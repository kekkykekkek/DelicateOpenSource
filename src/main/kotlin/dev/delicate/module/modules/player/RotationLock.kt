package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.util.Mth
import kotlin.math.roundToInt

/** Holds your heading on a fixed angle: straight down a highway, or on a pitch that keeps an elytra level. */
class RotationLock :
    Module(
        name = "RotationLock",
        description = "Locks your yaw and pitch to a fixed angle or the nearest step",
        category = Category.PLAYER,
    ) {
    private val yaw = bool("Yaw", "Lock the heading", true)
    private val yawStep = float("Yaw Step", "Round the heading to this many degrees; 45 is the eight highway directions", 45f, 1f, 90f).visibleWhen { yaw.value && !customYaw.value }
    private val customYaw = bool("Custom Yaw", "Hold one exact heading instead of the nearest step", false).visibleWhen { yaw.value }
    private val yawAngle = float("Yaw Angle", "The heading to hold", 0f, -180f, 180f).visibleWhen { yaw.value && customYaw.value }

    private val pitch = bool("Pitch", "Lock the vertical angle", false)
    private val pitchStep = float("Pitch Step", "Round the pitch to this many degrees", 15f, 1f, 90f).visibleWhen { pitch.value && !customPitch.value }
    private val customPitch = bool("Custom Pitch", "Hold one exact pitch", false).visibleWhen { pitch.value }
    private val pitchAngle = float("Pitch Angle", "The pitch to hold", 0f, -90f, 90f).visibleWhen { pitch.value && customPitch.value }

    private val hard = bool("Hard", "The mouse cannot move a locked axis at all", false)

    override fun onEnable() {
        apply()
        onEvent<PreTickEvent> { apply() }
    }

    /** Hard mode's question from `MixinEntity`: should the mouse be kept off this axis. */
    fun blocksYaw(): Boolean = enabled && hard.value && yaw.value

    fun blocksPitch(): Boolean = enabled && hard.value && pitch.value

    private fun apply() {
        val player = mc.player ?: return
        if (yaw.value) {
            val target = if (customYaw.value) yawAngle.value else snap(Mth.wrapDegrees(player.yRot), yawStep.value)
            val next = player.yRot + Mth.wrapDegrees(target - player.yRot)
            player.yRot = next
            player.yHeadRot = next
        }
        if (pitch.value) {
            val target = if (customPitch.value) pitchAngle.value else snap(player.xRot, pitchStep.value)
            player.xRot = target.coerceIn(-90f, 90f)
        }
    }

    private fun snap(
        angle: Float,
        step: Float,
    ): Float = (angle / step).roundToInt() * step
}
