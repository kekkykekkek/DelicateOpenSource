package dev.delicate.module.modules.player

import dev.delicate.command.CommandManager
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Timer
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.world.inventory.BrewingStandMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.alchemy.Potion
import net.minecraft.world.item.alchemy.Potions

/** Brews a chosen potion in an open brewing stand, step by step, from water bottles. */
class AutoBrewer :
    Module(
        name = "AutoBrewer",
        description = "Brews the chosen potion in an open brewing stand from water bottles, refilling until they run out",
        category = Category.PLAYER,
    ) {
    /** One step: the ingredient, and what the bottles hold after it. */
    private class Step(
        val ingredient: Item,
        val result: Holder<Potion>,
        val splash: Boolean = false,
    )

    private class Recipe(
        val name: String,
        val steps: List<Step>,
        val long: Holder<Potion>? = null,
        val strong: Holder<Potion>? = null,
    )

    private val recipes =
        listOf(
            awkward("Strength", Items.BLAZE_POWDER, Potions.STRENGTH, Potions.LONG_STRENGTH, Potions.STRONG_STRENGTH),
            awkward("Swiftness", Items.SUGAR, Potions.SWIFTNESS, Potions.LONG_SWIFTNESS, Potions.STRONG_SWIFTNESS),
            awkward("Fire Resistance", Items.MAGMA_CREAM, Potions.FIRE_RESISTANCE, Potions.LONG_FIRE_RESISTANCE, null),
            awkward("Healing", Items.GLISTERING_MELON_SLICE, Potions.HEALING, null, Potions.STRONG_HEALING),
            awkward("Regeneration", Items.GHAST_TEAR, Potions.REGENERATION, Potions.LONG_REGENERATION, Potions.STRONG_REGENERATION),
            awkward("Night Vision", Items.GOLDEN_CARROT, Potions.NIGHT_VISION, Potions.LONG_NIGHT_VISION, null),
            awkward("Water Breathing", Items.PUFFERFISH, Potions.WATER_BREATHING, Potions.LONG_WATER_BREATHING, null),
            awkward("Leaping", Items.RABBIT_FOOT, Potions.LEAPING, Potions.LONG_LEAPING, Potions.STRONG_LEAPING),
            awkward("Slow Falling", Items.PHANTOM_MEMBRANE, Potions.SLOW_FALLING, Potions.LONG_SLOW_FALLING, null),
            awkward("Turtle Master", Items.TURTLE_HELMET, Potions.TURTLE_MASTER, Potions.LONG_TURTLE_MASTER, Potions.STRONG_TURTLE_MASTER),
            awkward("Poison", Items.SPIDER_EYE, Potions.POISON, Potions.LONG_POISON, Potions.STRONG_POISON),
            Recipe(
                "Invisibility",
                listOf(
                    Step(Items.NETHER_WART, Potions.AWKWARD),
                    Step(Items.GOLDEN_CARROT, Potions.NIGHT_VISION),
                    Step(Items.FERMENTED_SPIDER_EYE, Potions.INVISIBILITY),
                ),
                long = Potions.LONG_INVISIBILITY,
            ),
            Recipe(
                "Harming",
                listOf(
                    Step(Items.NETHER_WART, Potions.AWKWARD),
                    Step(Items.GLISTERING_MELON_SLICE, Potions.HEALING),
                    Step(Items.FERMENTED_SPIDER_EYE, Potions.HARMING),
                ),
                strong = Potions.STRONG_HARMING,
            ),
            Recipe(
                "Slowness",
                listOf(
                    Step(Items.NETHER_WART, Potions.AWKWARD),
                    Step(Items.SUGAR, Potions.SWIFTNESS),
                    Step(Items.FERMENTED_SPIDER_EYE, Potions.SLOWNESS),
                ),
                long = Potions.LONG_SLOWNESS,
                strong = Potions.STRONG_SLOWNESS,
            ),
            Recipe("Weakness", listOf(Step(Items.FERMENTED_SPIDER_EYE, Potions.WEAKNESS)), long = Potions.LONG_WEAKNESS),
        )

    private val potion = enum("Potion", recipes.map { it.name }, 0, "What to brew")
    private val upgrade =
        enum("Upgrade", listOf(UPGRADE_NONE, UPGRADE_LONG, UPGRADE_STRONG), 0, "Redstone for a longer potion, glowstone for a stronger one, where the potion has it")
    private val splash = bool("Splash", "Gunpowder last, for a splash potion", false)
    private val delay = int("Delay", "Milliseconds between clicks", 100, 0, 1000)

    private val timer = Timer()

    override fun onEnable() {
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val menu = player.containerMenu as? BrewingStandMenu ?: return@onEvent
            if (!timer.passed(delay.value.toLong())) return@onEvent
            if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.WAIT)) return@onEvent
            step(player, menu)
        }
    }

    /** The whole chain for the chosen potion, upgrade and splash, as it applies. */
    private fun chain(): List<Step> {
        val recipe = recipes[potion.value]
        val steps = ArrayList(recipe.steps)
        val last = steps.last().result
        when (upgrade.current) {
            UPGRADE_LONG -> recipe.long?.let { steps.add(Step(Items.REDSTONE, it)) }
            UPGRADE_STRONG -> recipe.strong?.let { steps.add(Step(Items.GLOWSTONE_DUST, it)) }
        }
        if (splash.value) steps.add(Step(Items.GUNPOWDER, steps.lastOrNull()?.result ?: last, splash = true))
        return steps
    }

    /** How far along [stack] is: 0 is a water bottle, n has had n steps; -1 for anything off the chain. */
    private fun progress(
        stack: ItemStack,
        steps: List<Step>,
    ): Int {
        val contents = stack.get(DataComponents.POTION_CONTENTS) ?: return -1
        val isSplash = stack.`is`(Items.SPLASH_POTION)
        if (!isSplash && stack.`is`(Items.POTION) && contents.`is`(Potions.WATER)) return 0
        for (i in steps.indices.reversed()) {
            val step = steps[i]
            if (contents.`is`(step.result) && isSplash == step.splash) return i + 1
        }
        return -1
    }

    private fun step(
        player: LocalPlayer,
        menu: BrewingStandMenu,
    ) {
        if (menu.getBrewingTicks() > 0) return
        val steps = chain()
        val bottles = (0 until BOTTLES).map { menu.getSlot(it).item }

        // Finished or stray bottles come out first.
        val done = (0 until BOTTLES).firstOrNull { !bottles[it].isEmpty && progress(bottles[it], steps).let { p -> p == steps.size || p < 0 } }
        if (done != null) return click(player, menu, done, ContainerInput.QUICK_MOVE)

        // Fill empty bottle slots with water bottles.
        if (bottles.any { it.isEmpty }) {
            val water = playerSlot(menu) { progress(it, steps) == 0 }
            if (water >= 0) return click(player, menu, water, ContainerInput.QUICK_MOVE)
        }

        val brewing = bottles.filter { !it.isEmpty }
        if (brewing.isEmpty()) {
            if (playerSlot(menu) { progress(it, steps) == 0 } < 0) finish()
            return
        }

        if (menu.getFuel() == 0 && !menu.getSlot(FUEL).hasItem()) {
            val powder = playerSlot(menu) { it.`is`(Items.BLAZE_POWDER) }
            if (powder >= 0) return placeOne(player, menu, powder, FUEL)
            return warn("out of blaze powder for fuel")
        }

        if (menu.getSlot(INGREDIENT).hasItem()) return
        val stage = brewing.minOf { progress(it, steps) }
        val next = steps.getOrNull(stage) ?: return
        val source = playerSlot(menu) { it.`is`(next.ingredient) }
        if (source < 0) return warn("out of ${ItemStack(next.ingredient).hoverName.string}")
        placeOne(player, menu, source, INGREDIENT)
    }

    /** One item from [from] into [to]: pick the stack up, right-click one down, put the rest back. */
    private fun placeOne(
        player: LocalPlayer,
        menu: BrewingStandMenu,
        from: Int,
        to: Int,
    ) {
        val gameMode = mc.gameMode ?: return
        gameMode.handleContainerInput(menu.containerId, from, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(menu.containerId, to, 1, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(menu.containerId, from, 0, ContainerInput.PICKUP, player)
        timer.reset()
        warned = ""
    }

    private fun click(
        player: LocalPlayer,
        menu: BrewingStandMenu,
        slot: Int,
        input: ContainerInput,
    ) {
        mc.gameMode?.handleContainerInput(menu.containerId, slot, 0, input, player)
        timer.reset()
        warned = ""
    }

    private fun playerSlot(
        menu: BrewingStandMenu,
        accept: (ItemStack) -> Boolean,
    ): Int = (PLAYER_START until menu.slots.size).firstOrNull { menu.getSlot(it).hasItem() && accept(menu.getSlot(it).item) } ?: -1

    private var warned = ""

    private fun warn(message: String) {
        if (warned == message) return
        warned = message
        CommandManager.chat("§dAutoBrewer §7$message")
        timer.reset()
    }

    private fun finish() {
        CommandManager.chat("§dAutoBrewer §7no water bottles left; done")
        disable()
    }

    private fun awkward(
        name: String,
        ingredient: Item,
        result: Holder<Potion>,
        long: Holder<Potion>?,
        strong: Holder<Potion>?,
    ) = Recipe(name, listOf(Step(Items.NETHER_WART, Potions.AWKWARD), Step(ingredient, result)), long, strong)

    private companion object {
        const val BOTTLES = 3
        const val INGREDIENT = 3
        const val FUEL = 4
        const val PLAYER_START = 5
        const val UPGRADE_NONE = "None"
        const val UPGRADE_LONG = "Longer"
        const val UPGRADE_STRONG = "Stronger"
    }
}
