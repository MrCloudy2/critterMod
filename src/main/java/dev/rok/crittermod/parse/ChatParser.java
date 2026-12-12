package dev.rok.crittermod.parse;

import dev.rok.crittermod.data.Critter;
import dev.rok.crittermod.data.Critters;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a stripped (no §-codes) Hypixel chat line into a {@link CritterEvent}.
 *
 * <p>The message grammar this handles, as observed across ~3,200 real events:
 * <pre>
 * CAPTURE! You caught a|an &lt;C&gt; and gained a|an|Nx &lt;C&gt; Shard!
 * CAPTURE! You found Hideyho, and as a reward he gave you a|Nx Hideyho Shard!
 * LOOT SHARE! You received a|an|Nx &lt;C&gt; Shard from &lt;player&gt; catching a|an &lt;C&gt;!
 * LOOT SHARE! You received a|Nx &lt;C&gt; Shard from &lt;player&gt; finding Hideyho!
 * LOOT SHARE! You received a Rainbow Feather and Nx &lt;C&gt; Shard from &lt;player&gt; catching a SPARKLING &lt;C&gt;!
 * </pre>
 *
 * <p>Rather than pin one regex per wording, the parser keys off the {@code CAPTURE!}
 * / {@code LOOT SHARE!} prefix and then resolves the species by roster lookup. Unseen
 * wordings — notably the self-catch form of a SPARKLING, which has never appeared in
 * the sample logs — still parse correctly as long as the species name is present.
 */
public final class ChatParser {

	private static final Pattern SHARD_AMOUNT = Pattern.compile("(\\d[\\d,]*)x\\s+\\S");
	/**
	 * The quantity in front of a shard: {@code "a Macaw Shard"}, {@code "2x Mantis Shrimp
	 * Shard"}. Anchored to the word {@code Shard} so a count on something else in the same
	 * reward — {@code "a Rainbow Feather and 3x Foxtrot Shard"} — is not read as it.
	 */
	private static final Pattern SHARD_QUANTITY =
		Pattern.compile("(?:\\ban?|(\\d[\\d,]*)x)\\s+(?:[A-Z][A-Za-z]*\\s+)+Shards?\\b");
	/**
	 * {@code You caught a|an <C> and gained …} and {@code You found Hideyho, and as a
	 * reward he gave you …}: what was caught, then what it gave.
	 */
	private static final Pattern CAPTURE =
		Pattern.compile("^CAPTURE! You (?:caught|found) (.+?),? and (.+?)!?$");
	/**
	 * {@code You received <reward> from <player> catching|finding <C>!}: what you got,
	 * who caught it, and what they caught. The species and the sparkling flag are read
	 * from the last clause only — the player's name sits in the middle of the line and
	 * can contain anything a species name or {@code SPARKLING} can.
	 */
	private static final Pattern LOOT_SHARE =
		Pattern.compile("^LOOT SHARE! You received (.+?) from (\\w{1,16}) (?:catching|finding) (.+?)!?$");
	private static final Pattern SPARKLING = Pattern.compile("\\bSPARKLING\\b");
	private static final Pattern ATTEMPT =
		Pattern.compile("^You threw a Critter Capsule at the (.+)!$");
	private static final Pattern FAILED =
		Pattern.compile("^The (.+?) (?:escaped your Critter Capsule|dodged your critter capsule)\\b");
	private static final Pattern ENTERED =
		Pattern.compile("^(?:\\[[^]]+]\\s*)?(\\w{1,16}) entered Critter Safari!$");

	/**
	 * Lines a player typed, as opposed to lines the game sent.
	 *
	 * <p>Hypixel's chat channels announce themselves — {@code Party > [MVP+] Name: …} —
	 * and open chat carries a rank in front of the name. {@code [NPC]} and {@code [MOB]}
	 * look the same in shape but are the game talking, so they are excluded by name.
	 *
	 * <p>This exists because a partymate pasting a message they received made the mod act
	 * on it: someone copying their own hotspot line into party chat set the reader's
	 * hotspot and made it announce a second one, which the other client could then read
	 * back in turn.
	 */
	private static final Pattern PLAYER_SAID = Pattern.compile(
		"^(?i:Party|Guild|Officer|Co-op|Team|Friend) >.*"
			+ "|^(?:From|To) .*"
			+ "|^(?:\\[(?!NPC]|MOB])[^]]+]\\s*)?\\w{1,16}: .*");

	private ChatParser() {
	}

