package dev.rok.crittermod.importer;

import dev.rok.crittermod.session.RunHistory;
import dev.rok.crittermod.session.SafariSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogScannerMidnightTest {

	@TempDir
	Path logs;

	private static final LocalDate DAY = LocalDate.of(2026, 9, 2);

	private static String chat(String time, String message) {
		return "[" + time + "] [Render thread/INFO]: [CHAT] " + message;
	}

	private static String fox(String time) {
		return chat(time, "CAPTURE! You caught a Foxtrot and gained a Foxtrot Shard!");
	}

	private static String bird(String time) {
		return chat(time, "CAPTURE! You caught a Bluebird and gained a Bluebird Shard!");
	}

	private static long at(LocalDate day, int h, int m) {
		return LocalDateTime.of(day, java.time.LocalTime.of(h, m))
			.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
	}

	/** latest.log, last written at {@code endTime} on {@link #DAY}. */
	private void latest(LocalDateTime lastWritten, String... lines) throws IOException {
		Path file = logs.resolve("latest.log");
		Files.write(file, List.of(lines));
		Files.setLastModifiedTime(file, FileTime.from(lastWritten.atZone(ZoneId.systemDefault()).toInstant()));
	}

	@Test
	void twentyOneMinutesOverMidnightIsTwoRuns() throws IOException {
		latest(DAY.atTime(0, 25),
			"[23:58:00] [main/INFO]: Setting user: Me",
			fox("23:59:00"),
			bird("00:20:00"));

		List<SafariSession> runs = LogScanner.scan(logs, null);
		assertEquals(2, runs.size());
		assertEquals(at(DAY.minusDays(1), 23, 59), runs.get(0).startedAtMillis());
		assertEquals(at(DAY, 0, 20), runs.get(1).startedAtMillis());
		assertTrue(runs.get(0).startedAtMillis() < runs.get(1).startedAtMillis(), "chronological");
		assertEquals(0, runs.get(0).durationMillis());
		assertEquals(0, runs.get(1).durationMillis());
	}

	@Test
	void twoMinutesOverMidnightIsOneRun() throws IOException {
		latest(DAY.atTime(0, 5),
			fox("23:59:00"),
			bird("00:01:00"));

		List<SafariSession> runs = LogScanner.scan(logs, "Me");
		assertEquals(1, runs.size());
		assertEquals(at(DAY.minusDays(1), 23, 59), runs.getFirst().startedAtMillis());
		assertEquals(2 * 60_000, runs.getFirst().durationMillis());
		assertEquals(2, runs.getFirst().partyTotal());
	}

	@Test
	void sameDayLatestLogIsUnchanged() throws IOException {
		latest(DAY.atTime(18, 0), fox("17:00:00"), bird("17:05:00"));
		List<SafariSession> runs = LogScanner.scan(logs, "Me");
		assertEquals(1, runs.size());
		assertEquals(at(DAY, 17, 0), runs.getFirst().startedAtMillis());
		assertEquals(5 * 60_000, runs.getFirst().durationMillis());
	}

	@Test
	void rotatedLogStartsOnItsNamedDayAndRollsOver() throws IOException {
		Files.write(logs.resolve("2026-09-01-1.log"), List.of(fox("23:59:00"), bird("00:01:00")));
		latest(DAY.atTime(12, 0), fox("10:00:00"));

		List<SafariSession> runs = LogScanner.scan(logs, "Me");
		assertEquals(2, runs.size());
		assertEquals(at(LocalDate.of(2026, 9, 1), 23, 59), runs.get(0).startedAtMillis());
		assertEquals(2 * 60_000, runs.get(0).durationMillis());
		assertEquals(at(DAY, 10, 0), runs.get(1).startedAtMillis());
	}

	@Test
	void midnightSeenOnlyInNonChatLinesStillCounts() throws IOException {
		// Chat at 22:00 one day and 23:00 the next; the clock passing midnight shows in
		// the other log lines between them.
		latest(DAY.atTime(23, 30),
			fox("22:00:00"),
			"[23:59:59] [Render thread/INFO]: something",
			"[00:00:01] [Render thread/INFO]: something else",
			bird("23:00:00"));

		List<SafariSession> runs = LogScanner.scan(logs, "Me");
		assertEquals(2, runs.size());
		assertEquals(at(DAY.minusDays(1), 22, 0), runs.get(0).startedAtMillis());
		assertEquals(at(DAY, 23, 0), runs.get(1).startedAtMillis());
	}

	@Test
	void clockGoingBackAnHourIsNotANewDay() throws IOException {
		latest(DAY.atTime(4, 0), fox("02:50:00"), bird("02:10:00"));
		List<SafariSession> runs = LogScanner.scan(logs, "Me");
		assertEquals(1, runs.size());
		assertEquals(at(DAY, 2, 50), runs.getFirst().startedAtMillis());
	}

	/** Offline end-to-end: replay a synthetic log and import it twice. */
	@Test
	void importingTheSameSingleCatchLogTwiceIsIdempotent(@TempDir Path config) throws IOException {
		latest(DAY.atTime(18, 0), "[17:00:00] [main/INFO]: Setting user: Me", fox("17:00:00"));
		RunHistory.load(config.resolve("crittermod-runs.json"));
		try {
			assertEquals(1, RunHistory.importRuns(LogScanner.scan(logs, null)).added());
			assertEquals(0, RunHistory.importRuns(LogScanner.scan(logs, null)).added());
			RunHistory.load(config.resolve("crittermod-runs.json"));
			assertEquals(1, RunHistory.size());
			assertEquals(0, RunHistory.importRuns(LogScanner.scan(logs, null)).added(), "after reload too");
		} finally {
			RunHistory.load(null);
		}
	}
}
