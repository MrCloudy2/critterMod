package dev.rok.crittermod.session;

/**
 * Decides when an arrival at the Safari opens a new run.
 *
 * <p>Pure state, no Minecraft imports, so the order-of-events cases can be replayed
 * headless. {@link SessionManager} owns one and asks it each tick and on each chat line.
 *
 * <p>An island change <em>arms</em> the next arrival to open a run. That entry is used
 * up exactly once, by whichever proof of being inside comes first: the sidebar saying
 * Safari on a tick, or chat — the entry banner, a catch, a throw. The bug this exists to
 * stop was a catch landing between the island change and the first Safari tick: the
 * catch opened a run, then the tick, still armed, opened another and filed the first
 * one with its single catch as a finished run of its own.
 */
final class RunGate {

	/**
	 * Continuously away for this long, and coming back counts as a new run.
	 *
	 * <p>Far longer than any blink in the location: the area line is what answers it,
	 * and a blink means the server named a different area, not that it went quiet.
	 */
	static final int AWAY_TICKS = 100;

	private int ticksAway;
	/** Set by an island change, used up by the first proof of having arrived. */
	private boolean arrivalPending;

	/** An island change: the next arrival starts a new run. */
	void onWorldChange() {
		ticksAway = 0;
		arrivalPending = true;
	}

	/**
	 * One client tick.
	 *
	 * @param inSafari whether the location says the Safari this tick
	 * @return whether this tick is an arrival that should open a new run
	 */
	boolean tick(boolean inSafari) {
		if (!inSafari) {
			ticksAway++;
			return false;
		}
		// Having been properly away and then being here again is an arrival, whoever
		// the entry banner named and whether or not it survived the chat filters.
		boolean arrival = arrivalPending || ticksAway >= AWAY_TICKS;
		arrivalPending = false;
		ticksAway = 0;
		return arrival;
	}

	/**
	 * Chat has proved the player is inside — the banner, a catch or a throw.
	 *
	 * <p>Uses up a pending arrival, and forgets how long the sidebar has said elsewhere:
	 * chat can only come from inside, so whatever opened or is carrying the run now is
	 * the run this arrival belongs to.
	 *
	 * @return whether an arrival was pending, i.e. this is the first sign of a new visit
	 */
	boolean onChatEntry() {
		boolean wasPending = arrivalPending;
		arrivalPending = false;
		ticksAway = 0;
		return wasPending;
	}

	int ticksAway() {
		return ticksAway;
	}

	boolean arrivalPending() {
		return arrivalPending;
	}
}
