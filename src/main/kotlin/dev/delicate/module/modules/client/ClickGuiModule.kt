package dev.delicate.module.modules.client

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.on
import kotlin.math.roundToInt

/** How the ClickGUI itself looks and how much of the screen it takes. */
class ClickGuiModule :
    Module(
        name = "ClickGUI",
        description = "Size, density, particles and behaviour of the ClickGUI",
        category = Category.CLIENT,
        bindable = false,
    ) {
    val page = pages(PAGE_LAYOUT, PAGE_PARTICLES)

    val openKey = keybind("Open Key", "The key that opens and closes the GUI; cleared, it is Right Shift", InputConstants.KEY_RSHIFT).on(page, PAGE_LAYOUT)

    val style =
        enum("Look", listOf(STYLE_CLASSIC, STYLE_MODERN), 0, "Classic is the original look, with filled headers and no icons. Modern is the flat look with icons")
            .on(page, PAGE_LAYOUT)

    private val scaleSetting = float("Scale", "Size of the whole GUI, on top of Minecraft's GUI scale; held down to what fits the screen, and with Fit To Screen to what fits every column while text stays readable", 1f, 0.5f, 1.5f).on(page, PAGE_LAYOUT)
    val columnWidth = int("Width", "Width of each category column", 110, 90, 180).on(page, PAGE_LAYOUT)
    val rowHeight = int("Row Height", "Height of module and setting rows", 16, 12, 22).on(page, PAGE_LAYOUT)
    val maxHeight = int("Max Height", "How far down a column reaches before it scrolls, as a percentage of the screen", 70, 25, 100).on(page, PAGE_LAYOUT)
    val rounding = int("Rounding", "Corner radius of the columns and windows", 4, 0, 12).on(page, PAGE_LAYOUT)
    val dim = int("Dim", "How much the world behind the GUI is darkened", 144, 0, 255).on(page, PAGE_LAYOUT)
    val autoFit =
        bool(
            "Fit To Screen",
            "Shrink the GUI until every column fits side by side, down to a size text stays readable at; past that the columns overlap, " +
                "and the one you click comes to the front",
            true,
        ).on(page, PAGE_LAYOUT)
    val header =
        enum("Header", listOf(HEADER_MINIMAL, HEADER_ACCENT), 0, "Quiet column headers with an accent icon, or headers filled with the accent")
            .on(page, PAGE_LAYOUT) { !classic }
    val icons = bool("Icons", "An icon beside each category and tab", true).on(page, PAGE_LAYOUT) { !classic }

    val openAnimation = bool("Open Animation", "Ease the GUI up into place when it opens", true).on(page, PAGE_LAYOUT)
    val tooltips = bool("Tooltips", "Show a module's description when hovering it", true).on(page, PAGE_LAYOUT)
    val showBinds = bool("Show Binds", "Show each module's key on its row", true).on(page, PAGE_LAYOUT)

    val particles = bool("Particles", "Particles drifting behind the panels", true).on(page, PAGE_PARTICLES)
    val particleStyle = enum("Style", listOf("Dots", "Triangles", "Network"), default = 0, description = "Shape particles are drawn as").on(page, PAGE_PARTICLES) { particles.value }
    val particleCount = int("Count", "How many particles", 15, 1, 60).on(page, PAGE_PARTICLES) { particles.value }
    val particleSize = int("Size", "Size of each particle in pixels", 3, 1, 6).on(page, PAGE_PARTICLES) { particles.value }
    val particleSpeed = int("Speed", "How fast particles travel, in pixels per second", 400, 50, 900).on(page, PAGE_PARTICLES) { particles.value }
    val trails = bool("Trails", "A fading line behind each particle", true).on(page, PAGE_PARTICLES) { particles.value && particleStyle.value == 0 }
    val trailLength = int("Trail Length", "How long the trails are", 24, 4, 24).on(page, PAGE_PARTICLES) { particles.value && trails.value && particleStyle.value == 0 }
    val cursorOrbit = bool("Cursor Orbit", "Particles that fly at the cursor circle it before moving on", true).on(page, PAGE_PARTICLES) { particles.value && particleStyle.value == 0 }
    val triangleLife = int("Life", "How long each triangle lasts before fading and respawning, in milliseconds", 2500, 500, 8000).on(page, PAGE_PARTICLES) { particles.value && particleStyle.value == 1 }
    val networkConnectDistance = int("Connect Distance", "How close two particles must be before a line is drawn between them", 90, 30, 250).on(page, PAGE_PARTICLES) { particles.value && particleStyle.value == 2 }

    val scale: Float get() = scaleSetting.value

    /** Settings that reshape the GUI; the ClickGUI keeps the grabbed row steady while one is dragged. */
    fun isLayout(setting: Setting<*>) = setting === scaleSetting || setting === columnWidth || setting === rowHeight || setting === maxHeight

    fun isScale(setting: Setting<*>) = setting === scaleSetting

    /** Rounds Scale to two places once a drag lets go, so the slider reads 0.85 and not 0.8473. */
    fun tidyScale() {
        scaleSetting.value = (scaleSetting.value * 100f).roundToInt() / 100f
    }

    /** Whether the original look is picked over the flat one. */
    val classic: Boolean get() = style.current == STYLE_CLASSIC

    /** Whether categories and tabs carry icons; Classic never does. */
    val showIcons: Boolean get() = !classic && icons.value

    /** Whether the column headers are drawn in the accent. */
    val accentHeaders: Boolean get() = header.current == HEADER_ACCENT

    companion object {
        const val PAGE_LAYOUT = "Layout"
        const val PAGE_PARTICLES = "Particles"

        const val STYLE_CLASSIC = "Classic"
        const val STYLE_MODERN = "Modern"

        const val HEADER_ACCENT = "Accent"
        const val HEADER_MINIMAL = "Minimal"

        /** The registered instance, or null before modules are loaded. */
        val instance: ClickGuiModule? get() = ModuleManager.get<ClickGuiModule>()
    }
}
