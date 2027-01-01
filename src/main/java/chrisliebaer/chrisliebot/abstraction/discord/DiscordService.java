package chrisliebaer.chrisliebot.abstraction.discord;

import chrisliebaer.chrisliebot.Chrisliebot;
import chrisliebaer.chrisliebot.abstraction.ChrislieChannel;
import chrisliebaer.chrisliebot.abstraction.ChrislieMessage;
import chrisliebaer.chrisliebot.abstraction.ChrislieService;
import chrisliebaer.chrisliebot.abstraction.ChrislieUser;
import chrisliebaer.chrisliebot.abstraction.ServiceAttached;
import chrisliebaer.chrisliebot.command.ChrislieListener;
import chrisliebaer.chrisliebot.config.AliasSet;
import chrisliebaer.chrisliebot.config.ContextResolver;
import chrisliebaer.chrisliebot.config.flex.FlexConf;
import chrisliebaer.chrisliebot.config.scope.Selector;
import chrisliebaer.chrisliebot.util.BetterScheduledService;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.AbstractScheduledService;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ShutdownEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.hooks.SubscribeEvent;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.ErrorResponse;
import org.apache.commons.lang3.StringUtils;

import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static java.util.function.Predicate.not;

@Slf4j
public class DiscordService implements ChrislieService {
	
	public static final String PREFIX_GUILD_CHANNEL = "G:";
	public static final String PREFIX_PRIVATE_CHANNEL = "P:";
	public static final String SLASH_COMMAND_ARG_NAME = "args";
	
	@Getter private Chrisliebot bot;
	@Getter private JDA jda;
	@Getter private String identifier;
	private boolean updateSlashCommands;
	
	@Setter private Consumer<ChrislieMessage> sink;
	
	private ContextResolver ctxResolver;
	
	// keeps track of which guilds we have already registered our commands
	private final Set<Long> registeredGuilds = new HashSet<>();
	
	private final BetterScheduledService commandUpdaterService;
	
	private final Cache<MemberKey, Optional<Member>> memberCache = CacheBuilder.newBuilder()
			.expireAfterWrite(10, TimeUnit.MINUTES)
			.build();
	
	@SuppressWarnings("ThisEscapedInObjectConstruction")
	public DiscordService(Chrisliebot bot, JDA jda, String identifier, boolean updateSlashCommands) {
		this.bot = bot;
		this.jda = jda;
		this.identifier = identifier;
		this.updateSlashCommands = updateSlashCommands;
		
		jda.addEventListener(this);
		
		commandUpdaterService = new BetterScheduledService(this::refreshGuildCommands,
				AbstractScheduledService.Scheduler.newFixedDelaySchedule(0, 1, TimeUnit.HOURS));
	}
	
	@Override
	public void awaitReady() throws InterruptedException {
		jda.awaitReady();
	}
	
	@Override
	public Optional<ChrislieChannel> channel(String identifier) {
		if (identifier.startsWith(PREFIX_GUILD_CHANNEL)) {
			var channel = jda.getChannelById(GuildMessageChannel.class, identifier.substring(PREFIX_GUILD_CHANNEL.length()));
			return channel == null ? Optional.empty() : Optional.of(new DiscordGuildChannel(this, channel));
		}
		if (identifier.startsWith(PREFIX_PRIVATE_CHANNEL)) {
			var maybeUser = retrieveUser(identifier.substring(PREFIX_PRIVATE_CHANNEL.length()));
			if (maybeUser.isEmpty())
				return Optional.empty();
			var future = maybeUser.get().openPrivateChannel().submit();
			try {
				var channel = future.get();
				return Optional.of(new DiscordPrivateChannel(this, channel));
			} catch (InterruptedException ignore) {
				Thread.currentThread().interrupt();
				return Optional.empty();
			} catch (ExecutionException | CancellationException ignore) {
				return Optional.empty();
			}
		}
		
		return Optional.empty();
	}
	
	@Override
	public Optional<DiscordUser> user(String identifier) {
		return retrieveUser(identifier).map(user -> new DiscordUser(this, user));
	}
	
	/**
	 * Fetches a user from the Discord API.
	 *
	 * @param identifier The id of the user.
	 * @return The user or an empty optional if no such user exists.
	 */
	private Optional<User> retrieveUser(String identifier) {
		try {
			return Optional.of(jda.retrieveUserById(identifier).complete());
		} catch (ErrorResponseException e) {
			if (e.getErrorResponse() == ErrorResponse.UNKNOWN_USER)
				return Optional.empty();
			throw e;
		}
	}
	
