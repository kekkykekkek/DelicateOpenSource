package dev.delicate.module.modules.player

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.mixin.accessor.MinecraftClientAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.ItemList
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Shortens vanilla's four-tick right-click delay. */
class FastUse :
    Module(
        name = "FastUse",
        description = "Removes the cooldown between item uses",
        category = Category.PLAYER,
    ) {
    val delay = int("Delay", "Ticks between uses. 0 uses on every tick", 0, 0, 4)
    val startDelay =
        int("Start Delay", "Ticks the use key has to be held before uses speed up, so a single click still places one block", 0, 0, 20)
    private val filter =
        enum(
            "Items",
            listOf(ITEMS_ALL, ITEMS_PICK, ITEMS_LISTED, ITEMS_ALL_BUT_LISTED),
            0,
            "Which held items get the shorter delay: all of them, the kinds picked below, or the ones in the list",
        )
    private val xp = bool("XP Bottles", "Throw experience bottles faster", true).visibleWhen { filter.current == ITEMS_PICK }
    private val blocks = bool("Blocks", "Place blocks faster", true).visibleWhen { filter.current == ITEMS_PICK }
    private val crystals = bool("Crystals", "Place end crystals faster", true).visibleWhen { filter.current == ITEMS_PICK }
    private val throwables =
        bool("Throwables", "Throw snowballs, eggs, splash and lingering potions and wind charges faster", false)
            .visibleWhen { filter.current == ITEMS_PICK }
    private val others = bool("Others", "Every other item", false).visibleWhen { filter.current == ITEMS_PICK }
    private val items =
        text("List", "Item ids for Listed, separated by commas", "experience_bottle,end_crystal", 512)
            .visibleWhen { filter.current == ITEMS_LISTED || filter.current == ITEMS_ALL_BUT_LISTED }
    private val onlyOnGround = bool("Only On Ground", "Only while standing on the ground", false)

    private val listed = ItemList(items)

    /** Ticks the use key has been held without a break. */
    private var heldTicks = 0

    override fun onEnable() {
        heldTicks = 0
        onEvent<ClientTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            heldTicks = if (event.mc.options.keyUse.isDown) heldTicks + 1 else 0
            if (heldTicks <= startDelay.value) return@onEvent
            if (onlyOnGround.value && !player.onGround()) return@onEvent
            if (!applies(player.mainHandItem) && !applies(player.offhandItem)) return@onEvent

            @Suppress("CAST_NEVER_SUCCEEDS")
            val accessor = event.mc as MinecraftClientAccessor

            if (accessor.getItemUseCooldown() > delay.value) {
                accessor.setItemUseCooldown(delay.value)
            }
        }
    }

    private fun applies(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        return when (filter.current) {
            ITEMS_PICK -> picked(stack)
            ITEMS_LISTED -> stack in listed
            ITEMS_ALL_BUT_LISTED -> stack !in listed
            else -> true
        }
    }

    private fun picked(stack: ItemStack): Boolean = when {
        stack.`is`(Items.EXPERIENCE_BOTTLE) -> xp.value
        stack.`is`(Items.END_CRYSTAL) -> crystals.value
        stack.item is BlockItem -> blocks.value
        THROWABLES.any { stack.`is`(it) } -> throwables.value
        else -> others.value
    }

    private companion object {
        const val ITEMS_ALL = "All"

        // Was "Blocks" before the picks: saved configs keep index 1, and Blocks is on by default.
        const val ITEMS_PICK = "Pick"
        const val ITEMS_LISTED = "Listed"
        const val ITEMS_ALL_BUT_LISTED = "All But Listed"

        val THROWABLES = listOf(Items.SNOWBALL, Items.EGG, Items.SPLASH_POTION, Items.LINGERING_POTION, Items.WIND_CHARGE)
    }
}
