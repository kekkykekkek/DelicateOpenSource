package dev.delicate.util.world.basefinder

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BaseAreasTest {
    private val overworld = "minecraft:overworld"

    private fun BaseAreas.put(
        x: Int,
        z: Int,
        clue: Clue = Clue.SIGN,
        n: Int = 1,
        dimension: String = overworld,
    ) = update(dimension, x, z, 0L) { record ->
        record.blocks = ClueTally().also { if (n > 0) it.add(clue, clue.strict, n) }
        record.blockBox.clear()
        if (n > 0) record.blockBox.include(x * 16 + 8, 64, z * 16 + 8)
    }

    @Test
    fun nearChunksShareAnAreaAndFarOnesDoNot() {
        val areas = BaseAreas(mergeChunks = 3)
        val a = areas.put(100, 100).area!!
        val b = areas.put(103, 98).area!!
        assertSame(a, b)
        assertEquals(2, a.chunks.size)
        val far = areas.put(110, 100).area!!
        assertTrue(far !== a)
        assertEquals(2, areas.all.size)
    }

    @Test
    fun dimensionsNeverMix() {
        val areas = BaseAreas(mergeChunks = 3)
        val over = areas.put(0, 0).area!!
        val nether = areas.put(0, 0, dimension = "minecraft:the_nether").area!!
        assertTrue(over !== nether)
    }

    @Test
    fun aChunkBetweenTwoAreasJoinsThem() {
        val areas = BaseAreas(mergeChunks = 2)
        val left = areas.put(0, 0).area!!
        val right = areas.put(4, 0).area!!
        assertTrue(left !== right)
        right.announced = true
        right.waypoint = "Base #2"
        val bridge = areas.put(2, 0)
        // The announced area survives the merge and keeps its waypoint; the other is gone.
        assertSame(right, bridge.area)
        assertEquals(listOf(left), bridge.merged)
        assertEquals(1, areas.all.size)
        assertEquals(3, right.chunks.size)
        assertSame(right, areas.areaAt(overworld, 0, 0))
        assertEquals(3, right.tally().count(Clue.SIGN))
    }

    @Test
    fun anEmptiedChunkLeavesACandidateButNotABase() {
        val areas = BaseAreas(mergeChunks = 3)
        areas.put(5, 5)
        areas.put(5, 5, n = 0)
        assertNull(areas.areaAt(overworld, 5, 5))
        assertTrue(areas.all.isEmpty())

        val base = areas.put(9, 9).area!!
        base.announced = true
        areas.put(9, 9, n = 0)
        assertSame(base, areas.areaAt(overworld, 9, 9))
        assertEquals(1, areas.all.size)
    }

    @Test
    fun aRescanReplacesTheChunksCountsInsteadOfAdding() {
        val areas = BaseAreas(mergeChunks = 3)
        areas.put(1, 1, Clue.SHULKER, 2)
        val area = areas.put(1, 1, Clue.SHULKER, 3).area!!
        assertEquals(3, area.tally().count(Clue.SHULKER))
    }

    @Test
    fun restoredAreasAreFoundAgainAndKeepTheirIds() {
        val areas = BaseAreas(mergeChunks = 3)
        val saved = Area(7, overworld)
        saved.announced = true
        saved.chunks[BaseAreas.key(40, 40)] = ChunkRecord(40, 40).also { it.blocks.add(Clue.BEACON) }
        areas.restore(saved)
        assertSame(saved, areas.areaAt(overworld, 40, 40))
        val next = areas.put(500, 500).area!!
        assertEquals(8, next.id)
        val joined = areas.put(41, 41).area!!
        assertSame(saved, joined)
    }

    @Test
    fun oldCandidatesGiveWayButBasesStay() {
        val areas = BaseAreas(mergeChunks = 1, maxCandidates = 3)
        val base = areas.put(0, 0).area!!
        base.announced = true
        for (i in 1..6) areas.update(overworld, i * 10, 0, i.toLong()) { it.blocks = ClueTally().also { t -> t.add(Clue.BED) } }
        assertEquals(4, areas.all.size)
        assertNotNull(areas.areaAt(overworld, 0, 0))
        assertNull(areas.areaAt(overworld, 10, 0))
        assertNotNull(areas.areaAt(overworld, 60, 0))
    }

    @Test
    fun savedAreasRoundTrip() {
        val area = Area(3, overworld)
        area.announced = true
        area.announcedAt = 1234L
        area.peakScore = 21
        area.waypoint = "Base #3"
        val record = ChunkRecord(-2, 7)
        record.blocks.add(Clue.SIGN, true, 2)
        record.blocks.add(Clue.BED, false, 1)
        record.blockBox.include(-30, 70, 115)
        record.entities.add(Clue.ITEM_FRAME, true, 1)
        record.entityBox.include(-29, 71, 116)
        area.chunks[record.key] = record

        val back = BaseStore.fromSaved(BaseStore.toSaved(area))
        assertEquals(3, back.id)
        assertEquals(21, back.peakScore)
        assertEquals("Base #3", back.waypoint)
        assertEquals(area.tally(), back.tally())
        assertEquals(-30, back.box().minX)
        assertEquals(116, back.box().maxZ)
    }
}
