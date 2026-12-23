package dev.delicate.config

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.getValue
import dev.delicate.module.setting.setValue
import kotlin.math.pow
import kotlin.reflect.KProperty

object GlobalSettings {
    /** The settings `.set global` reaches, in the order the settings window shows them. */
    val settings = ArrayList<Setting<*>>()

    private fun <S : Setting<*>> add(setting: S): S = setting.also { settings.add(it) }

    private fun bool(
        name: String,
        description: String,
        default: Boolean,
    ) = add(BooleanSetting(name, description, default))

    /** A theme colour: read straight from its own channels, so it never syncs to the palette. */
    private fun color(
        name: String,
        description: String,
        default: ModColor,
    ) = add(ColorSetting(name, description, default, syncable = false))

    /** An [EnumSetting] read and written as one of [entries]. */
    private class Choice<E : Enum<E>>(
        private val entries: List<E>,
        val setting: EnumSetting,
    ) {
        operator fun getValue(
            thisRef: Any?,
            property: KProperty<*>,
        ): E = entries[setting.value.coerceIn(0, entries.size - 1)]

        operator fun setValue(
            thisRef: Any?,
            property: KProperty<*>,
            new: E,
        ) {
            setting.value = new.ordinal
        }
    }

    private fun <E : Enum<E>> choice(
        name: String,
        description: String,
        entries: List<E>,
        default: E,
        label: (E) -> String,
    ) = Choice(entries, add(EnumSetting(name, description, entries.map(label).toTypedArray(), default.ordinal)))

    enum class Sidebar(
        val display: String,
    ) {
        TOP("Top"),
        BOTTOM("Bottom"),
    }

    enum class FontChoice(
        val display: String,
    ) {
        GOOGLE_SANS("Google Sans"),
        MINECRAFT("Minecraft"),
        JETBRAINS("JetBrains"),
    }

    enum class AnimationCurve(
        val display: String,
    ) {
        LINEAR("Linear"),
        EXPO("Expo"),
        QUAD("Quad"),
        CUBIC("Cubic"),
    }

    /** How text is shadowed: one screen pixel (Soft), vanilla's whole GUI unit (Classic), or not at all. */
    enum class TextShadow(
        val display: String,
    ) {
        SOFT("Soft"),
        CLASSIC("Classic"),
        OFF("Off"),
    }

    /** The logo animations the main menu can open with; see ui/menu/MenuIntro.kt. */
    enum class IntroStyle(
        val display: String,
    ) {
        FLY_IN("Fly In"),
        FORGE("Forge"),
        DROP("Drop"),
        GLINT("Glint"),
        OFF("Off"),
    }

    var font by choice("Font", "The font Delicate draws its text in", FontChoice.entries, FontChoice.GOOGLE_SANS) { it.display }

    var textShadow by choice("Shadow", "Text shadows: one screen pixel, vanilla's whole GUI unit, or none", TextShadow.entries, TextShadow.SOFT) { it.display }

    /** Whether Minecraft's own menus, chat, tooltips and HUD use [font] too, rather than only Delicate's. */
    var fontEverywhere by bool("Font Everywhere", "Minecraft's own menus, chat, tooltips and HUD use the font too", true)

    var animations by choice("Easing", "The curve the GUI's animations follow", AnimationCurve.entries, AnimationCurve.EXPO) { it.display }

    var sidebar by choice("Tab Bar", "Whether the ClickGUI's tab bar sits at the top or the bottom", Sidebar.entries, Sidebar.BOTTOM) { it.display }

    var blur by bool("Blur", "Blur the world behind Delicate's menus", false)

    var intro by choice("Intro", "The logo animation the main menu opens with", IntroStyle.entries, IntroStyle.FLY_IN) { it.display }

    /** Whether the intro plays its amethyst chimes. */
    var introSound by bool("Intro Sound", "The intro plays its amethyst chimes", true)

    /** Whether the client asks the download server for a newer release at launch, and the main menu says when one is out. */
    var updateNotice by bool("Update Notice", "Ask for a newer release at launch and say so on the main menu", true)

    /** Rasterise rounded corners in a fragment shader instead of by scanline. */
    var smoothCorners by bool("Smooth Corners", "Round corners in a shader instead of in steps", true)

    /** Whether HUD elements snap to the screen and to each other while dragged in the HUD editor. */
    var hudSnap by bool("HUD Snap", "HUD elements snap to the screen and to each other while dragged", true)

    /** Whether the HUD editor shows a grid, which dragged elements then snap to. */
    var hudGrid by bool("HUD Grid", "The HUD editor shows a grid that dragged elements snap to", false)

    private val accent = color("Accent", "The GUI's accent", ModColor(119, 68, 255, 255))
    private val header = color("Header", "Column headers", ModColor(106, 60, 255, 255))
    private val background = color("Background", "Panels and windows; its alpha is the panel opacity", ModColor(8, 8, 18, 242))
    private val text = color("Text", "Text in the GUI", ModColor(255, 255, 255, 255))
    private val border = color("Border", "Panel and window borders", ModColor(42, 26, 96, 255))
    private val hover = color("Hover", "Rows under the cursor", ModColor(42, 26, 88, 255))
    private val enabled = color("Enabled", "Rows of modules that are on", ModColor(58, 34, 120, 255))

