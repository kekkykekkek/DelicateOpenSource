package dev.delicate.module.modules.client

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle

/** One look for every box the client draws. */
class RenderStyle :
    Module(
        name = "RenderStyle",
        description = "Shared shape, thickness, fade and animation for every box the client draws",
        category = Category.CLIENT,
        bindable = false,
    ) {
    val shapeSetting = enum("Shape", BoxStyle.SHAPES, 0, "Corner brackets, a full outline, both, or a plain fill")

    val lineWidth = float("Line Width", "Thickness of the edges", 2f, 1f, 6f)
    val cornerSize =
        float("Corner Size", "How far a bracket reaches along each edge", 0.3f, 0.1f, 0.5f)
            .visibleWhen { shape().drawsCorners }

    val fillStrength = int("Fill", "How solid the inside of a box is, as a percentage", 25, 0, 100)
    val outlineStrength = int("Outline", "How solid the edges are, as a percentage", 90, 10, 100)
    val gradient = bool("Gradient", "Fade the fill from solid at the base to faint at the top", true)
    val glow = bool("Glow", "Soft halo behind the edges", true)
    val glowStrength =
        int("Glow Strength", "How bright the halo is, as a percentage", 30, 5, 100)
            .visibleWhen { glow.value }
    val pulse = bool("Pulse", "Gently breathe the brightness", true)
    val inset = float("Inset", "Pull boxes in from the block faces", 0.02f, 0f, 0.2f)

    val distanceFade = bool("Distance Fade", "Fade boxes out toward the edge of their range", true)
    val fadeStart =
        float("Fade Start", "Where the fade begins, as a fraction of the range", 0.55f, 0.2f, 0.95f)
            .visibleWhen { distanceFade.value }

    val growIn = bool("Grow In", "Grow a box into place when it first appears", true)
    val growFrames = int("Grow Frames", "How many frames the growing takes", 8, 2, 30).visibleWhen { growIn.value }

    fun shape(): BoxStyle.Shape = BoxStyle.Shape.entries[shapeSetting.value.coerceIn(0, BoxStyle.Shape.entries.size - 1)]
}
