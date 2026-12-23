package dev.delicate.module.modules.render

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.mixin.accessor.LocalPlayerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.minecraft.client.CameraType
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.util.Mth
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Detaches the camera and leaves the body standing where it was. */
class Freecam :
    Module(
        name = "Freecam",
        description = "Flies the camera around while your body stays put",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val speed = float("Speed", "Camera blocks per tick", 1f, 0.1f, 5f)
    val verticalSpeed = float("Vertical", "Camera blocks per tick up and down", 1f, 0.1f, 5f)
    private val smoothing =
        float("Smoothing", "How much the camera eases into a new speed. 0 is instant, 1 barely moves", 0.6f, 0f, 0.95f)
    private val sensitivity = float("Sensitivity", "Mouse sensitivity multiplier while detached", 1f, 0.1f, 3f)
    private val maxDistance =
        int(
            "Max Distance",
            "Blocks the camera may travel from your body. The client only loads chunks around your body, so past " +
                "this you would be flying through unloaded void",
            256,
            16,
            1024,
        )
    val showBody = bool("Show Body", "Render your body where it was left", true)
    val freezeInput = bool("Freeze Input", "Stop the body from moving", true)
    val holdPackets = bool("Hold Packets", "Keep the server on your last position", true)
    private val sprintBoost = float("Sprint Boost", "Speed multiplier while the sprint key is held", 2.5f, 1f, 6f)
    private val disableOnDamage = bool("Disable On Damage", "Snap back to your body the moment it takes damage", true)
    private val disableOnDeath = bool("Disable On Death", "Snap back to your body when it dies", true)

    private var lastHealth = 0f

    private var prevX = 0.0
    private var prevY = 0.0
    private var prevZ = 0.0

    private var camX = 0.0
    private var camY = 0.0
    private var camZ = 0.0

    private var velocityX = 0.0
    private var velocityY = 0.0
    private var velocityZ = 0.0

    var camYaw = 0f
        private set

    var camPitch = 0f
        private set

    /** Set once the start position is known; the mixin will not touch the camera before then. */
    var active = false
        private set

    private var savedPerspective: CameraType? = null

    override fun onEnable() {
        val player = mc.player

        if (player == null) {
            disable()
            return
        }

        camX = player.x
        camY = player.eyeY
        camZ = player.z
        prevX = camX
        prevY = camY
        prevZ = camZ
        camYaw = player.yRot
        camPitch = player.xRot
        velocityX = 0.0
        velocityY = 0.0
        velocityZ = 0.0
        lastHealth = player.health + player.absorptionAmount
        active = true

        if (showBody.value) {
            savedPerspective = mc.options.cameraType
            mc.options.cameraType = CameraType.THIRD_PERSON_BACK
        }

        onEvent<MovementInputEvent> { event ->
            if (!freezeInput.value) return@onEvent

            event.forward = 0f
            event.sideways = 0f
            event.jump = false
            event.sneak = false
            event.sprint = false
        }

        onEvent<PacketSendEvent> { event ->
            if (!active || !holdPackets.value) return@onEvent
            if (event.packet !is ServerboundMovePlayerPacket) return@onEvent

            event.cancelled = true
        }

        onEvent<TickEvent> { event ->
            val body = event.mc.player ?: return@onEvent

            if (disableOnDeath.value && body.isDeadOrDying) {
                disable()
                return@onEvent
            }

            // Health plus absorption: a hit that only eats golden hearts still counts.
            val health = body.health + body.absorptionAmount
            if (disableOnDamage.value && health < lastHealth - 0.01f) {
                lastHealth = health
                disable()
                return@onEvent
            }
            lastHealth = health

            // F5 mid-flight would drop the body view and put the hand in front of the free camera.
            if (savedPerspective != null && event.mc.options.cameraType != CameraType.THIRD_PERSON_BACK) {
                event.mc.options.cameraType = CameraType.THIRD_PERSON_BACK
            }

            prevX = camX
            prevY = camY
            prevZ = camZ

            var targetX = 0.0
            var targetZ = 0.0
            var forward = 0.0
            if (event.mc.options.keyUp.isDown) forward += 1.0
            if (event.mc.options.keyDown.isDown) forward -= 1.0

            var sideways = 0.0
            if (event.mc.options.keyLeft.isDown) sideways += 1.0
            if (event.mc.options.keyRight.isDown) sideways -= 1.0

            if (forward != 0.0 || sideways != 0.0) {
                val length = sqrt(forward * forward + sideways * sideways)
                val boost = if (event.mc.options.keySprint.isDown) sprintBoost.value else 1f
                val magnitude = speed.value.toDouble() * boost

                forward = forward / length * magnitude
                sideways = sideways / length * magnitude

                val yaw = Math.toRadians(camYaw.toDouble())
                val sinYaw = sin(yaw)
                val cosYaw = cos(yaw)

                targetX = sideways * cosYaw - forward * sinYaw
                targetZ = forward * cosYaw + sideways * sinYaw
            }

            var targetY = 0.0
            if (event.mc.options.keyJump.isDown) targetY += verticalSpeed.value
            if (event.mc.options.keyShift.isDown) targetY -= verticalSpeed.value

            val keep = smoothing.value.toDouble()
            velocityX = velocityX * keep + targetX * (1.0 - keep)
            velocityY = velocityY * keep + targetY * (1.0 - keep)
            velocityZ = velocityZ * keep + targetZ * (1.0 - keep)

            camX += velocityX
            camY += velocityY
            camZ += velocityZ

            clampToRange(body.x, body.eyeY, body.z)
        }
    }

    override fun onDisable() {
        val wasActive = active
        active = false

        savedPerspective?.let { mc.options.cameraType = it }
        savedPerspective = null

        if (!wasActive) return
        resync(mc.player ?: return)
    }

    /**
     * Puts the body's position and look in vanilla's next movement packet. Sending one by hand could make a second
     * position in the same tick, which 26.3 servers kick for ("Invalid move player packet received").
     */
    private fun resync(player: LocalPlayer) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = player as LocalPlayerAccessor
        accessor.setPositionReminder(POSITION_REMINDER)
        // NaN never matches the yaw, so the look goes out with the position.
        accessor.setYRotLast(Float.NaN)
    }

    /** Pulls the camera back onto the edge of the loaded radius, so it slides along it rather than stopping dead. */
    private fun clampToRange(
        originX: Double,
        originY: Double,
        originZ: Double,
    ) {
        val limit = maxDistance.value.toDouble()
        val dx = camX - originX
        val dy = camY - originY
        val dz = camZ - originZ
        val distance = sqrt(dx * dx + dy * dy + dz * dz)
        if (distance <= limit || distance <= 1.0e-6) return
        val scale = limit / distance
        camX = originX + dx * scale
        camY = originY + dy * scale
        camZ = originZ + dz * scale
    }

    /** Leaving or changing worlds turns it off; the body has moved on, so no position is resent. */
    override fun onReset(reason: ResetReason) {
        active = false
        disable()
    }

    /** Vanilla's `changeLookDirection` arithmetic, applied to the camera instead. */
    fun applyLook(
        cursorDeltaX: Double,
        cursorDeltaY: Double,
    ) {
        val scale = 0.15 * sensitivity.value
        camYaw += (cursorDeltaX * scale).toFloat()
        camPitch = (camPitch + (cursorDeltaY * scale).toFloat()).coerceIn(-90f, 90f)
    }

    fun renderX(tickProgress: Float): Double = Mth.lerp(tickProgress.toDouble(), prevX, camX)

    fun renderY(tickProgress: Float): Double = Mth.lerp(tickProgress.toDouble(), prevY, camY)

    fun renderZ(tickProgress: Float): Double = Mth.lerp(tickProgress.toDouble(), prevZ, camZ)

    private companion object {
        /** Vanilla sends a position at least every 20 ticks; at 20, its next movement packet carries one. */
        const val POSITION_REMINDER = 20
    }
}
