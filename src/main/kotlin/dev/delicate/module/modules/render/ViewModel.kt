package dev.delicate.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import org.joml.Quaternionf
import org.joml.Vector3f

/** Where your hands sit on screen, and how they move. */
class ViewModel :
    Module(
        name = "ViewModel",
        description = "Moves, turns and scales the items in your hands",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_MAIN_HAND, PAGE_OFF_HAND, PAGE_SWING, PAGE_VIEW)

    val posX = float("X", "Out to the side", 0f, -1.5f, 1.5f).on(page, PAGE_MAIN_HAND)
    val posY = float("Y", "Up and down", 0f, -1.5f, 1.5f).on(page, PAGE_MAIN_HAND)
    val posZ = float("Z", "Toward you and away", 0f, -1.5f, 1.5f).on(page, PAGE_MAIN_HAND)
    val scale = float("Scale", "Size of the held item", 1f, 0.1f, 3f).on(page, PAGE_MAIN_HAND)
    val scaleX = float("Scale X", "Width, on top of Scale", 1f, 0.1f, 3f).on(page, PAGE_MAIN_HAND)
    val scaleY = float("Scale Y", "Height, on top of Scale", 1f, 0.1f, 3f).on(page, PAGE_MAIN_HAND)
    val scaleZ = float("Scale Z", "Depth, on top of Scale", 1f, 0.1f, 3f).on(page, PAGE_MAIN_HAND)

    val rotX = float("Pitch", "Tilt up and down, in degrees", 0f, -180f, 180f).on(page, PAGE_MAIN_HAND)
    val rotY = float("Yaw", "Turn left and right, in degrees", 0f, -180f, 180f).on(page, PAGE_MAIN_HAND)
    val rotZ = float("Roll", "Roll, in degrees", 0f, -180f, 180f).on(page, PAGE_MAIN_HAND)

    val separateOffHand = bool("Custom Off Hand", "Give the off hand its own numbers instead of mirroring the main hand", false).on(page, PAGE_OFF_HAND)
    val offX = float("Off X", "Out to the side", 0f, -1.5f, 1.5f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offY = float("Off Y", "Up and down", 0f, -1.5f, 1.5f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offZ = float("Off Z", "Toward you and away", 0f, -1.5f, 1.5f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offScale = float("Off Scale", "Size of the off-hand item", 1f, 0.1f, 3f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offScaleX = float("Off Scale X", "Width, on top of Off Scale", 1f, 0.1f, 3f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offScaleY = float("Off Scale Y", "Height, on top of Off Scale", 1f, 0.1f, 3f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offScaleZ = float("Off Scale Z", "Depth, on top of Off Scale", 1f, 0.1f, 3f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offRotX = float("Off Pitch", "Tilt up and down, in degrees", 0f, -180f, 180f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offRotY = float("Off Yaw", "Turn left and right, in degrees", 0f, -180f, 180f).on(page, PAGE_OFF_HAND) { separateOffHand.value }
    val offRotZ = float("Off Roll", "Roll, in degrees", 0f, -180f, 180f).on(page, PAGE_OFF_HAND) { separateOffHand.value }

    val swingScale = float("Swing", "How far the hand swings; 0 holds it still", 1f, 0f, 2f).on(page, PAGE_SWING)
    val swingSpeed = int("Swing Speed", "Ticks a swing takes; 6 is vanilla", 6, 1, 20).on(page, PAGE_SWING)
    val customSpeed = bool("Custom Speed", "Use Swing Speed instead of the attack cooldown", false).on(page, PAGE_SWING)
    val equip = bool("Equip Animation", "Keep the dip when an item is switched or used", true).on(page, PAGE_SWING)

    val noSway = bool("No Sway", "Hands keep up with your view instead of trailing behind when you turn", false).on(page, PAGE_VIEW)
    val handFov = int("Hand FOV", "Field of view the hands are drawn with; 0 keeps the game's", 0, 0, 150).on(page, PAGE_VIEW)

    /** Scratch values so the transform allocates nothing per frame. */
    private val axis = Vector3f()
    private val turn = Quaternionf()

    /** Called from the hand renderer before vanilla places the arm. */
    fun transform(
        poseStack: PoseStack,
        hand: InteractionHand,
    ) {
        val mirrored = hand == InteractionHand.OFF_HAND && !separateOffHand.value
        val custom = hand == InteractionHand.OFF_HAND && separateOffHand.value

        val x = if (custom) {
            offX.value
        } else if (mirrored) {
            -posX.value
        } else {
            posX.value
        }
        val y = if (custom) offY.value else posY.value
        val z = if (custom) offZ.value else posZ.value
        val size = if (custom) offScale.value else scale.value
        val sx = size * if (custom) offScaleX.value else scaleX.value
        val sy = size * if (custom) offScaleY.value else scaleY.value
        val sz = size * if (custom) offScaleZ.value else scaleZ.value

        // A mirrored off hand turns the other way about the vertical and forward axes, as a reflection does.
        val mirror = if (mirrored) -1f else 1f
        val pitch = if (custom) offRotX.value else rotX.value
        val yaw = if (custom) offRotY.value else rotY.value * mirror
        val roll = if (custom) offRotZ.value else rotZ.value * mirror

        poseStack.translate(x, y, z)

        if (sx != 1f || sy != 1f || sz != 1f) poseStack.scale(sx, sy, sz)

        if (pitch != 0f) poseStack.rotateAround(rotation(1f, 0f, 0f, pitch), 0f, 0f, 0f)
        if (yaw != 0f) poseStack.rotateAround(rotation(0f, 1f, 0f, yaw), 0f, 0f, 0f)
        if (roll != 0f) poseStack.rotateAround(rotation(0f, 0f, 1f, roll), 0f, 0f, 0f)
    }

    /** No Sway: the hands' trailing look is set to where you look, so there is nothing for them to catch up on. */
    fun steady(
        player: LocalPlayer,
        partialTick: Float,
    ) {
        if (!noSway.value) return
        player.xBob = player.getViewXRot(partialTick)
        player.xBobO = player.xBob
        player.yBob = player.getViewYRot(partialTick)
        player.yBobO = player.yBob
    }

    /** The FOV for the hands, or null to keep the game's. */
    fun handFov(): Float? = if (handFov.value > 0) handFov.value.toFloat() else null

    /** The swing arc, scaled. Zero holds the item still while the swing still registers. */
    fun swing(progress: Float): Float = progress * swingScale.value

    /** The equip dip, or none of it. */
    fun equipProgress(progress: Float): Float = if (equip.value) progress else 0f

    /** Ticks a swing animation lasts, or null to leave vanilla's cooldown-derived length. */
    fun swingDuration(): Int? = if (customSpeed.value) swingSpeed.value else null

    private fun rotation(
        x: Float,
        y: Float,
        z: Float,
        degrees: Float,
    ): Quaternionf = turn.rotationAxis(Math.toRadians(degrees.toDouble()).toFloat(), axis.set(x, y, z))

    private companion object {
        const val PAGE_MAIN_HAND = "Main Hand"
        const val PAGE_OFF_HAND = "Off Hand"
        const val PAGE_SWING = "Swing"
        const val PAGE_VIEW = "View"
    }
}
