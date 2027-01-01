package chrisliebaer.chrisliebot.command.mcp;

import lombok.NonNull;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Channel in which a command is executed.
 */
sealed interface McpTarget {
	
	/**
	 * JSON schema of the tool argument that is parsed by {@link #of(Map)}.
	 */
	String SCHEMA = """
			{
				"description": "Channel in which the command is executed. Replies are posted in this channel, except errors and read-only output. Timers are sent to the channel in which they were created.",
				"oneOf": [
					{
						"type": "object",
						"description": "Private chat with the user. Use this by default.",
						"properties": {
							"type": {"const": "dm"}
						},
						"required": ["type"],
						"additionalProperties": false
					},
					{
						"type": "object",
						"description": "Channel of a Discord server. Posts are public. The user and the bot need write permission.",
						"properties": {
							"type": {"const": "channel"},
							"channelId": {
								"type": "string",
								"pattern": "^[0-9]{17,20}$",
								"description": "Channel id from list_channels or from a channel link (https://discord.com/channels/<server id>/<channel id>)."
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
