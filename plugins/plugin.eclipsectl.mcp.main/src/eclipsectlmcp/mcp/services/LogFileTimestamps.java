package eclipsectlmcp.mcp.services;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Timestamp used at the start of the file names written to {@code .logs/eclipsectl}
 * (launch logs, coverage exports): UTC, {@code yyyy-MM-dd'T'HH'h'mm'm'ss'Z'}, e.g.
 * {@code 2026-12-10T19h38m01Z}. Safe on every file system and sorts chronologically.
 */
final class LogFileTimestamps {
	private static final DateTimeFormatter FORMAT =
			DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH'h'mm'm'ss'Z'").withZone(ZoneOffset.UTC);

	private LogFileTimestamps() {}

	static String format(Instant time) {
		return FORMAT.format(time);
	}
}
