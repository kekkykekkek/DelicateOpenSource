package dev.delicate.module.modules.combat

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.world.item.BowItem
import net.minecraft.world.item.TridentItem

/** Lets go of a drawn bow the moment it is charged. */
class AutoBowRelease :
    Module(
        name = "AutoBowRelease",
        description = "Releases a drawn bow or trident as soon as it is charged",
        category = Category.COMBAT,
    ) {
    private val ticks = int("Ticks", "Ticks of drawing before release; 20 is a full-power bow", 20, 3, 30)
    private val tridents = bool("Tridents", "Also throw tridents once charged (10 ticks)", false)

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (!player.isUsingItem) return@onEvent
            val item = player.useItem.item
            val needed =
                when {
                    item is BowItem -> ticks.value
                    item is TridentItem && tridents.value -> TRIDENT_TICKS
                    else -> return@onEvent
                }
            if (player.ticksUsingItem >= needed) event.mc.gameMode?.releaseUsingItem(player)
        }
    }

    private companion object {
        /** `TridentItem.THROW_THRESHOLD_TIME`. */
        const val TRIDENT_TICKS = 10
    }
}
