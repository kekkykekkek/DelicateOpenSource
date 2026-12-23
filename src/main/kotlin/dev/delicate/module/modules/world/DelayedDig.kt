package dev.delicate.module.modules.world

import net.minecraft.core.BlockPos

/**
 * A dig handed to the server's delayed destroy by Double Mine: it breaks on the first server tick where the item in
 * hand could have dug it whole since its START.
 */
internal class DelayedDig(
    val pos: BlockPos,
    val startTick: Int,
) {
    var progress = 0f

    /** The tick its own timer runs out with the tool held, counted like ours from its START. */
    var naturalTick = Int.MAX_VALUE

    /** The tick the dig beside it finishes; the server breaks this one in the tick before, so both go together. */
    var breakTick = Int.MAX_VALUE

    /** Waits past [naturalTick] for the dig beside it, the server holding nothing that breaks it. */
    var parked = false

    /** The tool stays on the server until the next dig has started, so Grim times that START at full speed. */
    var keepTool = false

    /** The hotbar slot it breaks with, or -1. */
    var toolSlot = -1

    /** The tick it was handed over. */
    var handOverTick = 0
}
