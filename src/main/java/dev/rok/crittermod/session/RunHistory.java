package dev.rok.crittermod.session;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import dev.rok.crittermod.data.Critter;
import dev.rok.crittermod.data.Critters;

import java.io.IOException;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Every run this client has finished, kept across restarts.
 *
 * <p>A run is written the moment the next one starts, which is also when it stops being
 * the run {@code /ct} shows. Nothing is ever written mid-run: a run in progress is
 * still changing, and half of one is not worth keeping.
 *
 * <p>The file is a plain list of {@link RunRecord}, so it can be read, edited or thrown
 * away by hand. An unreadable file costs the history, not the session: it is copied
 * aside as {@code crittermod-runs.json.unreadable-<time>} before anything is written over
 * it, and the mod carries on with an empty history rather than going down with it.
 *
 * <p>Saving never writes the real file in place. The list is serialised first, then
 * written to a sibling temporary file, and only a complete temporary file is moved over
 * the real one — atomically where the filesystem supports it. A crash, a full disk or a
 * serialisation error mid-save therefore leaves the previous file as it was.
 */
public final class RunHistory {

	/** Enough for months of play; the file stays small and the stats stay honest. */
	private static final int MAX_RUNS = 500;
	/** Runs with nothing in them are noise — leaving and re-entering makes plenty. */
	private static final int MIN_CATCHES = 1;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static final List<RunRecord> runs = new ArrayList<>();
	private static Path file;
	/**
	 * Set when the file on disk could not be read and has not yet been copied aside.
	 * Saving refuses to write over it until it has been, so a bad file is never lost.
	 */
	private static boolean unreadableUnpreserved;

	/** How the list becomes text. Swapped by tests to make serialisation fail. */
	static Serializer serializer = GSON::toJson;
	/** How the finished temporary file replaces the real one. Swapped by tests. */
	static Replacer replacer = RunHistory::replace;

	interface Serializer {
		String toJson(List<RunRecord> runs);
	}

	interface Replacer {
		void replace(Path temporary, Path target) throws IOException;
	}

	/** One species' record across every saved run. */
	public record SpeciesStat(Critter critter, int total, int runsSeen, int best) {
		/** Average per run over the runs it turned up in, not over every run. */
		public double perRunSeen() {
			return runsSeen == 0 ? 0 : (double) total / runsSeen;
		}
	}

	private RunHistory() {
	}

