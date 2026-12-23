package dev.delicate.event.events

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState

class BlockUpdateEvent(
    val pos: BlockPos,
    val state: BlockState,
)
