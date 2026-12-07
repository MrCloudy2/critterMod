package dev.rok.crittermod.client;

import dev.rok.crittermod.data.Critter;
import dev.rok.crittermod.data.Critters;
import dev.rok.crittermod.data.SafariBiome;
import dev.rok.crittermod.session.RunHistory;
import dev.rok.crittermod.session.SafariSession;
import dev.rok.crittermod.session.SessionManager;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.Map;

/**
 * Top-left overview panel: party and personal dex progress for this run, a bar per
 * biome, and who is covering which biome.
 */
public final class CritterHud implements HudElement {

	private static final int HEADER = 0xFFFFAA00;
	private static final int LABEL = 0xFFBBBBBB;
	private static final int DIM = 0xFF888888;
	private static final int WHITE = 0xFFFFFFFF;
	private static final int DONE = 0xFF55FF55;
	/** Gold, as coins are everywhere else in SkyBlock. */
	private static final int COINS = 0xFFFFD700;

	/** How often the all-time total is re-totted up. */
	private static final long TOTAL_INTERVAL_MILLIS = 1_000;
	private static String totalText;
	private static long totalAt;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		CritterConfig config = ConfigManager.get();
		if (!config.display.hudEnabled) return;

		Minecraft client = Minecraft.getInstance();
		if (client.player == null || client.gui.hud.isHidden()) return;
		if (!config.display.showsHere()) return;

		HudPanel panel = buildPanel();
		if (panel == null) return;

		HudBox box = HudBox.PROGRESS;
		panel.render(graphics, client.font,
			box.pixelX(graphics.guiWidth(), panel, client.font),
			box.pixelY(graphics.guiHeight(), panel, client.font),
			box.scale());
	}

	/** Builds the panel for the current run, or {@code null} when there is nothing to show. */
	static HudPanel buildPanel() {
		CritterConfig config = ConfigManager.get();

		// Standing at the entrance before going in, no run has been tracked yet. Showing
		// an empty tracker is right there: it says the mod is watching and gives the
		// biome targets. Returning nothing just looked like it was broken.
		SafariSession session = SessionManager.currentOrLast();
		boolean waiting = session == null;
		if (waiting) session = new SafariSession(Minecraft.getInstance().getUser().getName(),
			System.currentTimeMillis());

		int total = Critters.total();
		boolean live = SessionManager.current() != null;

		HudPanel panel = new HudPanel();
		panel.title(waiting ? "Critter Safari (ready)"
			: live ? "Critter Safari  " + formatDuration(session.elapsedMillis(System.currentTimeMillis()))
			: "Critter Safari (last run)", HEADER);

		panel.bar("Party", session.partyUnique(), total, LABEL,
			session.dexComplete() ? DONE : WHITE);
		panel.bar("You", session.ownUnique(), total, LABEL, 0xFF55FFFF);

		// Named a few seconds into the run, and different for everyone in the party, so
		// it is worth a line of its own rather than a mark on one of the bars.
		SafariBiome hotspot = HotspotWatch.biome();
		if (config.display.showHotspot && hotspot != null) {
			panel.pair("Hotspot", hotspot.displayName(), LABEL, 0xFF000000 | hotspot.colour());
		}
		panel.blank();

		for (SafariBiome biome : SafariBiome.values()) {
			int max = Critters.totalIn(biome);
			boolean complete = session.biomeComplete(biome);
			panel.bar(complete ? biome.displayName() + " *" : biome.displayName(),
				session.partyUnique(biome), max,
				0xFF000000 | biome.colour(),
				complete ? DONE : 0xFF000000 | biome.colour());
		}

		// Under the biome bars: what the run has actually earned so far. Left off until
		// there is a shard and a price to put on it — "0 coins" says nothing true.
		if (config.profit.enabled && config.profit.showOnHud
			&& session.totalShards() > 0 && BazaarPrices.known()) {
			panel.pair("Value", BazaarPrices.coinsText(session), LABEL, COINS);
		}

		// And under that, every run before this one. Asked for by a player who had been
		// counting runs by hand, not knowing the run screen already held the number.
		String allRuns = totalText();
		if (config.profit.enabled && config.profit.showTotalOnHud && allRuns != null) {
			panel.pair("Total", allRuns, LABEL, COINS);
		}

		if (config.display.showPerPlayer) {
			Map<String, Map<SafariBiome, Integer>> perPlayer = session.uniquePerPlayer();
			if (perPlayer.size() > 1) {
				panel.blank();
				perPlayer.forEach((player, counts) ->
					panel.pair(player, describe(counts), 0xFF55FFFF, DIM));
			}
		}

		return panel;
	}

	/**
	 * Every kept run's value and how many there are, or null when there is nothing to
	 * say yet — no prices, no history, or a history of runs that all predate shard
	 * tracking and so are worth an honest nothing rather than a zero.
	 *
	 * <p>Worked out once a second rather than once a frame: it walks every run ever
	 * kept, and the answer only moves when a run ends or the bazaar is refetched.
	 */
	private static String totalText() {
		if (!BazaarPrices.known()) return null;
		long now = System.currentTimeMillis();
		if (now - totalAt >= TOTAL_INTERVAL_MILLIS) {
			totalAt = now;
			long coins = BazaarPrices.totalValue(RunHistory.runs());
			int runs = RunHistory.size();
			totalText = coins <= 0 ? null : "%s coins  ·  %d run%s".formatted(
				BazaarPrices.format(coins), runs, runs == 1 ? "" : "s");
		}
		return totalText;
	}

	/** A player's coverage as {@code "Icy 9, Haunted 2"}, busiest biome first. */
	private static String describe(Map<SafariBiome, Integer> counts) {
		return counts.entrySet().stream()
			.sorted(Map.Entry.<SafariBiome, Integer>comparingByValue().reversed())
			.map(e -> e.getKey().displayName() + " " + e.getValue())
			.reduce((a, b) -> a + ", " + b)
			.orElse("-");
	}

	static String formatDuration(long millis) {
		long seconds = millis / 1000;
		return "%d:%02d".formatted(seconds / 60, seconds % 60);
	}

	static int rarityColour(Critter critter) {
		return 0xFF000000 | critter.rarity().colour();
	}
}
