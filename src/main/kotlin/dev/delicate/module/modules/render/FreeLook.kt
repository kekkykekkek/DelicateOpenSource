package dev.delicate.module.modules.render

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.Binds
import net.minecraft.client.CameraType
import net.minecraft.util.Mth

/** Turns the camera around you without turning you. */
class FreeLook :
    Module(
        name = "FreeLook",
        description = "Orbit the camera around you without turning your body",
        category = Category.RENDER,
    ) {
    private val perspective = enum("Camera", listOf("Back", "Front", "Keep"), 0, "Which view to switch to while it is on")
    private val onlyPitch = bool("Only Pitch", "Free the camera up and down only; turning left and right still turns you", false)
    private val mode = enum("Mode", listOf("Toggle", "Hold"), 0, "Hold frees the camera only while the bind is held down")

    var yaw = 0f
        private set
    var pitch = 0f
        private set

    private var savedPerspective: CameraType? = null

    override fun onEnable() {
        val player = mc.player ?: return disable()
        yaw = player.yRot
        pitch = player.xRot

        val next =
            when (perspective.value) {
                0 -> CameraType.THIRD_PERSON_BACK
                1 -> CameraType.THIRD_PERSON_FRONT
                else -> null
            }
        if (next != null && mc.options.cameraType != next) {
            savedPerspective = mc.options.cameraType
            mc.options.cameraType = next
        }

        onEvent<ClientTickEvent> {
            if (mode.value == 1 && !bindHeld()) disable()
        }
    }

    private fun bindHeld(): Boolean {
        val key = key
        if (!Binds.isValid(key)) return true
        return Binds.isDown(key)
    }

    override fun onDisable() {
        savedPerspective?.let { mc.options.cameraType = it }
        savedPerspective = null
    }

    /** Takes a frame's mouse movement. */
    fun applyLook(
        dx: Double,
        dy: Double,
    ): Boolean {
        if (onlyPitch.value) {
            yaw = mc.player?.yRot ?: yaw
            pitch = Mth.clamp(pitch + (dy * 0.15).toFloat(), -90f, 90f)
            return false
        }
        yaw += (dx * 0.15).toFloat()
        pitch = Mth.clamp(pitch + (dy * 0.15).toFloat(), -90f, 90f)
        return true
    }

    val onlyPitchMode: Boolean get() = onlyPitch.value
}
