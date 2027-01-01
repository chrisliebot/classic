package chrisliebaer.chrisliebot.command.mcp;

import chrisliebaer.chrisliebot.Chrisliebot;
import chrisliebaer.chrisliebot.abstraction.ChrislieService;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordService;
import chrisliebaer.chrisliebot.command.ChrislieListener;
import chrisliebaer.chrisliebot.config.ChrislieContext;
import chrisliebaer.chrisliebot.config.ContextResolver;
import chrisliebaer.chrisliebot.config.scope.Selector;
import chrisliebaer.chrisliebot.util.GsonValidator;
import chrisliebaer.chrisliebot.util.VersionUtil;
import com.google.gson.JsonElement;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import jakarta.servlet.DispatcherType;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jetty.ee11.servlet.FilterHolder;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Positive;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runs an MCP server that allows MCP clients to execute commands on behalf of a Discord user. Clients authenticate with
 * access tokens of an external OAuth authorization server.
 *
 * <p>
 * The server does not support TLS and requires a reverse proxy that forwards the path of the public url and
 * {@code /.well-known/oauth-protected-resource}.
 * </p>
 */
@Slf4j
public class McpListener implements ChrislieListener {
	
	private static final String METADATA_PATH = "/.well-known/oauth-protected-resource";
	
	private static final String INSTRUCTIONS = "Commands of the Discord bot Chrisliebot. Replies are in German. Use list_servers and list_channels to get a channel id.";
	
	private Config cfg;
	private Server server;
	
	@Override
	public void fromConfig(GsonValidator gson, JsonElement json) throws ListenerException {
		cfg = gson.fromJson(json, Config.class);
		
		if (cfg.publicUrl.getPath().length() < 2)
			throw new ListenerException("public url of MCP server requires a path: " + cfg.publicUrl);
	}
	
	@Override
	public void init(Chrisliebot bot, ContextResolver resolver) {
		server = new Server(new InetSocketAddress(cfg.bind, cfg.port));
	}
	
	@Override
	public void start(Chrisliebot bot, ContextResolver resolver) throws ListenerException {
		var maybeService = bot.service(cfg.service);
		if (maybeService.isEmpty()) {
			log.warn("MCP server is not started, service does not exist: {}", cfg.service);
			return;
		}
		
		var service = maybeService
				.filter(DiscordService.class::isInstance)
				.map(DiscordService.class::cast)
				.orElseThrow(() -> new ListenerException("unknown discord service for MCP server: " + cfg.service));
		
		var mcp = McpServer.builder()
				.serverInfo(Implementation.builder("chrisliebot", VersionUtil.version()).title("Chrisliebot").build())
				.instructions(INSTRUCTIONS)
				.feature(ToolsFeature.ofSync(new ToolRepository(tools(bot, resolver, service))))
				.build();
		
		var path = cfg.publicUrl.getPath();
		var transport = HttpServletMcpTransport.builder(mcp)
				.endpoint(path)
				.contextExtractor(request -> McpTransportContext.create(
						Map.of(AccessTokenFilter.CALLER, request.getAttribute(AccessTokenFilter.CALLER))))
				.build();
		
		var metadataPath = METADATA_PATH + path;
		var filter = new AccessTokenFilter(cfg.jwks, cfg.issuer, cfg.clientId, cfg.scope, cfg.userClaim,
				cfg.publicUrl.resolve(metadataPath).toString());
		
		// the transport and every filter in front of it must support asynchronous requests
		var filterHolder = new FilterHolder(filter);
		filterHolder.setAsyncSupported(true);
		var transportHolder = new ServletHolder(transport);
		transportHolder.setAsyncSupported(true);
		
		var handler = new ServletContextHandler();
		handler.addFilter(filterHolder, path, EnumSet.of(DispatcherType.REQUEST));
		handler.addServlet(transportHolder, path);
		handler.addServlet(new ServletHolder(new ResourceMetadataServlet(cfg.publicUrl.toString(), cfg.issuer, cfg.scope)), metadataPath);
		
		server.setHandler(handler);
		try {
			server.start();
		} catch (Exception e) {
			throw new ListenerException("failed to start MCP server on " + cfg.bind + ":" + cfg.port, e);
		}
		log.info("MCP server for {} is listening on {}:{} with tools {}", cfg.publicUrl, cfg.bind, cfg.port, cfg.tools);
	}
	
	@Override
	public void stop(Chrisliebot bot, ContextResolver resolver) throws ListenerException {
		try {
			server.stop();
		} catch (Exception e) {
			throw new ListenerException("failed to stop MCP server", e);
		}
	}
	
	private Map<String, McpSyncTool> tools(Chrisliebot bot, ContextResolver resolver, DiscordService service) throws ListenerException {
		var ctx = resolver.resolve(Selector::check, (ChrislieService) service);
		
		var tools = new LinkedHashMap<String, McpSyncTool>();
		for (var lookup : new McpLookupTools(service).tools())
			tools.put(lookup.definition().name(), lookup);
		for (var name : cfg.tools)
			if (tools.putIfAbsent(name, tool(bot, resolver, service, ctx, name)) != null)
				throw new ListenerException("name of MCP tool is not unique: " + name);
		return tools;
	}
	
	private static McpSyncTool tool(Chrisliebot bot, ContextResolver resolver, DiscordService service, ChrislieContext ctx, String name) throws ListenerException {
		var ref = ctx.listener(name)
				.filter(r -> r.envelope().listener() instanceof Command)
				.orElseThrow(() -> new ListenerException("MCP tool is not a command of service " + service.identifier() + ": " + name));
		
		var help = Optional.ofNullable(ref.help());
		if (help.isEmpty())
			help = ((Command) ref.envelope().listener()).help(ctx, ref);
		
		return new McpCommandTool(bot, resolver, service, ref,
				help.orElseThrow(() -> new ListenerException("MCP tool requires a help text: " + name))).tool();
	}
	
	/**
	 * @param tools All tools by name.
	 */
	private record ToolRepository(Map<String, McpSyncTool> tools) implements McpSyncToolRepository {
		
		@Override
		public ToolsPage list(McpRequestContext ctx, String cursor) {
			return ToolsPage.of(tools.values().stream().map(McpSyncTool::definition).toList());
		}
		
		@Override
		public McpSyncTool find(McpRequestContext ctx, String name) {
			return tools.get(name);
		}
	}
	
	private static class Config {
		
		/**
		 * Name of the Discord service in the core config.
		 */
		private @NotBlank String service;
		
		/**
		 * Address and port of the HTTP server.
		 */
		private @NotBlank String bind;
		private @Positive int port;
		
		/**
		 * URL that is used by MCP clients.
		 */
		private @NotNull URI publicUrl;
		
		/**
		 * Issuer of the access tokens, must match the {@code iss} claim exactly.
		 */
		private @NotBlank String issuer;
		
		/**
		 * URL of the public keys of the issuer.
		 */
		private @NotNull URL jwks;
		
		/**
		 * OAuth client id of the MCP clients, must match the {@code aud} claim.
		 */
		private @NotBlank String clientId;
		
		/**
		 * Scope that access tokens must contain.
		 */
		private @NotBlank String scope;
		
		/**
		 * Claim of the access token with the Discord user id.
		 */
		private @NotBlank String userClaim;
		
		/**
		 * Names of the commands that are available as tools. Commands must reply synchronously.
		 */
		private @NotEmpty List<@NotBlank String> tools;
	}
}
