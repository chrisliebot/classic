package chrisliebaer.chrisliebot.abstraction.discord;

import chrisliebaer.chrisliebot.abstraction.ChrislieMessage;
import chrisliebaer.chrisliebot.abstraction.ChrislieOutput;
import chrisliebaer.chrisliebot.abstraction.LimiterConfig;
import lombok.Getter;
import lombok.NonNull;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import org.apache.commons.text.StringEscapeUtils;

public class DiscordMessage implements ChrislieMessage {
	
	@Getter private DiscordService service;
	@Getter private MessageReceivedEvent ev;
	
	@Getter private DiscordChannel channel;
	
	public DiscordMessage(@NonNull DiscordService service, @NonNull MessageReceivedEvent ev) {
		this.service = service;
		this.ev = ev;
		
		channel = DiscordChannel.of(service, ev.getChannel());
	}
	
	@Override
	public DiscordUser user() {
		return new DiscordUser(service, ev.getAuthor());
	}
	
	@Override
	public String message() {
		return ev.getMessage().getContentRaw();
	}
	
	@Override
	public ChrislieOutput reply(LimiterConfig limiter) {
		return channel.output(limiter, this);
	}
	
	@Override
	public String toString() {
		var message = ev.getMessage();
		var mentions = message.getMentions();
		var guild = ev.isFromGuild() ? "guild=" + ev.getGuild().getId() + ", " : "";
		var mentionedUsers = mentions.getUsers().stream().map(User::getId).toList();
		var mentionedRoles = mentions.getRoles().stream().map(Role::getId).toList();
		
		return "DiscordMessage(service=%s, channelType=%s, %schannel=%s, author=%s, id=%s, type=%s, mentionedUsers=%s, mentionedRoles=%s, content=\"%s\")".formatted(
				service.identifier(),
				ev.getChannelType(),
				guild,
				ev.getChannel().getId(),
				ev.getAuthor().getId(),
				message.getId(),
				message.getType(),
				mentionedUsers,
				mentionedRoles,
				StringEscapeUtils.escapeJava(message.getContentRaw()));
	}
}
