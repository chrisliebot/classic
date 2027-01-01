package chrisliebaer.chrisliebot.command.mcp;

/**
 * Thrown if a tool call is not executed. The message is sent to the MCP client.
 */
class RejectedException extends Exception {
	
	RejectedException(String message) {
		super(message);
	}
}
