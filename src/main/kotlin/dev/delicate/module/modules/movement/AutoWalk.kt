package dev.delicate.module.modules.movement

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ServerStats
import dev.delicate.util.input.Keys
import dev.delicate.util.player.MoveInput
import net.minecraft.client.KeyMapping
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.SectionPos
import kotlin.math.abs

/** Holds a movement key down for you. */
class AutoWalk :
    Module(
        name = "AutoWalk",
        description = "Walks in one direction without holding the key",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val direction = enum("Direction", listOf("Forward", "Backward", "Left", "Right"), 0, "Direction to hold")
    val pauseInScreen = bool("Pause In GUI", "Stop while a screen is open", true)
    val stopOnCollision = bool("Stop On Wall", "Turn off when you walk into something", false)
    private val autoJump = bool("Auto Jump", "Jump onto blocks in the way instead of stopping at them", true)
    private val sprint = bool("Sprint", "Sprint while walking", false)
    private val pauseEating = bool("Pause Eating", "Stand still while eating or drinking", false)
    private val pauseLag = bool("Pause On Lag", "Stand still while the server has stopped answering", true)
    private val unloaded = bool("Stop At Unloaded", "Stand still at the edge of unloaded chunks instead of walking into them", true)
    private val yChange = bool("Y Change Disable", "Turn off once you rise or drop more than a block from where you started", false)

    private var held: KeyMapping? = null
    private var startY = 0.0
    private var paused = false

    override fun onEnable() {
        startY = mc.player?.y ?: 0.0
        onEvent<ClientTickEvent> { event ->
            val client = event.mc
            val player = client.player

            if (player == null || (pauseInScreen.value && client.gui.screen() != null)) {
                release()
                return@onEvent
            }

            if (stopOnCollision.value && player.horizontalCollision && !(autoJump.value && player.onGround())) {
                disable()
                return@onEvent
            }

            if (yChange.value && abs(player.y - startY) > Y_TOLERANCE) {
                disable()
                return@onEvent
            }

            paused = shouldPause(player)
            if (paused) {
                release()
                return@onEvent
            }

            val wanted =
                when (direction.value) {
                    0 -> client.options.keyUp
                    1 -> client.options.keyDown
                    2 -> client.options.keyLeft
                    else -> client.options.keyRight
                }

            if (held !== wanted) release()

            held = wanted
            wanted.isDown = true
        }

        onEvent<MovementInputEvent> { event ->
            if (paused || !event.hasInput) return@onEvent
            val player = mc.player ?: return@onEvent
            if (sprint.value && !player.isUsingItem) event.sprint = true
            if (autoJump.value && player.onGround() && player.horizontalCollision && !player.isInWater) event.jump = true
        }
    }

    private fun shouldPause(player: LocalPlayer): Boolean {
        if (pauseEating.value && player.isUsingItem) return true
        if (pauseLag.value && ServerStats.secondsSinceLastTick > LAG_SECONDS) return true
        if (unloaded.value && unloadedAhead(player)) return true
        return false
    }

    /** Whether the chunk a few blocks along the walk is missing. */
    private fun unloadedAhead(player: LocalPlayer): Boolean {
        val (forward, sideways) =
            when (direction.value) {
                0 -> 1f to 0f
                1 -> -1f to 0f
                2 -> 0f to 1f
                else -> 0f to -1f
            }
        val (dx, dz) = MoveInput.direction(forward, sideways, player.yRot) ?: return false
        val x = SectionPos.blockToSectionCoord(player.x + dx * LOOK_AHEAD)
        val z = SectionPos.blockToSectionCoord(player.z + dz * LOOK_AHEAD)
        return !player.level().chunkSource.hasChunk(x, z)
    }

    override fun onDisable() {
        release()
        paused = false
    }

    private fun release() {
        held?.isDown = false
        held = null
    }

    private companion object {
        const val LAG_SECONDS = 2f
        const val Y_TOLERANCE = 1.5
        const val LOOK_AHEAD = 8.0
    }
}
