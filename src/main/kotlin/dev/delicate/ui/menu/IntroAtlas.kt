/* Generated together with the texture it describes (textures/ui/intro.png); do not edit by hand. */
package dev.delicate.ui.menu

import net.minecraft.resources.Identifier

/** The pieces the main menu's intro builds the logo from, packed into one texture. */
internal object IntroAtlas {
    val TEXTURE: Identifier = Identifier.fromNamespaceAndPath("delicate", "textures/ui/intro.png")
    const val WIDTH = 2048
    const val HEIGHT = 1024

    /** The logo's size in logo units, and where its baseline is. */
    const val ART_W = 185.295f
    const val ART_H = 55.207f
    const val BASELINE = 37.405f

    /**
     * Where logo unit (0, 0) lies in [MenuTextures.LOGO] (574 x 182), in its pixels, and how many
     * of its pixels make a unit.
     */
    const val LOGO_ART_X = 9.003f
    const val LOGO_ART_Y = 7.944f
    const val LOGO_UNIT_X = 3.0006f
    const val LOGO_UNIT_Y = 2.9907f

    /**
     * A piece's rectangle in the texture (u, v, w, h, in pixels), its top left in the logo (x, y, in logo units), its
     * pivot (cx, cy), and its pixels per logo unit (k).
     */
    class Piece(
        val u: Int,
        val v: Int,
        val w: Int,
        val h: Int,
        val x: Float,
        val y: Float,
        val cx: Float,
        val cy: Float,
        val k: Float,
    )

    /** The crystal D, and the same shape in white for flashes of light. */
    val D = Piece(101, 0, 313, 352, 0.400f, 2.805f, 16.577f, 20.405f, 10f)
    val D_WHITE = Piece(607, 0, 313, 352, 0.400f, 2.805f, 16.577f, 20.405f, 10f)

    /** The D's six faces: top, upper chamfer, right, lower chamfer, bottom, stem. */
    val FACETS =
        listOf(
            Piece(579, 657, 189, 84, 0.400f, 2.805f, 11.125f, 7.002f, 10f),
            Piece(1316, 380, 166, 166, 15.075f, 2.805f, 22.323f, 12.160f, 10f),
            Piece(1788, 380, 84, 104, 23.285f, 15.228f, 27.481f, 20.405f, 10f),
            Piece(1486, 380, 166, 166, 15.075f, 21.403f, 22.323f, 28.651f, 10f),
            Piece(772, 657, 189, 84, 0.400f, 29.613f, 11.125f, 33.809f, 10f),
            Piece(418, 0, 94, 352, 0.400f, 2.805f, 5.087f, 20.405f, 10f),
        )
    val SPARKLE = Piece(965, 657, 77, 77, 27.535f, 0.844f, 31.404f, 4.713f, 10f)

    /** "elicate", a letter at a time. */
    val LETTERS =
        listOf(
            Piece(264, 380, 263, 272, 32.723f, 11.547f, 45.890f, 25.149f, 10f),
            Piece(516, 0, 87, 352, 61.625f, 2.805f, 65.968f, 20.405f, 10f),
            Piece(0, 0, 97, 376, 73.942f, 0.400f, 78.794f, 19.203f, 10f),
            Piece(0, 380, 260, 273, 85.889f, 11.496f, 98.880f, 25.127f, 10f),
            Piece(531, 380, 254, 272, 112.624f, 11.547f, 125.333f, 25.152f, 10f),
            Piece(924, 0, 179, 330, 139.392f, 5.750f, 148.357f, 22.253f, 10f),
            Piece(789, 380, 263, 272, 158.561f, 11.547f, 171.728f, 25.149f, 10f),
        )
    val CLIENT = Piece(0, 657, 575, 102, 127.419f, 44.805f, 156.157f, 49.911f, 10f)

    /** The D and letters as one soft white glow, for the band of light that crosses them. */
    val BLOOM = Piece(1107, 0, 805, 285, -8.000f, -8.000f, 92.647f, 27.604f, 4f)

    /** A round glow, a ring and a line fading out to its left, all white, tinted as they're drawn. */
    val GLOW = Piece(1656, 380, 128, 128, 0f, 0f, 0f, 0f, 1f)
    val RING = Piece(1056, 380, 256, 256, 0f, 0f, 0f, 0f, 1f)
    val STREAK = Piece(1046, 657, 256, 8, 0f, 0f, 0f, 0f, 1f)
}
