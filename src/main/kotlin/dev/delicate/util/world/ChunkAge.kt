package dev.delicate.util.world

import net.minecraft.core.Holder
import net.minecraft.util.BitStorage
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.chunk.HashMapPalette
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.LinearPalette
import net.minecraft.world.level.chunk.PalettedContainer
import net.minecraft.world.level.chunk.PalettedContainerRO
import net.minecraft.world.level.chunk.SingleValuePalette

/**
 * Tells a freshly generated chunk from one loaded off disk by the shape of its palettes, as sent. Ported from TT (MIT,
 * trime), which reimplements XaeroPlus's Palette NewChunks (MIT) from its description.
 *
 * During generation each section's palette gains states in the order they are first touched, including some later
 * overwritten. Saving rebuilds it, compacted and in storage order. So a fresh section has unused or out-of-order
 * entries and a reloaded one does not. Biomes show it too: a fresh section starts as plains, which stays in the palette
 * unused (`PalettedContainer.recreate` then `fillBiomesFromNoise`).
 *
 * Paper's Anti-Xray rewrites block palettes as it sends them, so old land below its height reads as new. Biome palettes
 * alone cannot stand in, as Paper also compacts some new chunks' biomes. NewChunks therefore uses Vote by default and
 * keeps this for TrailFinder.
 *
 * The client adds to palettes as blocks change, so judge a chunk once, on load.
 */
object ChunkAge {
    const val UNKNOWN = 0
    const val NEW = 1
    const val OLD = 2

    /** Sections showing the signal a new chunk needs, since one odd section (a player's edit) can happen by chance. */
    const val SECTIONS_NEEDED = 3

    private const val NONE = 0
    private const val FRESH = 1
    private const val CLEAN = 2

    /** What one [judge] saw, signal by signal, for tests and the debug counters. */
    class Counts {
        /** Block sections with a linear palette out of storage order (TT's ArrayPalette test). */
        var linearFresh = 0
        var linearClean = 0

        /** Block sections with a hash palette holding entries nothing uses (TT's BiMapPalette test). */
        var hashFresh = 0
        var hashClean = 0

        /** Biome sections built by generation (an unused or out-of-order entry), or compacted. */
        var biomeFresh = 0
        var biomeClean = 0

        fun clear() {
            linearFresh = 0
            linearClean = 0
            hashFresh = 0
            hashClean = 0
            biomeFresh = 0
            biomeClean = 0
        }
    }

    /**
     * [NEW] when [SECTIONS_NEEDED] sections show generation's leftovers, [OLD] when fewer do and some section is
     * compacted, else [UNKNOWN]. [counts], when given, is filled in full.
     */
    fun judge(
        chunk: LevelChunk,
        counts: Counts? = null,
    ): Int {
        counts?.clear()
        var fresh = 0
        var clean = 0
        for (section in chunk.sections) {
            val blocks = blockSignal(section.states, counts)
            val biomes = biomeSignal(section.biomes, counts)
            if (blocks == FRESH || biomes == FRESH) {
                fresh++
                if (counts == null && fresh >= SECTIONS_NEEDED) return NEW
            } else if (blocks == CLEAN || biomes == CLEAN) {
                clean++
            }
        }
        return when {
            fresh >= SECTIONS_NEEDED -> NEW
            clean > 0 -> OLD
            else -> UNKNOWN
        }
    }

    private fun blockSignal(
        states: PalettedContainer<*>,
        counts: Counts?,
    ): Int {
        val data = states.data
        val palette = data.palette()
        if (palette.size < 2) return NONE
        return when (palette) {
            is LinearPalette<*> -> {
                val fresh = outOfStorageOrder(palette.size, data.storage())
                if (counts != null) if (fresh) counts.linearFresh++ else counts.linearClean++
                if (fresh) FRESH else CLEAN
            }

            is HashMapPalette<*> -> {
                val fresh = hasUnusedEntries(palette.size, data.storage())
                if (counts != null) if (fresh) counts.hashFresh++ else counts.hashClean++
                if (fresh) FRESH else CLEAN
            }

            // A global palette carries no order or leftovers, so it says nothing either way.
            else -> NONE
        }
    }

    private fun biomeSignal(
        biomes: PalettedContainerRO<*>,
        counts: Counts?,
    ): Int {
        val container = biomes as? PalettedContainer<*> ?: return NONE
        val data = container.data
        val palette = data.palette()
        val signal =
            when {
                // Generation leaves plains where it started, so a lone other biome was compacted.
                palette is SingleValuePalette<*> -> if (isPlains(palette.valueFor(0))) NONE else CLEAN

                palette is LinearPalette<*> && palette.size >= 2 -> {
                    val storage = data.storage()
                    if (hasUnusedEntries(palette.size, storage) || outOfStorageOrder(palette.size, storage)) FRESH else CLEAN
                }

                else -> NONE
            }
        if (counts != null && signal == FRESH) counts.biomeFresh++
        if (counts != null && signal == CLEAN) counts.biomeClean++
        return signal
    }

    private fun isPlains(value: Any?): Boolean {
        val key = (value as? Holder<*>)?.unwrapKey() ?: return false
        return key.isPresent && key.get() == Biomes.PLAINS
    }

    /**
     * A rebuilt palette lists entries in the order storage first uses them, so each index not seen before must be
     * exactly the next one. Anything else was built by generation.
     */
    fun outOfStorageOrder(
        size: Int,
        storage: BitStorage,
    ): Boolean {
        var next = 0
        val n = storage.size
        var i = 0
        while (i < n && next < size) {
            val index = storage.get(i)
            i++
            if (index < next) continue
            if (index != next) return true
            next++
        }
        return false
    }

    /** A rebuilt palette holds only entries that storage uses. */
    fun hasUnusedEntries(
        size: Int,
        storage: BitStorage,
    ): Boolean {
        val used = BooleanArray(size)
        var distinct = 0
        val n = storage.size
        for (i in 0 until n) {
            val index = storage.get(i)
            if (index in 0 until size && !used[index]) {
                used[index] = true
                if (++distinct == size) return false
            }
        }
        return distinct < size
    }
}
