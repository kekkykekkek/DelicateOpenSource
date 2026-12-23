package dev.delicate.plugin.impl

import dev.delicate.plugin.api.WorldDraw
import dev.delicate.render.DrawScope
import net.minecraft.world.phys.AABB

class WorldDrawImpl(
    private val scope: DrawScope,
) : ScopedHandle(),
    WorldDraw {
    override fun box(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        color: Int,
    ) {
        if (use() && finite(minX, minY, minZ, maxX, maxY, maxZ)) scope.outlineBox(AABB(minX, minY, minZ, maxX, maxY, maxZ), argbToModColor(color))
    }

    override fun filledBox(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        color: Int,
    ) {
        if (use() && finite(minX, minY, minZ, maxX, maxY, maxZ)) scope.filledBox(AABB(minX, minY, minZ, maxX, maxY, maxZ), argbToModColor(color))
    }

    override fun line(
        x1: Double,
        y1: Double,
        z1: Double,
        x2: Double,
        y2: Double,
        z2: Double,
        color: Int,
    ) {
        if (use() && finite(x1, y1, z1, x2, y2, z2)) scope.line(x1, y1, z1, x2, y2, z2, argbToModColor(color))
    }

    private fun finite(vararg v: Double) = v.all { it.isFinite() && kotlin.math.abs(it) < 3.0e7 }
}
