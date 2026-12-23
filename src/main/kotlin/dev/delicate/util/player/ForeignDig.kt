package dev.delicate.util.player

import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.level.Level

/**
 * Another module's dig, from its START until its STOP or ABORT. The server keeps one dig, so SpeedMine waits on it for
 * at most [MAX_WAIT_TICKS] rather than throw it away.
 */
class ForeignDig {
    private var pos: BlockPos? = null
    private var since = 0

    /** A dig packet SpeedMine did not send itself went out at server tick [tick]. */
    fun sent(
        action: ServerboundPlayerActionPacket.Action,
        at: BlockPos,
        tick: Int,
    ) {
        when (action) {
            ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK -> {
                pos = at.immutable()
                since = tick
            }

            ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK -> {
                if (at == pos) pos = null
            }

            else -> {}
        }
    }

    /** Whether that dig is still going: its block standing, and not so long that it must have been dropped unsaid. */
    fun running(
        level: Level,
        tick: Int,
    ): Boolean {
        val at = pos ?: return false
        if (level.getBlockState(at).isAir || tick - since > MAX_WAIT_TICKS) {
            pos = null
            return false
        }
        return true
    }

    /** SpeedMine took the server's dig itself, or the world changed: the other dig is gone. */
    fun clear() {
        pos = null
    }

    private companion object {
        /** Five seconds: longer than any dig a module runs on a surround with a pickaxe, short enough not to stall a click's queue. */
        const val MAX_WAIT_TICKS = 100
    }
}
