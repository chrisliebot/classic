package chrisliebaer.chrisliebot.util.parser;

import com.joestelmach.natty.Parser;
import lombok.NonNull;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Optional;
import java.util.TimeZone;

/**
 * A point in time at the beginning of a user provided string.
 *
 * @param instant   The parsed point in time.
 * @param remaining The text after the point in time, empty if there is none.
 */
public record LeadingDate(@NonNull Instant instant, @NonNull String remaining) {
	
	/**
	 * Uses the longest sequence of words at the beginning of the input that is a complete date expression.
	 *
	 * @param input  The string to parse.
	 * @param zoneId The time zone of dates without an explicit offset.
	 * @return The parsed date or an empty optional if the input does not start with a date.
	 */
	public static Optional<LeadingDate> parse(@NonNull String input, @NonNull ZoneId zoneId) {
		var parser = new Parser(TimeZone.getTimeZone(zoneId));
		
		String[] words = input.split("\\s+");
		for (int i = words.length; i > 0; i--) {
			try {
				var candidate = String.join(" ", Arrays.copyOfRange(words, 0, i));
				var groups = parser.parse(candidate);
				
				if (!groups.isEmpty() && groups.getFirst().getText().equals(candidate)) {
					var remaining = String.join(" ", Arrays.copyOfRange(words, i, words.length));
					return Optional.of(new LeadingDate(groups.getFirst().getDates().getFirst().toInstant(), remaining));
				}
			} catch (Throwable ignore) {
				// natty fails with various exceptions on input that is not a date
			}
		}
		return Optional.empty();
	}
}
