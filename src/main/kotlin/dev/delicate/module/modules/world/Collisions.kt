package dev.delicate.module.modules.world

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.EntityCollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape

/** Treats chosen blocks as solid for you, and keeps you out of unloaded chunks. */
class Collisions :
    Module(
        name = "Collisions",
        description = "Walk over cobwebs, fire, berry bushes and magma; stop at unloaded chunks",
        category = Category.WORLD,
    ) {
    private val blocks =
        blocks(
            "Blocks",
            "Blocks that become solid for you (not Grim)",
            setOf("minecraft:cobweb", "minecraft:sweet_berry_bush", "minecraft:powder_snow", "minecraft:fire", "minecraft:soul_fire"),
        )
    private val magma = bool("Magma", "Air above magma is solid unless you sneak (not Grim)", false)
    private val unloaded = bool("Unloaded Chunks", "Stop at the edge of chunks that have not loaded yet", true)

    override fun onEnable() {
        instance = this

        onEvent<MovementInputEvent> { event ->
            if (!unloaded.value) return@onEvent
            val player = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            // Keys only: Grim simulates velocity, so stop by letting go early enough for friction to finish it.
            val velocity = player.deltaMovement
            val reach = LOOKAHEAD + velocity.horizontalDistance() * BRAKE_TICKS
            val speed = velocity.horizontalDistance().coerceAtLeast(1.0e-4)
            val ahead = player.position().add(velocity.x / speed * reach, 0.0, velocity.z / speed * reach)
            val pos = BlockPos.containing(ahead)
            if (level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) return@onEvent
            event.forward = 0f
            event.sideways = 0f
            event.sprint = false
        }
    }

    override fun onDisable() {
        instance = null
    }

    private fun shapeFor(
        state: BlockState,
        level: BlockGetter,
        pos: BlockPos,
    ): VoxelShape? {
        if (!state.fluidState.isEmpty) return null
        if (blocks.has(state.block)) return Shapes.block()
        val player = mc.player ?: return null
        if (magma.value && state.isAir && !player.isShiftKeyDown && level.getBlockState(pos.below()).`is`(Blocks.MAGMA_BLOCK)) {
            return Shapes.block()
        }
        return null
    }

    companion object {
        private const val LOOKAHEAD = 1.0
        private const val BRAKE_TICKS = 12.0

        @Volatile
        private var instance: Collisions? = null

        /** A solid shape in place of [state]'s, for the local player's own collisions only; null keeps vanilla's. */
        @JvmStatic
        fun shape(
            state: BlockState,
            level: BlockGetter,
            pos: BlockPos,
            context: CollisionContext,
        ): VoxelShape? {
            val module = instance ?: return null
            val entity = (context as? EntityCollisionContext)?.entity ?: return null
            if (entity !== module.mc.player) return null
            return module.shapeFor(state, level, pos)
        }
    }
}
