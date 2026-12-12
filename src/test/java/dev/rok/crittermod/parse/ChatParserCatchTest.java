package dev.rok.crittermod.parse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Catch lines: species, shard count, catcher and sparkling come from the right clause. */
class ChatParserCatchTest {

	private static CritterEvent parse(String line) {
		CritterEvent event = ChatParser.parse(ChatParser.clean(line), "Me");
		assertNotNull(event, "did not parse: " + line);
		return event;
	}

	private static void assertCatch(CritterEvent event, CritterEvent.Type type, String species,
									int shards, String catcher, boolean sparkling) {
		assertEquals(type, event.type());
		assertEquals(species, event.critter().name());
		assertEquals(shards, event.shards(), "shards");
		assertEquals(catcher, event.catcher(), "catcher");
		assertEquals(sparkling, event.sparkling(), "sparkling");
	}

	@Test
	void lootShareFromPlayerNamedAfterASpecies() {
		CritterEvent event = parse("LOOT SHARE! You received a Macaw Shard from Foxtrot42 catching a Macaw!");
		assertCatch(event, CritterEvent.Type.SHARED_CATCH, "Macaw", 1, "Foxtrot42", false);
	}

	@Test
	void usernameContainingSparklingIsNotASparkling() {
		assertCatch(parse("LOOT SHARE! You received a Foxtrot Shard from xSPARKLINGx catching a Foxtrot!"),
			CritterEvent.Type.SHARED_CATCH, "Foxtrot", 1, "xSPARKLINGx", false);
		assertCatch(parse("LOOT SHARE! You received a Foxtrot Shard from SPARKLING catching a Foxtrot!"),
			CritterEvent.Type.SHARED_CATCH, "Foxtrot", 1, "SPARKLING", false);
	}

	@Test
	void usernameWithAMultiplierIsNotAShardCount() {
		assertCatch(parse("LOOT SHARE! You received a Macaw Shard from Bob2x catching a Macaw!"),
			CritterEvent.Type.SHARED_CATCH, "Macaw", 1, "Bob2x", false);
	}

	@Test
	void sparklingLootShare() {
		assertCatch(parse("LOOT SHARE! You received a Rainbow Feather and 2x Macaw Shard from Bob catching a SPARKLING Macaw!"),
			CritterEvent.Type.SHARED_CATCH, "Macaw", 2, "Bob", true);
		// Name of another species, and a sparkling: both from the catch clause.
		assertCatch(parse("LOOT SHARE! You received a Rainbow Feather and 3x Foxtrot Shard from Macaw_Fan catching a SPARKLING Foxtrot!"),
			CritterEvent.Type.SHARED_CATCH, "Foxtrot", 3, "Macaw_Fan", true);
	}

	@Test
	void multipleShardsAndArticles() {
		assertCatch(parse("LOOT SHARE! You received 3x Areita Shard from Al catching an Areita!"),
			CritterEvent.Type.SHARED_CATCH, "Areita", 3, "Al", false);
		assertCatch(parse("LOOT SHARE! You received 1,204x Foxtrot Shard from Al catching a Foxtrot!"),
			CritterEvent.Type.SHARED_CATCH, "Foxtrot", 1204, "Al", false);
		assertCatch(parse("LOOT SHARE! You received a Mantis Shrimp Shard from Shrimpy catching a Mantis Shrimp!"),
			CritterEvent.Type.SHARED_CATCH, "Mantis Shrimp", 1, "Shrimpy", false);
	}

	@Test
	void hideyhoShared() {
		assertCatch(parse("LOOT SHARE! You received a Hideyho Shard from Gazer99 finding Hideyho!"),
			CritterEvent.Type.SHARED_CATCH, "Hideyho", 1, "Gazer99", false);
		assertCatch(parse("LOOT SHARE! You received 2x Hideyho Shard from Gazer99 finding Hideyho!"),
			CritterEvent.Type.SHARED_CATCH, "Hideyho", 2, "Gazer99", false);
	}

	@Test
	void ownCatches() {
		assertCatch(parse("CAPTURE! You caught a Foxtrot and gained a Foxtrot Shard!"),
			CritterEvent.Type.OWN_CATCH, "Foxtrot", 1, null, false);
		assertCatch(parse("CAPTURE! You caught an Areita and gained 2x Areita Shard!"),
			CritterEvent.Type.OWN_CATCH, "Areita", 2, null, false);
		assertCatch(parse("CAPTURE! You caught a Mantis Shrimp and gained 3x Mantis Shrimp Shard!"),
			CritterEvent.Type.OWN_CATCH, "Mantis Shrimp", 3, null, false);
		assertCatch(parse("CAPTURE! You found Hideyho, and as a reward he gave you a Hideyho Shard!"),
			CritterEvent.Type.OWN_CATCH, "Hideyho", 1, null, false);
		assertCatch(parse("CAPTURE! You found Hideyho, and as a reward he gave you 2x Hideyho Shard!"),
			CritterEvent.Type.OWN_CATCH, "Hideyho", 2, null, false);
	}

	@Test
	void ownSparklingInTheAssumedWording() {
		assertCatch(parse("CAPTURE! You caught a SPARKLING Foxtrot and gained a Rainbow Feather and 2x Foxtrot Shard!"),
			CritterEvent.Type.OWN_CATCH, "Foxtrot", 2, null, true);
	}

	@Test
	void chatCompactorCounterIsIgnored() {
		assertCatch(parse("§aLOOT SHARE! §fYou received §92x Macaw Shard §ffrom §bFoxtrot42 §fcatching a §6Macaw§f! (3)"),
			CritterEvent.Type.SHARED_CATCH, "Macaw", 2, "Foxtrot42", false);
	}

	@Test
	void unknownSpeciesIsNotACatch() {
		assertNull(ChatParser.parse("LOOT SHARE! You received a Dragon Shard from Foxtrot42 catching a Dragon!", "Me"));
	}

	@Test
	void sparklingFlagStillWorksWhenWordingDiffers() {
		// Unseen self wording: the fallback still finds the species and the flag.
		CritterEvent event = parse("CAPTURE! A SPARKLING Foxtrot was caught!");
		assertEquals("Foxtrot", event.critter().name());
		assertTrue(event.sparkling());
		assertFalse(parse("CAPTURE! You caught a Foxtrot and gained a Foxtrot Shard!").sparkling());
	}
}
