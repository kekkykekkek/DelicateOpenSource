package dev.delicate.event.events

import net.minecraft.core.BlockPos

/** An entity's block-breaking progress changed. */
class BlockBreakingEvent(
    val entityId: Int,
    val pos: BlockPos,
    val stage: Int,
)
