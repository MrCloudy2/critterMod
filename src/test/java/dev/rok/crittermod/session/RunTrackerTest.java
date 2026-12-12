package dev.rok.crittermod.session;

import dev.rok.crittermod.parse.ChatParser;
import dev.rok.crittermod.parse.CritterEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order in which an island change, the entry banner, catches and the first Safari
 * tick arrive must never split one visit into two runs.
 */
class RunTrackerTest {

	private static final String CATCH = "CAPTURE! You caught a Foxtrot and gained a Foxtrot Shard!";
	private static final String CATCH_2 = "CAPTURE! You caught a Bluebird and gained a Bluebird Shard!";
	private static final String BANNER = "Me entered Critter Safari!";

	private final List<SafariSession> archived = new ArrayList<>();
	private final List<String> opened = new ArrayList<>();
	private RunTracker tracker;
	private long now;

	@BeforeEach
	void setUp() {
		archived.clear();
		opened.clear();
		now = 1_000_000;
		tracker = new RunTracker(() -> "Me", new RunTracker.Listener() {
			@Override
			public void opened(String trigger) {
				opened.add(trigger);
			}

			@Override
			public void archived(SafariSession finished) {
				archived.add(finished);
			}

			@Override
			public void archiveFailed(RuntimeException failed) {
				throw new AssertionError(failed);
			}
		});
	}

	private void chat(String line) {
		CritterEvent event = ChatParser.parse(line, "Me");
		assertNotNull(event, line);
		now += 50;
		tracker.onEvent(event, now);
	}

	private void tick(boolean inSafari) {
		now += 50;
		tracker.tick(inSafari, now);
	}

	private void ticks(boolean inSafari, int count) {
		for (int i = 0; i < count; i++) tick(inSafari);
	}

	@Test
	void catchBeforeFirstSafariTickAfterWorldChange() {
		tracker.onWorldChange();
		chat(CATCH);
		tick(true);
		ticks(true, 20);

		assertEquals(1, tracker.current().partyTotal(), "live catches");
		assertTrue(archived.isEmpty(), "no run filed, got " + archived.size());
	}

	@Test
	void bannerFirstThenCatchThenTick() {
		tracker.onWorldChange();
		chat(BANNER);
		chat(CATCH);
		tick(true);

		assertEquals(1, tracker.current().partyTotal());
		assertTrue(archived.isEmpty());
	}

	@Test
	void bannerFirstThenTickThenCatch() {
		tracker.onWorldChange();
		chat(BANNER);
		tick(true);
		chat(CATCH);
		tick(true);

		assertEquals(1, tracker.current().partyTotal());
		assertTrue(archived.isEmpty());
	}

	@Test
	void sidebarFirstThenCatch() {
		tracker.onWorldChange();
		ticks(false, 10);
		tick(true);
		chat(CATCH);
		tick(true);

		assertEquals(1, tracker.current().partyTotal());
		assertTrue(archived.isEmpty());
		assertEquals(List.of("arrival"), opened);
	}

	@Test
	void missingBannerAndSidebarLateBeyondAwayThreshold() {
		tracker.onWorldChange();
		// Sidebar takes longer than the away threshold to say Safari after the transfer.
		ticks(false, RunGate.AWAY_TICKS + 20);
		chat(CATCH);
		tick(true);
		chat(CATCH_2);

		assertEquals(2, tracker.current().partyTotal());
		assertTrue(archived.isEmpty());
	}

	@Test
	void chatResetsAwayCounterMidRun() {
		tick(true);
		chat(CATCH);
		// Area line stops matching for a while; catches keep coming.
		ticks(false, RunGate.AWAY_TICKS + 50);
		chat(CATCH_2);
		tick(true);

		assertEquals(2, tracker.current().partyTotal());
		assertTrue(archived.isEmpty());
	}

	@Test
	void genuineReEntryAfterWorldChange() {
		tracker.onWorldChange();
		tick(true);
		chat(CATCH);
		SafariSession first = tracker.current();

		tracker.onWorldChange();               // left
		assertEquals(List.of(first), archived);
		tracker.onWorldChange();               // and came back
		chat(CATCH_2);                         // catch beats the first tick again
		tick(true);

		assertNotSame(first, tracker.current());
		assertEquals(1, tracker.current().partyTotal());
		assertEquals(1, archived.size(), "only the first run filed");
		assertSame(first, archived.getFirst());
		assertEquals(1, first.partyTotal());
	}

	@Test
	void genuineReEntryByTicksAwayStillOpensANewRun() {
		tick(true);
		chat(CATCH);
		SafariSession first = tracker.current();
		// Away long enough without an island change; activity is recent so it stays open.
		ticks(false, RunGate.AWAY_TICKS);
		tick(true);

		assertNotSame(first, tracker.current());
		assertEquals(List.of(first), archived);
		assertEquals(0, tracker.current().partyTotal());
	}

	@Test
	void leavingClosesAfterGraceAndQuiet() {
		tick(true);
		chat(CATCH);
		now += RunTracker.RECENT_ACTIVITY_MILLIS;
		ticks(false, RunTracker.LEAVE_GRACE_TICKS);

		assertEquals(null, tracker.current());
		assertEquals(1, archived.size());
	}
}
