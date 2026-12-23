package dev.delicate.module.modules.movement

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Spears
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.util.Mth
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.ItemStack
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Jabs a Lunge spear for its push alone, on a key or repeatedly while you move. The server pushes you 0.46 / 0.92 /
 * 1.37 blocks a tick by Lunge level, whether or not the jab hits.
 */
class AutoLunge :
    Module(
        name = "AutoLunge",
        description = "Dashes with a Lunge spear's jab, on a key or over and over while you move",
        category = Category.MOVEMENT,
    ) {
    val page = pages(PAGE_DASH, PAGE_SAFETY)

    val mode =
        enum("Mode", MODES, MODE_DASH, "Dash: one lunge for each press of Dash Key. Speed: lunge whenever the spear is ready while you move")
            .on(page, PAGE_DASH)
    val dashKey = keybind("Dash Key", "Lunge once").on(page, PAGE_DASH) { mode.value == MODE_DASH }
    val direction =
        enum(
            "Direction",
            DIRECTIONS,
            DIRECTION_MOVE,
            "Look: the way you face. Move: the way your movement keys point; the server is turned there a tick before the jab",
        ).on(page, PAGE_DASH)
    val flatten = bool("Flatten", "Turn level for the jab; a lunge weakens the further up or down you look", true).on(page, PAGE_DASH)
    val onlyOnGround = bool("Only On Ground", "Lunge only from the ground", false).on(page, PAGE_DASH) { mode.value == MODE_SPEED }
    val delay = int("Delay", "Ticks between lunges", 0, 0, 40).on(page, PAGE_DASH) { mode.value == MODE_SPEED }
    val swap =
        enum(
            "Swap",
            SWAPS,
            SWAP_SILENT,
            "Silent: the spear goes in hand on the server only, for the jab. Hotbar: switch to it for the jab. Off: only while you hold one",
        ).on(page, PAGE_DASH)
    val waitCooldown =
        bool(
            "Wait For Cooldown",
            "Wait out the spear's own cooldown. Off: a jab right after a swap is judged by the item you held, so from an empty hand, " +
                "food or a block it can lunge every few ticks",
            true,
        ).on(page, PAGE_DASH) { swap.value != SWAP_OFF }

    val minFood =
        int("Min Food", "Stop at this much food. The game needs 7; each lunge costs about one point per Lunge level", 7, 7, 20)
            .on(page, PAGE_SAFETY)
    val minDurability = int("Min Durability", "Leave a spear with this much durability alone; each lunge costs 1", 5, 0, 200).on(page, PAGE_SAFETY)
    val notify = bool("Notify", "Say in chat when a lunge cannot go out, and why", true).on(page, PAGE_SAFETY)

    private var forward = 0f
    private var sideways = 0f
    private var keyWasDown = false
    private var dashWanted = false
    private var lastLunge = Int.MIN_VALUE / 2
    private var lastWarning = ""

    override fun onEnable() {
        reset()
        onEvent<MovementInputEvent> { event ->
            forward = event.forward
            sideways = event.sideways
        }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            tick(event.mc, player)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = reset()

    private fun reset() {
        release()
        keyWasDown = false
        dashWanted = false
        forward = 0f
        sideways = 0f
        lastWarning = ""
    }

    private fun release() = RotationManager.withdraw(this)

    private fun tick(
        mc: Minecraft,
        player: LocalPlayer,
    ) {
        val keyDown = mc.gui.screen() == null && dashKey.isDown()
        if (mode.value == MODE_DASH && keyDown && !keyWasDown) dashWanted = true
        keyWasDown = keyDown

        val wanted =
            when (mode.value) {
                MODE_DASH -> dashWanted
                else -> (forward != 0f || sideways != 0f) && (!onlyOnGround.value || player.onGround())
            }
        if (!wanted) {
            release()
            return
        }

        val slot = spearSlot(player)
        val reason = blocked(player, slot)
        if (reason != null) {
            warn(reason)
            dashWanted = false
            release()
            return
        }
        lastWarning = ""

        // The push follows the server's copy of the look, so turn it first and jab once it is held.
        val yaw = if (direction.value == DIRECTION_MOVE) moveYaw(player) else RotationManager.cameraYaw(player)
        val pitch = if (flatten.value) 0f else RotationManager.cameraPitch(player)
        val turning = direction.value == DIRECTION_MOVE || flatten.value
        // A dash turns for a tick ahead of combat aim; Speed holds the turn while you run, so it yields to combat.
        val priority = if (mode.value == MODE_DASH) CombatPriority.LUNGE else CombatPriority.UTILITY
        if (turning) RotationManager.submit(this, yaw, pitch, priority, RotationManager.INSTANT_SPEED, silent = true)
        if (turning && !held(yaw, pitch)) return

        if (mode.value == MODE_SPEED && player.tickCount - lastLunge < delay.value) return
        if (!ready(player, slot)) return
        if (!PacketLedger.canSend(PacketLedger.Category.ATTACK)) return

        if (jab(player, slot)) {
            lastLunge = player.tickCount
            dashWanted = false
            if (mode.value == MODE_DASH) release()
        }
    }

    /** Why no lunge can go out now, or null when one can. */
    private fun blocked(
        player: LocalPlayer,
        slot: Int,
    ): String? = when {
        slot < 0 -> if (swap.value == SWAP_OFF) "hold a Lunge spear" else "no Lunge spear in the hotbar"

        player.isPassenger -> "it does not work while riding"

        player.isFallFlying -> "it does not work while gliding"

        player.isInWater -> "it does not work in water"

        // A jab while eating or drawing a bow flags (Grim MultiActions), and the vanilla client never sends one.
        player.isUsingItem -> "busy using an item"

        !player.abilities.instabuild && player.foodData.foodLevel < maxOf(minFood.value, Spears.HUNGRY + 1) -> "too hungry"

        else -> null
    }

    /** The hotbar spear to lunge with: the highest Lunge level, then the quickest to charge, with durability to spare. */
    private fun spearSlot(player: LocalPlayer): Int {
        val inventory = player.inventory
        if (swap.value == SWAP_OFF) {
            return inventory.selectedSlot.takeIf { usable(player, inventory.getItem(it)) } ?: -1
        }
        return (0..8)
            .filter { usable(player, inventory.getItem(it)) }
            .maxWithOrNull(compareBy<Int> { Spears.lungeLevel(player, inventory.getItem(it)) }.thenBy { -cooldownTicks(inventory.getItem(it)) })
            ?: -1
    }

    private fun usable(
        player: LocalPlayer,
        stack: ItemStack,
    ): Boolean = Spears.lungeLevel(player, stack) > 0 && Spears.usesLeft(stack) > minDurability.value

    /**
     * Whether the server will take the jab. A held spear needs full charge; right after a swap it is the previous
     * item's charge that counts.
     */
    private fun ready(
        player: LocalPlayer,
        slot: Int,
    ): Boolean {
        val spear = player.inventory.getItem(slot)
        if (slot == player.inventory.selectedSlot) return !player.cannotAttackWithItem(spear, 0)
        if (waitCooldown.value) return player.tickCount - lastLunge >= cooldownTicks(spear)
        // The held item's full charge: 5 ticks from an empty hand. Lunges add up, so sooner would fling you.
        return player.getAttackStrengthScale(0.5f) >= 1f
    }

    /** Ticks a full charge takes with [stack] in hand, rounded up the way the client counts them. */
    private fun cooldownTicks(stack: ItemStack): Int {
        val speed =
            stack
                .get(DataComponents.ATTRIBUTE_MODIFIERS)
                ?.compute(Attributes.ATTACK_SPEED, BASE_ATTACK_SPEED, EquipmentSlot.MAINHAND)
                ?: BASE_ATTACK_SPEED
        return Mth.ceil(TICKS_PER_SECOND / speed.coerceAtLeast(MIN_ATTACK_SPEED))
    }

    private fun jab(
        player: LocalPlayer,
        slot: Int,
    ): Boolean {
        val spear = player.inventory.getItem(slot)
        if (slot == player.inventory.selectedSlot) return Interactions.sendJab(player, spear)
        var sent = false
        val action = { sent = Interactions.sendJab(player, spear) }
        when (swap.value) {
            SWAP_SILENT -> InventoryManager.withServerSlot(slot, action)
            SWAP_HOTBAR -> InventoryManager.withSlot(slot, action)
            else -> return false
        }
        return sent
    }

    /** Whether the server already holds [yaw] and [pitch], so a jab now pushes that way. */
    private fun held(
        yaw: Float,
        pitch: Float,
    ): Boolean {
        val look = RotationManager.heldLook() ?: return false
        return abs(Mth.wrapDegrees(look.x - yaw)) <= LOOK_TOLERANCE && abs(look.y - pitch) <= LOOK_TOLERANCE
    }

    /** The yaw the movement keys point along, or the camera's with none held. */
    private fun moveYaw(player: LocalPlayer): Float {
        val camera = RotationManager.cameraYaw(player)
        val (x, z) = MoveInput.direction(forward, sideways, camera) ?: return camera
        return Math.toDegrees(atan2(-x, z)).toFloat()
    }

    private fun warn(reason: String) {
        if (!notify.value || reason == lastWarning) return
        lastWarning = reason
        CommandManager.chat("§5[AutoLunge] §r$reason")
    }

    private companion object {
        const val PAGE_DASH = "Dash"
        const val PAGE_SAFETY = "Safety"

        val MODES = listOf("Dash", "Speed")
        const val MODE_DASH = 0
        const val MODE_SPEED = 1

        val DIRECTIONS = listOf("Look", "Move")
        const val DIRECTION_MOVE = 1

        val SWAPS = listOf("Silent", "Hotbar", "Off")
        const val SWAP_SILENT = 0
        const val SWAP_HOTBAR = 1
        const val SWAP_OFF = 2

        const val BASE_ATTACK_SPEED = 4.0
        const val MIN_ATTACK_SPEED = 0.1
        const val TICKS_PER_SECOND = 20.0
        const val LOOK_TOLERANCE = 1f
    }
}
