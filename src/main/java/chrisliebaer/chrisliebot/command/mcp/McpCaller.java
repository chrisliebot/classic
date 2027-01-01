package chrisliebaer.chrisliebot.command.mcp;

import io.modelcontextprotocol.modern.server.McpRequestContext;
import lombok.NonNull;

import java.util.Optional;

/**
 * The user who authorized the MCP client.
 *
 * @param subject   Identifier of the user at the authorization server.
 * @param discordId Discord user id, empty if the user has not linked a Discord account.
 */
record McpCaller(@NonNull String subject, @NonNull Optional<String> discordId) {
	
	/**
	 * @return The caller that was authenticated by {@link AccessTokenFilter}.
	 */
	static McpCaller of(McpRequestContext request) {
		return (McpCaller) request.transportContext().get(AccessTokenFilter.CALLER);
	}
	
	String requireDiscordId() throws RejectedException {
		return discordId.orElseThrow(() -> new RejectedException("The user has to link a Discord account to their login first."));
	}
}
