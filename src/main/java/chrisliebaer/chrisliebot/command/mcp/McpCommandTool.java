package chrisliebaer.chrisliebot.command.mcp;

import chrisliebaer.chrisliebot.Chrisliebot;
import chrisliebaer.chrisliebot.abstraction.ChrislieMessage;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordChannel;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordGuildChannel;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordService;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordUser;
import chrisliebaer.chrisliebot.command.ChrislieDispatcher;
import chrisliebaer.chrisliebot.command.ChrislieListener;
import chrisliebaer.chrisliebot.command.ListenerReference;
import chrisliebaer.chrisliebot.config.ContextResolver;
import chrisliebaer.chrisliebot.config.flex.FlexConf;
import chrisliebaer.chrisliebot.config.scope.Selector;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.exceptions.PermissionException;
import net.dv8tion.jda.api.utils.MarkdownUtil;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Makes a command available as MCP tool. The command is executed as if the caller had used it in the target channel, so
 * the scopes and limits of the chat command apply.
 */
@Slf4j
class McpCommandTool {
	
	private static final String ARG_ARGUMENT = "argument";
	private static final String ARG_TARGET = "target";
	
	private static final String SCHEMA = """
			{
				"type": "object",
				"properties": {
					"argument": {
						"type": "string",
						"maxLength": 2000,
						"description": "Everything a chat user would write after the command name. Do not include the command name itself."
					},
					"target": %s
				},
				"required": ["argument", "target"],
				"additionalProperties": false
			}
			""".formatted(McpTarget.SCHEMA);
	
	private static final int MAX_ATTRIBUTION_LENGTH = 200;
	
	private final Chrisliebot bot;
	private final ContextResolver resolver;
	private final DiscordService service;
	
	private final String name;
	private final ChrislieListener.Command command;
	private final String help;
	
	/**
	 * @param ref  Reference to the command.
	 * @param help Help text of the command.
	 */
	McpCommandTool(@NonNull Chrisliebot bot, @NonNull ContextResolver resolver, @NonNull DiscordService service,
				   @NonNull ListenerReference ref, @NonNull String help) {
		this.bot = bot;
		this.resolver = resolver;
		this.service = service;
		this.help = help;
		name = ref.name();
		command = (ChrislieListener.Command) ref.envelope().listener();
	}
	
	McpSyncTool tool() {
		var definition = Tool.builder(name, McpJsonDefaults.getMapper(), SCHEMA)
				.description("Chrisliebot command `" + name + "`. " + help)
				.build();
		return McpSyncTool.of(definition, this::call);
	}
	
	private McpSyncResponse<CallToolOutcome> call(McpRequestContext request, CallToolRequest call) {
		var caller = McpCaller.of(request);
		var argument = (String) call.arguments().get(ARG_ARGUMENT);
		var target = McpTarget.of((Map<?, ?>) call.arguments().get(ARG_TARGET));
		
		log.info("MCP tool `{}` called by {} in {} with argument: {}", name, caller, target, argument);
		try {
			return McpSyncResponse.result(execute(caller, target, argument));
		} catch (RejectedException e) {
			return McpSyncResponse.result(result(e.getMessage(), true));
		} catch (ChrislieListener.ListenerException e) {
			log.error("MCP tool `{}` failed for {} in {} with argument: {}", name, caller, target, argument, e);
			return McpSyncResponse.result(result("The command failed with an internal error.", true));
		}
	}
	
	private CallToolResult execute(McpCaller caller, McpTarget target, String argument) throws RejectedException, ChrislieListener.ListenerException {
		var user = service.user(caller.requireDiscordId())
				.orElseThrow(() -> new RejectedException("The linked Discord account does not exist."));
		
		var message = new McpCommandMessage(user, channel(user, target), new ChrislieDispatcher.CommandParse(name, argument));
		
		var ctx = resolver.resolve(Selector::check, (ChrislieMessage) message);
		var ref = ctx.listener(command)
				.filter(r -> !ctx.flexConf().isSet(FlexConf.DISPATCHER_DISABLE) && !r.flexConf().isSet(FlexConf.DISPATCHER_DISABLE))
				.orElseThrow(() -> new RejectedException("This command is not available in the target."));
		
		command.execute(new ChrislieListener.Invocation(
				e -> log.error("MCP tool `{}` failed after its execution: {}", name, message, e),
				bot, message, ref, ctx, argument, name));
		
		var replies = message.replies();
		if (replies.isEmpty())
			throw new ChrislieListener.ListenerException("command did not reply during its execution");
		
		var text = replies.stream().map(McpCommandMessage.Reply::text).collect(Collectors.joining("\n\n"));
		var error = replies.stream().anyMatch(McpCommandMessage.Reply::error);
		
		if (!post(message))
			return result("The command was executed, but its reply could not be posted in the target. Do not repeat the command.\n\n" + text, true);
		
		return result(text, error);
	}
	
	/**
	 * @return The channel of the given target.
	 * @throws RejectedException If the target does not exist or the user is not allowed to write in it.
	 */
	private DiscordChannel channel(DiscordUser user, McpTarget target) throws RejectedException {
		return switch (target) {
			case McpTarget.DirectMessage() -> user.directMessage()
					.orElseThrow(() -> new RejectedException("The bot is unable to open a private chat with the user."));
			case McpTarget.GuildChannel(var channelId) -> service.channel(DiscordService.PREFIX_GUILD_CHANNEL + channelId)
					.map(DiscordGuildChannel.class::cast)
					.filter(channel -> channel.canTalk() && canTalk(channel, user))
					.orElseThrow(() -> new RejectedException("The channel does not exist, or the user or the bot can not write in it."));
		};
	}
	
	private boolean canTalk(DiscordGuildChannel channel, DiscordUser user) {
		return service.member(channel.channel().getGuild(), user.identifier())
				.map(channel.channel()::canTalk)
				.orElse(false);
	}
	
	/**
	 * Posts the replies in the channel of the message. The posted messages contain the user and the executed command.
	 * Errors and read-only replies are only meant for the caller and are not posted. Messages in private chats do not
	 * cause a push notification.
	 *
	 * @return {@code false} if Discord rejected a reply.
	 */
	private boolean post(McpCommandMessage message) {
		var invocation = StringUtils.abbreviate(name + " " + message.message(), MAX_ATTRIBUTION_LENGTH)
				.replaceAll("\\s+", " ")
				.replace('`', '\'')
				.trim();
		var attribution = "-# " + message.user().mention() + " hat " + MarkdownUtil.monospace(invocation) + " über MCP ausgeführt";
		
		try {
			for (var reply : message.replies()) {
				if (reply.error() || reply.readOnly())
					continue;
				
				// the allowed mentions of the reply do not change, so the attribution does not notify the user
				var data = MessageCreateBuilder.from(reply.data())
						.setContent(attribution + "\n" + reply.data().getContent())
						.setSuppressedNotifications(message.channel().isDirectMessage())
						.build();
				message.channel().messageChannel().sendMessage(data).complete();
			}
			return true;
		} catch (ErrorResponseException | PermissionException e) {
			log.warn("failed to post reply of MCP tool `{}` in channel {}", name, message.channel().identifier(), e);
			return false;
		}
	}
	
	static CallToolResult result(String text, boolean error) {
		return CallToolResult.builder()
				.addContent(TextContent.builder(text).build())
				.isError(error)
				.build();
	}
}
