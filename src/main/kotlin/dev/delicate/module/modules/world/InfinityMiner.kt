package dev.delicate.module.modules.world

import dev.delicate.command.CommandManager
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.BaritoneBridge
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.tags.ItemTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantments

/** Mines target blocks with Baritone for as long as the pickaxe lasts, mending it on XP ores in between. */
class InfinityMiner :
    Module(
        name = "InfinityMiner",
        description = "Mines target blocks with Baritone indefinitely, mending the pickaxe on XP ores, then heads home when full",
        category = Category.WORLD,
    ) {
    private val targets = blocks("Target Blocks", "What to mine", setOf("minecraft:ancient_debris"))
    private val repairBlocks =
        blocks(
            "Repair Blocks",
            "XP-dropping blocks mined to mend the pickaxe",
            setOf("minecraft:nether_quartz_ore", "minecraft:nether_gold_ore", "minecraft:coal_ore", "minecraft:deepslate_coal_ore"),
        )
    private val repairAt = int("Repair At", "Pickaxe durability, in percent, at which it goes to mend", 20, 1, 99)
    private val mineAt = int("Mine At", "Durability, in percent, at which mending stops and mining resumes", 70, 2, 100)
    private val walkHome = bool("Walk Home", "When the inventory fills, walk back to where it started", true)
    private val logOut = bool("Log Out", "Disconnect once full, at home if Walk Home is on", false)

    private enum class Phase { MINE, REPAIR, HOME }

    private var phase = Phase.MINE
    private var home: BlockPos? = null
    private var checkTicks = 0

    override fun onEnable() {
        if (!BaritoneBridge.isAvailable) {
            CommandManager.chat("§cInfinityMiner needs Baritone installed")
            disable()
            return
        }
        home = mc.player?.blockPosition()
        phase = Phase.MINE
        checkTicks = 0
        startPhase()
        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            if (++checkTicks < CHECK_TICKS) return@onEvent
            checkTicks = 0
            tick(player)
        }
    }

    override fun onDisable() {
        if (BaritoneBridge.isAvailable) BaritoneBridge.cancel()
    }

    private fun tick(player: LocalPlayer) {
        when (phase) {
            Phase.HOME -> {
                val target = home
                if (target == null || (!BaritoneBridge.isPathing() && player.blockPosition().closerThan(target, HOME_RADIUS))) finish()
            }

            Phase.MINE -> {
                if (full(player)) return goHome()
                val wear = durability(player) ?: return
                if (wear <= repairAt.value && mending(player)) switchTo(Phase.REPAIR)
            }

            Phase.REPAIR -> {
                if (full(player)) return goHome()
                val wear = durability(player) ?: return
                if (wear >= mineAt.value) switchTo(Phase.MINE)
            }
        }
    }

    private fun switchTo(next: Phase) {
        phase = next
        startPhase()
    }

    private fun startPhase() {
        val list = if (phase == Phase.REPAIR) repairBlocks.value else targets.value
        if (list.isEmpty()) {
            CommandManager.chat("§cInfinityMiner: the ${if (phase == Phase.REPAIR) "repair" else "target"} block list is empty")
            disable()
            return
        }
        BaritoneBridge.execute("mine " + list.joinToString(" ") { it.removePrefix("minecraft:") })
        CommandManager.chat("§dInfinityMiner §7${if (phase == Phase.REPAIR) "mending the pickaxe" else "mining"}")
    }

    private fun goHome() {
        val target = home
        if (!walkHome.value || target == null) return finish()
        phase = Phase.HOME
        BaritoneBridge.execute("goto ${target.x} ${target.y} ${target.z}")
        CommandManager.chat("§dInfinityMiner §7inventory full, heading home")
    }

    private fun finish() {
        BaritoneBridge.cancel()
        if (logOut.value) mc.connection?.connection?.disconnect(Component.literal("[InfinityMiner] Inventory full"))
        CommandManager.chat("§dInfinityMiner §7done")
        disable()
    }

    private fun full(player: LocalPlayer): Boolean = (0 until MAIN_INVENTORY).none { player.inventory.getItem(it).isEmpty }

    /** The best pickaxe's durability left, in percent. */
    private fun durability(player: LocalPlayer): Int? {
        val pick = pickaxe(player) ?: return null
        if (!pick.isDamageableItem || pick.maxDamage <= 0) return null
        return (pick.maxDamage - pick.damageValue) * PERCENT / pick.maxDamage
    }

    private fun mending(player: LocalPlayer): Boolean {
        val pick = pickaxe(player) ?: return false
        return pick.enchantments.keySet().any { it.`is`(Enchantments.MENDING) }
    }

    private fun pickaxe(player: LocalPlayer): ItemStack? {
        if (player.mainHandItem.`is`(ItemTags.PICKAXES)) return player.mainHandItem
        return (0..HOTBAR_END).map { player.inventory.getItem(it) }.firstOrNull { it.`is`(ItemTags.PICKAXES) }
    }

    private companion object {
        const val CHECK_TICKS = 20
        const val HOME_RADIUS = 3.0
        const val MAIN_INVENTORY = 36
        const val HOTBAR_END = 8
        const val PERCENT = 100
    }
}
