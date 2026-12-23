package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.CoordsPrivacy
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.level.Level
import kotlin.math.floor

/** Where you are, and where that is in the other dimension. */
class CoordsPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "coords",
        displayName = "Coords",
        anchorH = HudEditor.HAnchor.LEFT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 4,
        offsetY = 4,
    ) {
    private val paired = bool("Paired", "Show the matching coordinates in the other dimension", true)
    private val coloured = bool("Colored", "Tint the coordinates by the dimension you are in", true)
    private val direction = bool("Direction", "Show which way you face, and which coordinates climb as you walk", false)

    private val hide =
        bool(
            "Hide",
            "Read Hidden for a few seconds after you join, respawn, change dimension or are teleported 100 blocks or more: " +
                "the moments a screenshot or a stream catches where your base is. Also covers {x} {y} {z} {nx} {nz} in Text",
            false,
        )
    private val hideFor = int("Hide For", "Seconds to keep them hidden", 5, 1, 30).visibleWhen { on && hide.value }
    private val safeRange =
        int(
            "Safe Range",
            "Never hide within this many thousand blocks of 0, 0, in Overworld blocks: spawn gives nothing away. 0 hides anywhere",
            0,
            0,
            100,
        ).visibleWhen { on && hide.value }
    private val fakeOffset =
        bool(
            "Fake Offset",
            "Shift X and Z by a random 100,000 to 1,000,000 blocks, drawn again each time you turn it on, so a screenshot " +
                "shows no real position. Also covers the Text placeholders",
            false,
        )
    private val followFreecam = bool("Follow Freecam", "While Freecam is out, show where the camera is, not your body", true)

    private val rows = Rows()

    init {
        CoordsPrivacy.bind(hide, hideFor, safeRange, fakeOffset, followFreecam)
    }

    override fun measure(tr: Font) {
        collect()
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private fun collect() {
        rows.clear()

        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            rows.add("", NO_VALUE)
            return
        }

        val dimension = level.dimension()

        if (direction.value) {
            val yaw = ((player.yRot % 360f) + 360f) % 360f
            val index = floor(((yaw + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)
            rows.add(FACING[index], AXES[index], valueArgb = PAIRED)
        }

        val tint = if (!coloured.value) 0 else dimensionColour(dimension)
        val shown = CoordsPrivacy.shown()
        if (shown == null) {
            rows.add(HIDDEN, "", labelArgb = tint)
            return
        }
        val x = floor(shown.x).toInt()
        val y = floor(shown.y).toInt()
        val z = floor(shown.z).toInt()
        val here = "$x, $y, $z"

        if (!paired.value) {
            rows.add(here, "", labelArgb = tint)
            return
        }

        // The End has no counterpart, so the row stays a single set of numbers there.
        val other =
            when (dimension) {
                Level.NETHER -> "${x * 8}, $y, ${z * 8}"
                Level.OVERWORLD -> "${x / 8}, $y, ${z / 8}"
                else -> ""
            }

        rows.add(here, if (other.isEmpty()) "" else "($other)", labelArgb = tint, valueArgb = PAIRED)
    }

    private fun dimensionColour(dimension: Any?) = when (dimension) {
        Level.NETHER -> NETHER
        Level.END -> END
        else -> OVERWORLD
    }

    private companion object {
        const val OVERWORLD = 0xFF77DD77.toInt()
        const val NETHER = 0xFFFF7766.toInt()
        const val END = 0xFFC08CFF.toInt()
        const val PAIRED = 0xFF9A9AA8.toInt()
        const val HIDDEN = "Hidden"

        val FACING = arrayOf("South", "South West", "West", "North West", "North", "North East", "East", "South East")
        val AXES = arrayOf("+Z", "+Z -X", "-X", "-X -Z", "-Z", "+X -Z", "+X", "+X +Z")
    }
}
