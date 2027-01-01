package chrisliebaer.chrisliebot.command.mcp;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URL;
import java.text.ParseException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Rejects requests without a valid OAuth access token. The {@link McpCaller} of accepted requests is stored in the
 * request attribute {@link #CALLER}.
 */
@Slf4j
class AccessTokenFilter extends HttpFilter {
	
	static final String CALLER = McpCaller.class.getName();
	
	private static final String BEARER = "Bearer ";
	
	// ID tokens have the same issuer and audience as access tokens, but lack this claim
	private static final String CLAIM_SCOPE = "scope";
	
	private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
	private final String scope;
	private final String userClaim;
	private final String challenge;
	
	/**
	 * @param jwks        Location of the public keys of the authorization server.
	 * @param issuer      Expected issuer of access tokens.
	 * @param clientId    Expected audience of access tokens.
	 * @param scope       Scope that access tokens must contain.
	 * @param userClaim   Claim with the Discord user id.
	 * @param metadataUrl Public location of the protected resource metadata.
	 */
	AccessTokenFilter(@NonNull URL jwks, @NonNull String issuer, @NonNull String clientId,
					  @NonNull String scope, @NonNull String userClaim, @NonNull String metadataUrl) {
		this.scope = scope;
		this.userClaim = userClaim;
		challenge = "Bearer resource_metadata=\"" + metadataUrl + "\", scope=\"" + scope + "\"";
		
		processor.setJWSKeySelector(new JWSVerificationKeySelector<>(
				Set.of(JWSAlgorithm.RS256, JWSAlgorithm.ES256),
				JWKSourceBuilder.create(jwks, new JwkSetRetriever()).build()));
		processor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(
				clientId,
				new JWTClaimsSet.Builder().issuer(issuer).build(),
				Set.of("sub", "exp", CLAIM_SCOPE)));
	}
	
	@Override
	protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
		var header = request.getHeader("Authorization");
		if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
			reject(response, HttpServletResponse.SC_UNAUTHORIZED, challenge);
			return;
		}
		
		McpCaller caller;
		try {
			var claims = processor.process(header.substring(BEARER.length()).trim(), null);
			
			if (!List.of(claims.getStringClaim(CLAIM_SCOPE).split(" ")).contains(scope)) {
				log.debug("access token of {} lacks scope {}", claims.getSubject(), scope);
				reject(response, HttpServletResponse.SC_FORBIDDEN, challenge + ", error=\"insufficient_scope\"");
				return;
			}
			
			caller = new McpCaller(claims.getSubject(), Optional.ofNullable(claims.getStringClaim(userClaim)));
		} catch (ParseException | BadJOSEException e) {
			log.debug("rejected access token", e);
			reject(response, HttpServletResponse.SC_UNAUTHORIZED, challenge + ", error=\"invalid_token\"");
			return;
		} catch (KeySourceException e) {
			log.warn("unable to fetch public keys of authorization server", e);
			response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		} catch (JOSEException e) {
			throw new ServletException("failed to process access token", e);
		}
		
		request.setAttribute(CALLER, caller);
		chain.doFilter(request, response);
	}
	
	private static void reject(HttpServletResponse response, int status, String challenge) {
		response.setHeader("WWW-Authenticate", challenge);
		response.setStatus(status);
	}
}
