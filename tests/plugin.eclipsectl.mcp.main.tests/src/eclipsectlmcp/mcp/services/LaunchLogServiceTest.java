package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class LaunchLogServiceTest {
	private static final LocalDateTime TIME = LocalDateTime.of(2026, 12, 9, 14, 5, 7, 123_000_000);

	private Path temp;

	@BeforeEach public void createDirectory() throws Exception { temp = Files.createTempDirectory("launch-log-"); }

	@AfterEach public void removeDirectory() throws Exception {
		if (temp != null) {
			try (var paths = Files.walk(temp)) {
				for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
			}
		}
	}

	@Test
	public void namesLogFileWithTimestampFirstAndNoLaunchId() throws Exception {
		Path file = LaunchLogService.createLogFile(temp, "My App [run]", TIME);

		assertEquals("2026-12-09_14-05-07_My_App__run_.log", file.getFileName().toString());
		assertTrue(Files.isRegularFile(file));
	}

	@Test
	public void addsSuffixWhenLaunchesStartInTheSameSecond() throws Exception {
		Path first = LaunchLogService.createLogFile(temp, "Foo", TIME);
		Path second = LaunchLogService.createLogFile(temp, "Foo", TIME);
		Path third = LaunchLogService.createLogFile(temp, "Foo", TIME);

		assertEquals("2026-12-09_14-05-07_Foo.log", first.getFileName().toString());
		assertEquals("2026-12-09_14-05-07-1_Foo.log", second.getFileName().toString());
		assertEquals("2026-12-09_14-05-07-2_Foo.log", third.getFileName().toString());
	}

	@Test
	public void truncatesLongConfigurationNames() throws Exception {
		Path file = LaunchLogService.createLogFile(temp, "x".repeat(200), TIME);

		assertEquals("2026-12-09_14-05-07_" + "x".repeat(128) + ".log", file.getFileName().toString());
	}
}
