package dev.delicate.util.world.basefinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BaseScoreTest {
    private val defaults = ClueWeights()

    private fun tally(vararg finds: Triple<Clue, Int, Boolean>): ClueTally {
        val tally = ClueTally()
        for ((clue, n, strict) in finds) tally.add(clue, strict, n)
        return tally
    }

    @Test
    fun scoreIsPointsTimesCountUpToTheCap() {
        val t = tally(Triple(Clue.SHULKER, 2, true), Triple(Clue.SIGN, 3, true), Triple(Clue.BED, 1, false))
        assertEquals(2 * 4 + 3 * 3 + 1 * 1, BaseScore.score(t, defaults))

        // Twenty signs count as the cap of ten.
        val wall = tally(Triple(Clue.SIGN, 20, true))
        assertEquals(10 * 3, BaseScore.score(wall, defaults))
    }

    @Test
    fun zeroPointsTurnsAClueOffForScoreAndProof() {
        val points = IntArray(Clue.COUNT) { Clue.entries[it].weight }
        points[Clue.SHULKER.ordinal] = 0
        val weights = ClueWeights(points)
        val t = tally(Triple(Clue.SHULKER, 5, true), Triple(Clue.BED, 12, false))
        assertEquals(10, BaseScore.score(t, weights))
        assertFalse(BaseScore.proven(t, weights))
    }

    @Test
    fun aBaseNeedsTheMinimumAndEnoughNeverNaturalPoints() {
        val small = tally(Triple(Clue.SIGN, 1, true))
        assertFalse(BaseScore.isBase(small, defaults, 10, 5))

        val base = tally(Triple(Clue.SHULKER, 2, true), Triple(Clue.SIGN, 1, true))
        assertEquals(11, BaseScore.score(base, defaults))
        assertEquals(11, BaseScore.proof(base, defaults))
        assertTrue(BaseScore.isBase(base, defaults, 10, 5))
    }

    @Test
    fun aVillageScoresButIsNoBase() {
        // A big village: a dozen beds, a cleric's brewing stand or two, wall banners, a crowd of villagers.
        val village = tally(Triple(Clue.BED, 12, false), Triple(Clue.BREWING, 2, false), Triple(Clue.BANNER, 3, false), Triple(Clue.CROWD, 1, false))
        val score = BaseScore.score(village, defaults)
        assertEquals(10 + 4 + 6 + 4, score)
        assertFalse(BaseScore.proven(village, defaults))
        assertFalse(BaseScore.isBase(village, defaults, 10, 5))
        // A passer-by's portal beside it proves 2 points: still no base.
        village.add(Clue.PORTAL, strict = true)
        assertEquals(2, BaseScore.proof(village, defaults))
        assertFalse(BaseScore.isBase(village, defaults, 10, 5))
    }

    @Test
    fun naturalCluesOnlyAddOnTopOfTheProof() {
        // A trial chamber and its camp: hoppers, beds, wall banners, all of them natural there.
        val pile = tally(Triple(Clue.HOPPER, 11, false), Triple(Clue.BED, 5, false), Triple(Clue.BANNER, 8, false), Triple(Clue.CAVE_DIG, 4, false))
        assertEquals(30 + 5 + 16 + 8, BaseScore.score(pile, defaults))
        assertFalse(BaseScore.isBase(pile, defaults, 10, 5))
        // A written sign and a shulker box there make it someone's.
        pile.add(Clue.SIGN, strict = true)
        pile.add(Clue.SHULKER, strict = true)
        assertEquals(7, BaseScore.proof(pile, defaults))
        assertTrue(BaseScore.isBase(pile, defaults, 10, 5))
        // Min Proof 1 is TT's own rule: any one never-natural find.
        assertTrue(BaseScore.isBase(tally(Triple(Clue.BED, 10, false), Triple(Clue.PORTAL, 1, true)), defaults, 10, 1))
    }

    @Test
    fun theProofIsPerFindNotPerClue() {
        // A hopper in a trial chamber proves nothing; one outside does.
        val chamber = tally(Triple(Clue.HOPPER, 4, false))
        assertFalse(BaseScore.proven(chamber, defaults))
        chamber.add(Clue.HOPPER, strict = true)
        assertTrue(BaseScore.proven(chamber, defaults))
        assertEquals(15, BaseScore.score(chamber, defaults))
    }

    @Test
    fun summaryListsTheHeaviestCluesFirst() {
        val t = tally(Triple(Clue.BED, 1, false), Triple(Clue.BEACON, 1, true), Triple(Clue.SIGN, 2, true))
        assertEquals("1 beacon, 2 signs, 1 bed", BaseScore.summary(t, defaults))
        assertEquals("1 beacon and 2 more", BaseScore.summary(t, defaults, limit = 1))
        assertEquals("nothing", BaseScore.summary(ClueTally(), defaults))
    }

    @Test
    fun entitiesKeepTheMostSeenAtOnce() {
        val kept = tally(Triple(Clue.ITEM_FRAME, 3, true))
        assertTrue(kept.keepMost(tally(Triple(Clue.ITEM_FRAME, 2, true), Triple(Clue.NAMED, 1, true))))
        assertEquals(3, kept.count(Clue.ITEM_FRAME))
        assertEquals(1, kept.count(Clue.NAMED))
        assertFalse(kept.keepMost(tally(Triple(Clue.ITEM_FRAME, 1, true))))
    }

    @Test
    fun savedMapsRoundTripByName() {
        val t = tally(Triple(Clue.BED, 3, false), Triple(Clue.BED, 1, true), Triple(Clue.PORTAL_HOLE, 1, true))
        val back = ClueTally.fromMaps(t.toMap(strictOnly = false), t.toMap(strictOnly = true))
        assertEquals(t, back)
        // A clue a newer build named is skipped; a proof count above the count is clamped.
        val odd = ClueTally.fromMaps(mapOf("BED" to 2, "SOMETHING_NEW" to 5), mapOf("BED" to 9))
        assertEquals(2, odd.count(Clue.BED))
        assertEquals(2, odd.strictCount(Clue.BED))
    }

    @Test
    fun statsTrackMeanAndPercentiles() {
        val stats = ScanStats(keep = 10)
        for (n in 1..10) stats.add(n * 1000L)
        assertEquals(5500L, stats.meanNanos())
        assertEquals(10_000L, stats.maxNanos)
        assertEquals(5000L, stats.percentile(0.5))
        assertEquals(10_000L, stats.percentile(1.0))
    }

    @Test
    fun everyClueHasSaneDefaults() {
        for (clue in Clue.entries) {
            assertTrue(clue.weight in 0..20, "${clue.name} weight")
            assertTrue(clue.cap >= 1, "${clue.name} cap")
            assertTrue(clue.help.isNotBlank() && !clue.help.endsWith("."), "${clue.name} help")
        }
        assertEquals(Clue.entries.size, Clue.entries.map { it.label }.toSet().size)
    }
}