    // The theme colours are edited in place by the pickers and presets, so these always hand out the stored instance.
    val accentColor: ModColor get() = accent.custom
    val headerColor: ModColor get() = header.custom
    val backgroundColor: ModColor get() = background.custom
    val textColor: ModColor get() = text.custom
    val borderColor: ModColor get() = border.custom
    val hoverColor: ModColor get() = hover.custom
    val enabledColor: ModColor get() = enabled.custom

    /** The command prefix. One to three characters, never a slash, which the server owns; `.prefix` sets it. */
    var prefix = "."

    /** Whether the ClickGUI has ever been opened; until then [dev.delicate.gui.GuiHint] says how. */
    var guiOpened = false

    /**
     * An alternative share server for testing; blank means the default. Left out of [settings] so `.set global` never
     * lists it; set `globalSettings.shareServer` in a profile file.
     */
    @Volatile
    var shareServer = ""

    /** The config keys of the theme colours, which predate these settings. */
    private val colorKeys =
        listOf(
            "accentColor" to accent,
            "backgroundColor" to background,
            "textColor" to text,
            "borderColor" to border,
            "hoverColor" to hover,
            "enabledColor" to enabled,
            "headerColor" to header,
        )

    fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return when (animations) {
            AnimationCurve.LINEAR -> x
            AnimationCurve.EXPO -> if (x == 1f) 1f else 1f - 2f.pow(-10f * x)
            AnimationCurve.QUAD -> 1f - (1f - x) * (1f - x)
            AnimationCurve.CUBIC -> 1f - (1f - x) * (1f - x) * (1f - x)
        }
    }

    fun toJson(): JsonObject {
        val obj = JsonObject()
        obj.addProperty("blur", blur)
        obj.addProperty("prefix", prefix)
        obj.addProperty("smoothCorners", smoothCorners)
        obj.addProperty("sidebar", sidebar.name)
        obj.addProperty("font", font.name)
        obj.addProperty("textShadow", textShadow.name)
        obj.addProperty("fontEverywhere", fontEverywhere)
        obj.addProperty("animations", animations.name)
        obj.addProperty("intro", intro.name)
        obj.addProperty("introSound", introSound)
        obj.addProperty("updateNotice", updateNotice)
        obj.addProperty("hudSnap", hudSnap)
        obj.addProperty("hudGrid", hudGrid)
        obj.addProperty("guiOpened", guiOpened)
        if (shareServer.isNotBlank()) obj.addProperty("shareServer", shareServer)
        for ((key, setting) in colorKeys) obj.add(key, colorToJson(setting.custom))
        return obj
    }

    fun loadFromJson(elem: JsonElement?) {
        val obj = (elem as? JsonObject) ?: return
        obj.get("blur")?.asBoolean?.let { blur = it }
        runCatching { obj.get("prefix")?.asString }.getOrNull()?.let { if (isValidPrefix(it)) prefix = it }
        obj.get("smoothCorners")?.asBoolean?.let { smoothCorners = it }
        obj.get("sidebar")?.asString?.let { name ->
            Sidebar.entries.firstOrNull { it.name == name }?.let { sidebar = it }
        }
        obj.get("font")?.asString?.let { name ->
            // Product Sans gave way to Google Sans Flex, its open successor; a config that chose it keeps the look.
            val current = if (name == "PRODUCT_SANS") FontChoice.GOOGLE_SANS.name else name
            FontChoice.entries.firstOrNull { it.name == current }?.let { font = it }
        }
        obj.get("textShadow")?.asString?.let { name ->
            TextShadow.entries.firstOrNull { it.name == name }?.let { textShadow = it }
        }
        obj.get("animations")?.asString?.let { name ->
            AnimationCurve.entries.firstOrNull { it.name == name }?.let { animations = it }
        }
        obj.get("intro")?.asString?.let { name ->
            IntroStyle.entries.firstOrNull { it.name == name }?.let { intro = it }
        }
        obj.get("introSound")?.asBoolean?.let { introSound = it }
        obj.get("updateNotice")?.asBoolean?.let { updateNotice = it }
        obj.get("fontEverywhere")?.asBoolean?.let { fontEverywhere = it }
        obj.get("hudSnap")?.asBoolean?.let { hudSnap = it }
        obj.get("hudGrid")?.asBoolean?.let { hudGrid = it }
        // A config saved before the hint existed belongs to someone who already knows the key.
        guiOpened = guiOpened || runCatching { obj.get("guiOpened")?.asBoolean }.getOrNull() ?: true
        shareServer = runCatching { obj.get("shareServer")?.asString }.getOrNull()?.takeIf { it.length <= 200 } ?: ""
        for ((key, setting) in colorKeys) colorFromJson(obj.get(key), setting)
    }

    fun isValidPrefix(candidate: String) = candidate.length in 1..3 && !candidate.startsWith("/") && candidate.none { it.isWhitespace() }

    private fun colorToJson(c: ModColor): JsonObject {
        val o = JsonObject()
        o.addProperty("r", c.r)
        o.addProperty("g", c.g)
        o.addProperty("b", c.b)
        o.addProperty("a", c.a)
        return o
    }

    private fun colorFromJson(
        elem: JsonElement?,
        dst: ColorSetting,
    ) {
        val o = (elem as? JsonObject) ?: return
        val c = dst.custom
        val _ = runCatching {
            dst.setCustom(ModColor(o.get("r")?.asInt ?: c.r, o.get("g")?.asInt ?: c.g, o.get("b")?.asInt ?: c.b, o.get("a")?.asInt ?: c.a))
        }
    }
}
