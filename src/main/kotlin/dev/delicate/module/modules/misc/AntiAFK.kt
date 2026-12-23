package dev.delicate.module.modules.misc

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ChatGuard
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import kotlin.random.Random

/** Keeps the server from deciding you are away. */
class AntiAFK :
    Module(
        name = "AntiAFK",
        description = "Swings, sneaks, jumps or turns now and then so the server does not kick you as idle",
        category = Category.MISC,
    ) {
    private val interval = int("Interval", "Seconds between actions", 20, 2, 300)
    private val jitter = int("Random", "Up to this many extra seconds, so actions are not evenly spaced", 5, 0, 60)
    private val onlyIdle = bool("Only When Idle", "Wait until you have not touched the keys for a while", true)
    private val idleTime = int("Idle Time", "Seconds without input before acting", 30, 5, 600).visibleWhen { onlyIdle.value }
    private val swing = bool("Swing", "Swing your hand", true)
    private val sneak = bool("Sneak", "Tap sneak", true)
    private val jump = bool("Jump", "Jump once", false)
    private val walk = bool("Walk", "Step forward and back", false)
    private val hotbar = bool("Hotbar", "Scroll to the next slot and back", false)
    private val rotate = bool("Rotate", "Turn your head a little, for plugins that watch it", false)
    private val message = bool("Message", "Say something in chat", false)
    private val messageText = text("Text", "What to say; a leading / sends it as a command", "/ping", 128).visibleWhen { message.value }
    private val onTwoBeeTwoTee =
        bool("On 2b2t", "Send the message on 2b2t too, whose rules can mute or ban an account for automated chat", false)
            .visibleWhen { message.value }
    private val pauseInScreens = bool("Pause In Screens", "Do nothing while a screen is open", true)

    private var lastInputAt = 0L
    private var nextActionAt = 0L

    /** Ticks left on each staged input, applied in the movement input event. */
    private var sneakTicks = 0
    private var jumpTicks = 0
    private var walkTicks = 0
    private var returnSlot = -1
    private var returnAtTick = 0

    override fun onEnable() {
        val now = System.currentTimeMillis()
        lastInputAt = now
        nextActionAt = now + interval.value * 1000L

        onEvent<MovementInputEvent> { event ->
            val ours = sneakTicks > 0 || jumpTicks > 0 || walkTicks > 0
            if (!ours && (event.hasInput || event.jump || event.sneak)) lastInputAt = System.currentTimeMillis()

            if (sneakTicks > 0) {
                event.sneak = true
                sneakTicks--
            }
            if (jumpTicks > 0) {
                event.jump = true
                jumpTicks--
            }
            if (walkTicks > 0) {
                // First half forward, second half back, so you end where you started.
                event.forward = if (walkTicks > WALK_TICKS / 2) 1f else -1f
                walkTicks--
            }
        }

        onEvent<PreTickEvent> { event ->
            val mc = event.mc
            val player = mc.player ?: return@onEvent
            val time = System.currentTimeMillis()

            if (returnSlot != -1 && player.tickCount >= returnAtTick) {
                InventoryManager.select(returnSlot)
                returnSlot = -1
            }
            if (mc.options.keyAttack.isDown || mc.options.keyUse.isDown) lastInputAt = time
            if (pauseInScreens.value && mc.gui.screen() != null) return@onEvent
            if (player.isDeadOrDying || player.isSleeping) return@onEvent
            if (onlyIdle.value && time - lastInputAt < idleTime.value * 1000L) return@onEvent
            if (time < nextActionAt) return@onEvent

            act(player)
            nextActionAt = time + interval.value * 1000L + if (jitter.value > 0) Random.nextLong(jitter.value * 1000L + 1) else 0L
        }
    }

    override fun onDisable() {
        sneakTicks = 0
        jumpTicks = 0
        walkTicks = 0
        returnSlot = -1
    }

    private fun act(player: LocalPlayer) {
        if (swing.value) Interactions.swingAttack(player)
        if (sneak.value) sneakTicks = 2
        if (jump.value && player.onGround()) jumpTicks = 1
        if (walk.value && player.onGround()) walkTicks = WALK_TICKS
        if (hotbar.value && returnSlot == -1) {
            val current = player.inventory.selectedSlot
            if (InventoryManager.select((current + 1) % 9)) {
                returnSlot = current
                returnAtTick = player.tickCount + 2
            }
        }
        if (rotate.value) {
            player.yRot += Random.nextFloat() * 40f - 20f
            player.xRot = (player.xRot + Random.nextFloat() * 10f - 5f).coerceIn(-90f, 90f)
        }
        if (message.value && messageText.value.isNotBlank() && ChatGuard.allows(this, onTwoBeeTwoTee.value)) {
            val text = messageText.value.trim()
            val connection = player.connection
            if (text.startsWith("/")) connection.sendCommand(text.substring(1)) else connection.sendChat(text)
        }
    }

    private companion object {
        const val WALK_TICKS = 6
    }
}
