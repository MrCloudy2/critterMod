package dev.rok.crittermod.session;

import dev.rok.crittermod.parse.ChatParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunHistoryTest {

	@TempDir
	Path dir;
	private Path file;
	private RunHistory.Serializer originalSerializer;
	private RunHistory.Replacer originalReplacer;

	@BeforeEach
	void setUp() {
		file = dir.resolve("crittermod-runs.json");
		originalSerializer = RunHistory.serializer;
		originalReplacer = RunHistory.replacer;
		RunHistory.load(file);
	}

	@AfterEach
	void tearDown() {
		RunHistory.serializer = originalSerializer;
		RunHistory.replacer = originalReplacer;
		RunHistory.load(null);
	}

	private static SafariSession run(long start, String... lines) {
		SafariSession session = new SafariSession("Me", start);
		long t = start;
		for (String line : lines) {
			session.record(ChatParser.parse(line, "Me"), t);
			t += 30_000;
		}
		return session;
	}

	private static final String FOX = "CAPTURE! You caught a Foxtrot and gained a Foxtrot Shard!";
	private static final String BIRD = "CAPTURE! You caught a Bluebird and gained a Bluebird Shard!";

	private List<Path> siblings(String contains) throws IOException {
		try (Stream<Path> files = Files.list(dir)) {
			return files.filter(p -> p.getFileName().toString().contains(contains)).toList();
		}
	}

	// --- durability ----------------------------------------------------------

	@Test
	void normalSaveLeavesNoTemporaryFiles() throws IOException {
		RunHistory.record(run(1_000, FOX));
		RunHistory.load(file);
		assertEquals(1, RunHistory.size());
		assertTrue(siblings(".tmp").isEmpty());
	}

	@Test
	void unreadableOriginalIsKeptBeforeTheNextSave() throws IOException {
		byte[] broken = "[{\"started\": 1, oops".getBytes(StandardCharsets.UTF_8);
		Files.write(file, broken);

		RunHistory.load(file);
		assertEquals(0, RunHistory.size(), "unreadable history loads as empty");
		RunHistory.record(run(5_000, FOX));

		List<Path> kept = siblings(".unreadable-");
		assertEquals(1, kept.size(), "original copied aside");
		assertArrayEquals(broken, Files.readAllBytes(kept.getFirst()));

		RunHistory.load(file);
		assertEquals(1, RunHistory.size(), "new file is readable and holds the new run");
	}

	@Test
	void serializationFailureKeepsTheLastReadableFile() throws IOException {
		RunHistory.record(run(1_000, FOX));
		byte[] good = Files.readAllBytes(file);

		RunHistory.serializer = runs -> {
			throw new IllegalStateException("simulated serialisation failure");
		};
		assertDoesNotThrow(() -> RunHistory.record(run(100_000, BIRD)));
		assertEquals(2, RunHistory.size(), "still usable in memory");
		assertArrayEquals(good, Files.readAllBytes(file), "file untouched");
		assertTrue(siblings(".tmp").isEmpty(), "no temp file left behind");

		RunHistory.serializer = originalSerializer;
		RunHistory.record(run(200_000, FOX));
		RunHistory.load(file);
		assertEquals(3, RunHistory.size(), "next save catches up");
	}

	@Test
	void replacementFailureKeepsTheLastReadableFile() throws IOException {
		RunHistory.record(run(1_000, FOX));
		byte[] good = Files.readAllBytes(file);

		RunHistory.replacer = (temporary, target) -> {
			throw new IOException("simulated replace failure");
		};
		assertDoesNotThrow(() -> RunHistory.record(run(100_000, BIRD)));
		assertEquals(2, RunHistory.size());
		assertArrayEquals(good, Files.readAllBytes(file), "file untouched");
		assertTrue(siblings(".tmp").isEmpty(), "temp file cleaned up");

		RunHistory.replacer = originalReplacer;
		RunHistory.record(run(200_000, FOX));
		RunHistory.load(file);
		assertEquals(3, RunHistory.size());
	}

	@Test
	void replacementWritesTheWholeFileBeforeSwapping() throws IOException {
		RunHistory.record(run(1_000, FOX));
		byte[] good = Files.readAllBytes(file);
		RunHistory.replacer = (temporary, target) -> {
			// At the moment of replacement the target is still the old file and the
			// temporary is a complete, separate sibling.
			assertEquals(target.getParent(), temporary.getParent());
			assertArrayEquals(good, Files.readAllBytes(target));
			assertTrue(new String(Files.readAllBytes(temporary), StandardCharsets.UTF_8).trim().endsWith("]"));
			originalReplacer.replace(temporary, target);
		};
		RunHistory.record(run(100_000, BIRD));
		RunHistory.load(file);
		assertEquals(2, RunHistory.size());
	}

	// --- idempotent import ---------------------------------------------------

	@Test
	void importingTheSameSingleCatchRunTwiceAddsNothingTheSecondTime() {
		assertEquals(1, RunHistory.importRuns(List.of(run(1_000, FOX))).added());
		assertEquals(0, RunHistory.importRuns(List.of(run(1_000, FOX))).added());
		assertEquals(1, RunHistory.size());
	}

	@Test
	void distinctNearbyInstantRunsStaySeparate() {
		RunHistory.importRuns(List.of(run(1_000, FOX)));
		// Thirty seconds later: a different run.
		assertEquals(1, RunHistory.importRuns(List.of(run(31_000, FOX))).added());
		// Same moment, different catch: not the same run either.
		assertEquals(1, RunHistory.importRuns(List.of(run(1_000, BIRD))).added());
		assertEquals(3, RunHistory.size());
	}

	@Test
	void instantJustAfterARunIsItsOwnRun() {
		SafariSession longRun = run(0, FOX, BIRD, FOX);   // 0 .. 60s
		RunHistory.importRuns(List.of(longRun));
		assertEquals(1, RunHistory.importRuns(List.of(run(90_000, BIRD))).added());
		assertEquals(2, RunHistory.size());
	}

	@Test
	void liveRunAndItsSingleCatchReplayAreOneRun() {
		// Live: opened on arrival, one catch 30s later. Replay: an instant at the catch.
		RunHistory.importRuns(List.of(run(0, FOX, BIRD)));          // 0 .. 30s
		assertEquals(0, RunHistory.importRuns(List.of(run(30_000, BIRD))).added());
	}

	@Test
	void backToBackPositiveRunsStaySeparate() {
		RunHistory.importRuns(List.of(run(0, FOX, BIRD, FOX)));          // 0 .. 60s
		assertEquals(1, RunHistory.importRuns(List.of(run(65_000, FOX, BIRD))).added());
		assertEquals(0, RunHistory.importRuns(List.of(run(5_000, FOX, BIRD))).added());
	}
}
