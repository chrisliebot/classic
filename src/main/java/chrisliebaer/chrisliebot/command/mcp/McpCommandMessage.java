package chrisliebaer.chrisliebot.command.mcp;

import chrisliebaer.chrisliebot.abstraction.ChrislieMessage;
import chrisliebaer.chrisliebot.abstraction.ChrislieOutput;
import chrisliebaer.chrisliebot.abstraction.LimiterConfig;
import chrisliebaer.chrisliebot.abstraction.discord.AbstractDiscordOutput;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordChannel;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordService;
import chrisliebaer.chrisliebot.abstraction.discord.DiscordUser;
import chrisliebaer.chrisliebot.command.ChrislieDispatcher;
import lombok.Getter;
import lombok.NonNull;
import lombok.ToString;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Command invocation of an MCP client. Replies are collected instead of being sent to the channel.
 */
@ToString(onlyExplicitlyIncluded = true)
class McpCommandMessage implements ChrislieMessage {
	
	@Getter private final DiscordUser user;
	@Getter private final DiscordChannel channel;
	
	@ToString.Include private final ChrislieDispatcher.CommandParse parse;
	
	private final List<Reply> replies = new CopyOnWriteArrayList<>();
	
	McpCommandMessage(@NonNull DiscordUser user, @NonNull DiscordChannel channel, @NonNull ChrislieDispatcher.CommandParse parse) {
		this.user = user;
		this.channel = channel;
		this.parse = parse;
	}
	
	@Override
	public DiscordService service() {
		return channel.service();
	}
	
	@Override
	public String message() {
		return parse.args();
	}
	
	@Override
	public Optional<ChrislieDispatcher.CommandParse> forcedInvocation() {
		return Optional.of(parse);
	}
	
	@Override
	public ChrislieOutput reply(LimiterConfig limiter) {
		return new AbstractDiscordOutput<Void>() {
			
			private boolean error;
			private boolean readOnly;
			
			@Override
			public void markAsError() {
				error = true;
			}
			
			@Override
			public void markAsReadOnly() {
				readOnly = true;
			}
			
			@Override
			protected CompletableFuture<Void> send(AbstractDiscordOutput<Void>.SinkMessage message) {
				replies.add(new Reply(message.noUpload(), error, readOnly));
				return CompletableFuture.completedFuture(null);
			}
		};
	}
	
	/**
	 * @return The replies that were sent by the command so far.
	 */
	List<Reply> replies() {
		return List.copyOf(replies);
	}
	
	/**
	 * @param data     The Discord message.
	 * @param error    Set to {@code true} if the message informs the user about an error.
	 * @param readOnly Set to {@code true} if the message only displays information.
	 */
	record Reply(@NonNull MessageCreateData data, boolean error, boolean readOnly) {
		
		/**
		 * @return The content of the message, including its embeds, as markdown.
		 */
		String text() {
			return Stream.concat(Stream.of(data.getContent()), data.getEmbeds().stream().flatMap(Reply::lines))
					.filter(line -> line != null && !line.isBlank())
					.collect(Collectors.joining("\n"));
		}
		
		private static Stream<String> lines(MessageEmbed embed) {
			return Stream.concat(
					Stream.of(embed.getTitle(), embed.getDescription()),
					embed.getFields().stream().map(field -> field.getName() + ": " + field.getValue()));
		}
	}
}
