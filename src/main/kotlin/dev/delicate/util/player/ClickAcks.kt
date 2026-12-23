package dev.delicate.util.player

import dev.delicate.mixin.accessor.ClientLevelAccessor
import net.minecraft.world.level.Level

/**
 * The server's answers to block clicks. Every click carries a sequence number that the server acknowledges after the
 * block updates it causes, refused ones included, so this tells a pending click from one already dealt with.
 */
object ClickAcks {
    private var level: Level? = null
    private var upTo = -1

    /** From ClientLevel.handleBlockChangedAck: the server has answered every click up to [sequence] in [level]. */
    fun acknowledged(
        level: Level,
        sequence: Int,
    ) {
        if (this.level !== level) {
            this.level = level
            upTo = -1
        }
        if (sequence > upTo) upTo = sequence
    }

    /** The number of the last click sent in [level]: read it straight after the click. */
    fun last(level: Level): Int {
        @Suppress("CAST_NEVER_SUCCEEDS")
        return (level as ClientLevelAccessor).getPredictionHandler().currentSequence()
    }

    /** Whether the server has answered the click numbered [sequence] in [level]. */
    fun answered(
        level: Level,
        sequence: Int,
    ): Boolean = this.level === level && upTo >= sequence
}
