package dev.delicate.module.modules.movement

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.ClickType

/** - Drives key bindings, not the input vector, so sprint works. */
class InventoryMove :
    Module(
        name = "InventoryMove",
        description = "Walk, jump and sprint while a screen is open",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val jump = bool("Jump", "Also hold jump", true)
    val sneak = bool("Sneak", "Also hold sneak", true)
    val sprint = bool("Sprint", "Also hold sprint", true)
    val arrows = bool("Arrows", "Turn with the arrow keys", true)
    val arrowSpeed = float("Arrow Speed", "Degrees per tick the arrow keys turn", 4f, 1f, 15f)
    private val strict =
        bool(
            "Strict",
            "Hold a click made while you move until you stand still for a tick, then send it: Grim cancels inventory " +
                "clicks sent while moving, sneaking or sprinting",
            false,
        )

    private val driven = HashSet<KeyMapping>()

    private class HeldClick(
        val containerId: Int,
        val slotId: Int,
        val button: Int,
        val input: ClickType,
    )

    private val held = ArrayDeque<HeldClick>()

    override fun onEnable() {
        held.clear()
        // Tick start, where vanilla's own clicks would go: Grim's Post check rejects one after the tick packet.
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            sendHeld(player)
        }

        onEvent<ClientTickEvent> { event ->
            val mc = event.mc
            val player = mc.player
            val screen = mc.screen

            if (player == null || screen == null || typing(mc)) {
                release()
                return@onEvent
            }

            val options = mc.options
            drive(options.keyUp)
            drive(options.keyDown)
            drive(options.keyLeft)
            drive(options.keyRight)
            if (jump.value) drive(options.keyJump)
            if (sneak.value) drive(options.keyShift)
            if (sprint.value) drive(options.keySprint)

            if (!arrows.value) return@onEvent

            val step = arrowSpeed.value
            var yaw = 0f
            var pitch = 0f
            if (Keys.isDown(InputConstants.KEY_LEFT)) yaw -= step
            if (Keys.isDown(InputConstants.KEY_RIGHT)) yaw += step
            if (Keys.isDown(InputConstants.KEY_UP)) pitch -= step
            if (Keys.isDown(InputConstants.KEY_DOWN)) pitch += step
            if (yaw == 0f && pitch == 0f) return@onEvent

            // turn() scales by 0.15 like the mouse.
            player.turn((yaw / MOUSE_SCALE).toDouble(), (pitch / MOUSE_SCALE).toDouble())
        }
    }

    override fun onDisable() {
        release()
        held.clear()
    }

    /** Strict: whether a click should wait for a still tick; it is kept, and sent then. */
    fun holdsClick(
        player: LocalPlayer,
        containerId: Int,
        slotId: Int,
        button: Int,
        input: ClickType,
    ): Boolean {
        if (!enabled || !strict.value) return false
        if (held.isEmpty() && InventoryManager.isInventoryQuiet(player)) return false
        if (held.size < MAX_HELD) held.addLast(HeldClick(containerId, slotId, button, input))
        InventoryManager.requestQuiet(player)
        return true
    }

    private fun sendHeld(player: LocalPlayer) {
        if (held.isEmpty()) return
        if (!InventoryManager.isInventoryQuiet(player)) {
            InventoryManager.requestQuiet(player)
            return
        }
        val gameMode = mc.gameMode ?: return held.clear()
        while (held.isNotEmpty()) {
            val click = held.removeFirst()
            // A click for a screen since closed belongs to nothing.
            if (player.containerMenu.containerId != click.containerId) continue
            gameMode.handleInventoryMouseClick(click.containerId, click.slotId, click.button, click.input, player)
        }
    }

    private fun drive(mapping: KeyMapping) {
        val key = KeyBindingHelper.getBoundKeyOf(mapping)
        if (key.type != InputConstants.Type.KEYSYM || key.value == Keys.UNKNOWN) return

        val down = Keys.isDown(key.value)
        if (down) driven.add(mapping) else driven.remove(mapping)
        mapping.isDown = down
    }

    private fun release() {
        for (mapping in driven) mapping.isDown = false
        driven.clear()
    }

    /** True while a text field has the keyboard: 1.21.11 has no TextInputManager, so follow the focus to an EditBox. */
    private fun typing(mc: Minecraft): Boolean {
        val screen = mc.screen ?: return false
        // 26.3 turned text input on for sign editing and for focused edit boxes, multi-line ones (books) included.
        if (screen is AbstractSignEditScreen) return true
        var focused = screen.focused
        while (focused is ContainerEventHandler && focused !is EditBox && focused !is MultiLineEditBox) focused = focused.focused
        return (focused is EditBox || focused is MultiLineEditBox) && focused.isFocused
    }

    private companion object {
        const val MOUSE_SCALE = 0.15f
        const val MAX_HELD = 16
    }
}
