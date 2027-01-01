package chrisliebaer.chrisliebot.command.mcp;

import lombok.NonNull;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * The place a command is executed in on behalf of an MCP client.
 */
sealed interface McpTarget {
	
	/**
	 * JSON schema of the tool argument that is parsed by {@link #of(Map)}.
	 */
	String SCHEMA = """
			{
				"description": "Where the command is executed. Timers are delivered in the place they were created in. If the command changes something, its reply is also posted there and attributed to the user. Errors and replies that only display information are sent to you only.",
				"oneOf": [
					{
						"type": "object",
						"description": "Private chat between the user and the bot. Use this unless the user asked for a specific channel.",
						"properties": {
							"type": {"const": "dm"}
						},
						"required": ["type"],
						"additionalProperties": false
					},
					{
						"type": "object",
						"description": "Discord channel of a server. Posted replies are visible to everyone in the channel. Requires that the user can write in the channel.",
						"properties": {
							"type": {"const": "channel"},
							"channelId": {
								"type": "string",
								"pattern": "^[0-9]{17,20}$",
								"description": "Discord channel id from list_channels, or the last number of a channel link (https://discord.com/channels/<server>/<channel>)."
							}
						},
						"required": ["type", "channelId"],
						"additionalProperties": false
					}
				]
			}
			""";
	
	record DirectMessage() implements McpTarget {}
	
	record GuildChannel(@NonNull String channelId) implements McpTarget {
		
		private static final Pattern CHANNEL_ID = Pattern.compile("[0-9]{17,20}");
		
		public GuildChannel {
			if (!CHANNEL_ID.matcher(channelId).matches())
				throw new IllegalArgumentException("not a discord channel id: " + channelId);
		}
	}
	
	/**
	 * @param target The JSON object from the tool arguments.
	 * @return The target represented by the JSON object.
	 * @throws IllegalArgumentException If the JSON object does not match {@link #SCHEMA}.
	 */
	static McpTarget of(Map<?, ?> target) {
		return switch ((String) target.get("type")) {
			case "dm" -> new DirectMessage();
			case "channel" -> new GuildChannel((String) target.get("channelId"));
			default -> throw new IllegalArgumentException("unknown target type: " + target.get("type"));
		};
	}
}
