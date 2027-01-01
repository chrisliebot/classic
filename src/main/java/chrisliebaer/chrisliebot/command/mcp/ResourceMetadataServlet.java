package chrisliebaer.chrisliebot.command.mcp;

import com.google.gson.Gson;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Publishes the OAuth protected resource metadata (RFC 9728). MCP clients use it to find the authorization server.
 */
class ResourceMetadataServlet extends HttpServlet {
	
	private final String metadata;
	
	ResourceMetadataServlet(@NonNull String resource, @NonNull String issuer, @NonNull String scope) {
		metadata = new Gson().toJson(Map.of(
				"resource", resource,
				"resource_name", "Chrisliebot",
				"authorization_servers", List.of(issuer),
				"scopes_supported", List.of(scope),
				"bearer_methods_supported", List.of("header")));
	}
	
	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		response.setContentType("application/json");
		response.getWriter().write(metadata);
	}
}
