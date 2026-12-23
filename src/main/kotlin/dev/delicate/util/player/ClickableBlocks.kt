package dev.delicate.util.player

import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState

/** Blocks that do something of their own when clicked: chests open, levers flip, and nothing gets placed unless the player sneaks. */
object ClickableBlocks {
    private const val USE_WITHOUT_ITEM = "useWithoutItem"
    private const val USE_ITEM_ON = "useItemOn"

    private val known = HashMap<Class<*>, Boolean>()

    fun opens(state: BlockState): Boolean = known.getOrPut(state.block.javaClass) { overridesUse(state.block.javaClass) }

    /** A block reacts to a click by overriding one of [BlockBehaviour]'s use methods: no list of them to keep up with new blocks. */
    private fun overridesUse(type: Class<*>): Boolean {
        var current: Class<*>? = type
        while (current != null && current != BlockBehaviour::class.java) {
            if (current.declaredMethods.any { it.name == USE_WITHOUT_ITEM || it.name == USE_ITEM_ON }) return true
            current = current.superclass
        }
        return false
    }
}
