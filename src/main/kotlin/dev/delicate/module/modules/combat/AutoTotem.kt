package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.Offhand
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.ThreatModel
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.player.TotemDeathReport
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items

/** Puts a totem in the offhand when you are about to need one. */
class AutoTotem :
    Module(
        name = "AutoTotem",
        description = "Holds a totem when a fall, a crystal or low health could kill you. With Offhand on, Offhand decides",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    private val health = float("Health", "Below this much health, always hold a totem", 10f, 1f, 20f)
    private val absorption =
        bool("Absorption", "Count absorption hearts towards Health, the way damage uses them", true)
    private val fallDist = float("Fall Distance", "Falling further than this forces a totem", 8f, 1f, 50f).alias("FallDistance")

    private val explosions =
        enum(
            "Explosions",
            listOf("Lethal", "Any", "Off"),
            0,
            "Lethal holds a totem whenever one crystal could take the rest of your health: one already standing, " +
                "or one an enemy in reach could place by your feet. Any holds one whenever a crystal is nearby at low health",
        )
    private val crystalRange = float("Crystal Range", "How far to look for crystals", 6f, 1f, 12f).alias("CrystalRange").visibleWhen { explosions.value != 2 }
    private val margin =
        float("Lethal Margin", "Health to keep in hand beyond the predicted damage", 2f, 0f, 10f)
            .visibleWhen { explosions.value == 0 }

    private val missingArmor = bool("Missing Armor", "Hold a totem while any armour slot is empty", false)
    private val elytra = bool("Elytra", "Hold a totem while flying an elytra", true)

    private val alwaysHold =
        bool(
            "Always Hold",
            "Keep a totem in the offhand at rest too, not only once a trigger fires. " +
                "Anything that needs the slot more still takes it",
            true,
        )
    private val soft =
        bool("Soft", "At rest, only put a totem into an empty offhand; never replace what you chose to hold", false)
            .visibleWhen { alwaysHold.value }

    private val mainhand =
        bool("Mainhand", "In danger, also hold a totem from the hotbar in your main hand, for a second pop", false)

    private val hotbarSlot =
        int(
            "Hotbar Slot",
            "Keep a spare totem in this hotbar slot (0 is off). The swap after a pop is then one offhand-key " +
                "packet, which Grim allows while you move; an inventory click needs you standing still",
            0,
            0,
            9,
        )

    private val spare =
        bool(
            "Spare",
            "Keep one totem in an empty hotbar slot, so the swap after a pop is the offhand key, which goes out at once " +
                "even while you move. Without one the swap is an inventory click that waits for a tick you stand still. " +
                "Only an empty slot is used",
            true,
        ).visibleWhen { hotbarSlot.value == 0 }

    private val instant =
        bool(
            "Instant",
            "Put the next totem in the moment one pops, or the moment a crystal that could kill you appears, instead of " +
                "at the next tick. Grim's Post check flags a swap sent between ticks. Off still swaps at the very next " +
                "tick, with no swap delay",
            false,
        )

    private val warnEmpty = bool("Warn Empty", "Say in chat when you run out of totems", true)

    private val deathReport =
        bool(
            "Death Report",
            "When you die with a totem in hand, say in chat how long after your last pop it was and what your ping " +
                "was: a hit that lands before the server sees the swap kills through a totem you appear to hold",
            true,
        )

    private var warned = false

    override fun onEnable() {
        warned = false

        onEvent<TotemPopEvent> { event ->
            if (event.player !== mc.player) return@onEvent
            // Offhand owns the slot when it is on, and answers the pop itself.
            if (ModuleManager.get<Offhand>()?.enabled == true) return@onEvent
            OffhandManager.onPopped(instant.value)
        }

        onEvent<EntityDeathEvent> { event ->
            val player = mc.player ?: return@onEvent
            // Offhand reports a death itself when it is on.
            if (event.entity !== player || !deathReport.value || ModuleManager.get<Offhand>()?.enabled == true) return@onEvent
            TotemDeathReport.report(player)
        }

        // Instant: a crystal that could kill you gets the totem in before the next tick does.
        onEvent<EntitySpawnEvent> { event ->
            val player = mc.player ?: return@onEvent
            val crystal = event.entity as? EndCrystal ?: return@onEvent
            if (!instant.value || explosions.value != 0 || ModuleManager.get<Offhand>()?.enabled == true) return@onEvent
            if (player.distanceToSqr(crystal) > crystalRange.value * crystalRange.value) return@onEvent
            if (!OffhandManager.lethalAt(player, crystal.position(), margin.value)) return@onEvent
            OffhandManager.request(this, OffhandManager.Priority.SURVIVAL, Items.TOTEM_OF_UNDYING)
            OffhandManager.swapNow()
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            if (event.mc.level == null) return@onEvent

            warnIfEmpty()
            refillHotbar(player)

            // Offhand owns the slot when it is on: one totem threshold, so the two never trade the slot.
            if (ModuleManager.get<Offhand>()?.enabled == true) {
                OffhandManager.release(this)
                InventoryManager.releaseSlot(this)
                return@onEvent
            }

            if (spare.value && hotbarSlot.value == 0) OffhandManager.keepSpare(player)
            if (shouldEquip(player)) {
                OffhandManager.request(this, OffhandManager.Priority.SURVIVAL, Items.TOTEM_OF_UNDYING)
                holdMainhand()
                return@onEvent
            }
            InventoryManager.releaseSlot(this)

            val restOk = alwaysHold.value && (!soft.value || player.offhandItem.isEmpty || player.offhandItem.`is`(Items.TOTEM_OF_UNDYING))
            if (restOk) {
                OffhandManager.request(this, OffhandManager.Priority.IDLE, Items.TOTEM_OF_UNDYING)
            } else {
                OffhandManager.release(this)
            }
        }
    }

    override fun onDisable() {
        OffhandManager.release(this)
        InventoryManager.releaseSlot(this)
    }

    private fun shouldEquip(player: LocalPlayer): Boolean {
        val hp = player.health + if (absorption.value) player.absorptionAmount else 0f
        if (hp <= health.value) return true
        if (player.fallDistance >= fallDist.value) return true
        if (elytra.value && player.isFallFlying) return true
        if (missingArmor.value && ARMOR.any { player.getItemBySlot(it).isEmpty }) return true

        return when (explosions.value) {
            0 -> ThreatModel.lethalSoon(crystalRange.value.toDouble(), margin.value)
            1 -> player.health <= 12f && crystalNear(player)
            else -> false
        }
    }

    private fun crystalNear(player: LocalPlayer): Boolean {
        val range = crystalRange.value.toDouble()
        return CrystalTracker.live.any { it.isAlive && player.distanceToSqr(it) <= range * range }
    }

    private fun holdMainhand() {
        if (!mainhand.value) return
        val slot = InventoryManager.findHotbarSlot(Items.TOTEM_OF_UNDYING)
        if (slot == -1) return
        InventoryManager.requestSlot(this, slot, MAINHAND_PRIORITY)
    }

    /**
     * Moves a totem from the inventory into the reserved hotbar slot, paced by [OffhandManager.restockPolicy]. An item
     * in your hand is never swapped out of the slot.
     */
    private fun refillHotbar(player: LocalPlayer) {
        val index = hotbarSlot.value - 1
        if (index < 0) return
        val inventory = player.inventory
        if (inventory.getItem(index).`is`(Items.TOTEM_OF_UNDYING)) return
        if (player.containerMenu !== player.inventoryMenu) return
        val inHand = index == inventory.selectedSlot || index == InventoryManager.sentSlot()
        if (inHand && !inventory.getItem(index).isEmpty) return
        val donor = (INVENTORY_START until INVENTORY_END).firstOrNull { inventory.getItem(it).`is`(Items.TOTEM_OF_UNDYING) } ?: return
        if (!InventoryManager.readyToClick(player, OffhandManager.restockPolicy())) return
        val interaction = mc.gameMode ?: return
        interaction.handleContainerInput(player.inventoryMenu.containerId, donor, index, ContainerInput.SWAP, player)
    }

    private fun warnIfEmpty() {
        val has = OffhandManager.has(Items.TOTEM_OF_UNDYING) || mc.player?.offhandItem?.`is`(Items.TOTEM_OF_UNDYING) == true
        if (has) {
            warned = false
            return
        }
        if (warnEmpty.value && !warned) {
            CommandManager.chat("§cOut of totems")
            warned = true
        }
    }

    private companion object {
        val ARMOR = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

        /** Above AutoCrystal's swaps: a totem in hand outranks the next crystal. */
        const val MAINHAND_PRIORITY = 90

        /** Main inventory, as both inventory and menu slot indices. */
        const val INVENTORY_START = 9
        const val INVENTORY_END = 36
    }
}
