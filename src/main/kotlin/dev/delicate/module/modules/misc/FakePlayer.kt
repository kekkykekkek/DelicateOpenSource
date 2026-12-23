package dev.delicate.module.modules.misc

import com.mojang.authlib.GameProfile
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.PopChams
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.entity.FakePlayerRegistry
import dev.delicate.util.input.Keys
import net.minecraft.client.player.RemotePlayer
import net.minecraft.core.registries.Registries
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** A practice dummy that takes damage the way a real player on the server would. */
class FakePlayer :
    Module(
        name = "FakePlayer",
        description = "Spawns a practice dummy that takes crystal and melee damage like a real player",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val move = bool("Move", "Make fake player move", false)
    val distance = float("Distance", "Spawn distance", 3f, 1f, 6f)
    val speed = float("Speed", "Movement speed", 0.05f, 0.01f, 0.5f).visibleWhen { move.value }
    val totem = bool("Totem", "Hold a totem and pop it the way a player's pops", true)
    val armor = bool("Armor", "Wear crystal PvP gear: Protection IV netherite with Blast Protection IV leggings", true)
    val maxHealth = float("Max Health", "Fake player max health", 20f, 1f, 40f).alias("MaxHealth")
    private val popKey = keybind("Pop Key", "Press to make the dummy pop a totem straight away, for testing")
    private val regen =
        bool("Regen", "Heal like a player eating golden apples: a heart every 2.5 seconds while under full health", true)

    private var fake: RemotePlayer? = null
    private var angle = 0.0

    // The server's view of the dummy.
    private var health = 20f
    private var absorption = 0f
    private var lastHurt = 0f
    private var cooldown = 0
    private var regenTicks = 0
    private var popKeyHeld = false

    /** Explosions announced by the server, queued from the network thread. */
    private val blasts = ConcurrentLinkedQueue<Pair<Vec3, Float>>()

    override fun onEnable() {
        health = maxHealth.value
        absorption = 0f
        lastHurt = 0f
        cooldown = 0
        blasts.clear()

        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundExplodePacket ?: return@onEvent
            blasts.add(packet.center() to packet.radius())
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent

            if (fake == null) spawn(player, world)
            val dummy = fake ?: return@onEvent

            equip(dummy)

            if (move.value) {
                angle += speed.value
                val x = player.x + cos(angle) * distance.value
                val z = player.z + sin(angle) * distance.value
                dummy.setPos(x, player.y, z)
                val yaw = Math.toDegrees(atan2(player.z - z, player.x - x)).toFloat() - 90f
                dummy.yRot = yaw
                dummy.yHeadRot = yaw
            }

            val popPressed = event.mc.gui.screen() == null && popKey.isDown()
            if (popPressed && !popKeyHeld) pop(dummy)
            popKeyHeld = popPressed

            // The server counts the cooldown down once per tick.
            if (cooldown > 0) cooldown--

            while (true) {
                val (center, power) = blasts.poll() ?: break
                hurt(dummy, DamageManager.explosionRawAt(center, dummy, dummy.boundingBox, power))
            }

            if (regen.value && health + absorption < maxHealth.value && ++regenTicks >= REGEN_TICKS) {
                regenTicks = 0
                health = (health + 1f).coerceAtMost(maxHealth.value)
            }
            sync(dummy)
            FakePlayerRegistry.setCooldown(dummy, cooldown)
        }
    }

    private fun spawn(
        player: Player,
        world: net.minecraft.client.multiplayer.ClientLevel,
    ) {
        val dummy = RemotePlayer(world, GameProfile(UUID.randomUUID(), "Delicate Client"))
        dummy.snapTo(player.x + distance.value, player.y, player.z, player.yRot, player.xRot)
        FakePlayerRegistry.assignId(dummy)
        world.addEntity(dummy)
        FakePlayerRegistry.register(dummy)
        fake = dummy
    }

    /** A melee hit from [attacker], the way the server scores it. */
    fun onEntityAttacked(
        attacker: Player,
        target: Entity,
    ) {
        val dummy = fake ?: return
        if (target !== dummy) return
        hurt(dummy, attacker.getAttributeValue(Attributes.ATTACK_DAMAGE).toFloat().coerceAtLeast(1f))
        sync(dummy)
    }

    /** `LivingEntity.hurtServer` for the dummy. */
    private fun hurt(
        dummy: RemotePlayer,
        raw: Float,
    ) {
        val damage = raw
        if (damage <= 0f) return

        val applied: Float
        if (cooldown > COOLDOWN_OPEN) {
            if (damage <= lastHurt) return
            applied = DamageManager.afterDefenses(dummy, damage - lastHurt)
            lastHurt = damage
        } else {
            applied = DamageManager.afterDefenses(dummy, damage)
            lastHurt = damage
            cooldown = COOLDOWN_START
            // What a full hit looks like from the outside: the flinch, and the counter clients track.
            dummy.handleDamageEvent(dummy.damageSources().generic())
        }

        val fromAbsorption = applied.coerceAtMost(absorption)
        absorption -= fromAbsorption
        health -= applied - fromAbsorption
        if (health > 0f) return

        if (totem.value) {
            pop(dummy)
        } else {
            // No totem: it dies, and stands back up at full health so testing can go on.
            health = maxHealth.value
            absorption = 0f
        }
    }

    /** What the server does when the held totem saves the dummy: the animation, the pop, and Absorption II. */
    private fun pop(dummy: RemotePlayer) {
        health = 1f
        absorption = TOTEM_ABSORPTION
        dummy.handleEntityEvent(TOTEM_EVENT)
        val popChams = ModuleManager.get<PopChams>()
        if (popChams?.enabled == true && popChams.totems.value) popChams.addPop(dummy)
        sync(dummy)
    }

    private fun sync(dummy: RemotePlayer) {
        dummy.health = (health / maxHealth.value * dummy.maxHealth).coerceIn(0f, dummy.maxHealth)
        // Absorption is capped at this attribute, which only the Absorption effect raises on a real player.
        setTotal(dummy, Attributes.MAX_ABSORPTION, TOTEM_ABSORPTION.toDouble())
        dummy.absorptionAmount = absorption
    }

    private fun equip(dummy: RemotePlayer) {
        dummy.setItemSlot(EquipmentSlot.OFFHAND, if (totem.value) ItemStack(Items.TOTEM_OF_UNDYING) else ItemStack.EMPTY)
        if (armor.value) {
            if (dummy.getItemBySlot(EquipmentSlot.HEAD).isEmpty) {
                dummy.setItemSlot(EquipmentSlot.HEAD, enchanted(Items.NETHERITE_HELMET, Enchantments.PROTECTION))
                dummy.setItemSlot(EquipmentSlot.CHEST, enchanted(Items.NETHERITE_CHESTPLATE, Enchantments.PROTECTION))
                dummy.setItemSlot(EquipmentSlot.LEGS, enchanted(Items.NETHERITE_LEGGINGS, Enchantments.BLAST_PROTECTION))
                dummy.setItemSlot(EquipmentSlot.FEET, enchanted(Items.NETHERITE_BOOTS, Enchantments.PROTECTION))
            }
        } else {
            for (slot in ARMOR_SLOTS) dummy.setItemSlot(slot, ItemStack.EMPTY)
        }

        // Worn armour's attributes are applied on the server; set the totals netherite gives.
        setTotal(dummy, Attributes.ARMOR, if (armor.value) NETHERITE_ARMOR else 0.0)
        setTotal(dummy, Attributes.ARMOR_TOUGHNESS, if (armor.value) NETHERITE_TOUGHNESS else 0.0)
    }

    private fun setTotal(
        dummy: RemotePlayer,
        attribute: net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute>,
        total: Double,
    ) {
        val instance = dummy.getAttribute(attribute) ?: return
        val fromModifiers = instance.value - instance.baseValue
        instance.baseValue = (total - fromModifiers).coerceAtLeast(0.0)
    }

    private fun enchanted(
        item: Item,
        protection: ResourceKey<Enchantment>,
    ): ItemStack {
        val stack = ItemStack(item)
        val registry = mc.level?.registryAccess()?.lookupOrThrow(Registries.ENCHANTMENT) ?: return stack
        registry.get(protection).ifPresent { stack.enchant(it, PROTECTION_LEVEL) }
        registry.get(Enchantments.UNBREAKING).ifPresent { stack.enchant(it, UNBREAKING_LEVEL) }
        return stack
    }

    override fun onDisable() {
        val world = mc.level
        fake?.let {
            FakePlayerRegistry.unregister(it)
            world?.removeEntity(it.id, Entity.RemovalReason.DISCARDED)
        }
        fake = null
        blasts.clear()
    }

    override fun onReset(reason: ResetReason) {
        fake?.let { FakePlayerRegistry.unregister(it) }
        fake = null
        blasts.clear()
        health = maxHealth.value
        absorption = 0f
        cooldown = 0
    }

    private companion object {
        const val NETHERITE_ARMOR = 20.0
        const val NETHERITE_TOUGHNESS = 12.0
        const val PROTECTION_LEVEL = 4
        const val UNBREAKING_LEVEL = 3

        /** `LivingEntity.hurtServer`: a full hit sets 20; above 10 only the excess lands. */
        const val COOLDOWN_START = 20
        const val COOLDOWN_OPEN = 10

        /** A totem's Absorption II: four hearts. */
        const val TOTEM_ABSORPTION = 8f

        /** `EntityEvent.PROTECTED_FROM_DEATH`: the totem animation. */
        const val TOTEM_EVENT: Byte = 35

        const val REGEN_TICKS = 50

        val ARMOR_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    }
}
