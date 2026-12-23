package dev.delicate.util.player

import net.minecraft.client.Minecraft
import net.minecraft.core.SectionPos
import net.minecraft.world.level.Level

/**
 * ElytraFly's Chunk Guard: whether the chunks along a heading have loaded. Asks the chunk source, because on the client
 * `Level.hasChunk` always answers yes.
 */
object ChunkGuard {
    /** Spacing of the samples along the heading, in blocks. */
    const val STEP = 8.0

    /** Control and Packet stop on the spot, so a few ticks of travel is warning enough. */
    private const val STEER_TICKS = 3.0

    /** A glide takes a while to pull up: this many ticks of travel, and never less than [GLIDE_MIN_DISTANCE]. */
    private const val GLIDE_TICKS = 40.0
    private const val GLIDE_MIN_DISTANCE = 24.0

    /**
     * How far ahead the guard looks at [horizontal] blocks a tick, for a flight that steers itself ([steers]) or a
     * glide. Capped at the view distance less one chunk, or it would hold off everywhere.
     */
    fun reach(
        horizontal: Double,
        steers: Boolean,
    ): Double {
        val wanted = if (steers) horizontal * STEER_TICKS else maxOf(GLIDE_MIN_DISTANCE, horizontal * GLIDE_TICKS)
        val sent = (Minecraft.getInstance().options.effectiveRenderDistance - 1) * 16.0
        return minOf(wanted, sent).coerceAtLeast(STEP)
    }

    /** Whether every chunk from [x], [z] out to [reach] blocks along the unit heading [dirX], [dirZ] has loaded. */
    fun loaded(
        level: Level,
        x: Double,
        z: Double,
        dirX: Double,
        dirZ: Double,
        reach: Double,
    ): Boolean {
        var travelled = STEP
        while (travelled <= reach) {
            val chunkX = SectionPos.blockToSectionCoord(x + dirX * travelled)
            val chunkZ = SectionPos.blockToSectionCoord(z + dirZ * travelled)
            if (!level.chunkSource.hasChunk(chunkX, chunkZ)) return false
            travelled += STEP
        }
        return true
    }
}
