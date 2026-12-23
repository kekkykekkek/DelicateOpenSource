package dev.delicate.plugin.api

/** 2D drawing, valid only inside the callback that received it. */
@RequiresPermission("render.hud")
interface HudDraw {
    /** Size of the area: the screen, or a HUD part. */
    val width: Int
    val height: Int
    val lineHeight: Int

    fun textWidth(text: String): Int

    fun text(
        text: String,
        x: Float,
        y: Float,
        color: Int,
    )

    fun rect(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        color: Int,
    )

    fun roundedRect(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        color: Int,
    )

    fun outline(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        radius: Float,
        color: Int,
    )

    fun circle(
        cx: Float,
        cy: Float,
        radius: Float,
        color: Int,
    )
}

/** World-space drawing, valid only inside the callback that received it. */
@RequiresPermission("render.world")
interface WorldDraw {
    fun box(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        color: Int,
    )

    fun filledBox(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        color: Int,
    )

    fun line(
        x1: Double,
        y1: Double,
        z1: Double,
        x2: Double,
        y2: Double,
        z2: Double,
        color: Int,
    )
}