	/**
	 * Fetches a member from the Discord API. Results, including absent members, are cached for a limited time.
	 *
	 * @param guild  The guild to look up the member in.
	 * @param userId The id of the user.
	 * @return The member or an empty optional if the user is not part of the guild.
	 */
	public Optional<Member> member(Guild guild, String userId) {
		var key = new MemberKey(guild.getIdLong(), userId);
		var cached = memberCache.getIfPresent(key);
		if (cached != null)
			return cached;
		
		Optional<Member> member;
		try {
			member = Optional.of(guild.retrieveMemberById(userId).complete());
		} catch (ErrorResponseException e) {
			if (e.getErrorResponse() != ErrorResponse.UNKNOWN_MEMBER)
				throw e;
			member = Optional.empty();
		}
		memberCache.put(key, member);
		return member;
	}
	
	/**
	 * Fetches a member from the Discord API without using any cache.
	 *
	 * @param guild  The guild to look up the member in.
	 * @param userId The id of the user.
	 * @return The member or an empty optional if the user is not part of the guild.
	 */
	public CompletableFuture<Optional<Member>> fetchMember(Guild guild, String userId) {
		return guild.retrieveMemberById(userId)
				.useCache(false)
				.map(Optional::of)
				.onErrorMap(ErrorResponse.UNKNOWN_MEMBER::test, e -> Optional.empty())
				.submit();
	}
	
	@Override
	public Optional<DiscordGuild> guild(String identifier) {
		return Optional.ofNullable(jda.getGuildById(identifier))
				.map(guild -> new DiscordGuild(this, guild));
	}
	
	@Override
	public ChrislieUser botUser() {
		return new DiscordUser(this, jda.getSelfUser());
	}
	
	@SubscribeEvent
	public void onMessage(MessageReceivedEvent ev) {
		if (ev.getAuthor().isBot())
			return;
		
		var sink = this.sink;
		if (sink != null)
			sink.accept(new DiscordMessage(this, ev));
	}
	
	@Override
	public void announceResolver(@NonNull ContextResolver ctxResolver) {
		this.ctxResolver = ctxResolver;
		
		if (!commandUpdaterService.isRunning()) {
			commandUpdaterService.startAsync();
		}
	}
	