	/** Points the history at a file and reads whatever is in it. */
	public static void load(Path path) {
		file = path;
		runs.clear();
		unreadableUnpreserved = false;
		if (path == null || !Files.isRegularFile(path)) return;

		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			List<RunRecord> loaded = GSON.fromJson(reader,
				new TypeToken<List<RunRecord>>() {
				}.getType());
			if (loaded != null) {
				loaded.removeIf(java.util.Objects::isNull);
				runs.addAll(loaded);
			}
		} catch (IOException | RuntimeException unreadable) {
			// Kept, not deleted and not overwritten: copied aside now, and if that fails
			// too, saving stays off until it works, so the file is still there to look at.
			runs.clear();
			unreadableUnpreserved = true;
			preserveUnreadable();
		}
	}

	/**
	 * Copies an unreadable history file aside, next to it.
	 *
	 * @return whether the original is now safe to write over
	 */
	private static boolean preserveUnreadable() {
		if (!unreadableUnpreserved) return true;
		if (!Files.exists(file)) {
			unreadableUnpreserved = false;
			return true;
		}
		String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
		try {
			Path aside = file.resolveSibling(file.getFileName() + ".unreadable-" + stamp);
			for (int n = 2; Files.exists(aside); n++) {
				aside = file.resolveSibling(file.getFileName() + ".unreadable-" + stamp + "-" + n);
			}
			Files.copy(file, aside, StandardCopyOption.COPY_ATTRIBUTES);
			unreadableUnpreserved = false;
			return true;
		} catch (IOException | RuntimeException failed) {
			return false;
		}
	}

	/**
	 * Saves a finished run.
	 *
	 * <p>An empty run is dropped. Walking through the entrance and out again produces
	 * one, and a history full of those buries the runs that happened.
	 */
	public static void record(SafariSession session) {
		if (session == null) return;
		RunRecord record = RunRecord.of(session);
		if (record.partyTotal() < MIN_CATCHES) return;

		runs.add(record);
		while (runs.size() > MAX_RUNS) runs.removeFirst();
		save();
	}

	/** Saved runs, oldest first. */
	public static List<RunRecord> runs() {
		return Collections.unmodifiableList(runs);
	}

	public static int size() {
		return runs.size();
	}

	/** Drops everything, on disk as well. */
	public static void clear() {
		runs.clear();
		save();
	}

	/** What an import did: runs that were new, and old ones it could fill in. */
	public record Imported(int added, int filled) {
		public boolean changedAnything() {
			return added > 0 || filled > 0;
		}
	}

	/**
	 * Adds runs read from somewhere else, and fills in what the ones already held are
	 * missing.
	 *
	 * <p>A run saved before the shard breakdown existed knows how many shards it gave but
	 * not of what, so it can never be priced. The logs still say, and the same parser
	 * reads them, so re-importing backfills the breakdown onto the run that is already
	 * there rather than adding a second copy of it.
	 *
	 * <p>Nothing else is overwritten. A saved run's catch counts are what was actually
	 * seen at the time; a replay of a log that rotated mid-run would only know less.
	 */
	public static Imported importRuns(List<SafariSession> sessions) {
		int added = 0;
		int filled = 0;
		for (SafariSession session : sessions) {
			RunRecord record = RunRecord.of(session);
			if (record.partyTotal() < MIN_CATCHES) continue;

			RunRecord existing = sameRun(record);
			if (existing != null) {
				if (!existing.hasShardData() && record.hasShardData()) {
					existing.shards = record.shards;
					filled++;
				}
				continue;
			}
			runs.add(record);
			added++;
		}
		runs.sort((a, b) -> Long.compare(a.started, b.started));
		while (runs.size() > MAX_RUNS) runs.removeFirst();
		Imported result = new Imported(added, filled);
		if (result.changedAnything()) save();
		return result;
	}

	/**
	 * The saved run {@code record} is a replay of, or {@code null} if it is a new one.
	 *
	 * <p>Matched on overlapping time rather than on an equal start: a live run opens when
	 * you arrive, while a replayed one opens at its first chat line, so the same run is
	 * saved under two start times seconds apart. Half of the shorter run has to be shared
	 * before they count as the same, because runs come back to back — one starts seconds
	 * after the last one ended, and anything looser welds two of them together.
	 *
	 * <p>A run of a single catch replays as an instant — it starts and ends on that one
	 * chat line — and an instant shares no time with anything, itself included, so the
	 * overlap test alone let every re-import add it again. Instants are matched instead
	 * on what can be compared: two instants are the same run when they are at the same
	 * time with the same catches, and an instant is part of a run whose window it falls
	 * inside, since one player's runs never overlap.
	 */
	static RunRecord sameRun(RunRecord record) {
		RunRecord best = null;
		long bestOverlap = 0;
		for (RunRecord existing : runs) {
			if (existing.durationMillis() == 0 || record.durationMillis() == 0) {
				if (best == null && sameInstant(existing, record)) best = existing;
				continue;
			}
			long shared = Math.min(existing.ended, record.ended)
				- Math.max(existing.started, record.started);
			if (shared <= 0 || shared <= bestOverlap) continue;
			if (shared * 2 < Math.min(existing.durationMillis(), record.durationMillis())) continue;
			best = existing;
			bestOverlap = shared;
		}
		return best;
	}

	/** {@link #sameRun} for when at least one of the two runs has no duration. */
	private static boolean sameInstant(RunRecord a, RunRecord b) {
		if (a.durationMillis() == 0 && b.durationMillis() == 0) {
			return a.started == b.started
				&& java.util.Objects.equals(a.own, b.own)
				&& java.util.Objects.equals(a.shared, b.shared);
		}
		RunRecord instant = a.durationMillis() == 0 ? a : b;
		RunRecord window = instant == a ? b : a;
		return instant.started >= window.started && instant.started <= window.ended;
	}

	/** Saved runs that kept a shard breakdown, and so can be priced. */
	public static int pricedRuns() {
		return (int) runs.stream().filter(RunRecord::hasShardData).count();
	}

	// --- stats ---------------------------------------------------------------

	/** Every species with its totals across the saved runs, most-caught first. */
	public static List<SpeciesStat> speciesStats() {
		List<SpeciesStat> stats = new ArrayList<>();
		for (Critter critter : Critters.all()) {
			int total = 0;
			int runsSeen = 0;
			int best = 0;
			for (RunRecord run : runs) {
				int caught = run.caught(critter);
				if (caught == 0) continue;
				total += caught;
				runsSeen++;
				best = Math.max(best, caught);
			}
			stats.add(new SpeciesStat(critter, total, runsSeen, best));
		}
		return stats;
	}

	/** The stat for one species, so a view can look one up without scanning. */
	public static SpeciesStat statFor(Critter critter) {
		return speciesStats().stream()
			.filter(stat -> stat.critter().equals(critter))
			.findFirst()
			.orElse(new SpeciesStat(critter, 0, 0, 0));
	}

	public static long totalTimeMillis() {
		return runs.stream().mapToLong(RunRecord::durationMillis).sum();
	}

	public static int totalCatches() {
		return runs.stream().mapToInt(RunRecord::partyTotal).sum();
	}

	public static int ownCatches() {
		return runs.stream().mapToInt(RunRecord::ownTotal).sum();
	}

	public static int totalShards() {
		return runs.stream().mapToInt(run -> run.totalShards).sum();
	}

	/** The best party dex any saved run reached. */
	public static int bestDex() {
		return runs.stream().mapToInt(RunRecord::partyUnique).max().orElse(0);
	}

	/** How many runs went all the way to every species. */
	public static int perfectRuns() {
		int total = Critters.total();
		return (int) runs.stream().filter(run -> run.partyUnique() == total).count();
	}

	/** Species that have never once been caught in a saved run. */
	public static List<Critter> neverCaught() {
		return speciesStats().stream()
			.filter(stat -> stat.total() == 0)
			.map(SpeciesStat::critter)
			.toList();
	}

	/**
	 * Writes the history out, or leaves the previous file untouched if it cannot.
	 *
	 * @return whether the file on disk now holds {@link #runs}
	 */
	static boolean save() {
		if (file == null) return false;
		// Never write over a file that could not be read until it has been kept.
		if (!preserveUnreadable()) return false;

		Path temporary = null;
		try {
			// Serialised before the disk is touched, so a failure here costs nothing.
			String json = serializer.toJson(runs);
			Path dir = file.toAbsolutePath().getParent();
			Files.createDirectories(dir);
			temporary = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
			try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
				StandardOpenOption.TRUNCATE_EXISTING)) {
				var buffer = StandardCharsets.UTF_8.encode(json);
				while (buffer.hasRemaining()) channel.write(buffer);
				channel.force(true);
			}
			replacer.replace(temporary, file);
			temporary = null;
			return true;
		} catch (IOException | RuntimeException failed) {
			// Losing the history is not worth interrupting a run over, and the last good
			// file is still in place.
			return false;
		} finally {
			if (temporary != null) {
				try {
					Files.deleteIfExists(temporary);
				} catch (IOException ignored) {
					// A stray .tmp next to the history is harmless.
				}
			}
		}
	}

	/** Moves the finished temporary file over the real one, atomically if possible. */
	private static void replace(Path temporary, Path target) throws IOException {
		try {
			Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
				StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException notSupported) {
			Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
