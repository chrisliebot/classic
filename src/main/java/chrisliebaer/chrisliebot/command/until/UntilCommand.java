package chrisliebaer.chrisliebot.command.until;

import chrisliebaer.chrisliebot.C;
import chrisliebaer.chrisliebot.abstraction.ChrislieFormat;
import chrisliebaer.chrisliebot.command.ChrislieListener;
import chrisliebaer.chrisliebot.command.ListenerReference;
import chrisliebaer.chrisliebot.config.ChrislieContext;
import chrisliebaer.chrisliebot.config.flex.CommonFlex;
import chrisliebaer.chrisliebot.util.ErrorOutputBuilder;
import chrisliebaer.chrisliebot.util.parser.LeadingDate;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

// TODO: port to new v3 architecture
public class UntilCommand implements ChrislieListener.Command {
	
	private static final ErrorOutputBuilder ERROR_INVALID_DATE = ErrorOutputBuilder.generic("Ich seh da nichts was einen Zeitpunkt darstellt.");
	
	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("EE dd.MM.yyyy HH:mm:ss", Locale.GERMAN);
	
	@Override
	public Optional<String> help(ChrislieContext ctx, ListenerReference ref) throws ListenerException {
		return Optional.of("Zeigt, welchen Zeitpunkt und Text der Timer-Befehl aus einer Eingabe liest, ohne einen Timer anzulegen: tomorrow 18:00 Pizza");
	}
	
	@Override
	public void execute(Invocation invc) throws ListenerException {
		var zoneId = CommonFlex.ZONE_ID().getOrFail(invc);
		
		var maybeDate = LeadingDate.parse(invc.arg(), zoneId);
		if (maybeDate.isEmpty()) {
			ERROR_INVALID_DATE.write(invc).send();
			return;
		}
		
		var date = maybeDate.get();
		long diff = Duration.between(Instant.now(), date.instant()).toMillis();
		
		String pre = diff < 0 ? "war vor" : "ist in";
		
		var reply = invc.reply();
		reply.markAsReadOnly();
		reply.description(out -> {
			out.appendEscape("Das Datum ").appendEscape(DATE_FORMAT.format(date.instant().atZone(zoneId)), ChrislieFormat.HIGHLIGHT)
					.appendEscape(" ").appendEscape(pre).appendEscape(" ").appendEscape(C.durationToString(diff), ChrislieFormat.HIGHLIGHT);
			
			if (!date.remaining().isEmpty())
				out.appendEscape(", Text: ").appendEscape(date.remaining(), ChrislieFormat.HIGHLIGHT);
		}).send();
	}
}