	/**
	 * Whether a cleaned line was typed by a player.
	 *
	 * <p>Watchers that match on a phrase anywhere in the line must not run on these:
	 * anything a player can type, a player can quote.
	 */
	public static boolean playerSaid(String line) {
		return PLAYER_SAID.matcher(line).matches();
	}

	/**
	 * Strips §-colour codes and the trailing duplicate counter that chat-compacting
	 * mods (chatpatches, enhanced_chat) append — {@code " (3)"}, {@code " (×3)"},
	 * {@code " [x3]"}. Those suffixes are display artefacts, not part of the message.
	 */
	public static String clean(String raw) {
		String text = raw.replaceAll("§.", "").trim();
		text = text.replaceAll("\\s*(?:\\(\\s*[x×]?\\s*\\d+\\s*\\)|\\[\\s*[x×]?\\s*\\d+\\s*])$", "");
		return text.trim();
	}

	/**
	 * Parses one already-{@linkplain #clean cleaned} chat line.
	 *
	 * @param selfName the local player's name, used to tell your own "entered Critter
	 *                 Safari!" line from a partymate's; may be {@code null}
	 * @return the event, or {@code null} if the line is not a Critter Safari event
	 */
	public static CritterEvent parse(String line, String selfName) {
		if (line.startsWith("CAPTURE!")) {
			Matcher capture = CAPTURE.matcher(line);
			if (capture.matches()) {
				Critter critter = species(capture.group(1), capture.group(2));
				if (critter != null) {
					return new CritterEvent(CritterEvent.Type.OWN_CATCH, critter, null,
						shardQuantity(capture.group(2)), SPARKLING.matcher(capture.group(1)).find());
				}
			}
			// A wording not seen yet. Your own catch names nobody else, so the roster
			// lookup over the whole line is still safe here.
			Critter critter = Critters.findIn(line);
			if (critter == null) return null;
			return new CritterEvent(CritterEvent.Type.OWN_CATCH, critter, null,
				shardAmount(line), SPARKLING.matcher(line).find());
		}

		if (line.startsWith("LOOT SHARE!")) {
			Matcher share = LOOT_SHARE.matcher(line);
			if (!share.matches()) return null;
			Critter critter = species(share.group(3), share.group(1));
			if (critter == null) return null;
			return new CritterEvent(CritterEvent.Type.SHARED_CATCH, critter, share.group(2),
				shardQuantity(share.group(1)), SPARKLING.matcher(share.group(3)).find());
		}

		Matcher attempt = ATTEMPT.matcher(line);
		if (attempt.matches()) {
			Critter critter = Critters.byName(attempt.group(1));
			if (critter == null) return null;
			return new CritterEvent(CritterEvent.Type.ATTEMPT, critter, null, 0, false);
		}

		Matcher failed = FAILED.matcher(line);
		if (failed.find()) {
			Critter critter = Critters.byName(failed.group(1));
			if (critter == null) return null;
			return new CritterEvent(CritterEvent.Type.FAILED, critter, null, 0, false);
		}

		Matcher entered = ENTERED.matcher(line);
		if (entered.matches() && selfName != null && selfName.equals(entered.group(1))) {
			return new CritterEvent(CritterEvent.Type.ENTERED_SAFARI, null, selfName, 0, false);
		}

		return null;
	}

	/**
	 * The species a catch is for: the one the catch clause names, or failing that the
	 * one whose shard the reward names. Neither clause contains a player's name.
	 */
	private static Critter species(String caught, String reward) {
		Critter critter = Critters.fromClause(caught);
		return critter != null ? critter : Critters.findIn(reward);
	}

	/**
	 * The number of shards a reward clause gives: {@code "a Macaw Shard"} is 1,
	 * {@code "a Rainbow Feather and 2x Foxtrot Shard"} is 2.
	 */
	private static int shardQuantity(String reward) {
		Matcher matcher = SHARD_QUANTITY.matcher(reward);
		if (!matcher.find()) return shardAmount(reward);
		if (matcher.group(1) == null) return 1;
		try {
			return Integer.parseInt(matcher.group(1).replace(",", ""));
		} catch (NumberFormatException e) {
			return 1;
		}
	}

	/**
	 * Reads the shard count out of a catch message. {@code "gained 2x Foxtrot Shard"}
	 * yields 2; {@code "gained a Foxtrot Shard"} has no numeral and yields 1.
	 */
	private static int shardAmount(String line) {
		Matcher matcher = SHARD_AMOUNT.matcher(line);
		if (!matcher.find()) return 1;
		try {
			return Integer.parseInt(matcher.group(1).replace(",", ""));
		} catch (NumberFormatException e) {
			return 1;
		}
	}
}
