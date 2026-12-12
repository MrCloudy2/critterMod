package dev.rok.crittermod.session;

import dev.rok.crittermod.parse.CritterEvent;

import java.util.function.Supplier;

/**
 * The open/close lifecycle of the live run, without the game around it.
 *
 * <p>{@link SessionManager} feeds this the location each tick, chat events and island
 * changes, and hears back through a {@link Listener} when a run opens or a finished one
 * should be filed. Kept free of Minecraft imports so the order-of-events cases — catch
 * before the first Safari tick, banner first, no banner — run as plain tests.
 */
final class RunTracker {

	/** Sidebar can lag a tick or two on island transfer; require a few misses in a row. */
	static final int LEAVE_GRACE_TICKS = 40;
	/**
	 * A run is never closed while catches are still arriving, whatever the sidebar
	 * says. Guards against the area lines inside the Safari not matching expectations.
	 */
	static final long RECENT_ACTIVITY_MILLIS = 60_000;

	/** What the tracker tells its owner. */
	interface Listener {
		/** A new run is live; per-run state elsewhere should reset. */
		void opened(String trigger);

		/** A finished, non-empty run should be filed. */
		void archived(SafariSession finished);

		/** Filing threw; the new run is already live, so this is only reported. */
		void archiveFailed(RuntimeException failed);
	}

	private final RunGate gate = new RunGate();
	private final Supplier<String> selfName;
	private final Listener listener;

	private SafariSession current;
	private String startedBy = "nothing yet";
	private long startedAt;
	/** When the last critter event landed, used to keep an active run from closing. */
	private long lastEventMillis;

	RunTracker(Supplier<String> selfName, Listener listener) {
		this.selfName = selfName;
		this.listener = listener;
	}

	/**
	 * One client tick: opens a run on arrival, closes it once properly gone.
	 *
	 * <p>Being at the Safari — including its entrance — keeps a run open. A run opened
	 * here rather than at the first catch means the panel reads 0/37 on the way in
	 * instead of showing the run before it.
	 */
	void tick(boolean inSafari, long now) {
		if (gate.tick(inSafari)) {
			open("arrival", now);
			return;
		}
		if (inSafari) return;

		// A session can also be opened by a catch arriving, so closing must not depend
		// on this path having opened it.
		if (current == null) return;
		if (now - lastEventMillis < RECENT_ACTIVITY_MILLIS) return;
		if (gate.ticksAway() < LEAVE_GRACE_TICKS) return;
		close();
	}

	/**
	 * One parsed chat event.
	 *
	 * <p>The entry banner opens a run outright: it usually beats the sidebar update. Any
	 * other event only happens inside the Safari, so it is proof of presence in its own
	 * right and opens a run if none is open. Either way it uses up a pending arrival, so
	 * the next Safari tick does not open a second run and file this one.
	 *
	 * @return whether the event went into the run (everything except the banner)
	 */
	boolean onEvent(CritterEvent event, long now) {
		boolean newVisit = gate.onChatEntry();
		if (event.type() == CritterEvent.Type.ENTERED_SAFARI) {
			open("entry banner", now);
			return false;
		}
		if (current == null) open(newVisit ? "first catch after arrival" : "first catch", now);
		lastEventMillis = now;
		current.record(event, now);
		return true;
	}

	/** An island change: closes the run and arms the next arrival. */
	void onWorldChange() {
		close();
		gate.onWorldChange();
	}

	/**
	 * Opens a run, filing whatever was open before it.
	 *
	 * <p>The new run is put in place <em>before</em> the old one is filed, and filing is
	 * guarded. Written the other way round — file, then replace — anything thrown while
	 * writing history would leave the finished run still live, and every catch after it
	 * would land in the wrong run with no way for the player to tell.
	 */
	void open(String trigger, long now) {
		SafariSession finished = current;
		current = new SafariSession(selfName.get(), now);
		startedBy = trigger;
		startedAt = now;
		file(finished);
		listener.opened(trigger);
	}

	/** Wipes the live run's tallies without filing them. */
	void reset(long now) {
		current = new SafariSession(selfName.get(), now);
	}

	private void close() {
		SafariSession finished = current;
		current = null;
		file(finished);
	}

	private void file(SafariSession finished) {
		if (finished == null || finished.isEmpty()) return;
		try {
			listener.archived(finished);
		} catch (RuntimeException failed) {
			listener.archiveFailed(failed);
		}
	}

	SafariSession current() {
		return current;
	}

	String startedBy() {
		return startedBy;
	}

	long startedAt() {
		return startedAt;
	}

	RunGate gate() {
		return gate;
	}
}
