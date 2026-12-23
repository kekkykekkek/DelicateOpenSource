package dev.delicate.util

import net.minecraft.world.item.DyeColor

/** Each dye's colour as vanilla tints with it, opaque ARGB. 26.4 took the colours off the enum. */
object DyeColors {
    private val DIFFUSE =
        intArrayOf(
            0xF9FFFE, // white
            0xF9801D, // orange
            0xC74EBD, // magenta
            0x3AB3DA, // light blue
            0xFED83D, // yellow
            0x80C71F, // lime
            0xF38BAA, // pink
            0x474F52, // gray
            0x9D9D97, // light gray
            0x169C9C, // cyan
            0x8932B8, // purple
            0x3C44AA, // blue
            0x835432, // brown
            0x5E7C16, // green
            0xB02E26, // red
            0x1D1D21, // black
        )

    fun diffuse(color: DyeColor): Int = DIFFUSE[color.id] or 0xFF000000.toInt()
}
