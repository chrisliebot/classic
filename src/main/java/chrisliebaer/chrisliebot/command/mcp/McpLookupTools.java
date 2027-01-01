package chrisliebaer.chrisliebot.command.mcp;

import chrisliebaer.chrisliebot.abstraction.discord.DiscordGuild;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordGuildChannel;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordService;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.McpSchema.ToolAnnotations;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.attribute.ICategorizableChannel;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Tools to find the id of a Discord channel. Results only contain servers the caller is a member of and channels the
 * caller can read. Permissions are requested from Discord for each call, because the member cache of the service may
 * contain permissions that the caller has lost.
 */
@Slf4j
class McpLookupTools {
	
	private static final String ARG_SERVER = "serverId";
	private static final String ARG_SEARCH = "search";
	
	private static final String SERVERS_SCHEMA = """
			{
				"type": "object",
				"properties": {
					"search": {"type": "string", "minLength": 1, "description": "Only return servers with this text in their name. Omit it to get all servers."}
				},
				"additionalProperties": false
			}
			""";
	
	private static final String CHANNELS_SCHEMA = """
			{
				"type": "object",
				"properties": {
					"serverId": {"type": "string", "pattern": "^[0-9]{17,20}$", "description": "Id of the server from list_servers."},
					"search": {"type": "string", "minLength": 1, "description": "Only return channels with this text in their name. Omit it to get all channels of the server."}
				},
				"required": ["serverId"],
				"additionalProperties": false
			}
			""";
	
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	
	private final DiscordService service;
	
	McpLookupTools(@NonNull DiscordService service) {
		this.service = service;
	}
	
	List<McpSyncTool> tools() {
		return List.of(
				tool("list_servers", SERVERS_SCHEMA, this::servers,
						"Returns the Discord servers that both the user and Chrisliebot are members of."),
				tool("list_channels", CHANNELS_SCHEMA, this::channels,
						"Returns the text channels and threads of one Discord server that the user can read, grouped by category. "
								+ "The group without a category contains the channels that are not part of any category. "
								+ "Commands can only target channels with canWrite set to true."));
	}
	
	private static McpSyncTool tool(String name, String schema, Lookup lookup, String description) {
		var definition = Tool.builder(name, McpJsonDefaults.getMapper(), schema)
				.description(description)
				.annotations(ToolAnnotations.builder().readOnlyHint(true).build())
				.build();
		return McpSyncTool.of(definition, (request, call) -> call(name, lookup, request, call));
	}
	
	private static McpSyncResponse<CallToolOutcome> call(String name, Lookup lookup, McpRequestContext request, CallToolRequest call) {
		var caller = McpCaller.of(request);
		var arguments = Optional.ofNullable(call.arguments()).orElse(Map.of());
		
		log.info("MCP tool `{}` called by {} with arguments: {}", name, caller, arguments);
		try {
			return McpSyncResponse.result(McpCommandTool.result(GSON.toJson(lookup.execute(caller.requireDiscordId(), arguments)), false));
		} catch (RejectedException e) {
			return McpSyncResponse.result(McpCommandTool.result(e.getMessage(), true));
		}
	}
	
	private JsonArray servers(String discordId, Map<String, Object> arguments) {
		var requests = service.jda().getGuilds().stream()
				.filter(guild -> matches(guild.getName(), arguments))
				.map(guild -> service.fetchMember(guild, discordId))
				.toList();
		
		var servers = new JsonArray();
		for (var request : requests) {
			request.join().ifPresent(member -> {
				var server = new JsonObject();
				server.addProperty("id", member.getGuild().getId());
				server.addProperty("name", member.getGuild().getName());
				servers.add(server);
			});
		}
		return servers;
	}
	
	private JsonArray channels(String discordId, Map<String, Object> arguments) throws RejectedException {
		var member = Optional.ofNullable(service.jda().getGuildById((String) arguments.get(ARG_SERVER)))
				.flatMap(guild -> service.fetchMember(guild, discordId).join())
				.orElseThrow(() -> new RejectedException("The server does not exist, or the user or the bot is not a member of it."));
		
		var channelsByCategory = new LinkedHashMap<Optional<String>, JsonArray>();
		new DiscordGuild(service, member.getGuild()).channels().stream()
				.map(DiscordGuildChannel::channel)
				.filter(channel -> !(channel instanceof AudioChannel))
				.filter(channel -> canRead(member, channel) && matches(channel.getName(), arguments))
				.forEach(channel -> channelsByCategory.computeIfAbsent(category(channel), c -> new JsonArray()).add(toJson(member, channel)));
		
		var groups = new JsonArray();
		channelsByCategory.forEach((category, channels) -> {
			var group = new JsonObject();
			category.ifPresent(name -> group.addProperty("category", name));
			group.add("channels", channels);
			groups.add(group);
		});
		return groups;
	}
	
	/**
	 * @return Name of the category of the channel. Threads are part of the category of their parent channel.
	 */
	private static Optional<String> category(GuildMessageChannel channel) {
		var categorized = channel instanceof ThreadChannel thread ? thread.getParentChannel() : channel;
		return categorized instanceof ICategorizableChannel categorizable
				? Optional.ofNullable(categorizable.getParentCategory()).map(Category::getName)
				: Optional.empty();
	}
	
	private static boolean canRead(Member member, GuildMessageChannel channel) {
		// the permissions of a private thread do not reveal whether the member was invited to it
		if (channel instanceof ThreadChannel thread && !thread.isPublic())
			return false;
		
		return member.hasPermission(channel, Permission.VIEW_CHANNEL);
	}
	
	private static JsonObject toJson(Member member, GuildMessageChannel channel) {
		var json = new JsonObject();
		json.addProperty("id", channel.getId());
		json.addProperty("name", channel.getName());
		
		if (channel instanceof ThreadChannel thread)
			json.addProperty("threadOf", thread.getParentChannel().getName());
		else if (channel instanceof StandardGuildMessageChannel standard && standard.getTopic() != null)
			json.addProperty("description", standard.getTopic());
		
		json.addProperty("canWrite", channel.canTalk() && channel.canTalk(member));
		return json;
	}
	
	private static boolean matches(String name, Map<String, Object> arguments) {
		var search = (String) arguments.get(ARG_SEARCH);
		return search == null || StringUtils.containsIgnoreCase(name, search);
	}
	
	@FunctionalInterface
	private interface Lookup {
		
		JsonArray execute(String discordId, Map<String, Object> arguments) throws RejectedException;
	}
}
