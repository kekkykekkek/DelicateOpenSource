package dev.delicate.module.modules.world

import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block

/** Your own breaks and placements show only once the server makes them. */
class NoGlitchBlocks :
    Module(
        name = "NoGlitchBlocks",
        description = "Shows the blocks you break and place only once the server has, so a refused one never leaves a ghost",
        category = Category.WORLD,
    ) {
    private val breaking = bool("Break", "Keep a block you break on screen until the server removes it", true)
    private val placing = bool("Place", "Show a block you place only once the server puts it there", true)

    /** Whether the client's own removal of [pos] is held back; plays the break effects vanilla would have. */
    fun holdsBreak(pos: BlockPos): Boolean {
        if (!enabled || !breaking.value || manualDepth == 0) return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        // The server leaves the breaker out of the effects it sends, as the client makes its own.
        level.levelEvent(player, LEVEL_EVENT_DESTROY_BLOCK, pos, Block.getId(level.getBlockState(pos)))
        return true
    }

    /** Whether the client's own placement is held back. */
    fun holdsPlace(): Boolean = enabled && placing.value && manualDepth > 0

    companion object {
        /** `LevelEvent.PARTICLES_DESTROY_BLOCK`: the break particles and sound. */
        private const val LEVEL_EVENT_DESTROY_BLOCK = 2001

        /** How deep we are in the player's own clicks; only those have their prediction held back. */
        private var manualDepth = 0

        /** Runs the player's own click, from the key they pressed. Called by `MixinMinecraftMultiTask`. */
        @JvmStatic
        fun <T> manual(action: () -> T): T {
            manualDepth++
            try {
                return action()
            } finally {
                manualDepth--
            }
        }
    }
}