	private void refreshGuildCommands() {
		// need to wait for bot framework to announce resolver
		if (ctxResolver == null)
			return;
		
		if (!updateSlashCommands)
			return;
		
		try {
			
			// there is no easy way to check which guilds need to be updated with new commands, so we simply update all
			synchronized (registeredGuilds) {
				var guilds = new ArrayList<>(jda.getGuilds()); // returned list is immutable
				guilds.removeIf(guild -> registeredGuilds.contains(guild.getIdLong()));
				
				for (var guild : guilds) {
					try {
						registerCommandsOnGuild(guild);
						registeredGuilds.add(guild.getIdLong());
					} catch (ExecutionException e) {
						if (e.getCause() instanceof ErrorResponseException) {
							var ere = (ErrorResponseException) e.getCause();
							if (ere.getErrorCode() == 50001) {
								log.debug("missing permission to modify slash commands on guild {}", guild);
								registeredGuilds.add(guild.getIdLong());
							}
						} else {
							log.warn("failed to update commands on guild {}", guild, e);
						}
					} catch (TimeoutException e) {
						log.warn("ran out of time while updating guild {}", guild);
					}
				}
			}
		} catch (InterruptedException ignore) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			log.warn("failed to update guild commands", e);
		}
	}
	
	private void registerCommandsOnGuild(Guild guild) throws ExecutionException, InterruptedException, TimeoutException {
		
		var existing = guild.retrieveCommands().submit().get().stream().map(Command::getName).collect(Collectors.toSet());
		
		var update = guild.updateCommands();
		var chrislieGuild = new DiscordGuild(this, guild);
		
		var ctx = ctxResolver.resolve(Selector::check, chrislieGuild);
		var refs = ctx.listeners().values();
		
		// build list of command data for discord api from context refs
		var commandDatas = new ArrayList<SlashCommandData>();
		for (var ref : refs) {
			
			// check if dispatcher is disabled for command (inheritance will also make global disable flag visible)
			if (ctx.flexConf().isSet(FlexConf.DISPATCHER_DISABLE))
				continue;
			
			var aliases = ref.aliasSet();
			
			// get first alias as primary alias
			var maybeAlias = ref.aliasSet().get().values().stream()
					.filter(AliasSet.Alias::exposed)
					.map(AliasSet.Alias::name)
					.sorted()
					.filter(s -> s.length() >= 2) // magic number ¯\_(ツ)_/¯
					.findFirst();
			
			if (maybeAlias.isEmpty())
				continue;
			
			var alias = maybeAlias.get();
			
			var command = (ChrislieListener.Command) ref.envelope().listener();
			
			var help = Optional.ofNullable(ref.help());
			if (help.isEmpty()) {
				try {
					help = command.help(ctx, ref);
				} catch (ChrislieListener.ListenerException ignore) {}
			}
			if (help.isEmpty()) {
				help = Optional.of("Keine Hilfe verfügbar.");
			}
			
			commandDatas.add(Commands.slash(alias, StringUtils.abbreviate(help.get(), 100))
					.addOption(OptionType.STRING, SLASH_COMMAND_ARG_NAME, "Argumente für diesen befehl."));
		}
		
		// collect new commands
		var neww = commandDatas.stream()
				.map(SlashCommandData::getName)
				.filter(not(existing::contains))
				.collect(Collectors.toList());
		
		// check if online and local commands match
		for (var data : commandDatas) {
			existing.remove(data.getName());
		}
		
		if (!existing.isEmpty() || !neww.isEmpty()) {
			log.trace("updating commands for {}: (new: {}, removed: {}) {} total", chrislieGuild, neww, existing, commandDatas.size());
			update.addCommands(commandDatas).submit().get(5, TimeUnit.MINUTES);
		} else {
			log.trace("guild {} is already in sync", guild);
		}
	}
	
	@SubscribeEvent
	public void onGuildJoin(GuildJoinEvent ev) {
		refreshGuildCommands();
	}
	
	@SubscribeEvent
	public void onSlashCommand(SlashCommandInteractionEvent ev) {
		if (sink == null)
			return;
		
		var argsOpt = ev.getOption("args");
		var args = argsOpt == null ? "" : argsOpt.getAsString();
		
		var slashCommand = new DiscordSlashCommandMessage(this, ev);
		
		sink.accept(slashCommand);
		
		// if invoked command is doing asynchronous processing, we need to acknowledge the message ourself
		if (!ev.isAcknowledged())
			ev.deferReply().submit();
	}
	
	@Override
	public void exit() throws ServiceException {
		@SuppressWarnings("UnnecessaryFinalOnLocalVariableOrParameter") final var helper = new Object() {
			private final CountDownLatch latch = new CountDownLatch(1);
			
			@SubscribeEvent
			public void onShutdown(ShutdownEvent ev) {
				latch.countDown();
			}
		};
		
		// register helper to keep track shutdown event
		jda.addEventListener(helper);
		if (commandUpdaterService.isRunning())
			commandUpdaterService.stopAsync().awaitTerminated();
		jda.removeEventListener(this);
		jda.shutdownNow();
		
		// wait for shutdown event to occur
		try {
			helper.latch.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ServiceException("got interrupted while waiting for jda shutdown", e);
		}
	}
	
	public void traceMessage(@NonNull Message source, @NonNull Message result) {
		var sql = """
					INSERT INTO `discord_message_trace`
					(
						`channelId`, `messageId`,
						`sourceGuildId`, `sourceChannelId`, `sourceMessageId`, `sourceUserNickname`, `sourceUserId`,
						`sourceContent`
					) VALUES (
						?, ?, ?, ?, ?, ?, ?, ?
					) ON DUPLICATE KEY UPDATE
						`sourceGuildId` = ?,
						`sourceChannelId` = ?,
						`sourceMessageId` = ?,
						`sourceUserNickname` = ?,
						`sourceUserId` = ?,
						`sourceContent` = ?
				""";
		
		try (var conn = bot.sharedResources().dataSource().getConnection(); var stmt = conn.prepareStatement(sql)) {
			stmt.setLong(1, result.getChannel().getIdLong());
			stmt.setLong(2, result.getIdLong());
			
			// required twice because of ON DUPLICATE KEY UPDATE
			for (int i = 0; i < 2; i++) {
				int k = i * 6;
				
				if (source.isFromGuild())
					stmt.setLong(3 + k, source.getGuild().getIdLong());
				else
					stmt.setNull(3 + k, Types.BIGINT);
				
				stmt.setLong(4 + k, source.getChannel().getIdLong());
				stmt.setLong(5 + k, source.getIdLong());
				
				var user = source.getAuthor();
				stmt.setString(6 + k, user.getName());
				stmt.setLong(7 + k, user.getIdLong());
				stmt.setString(8 + k, source.getContentRaw());
			}
			
			
			
			stmt.executeUpdate();
		} catch (SQLException e) {
			log.error("error inserting message trace to database", e);
		}
	}
	
	public Optional<TraceMessageSource> fetchMessageTrace(@NonNull Message msg) {
		var sql = """
					SELECT `sourceGuildId`, `sourceChannelId`, `sourceMessageId`, `sourceUserNickname`, `sourceUserId`, `sourceContent`
					FROM discord_message_trace
					WHERE channelId = ? AND messageId = ?
					LIMIT 1
				""";
		
		try (var conn = bot.sharedResources().dataSource().getConnection(); var stmt = conn.prepareStatement(sql)) {
			stmt.setLong(1, msg.getChannel().getIdLong());
			stmt.setLong(2, msg.getIdLong());
			
			try (var rs = stmt.executeQuery()) {
				if (rs.next())
					return Optional.of(TraceMessageSource.fromResultSet(rs));
			}
		} catch (SQLException e) {
			log.error("error fetching trace from database", e);
		}
		return Optional.empty();
	}
	
	public static boolean isDiscord(ServiceAttached service) {
		return service.service() instanceof DiscordService;
	}
	
	private record MemberKey(long guildId, String userId) {}
}
