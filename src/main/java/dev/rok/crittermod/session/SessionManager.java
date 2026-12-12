package dev.rok.crittermod.session;

import dev.rok.crittermod.CritterMod;
import dev.rok.crittermod.client.BeeSpots;
import dev.rok.crittermod.client.ConfigManager;
import dev.rok.crittermod.client.EncounterAlerts;
import dev.rok.crittermod.client.FloorDrops;
import dev.rok.crittermod.client.HideonwallSpots;
import dev.rok.crittermod.client.HotspotWatch;
import dev.rok.crittermod.client.SafariLocation;
import dev.rok.crittermod.client.TraderWatch;
import dev.rok.crittermod.client.BirdfeederWatch;
import dev.rok.crittermod.client.SparklingWatch;
import dev.rok.crittermod.client.MoundSpotter;
import dev.rok.crittermod.client.MoundTracker;
import dev.rok.crittermod.client.RecatchSpots;
import dev.rok.crittermod.client.WallTracker;
import dev.rok.crittermod.data.Critter;
import dev.rok.crittermod.parse.ChatParser;
import dev.rok.crittermod.data.Critters;
import dev.rok.crittermod.data.SafariBiome;
import dev.rok.crittermod.parse.CritterEvent;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Owns the live session: starts one on entering the Critter Safari, feeds it
 * parsed chat events, and closes it on the way out.
 *
 * <p>A run ends when the sidebar stops showing a Safari area. The finished run is
 * kept as {@link #lastSession()} so {@code /critters} still works after you leave.
 */
public final class SessionManager {

	private static final int MAX_HISTORY = 20;

	private static final RunTracker tracker = new RunTracker(SessionManager::selfName,
		new RunTracker.Listener() {
			@Override
			public void opened(String trigger) {
				resetRunState();
			}

			@Override
			public void archived(SafariSession finished) {
				archive(finished);
			}

			@Override
			public void archiveFailed(RuntimeException failed) {
				CritterMod.LOGGER.warn("Could not file the finished run", failed);
			}
		});

	private static SafariSession lastSession;
	private static final List<SafariSession> history = new ArrayList<>();

	private static final java.util.EnumSet<SafariBiome> announcedBiomes =
		java.util.EnumSet.noneOf(SafariBiome.class);

	private static boolean announcedAllButMacaw;
	private static boolean announcedAllDone;

	private SessionManager() {
	}

	/** Called every client tick to open/close runs as the player moves around. */
	public static void tick() {
		TrackingMode.setUniqueOnly(ConfigManager.get().display.uniqueOnly);
		TrackingMode.setCountSpawns(ConfigManager.get().display.countSpawns);
		updateUnavailable();
		// Opens a run on arrival — after an island change, or after being properly away —
		// and closes it once the player has left and gone quiet. See RunTracker.
		tracker.tick(SafariLocation.inSafari(), System.currentTimeMillis());
	}

	/**
	 * Works out what the run can no longer produce.
	 *
	 * <p>Snoozle comes from the breakable Cavern walls. Once all of them are confirmed
	 * broken and none has turned up, there is no way for one to appear, which is
	 * reportedly common — so it stops being listed as outstanding.
	 */
	private static void updateUnavailable() {
		SafariSession current = tracker.current();
		if (current == null) {
			TrackingMode.setUnavailable(Set.of());
			return;
		}
		Critter snoozle = Critters.byName("Snoozle");
		boolean gone = snoozle != null
			&& WallTracker.SNOOPER.allConfirmedBroken()
			&& current.partyCatches(snoozle) == 0
			&& current.nearby(snoozle) == 0;
		TrackingMode.setUnavailable(gone ? Set.of(snoozle) : Set.of());
	}

	/** Feeds one raw chat line into the active run. */
	public static void onChatMessage(String rawText) {
		String line = ChatParser.clean(rawText);
		if (line.isEmpty()) return;

		CritterEvent event = ChatParser.parse(line, selfName());
		if (event == null) return;

		// Any of these is proof of being inside — a catch or capsule throw only happens in
		// the Safari, and the banner is the way in. Relying on the banner alone would leave
		// the mod blind after joining mid-run or missing that one message.
		SafariLocation.markEntered();

		// The banner usually beats the sidebar update, so it opens a run outright. Either
		// way this uses up the arrival an island change armed: a catch that beats the first
		// Safari tick must not have its run filed by that tick.
		boolean recorded = tracker.onEvent(event, System.currentTimeMillis());
		if (!recorded) return;

		if (event.isCatch()) {
			EncounterAlerts.onCatch(event.critter().name());
			announceNewlyCompleteBiomes();
			announceRunMilestones();
		}
	}

	/**
	 * Fires a completion alert the moment a biome's last species is caught by anyone.
	 * Each biome announces at most once per run.
	 */
	private static void announceNewlyCompleteBiomes() {
		for (SafariBiome biome : SafariBiome.values()) {
			if (announcedBiomes.contains(biome)) continue;
			if (!tracker.current().biomeComplete(biome)) continue;
			announcedBiomes.add(biome);
			EncounterAlerts.onBiomeComplete(biome);
		}
	}

	/**
	 * Fires the two whole-run milestones, at most once each per run.
	 *
	 * <p>They are mutually exclusive: if a single catch completes the dex outright,
	 * only "Everything Done!" fires, and the weaker "except Macaw" message is marked
	 * as already announced so it cannot follow it.
	 */
	private static void announceRunMilestones() {
		SafariSession current = tracker.current();
		if (!announcedAllDone && current.dexComplete()) {
			announcedAllDone = true;
			announcedAllButMacaw = true;
			EncounterAlerts.onAllDone();
			return;
		}
		if (!announcedAllButMacaw && current.allCaughtExcept(Critters.MACAW)) {
			announcedAllButMacaw = true;
			EncounterAlerts.onAllButMacaw();
		}
	}

	public static void startSession() {
		startSession("command");
	}

	/**
	 * Opens a run, filing whatever was open before it.
	 *
	 * @param trigger what opened it, for {@code /critters debug}
	 */
	public static void startSession(String trigger) {
		tracker.open(trigger, System.currentTimeMillis());
	}

	/** Everything that belongs to one run and starts over with the next. */
	private static void resetRunState() {
		announcedBiomes.clear();
		announcedAllButMacaw = false;
		announcedAllDone = false;
		EncounterAlerts.reset();
		TraderWatch.reset();
		BeeSpots.reset();
		HideonwallSpots.reset();
		WallTracker.resetAll();
		MoundSpotter.reset();
		MoundTracker.reset();
		RecatchSpots.reset();
		BirdfeederWatch.reset();
		SparklingWatch.reset();
		HotspotWatch.reset();
		FloorDrops.reset();
	}

	/**
	 * Ends the run when the player changes island.
	 *
	 * <p>The tick close needs three things at once — away from the Safari, quiet for a
	 * minute, and past a grace period — because the location can blink mid-run and
	 * closing a live run would be worse than holding a stale one. A server transfer is
	 * different: it is not a blink, and every way in or out of the Safari is one. So it
	 * closes the run outright.
	 *
	 * <p>This is what stops a run following the player into the next one. Starting a run
	 * used to rest entirely on the entry banner, and that banner never arrives if another
	 * mod's chat filter cancels it — nothing downstream of {@code ALLOW_GAME} sees a
	 * cancelled message. With the old run left open, the guard that starts a new one on
	 * the first catch never fires, and the catches land in the previous run.
	 *
	 * <p>It also arms the next arrival to open a fresh run, so the panel resets on the
	 * way in rather than at the first catch.
	 */
	public static void onWorldChange() {
		tracker.onWorldChange();
	}

	/**
	 * Files a finished run.
	 *
	 * <p>Kept in memory for this session and written to disk, which happens here rather
	 * than mid-run: a run that is still going is still changing.
	 */
	private static void archive(SafariSession session) {
		lastSession = session;
		history.add(session);
		while (history.size() > MAX_HISTORY) history.removeFirst();
		RunHistory.record(session);
	}

	/** What opened the live run — "entry banner", "arrival", "first catch" or a command. */
	public static String startedBy() {
		return tracker.current() == null ? "no run open"
			: "%s, %ds ago".formatted(tracker.startedBy(),
				(System.currentTimeMillis() - tracker.startedAt()) / 1000);
	}

	/** The run in progress, or {@code null} outside the Safari. */
	public static SafariSession current() {
		return tracker.current();
	}

	/** The run in progress if there is one, otherwise the most recent finished run. */
	public static SafariSession currentOrLast() {
		SafariSession current = tracker.current();
		return current != null ? current : lastSession;
	}

	public static SafariSession lastSession() {
		return lastSession;
	}

	public static List<SafariSession> history() {
		return List.copyOf(history);
	}

	/** Wipes the active run's tallies without waiting to leave the island. */
	public static void reset() {
		tracker.reset(System.currentTimeMillis());
	}

	private static String selfName() {
		return Minecraft.getInstance().getUser().getName();
	}
}
