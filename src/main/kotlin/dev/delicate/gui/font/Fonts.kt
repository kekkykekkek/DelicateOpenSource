package dev.delicate.gui.font

import dev.delicate.config.GlobalSettings
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier

object Fonts {
    private fun resource(path: String) = FontDescription.Resource(Identifier.fromNamespaceAndPath("delicate", path))

    private val GOOGLE_SANS = resource("google_sans")
    private val JETBRAINS = resource("jetbrains")
    private val GOOGLE_SANS_GUI = resource("google_sans" + SharpFonts.GUI_SUFFIX)
    private val JETBRAINS_GUI = resource("jetbrains" + SharpFonts.GUI_SUFFIX)
    private val ICONS = resource("icons")
    private val ICONS_GUI = resource("icons" + SharpFonts.GUI_SUFFIX)
    private val MINECRAFT_DEFAULT = FontDescription.Resource(Identifier.fromNamespaceAndPath("minecraft", "default"))

    /** Upper bound on cached components. */
    private const val CACHE_LIMIT = 512

    /**
     * True while the ClickGUI draws. It is scaled on top of the GUI scale, so it reads fonts made at its own pixel size
     * (see [SharpFonts]).
     */
    var guiPass = false

    /** Components, widths and styles for one of the two passes. */
    private class Cache {
        val styles = HashMap<GlobalSettings.FontChoice, Style>(4)

        /** Styled components, cached because [styled] and [fontWidth] run for every string each frame. */
        val texts = HashMap<String, MutableComponent>(256)

        /** Measured widths: the HUD asks for the same strings several times a frame. */
        val widths = HashMap<String, Int>(256)
        val monoTexts = HashMap<String, MutableComponent>()
        val icons = HashMap<Char, MutableComponent>()

        fun clear() {
            styles.clear()
            texts.clear()
            widths.clear()
            monoTexts.clear()
            icons.clear()
        }
    }

    private val plain = Cache()
    private val gui = Cache()

    private fun cache() = if (guiPass) gui else plain

    private var widthFont: Font? = null
    private var cachedFor: GlobalSettings.FontChoice? = null
    private var cachedShadow: GlobalSettings.TextShadow? = null

    private val sansTexts = HashMap<String, MutableComponent>()
    private val sansGuiTexts = HashMap<String, MutableComponent>()

    fun current(): FontDescription = when (GlobalSettings.font) {
        GlobalSettings.FontChoice.GOOGLE_SANS -> if (guiPass) GOOGLE_SANS_GUI else GOOGLE_SANS
        GlobalSettings.FontChoice.JETBRAINS -> if (guiPass) JETBRAINS_GUI else JETBRAINS
        GlobalSettings.FontChoice.MINECRAFT -> MINECRAFT_DEFAULT
    }

    private fun mono(): FontDescription = if (guiPass) JETBRAINS_GUI else JETBRAINS

    /** The plain set of the chosen font, which Minecraft's own text is read from with Font Everywhere on; null for Minecraft's. */
    fun base(): FontDescription? = when (GlobalSettings.font) {
        GlobalSettings.FontChoice.GOOGLE_SANS -> GOOGLE_SANS
        GlobalSettings.FontChoice.JETBRAINS -> JETBRAINS
        GlobalSettings.FontChoice.MINECRAFT -> null
    }

    /** Whether text is drawn with a shadow at all; how far it sits is part of the font, see [SharpFonts]. */
    val shadows: Boolean get() = GlobalSettings.textShadow != GlobalSettings.TextShadow.OFF

    /** Drops every cached component and width, after the fonts were rebuilt at a new size. */
    fun invalidate() {
        plain.clear()
        gui.clear()
    }

    /** Cached components and widths carry the old font, so they can't outlive a switch of it. */
    private fun checkChoice() {
        val choice = GlobalSettings.font
        val shadow = GlobalSettings.textShadow
        if (choice != cachedFor || shadow != cachedShadow) {
            invalidate()
            cachedFor = choice
            cachedShadow = shadow
        }
    }

    private fun style(): Style = cache().styles.getOrPut(GlobalSettings.font) { Style.EMPTY.withFont(current()) }

    /** Styled with JetBrains regardless of the configured font. */
    fun styledMono(s: String): MutableComponent {
        checkChoice()
        return cache().monoTexts.getOrPut(s) { Component.literal(s).setStyle(Style.EMPTY.withFont(mono())) }
    }

    /** One glyph of Delicate's icon font; see [dev.delicate.gui.kit.Icons]. */
    fun styledIcon(icon: Char): MutableComponent {
        checkChoice()
        return cache().icons.getOrPut(icon) { Component.literal(icon.toString()).setStyle(Style.EMPTY.withFont(if (guiPass) ICONS_GUI else ICONS)) }
    }

    /** Styled with Google Sans regardless of the configured font. */
    fun styledSans(s: String): MutableComponent {
        val texts = if (guiPass) sansGuiTexts else sansTexts
        if (texts.size > CACHE_LIMIT) texts.clear()
        return texts.getOrPut(s) { Component.literal(s).setStyle(Style.EMPTY.withFont(if (guiPass) GOOGLE_SANS_GUI else GOOGLE_SANS)) }
    }

    fun styled(s: String): MutableComponent {
        checkChoice()
        val texts = cache().texts
        // Values that change every frame would otherwise grow the cache without end.
        if (texts.size > CACHE_LIMIT) texts.clear()
        return texts.getOrPut(s) { Component.literal(s).setStyle(style()) }
    }

    fun width(
        font: Font,
        s: String,
    ): Int {
        checkChoice()
        if (font !== widthFont) {
            invalidate()
            widthFont = font
        }
        val widths = cache().widths
        widths[s]?.let { return it }
        val width = font.width(styled(s))
        if (widths.size > CACHE_LIMIT) widths.clear()
        widths[s] = width
        return width
    }
}

fun Font.fontWidth(s: String): Int = Fonts.width(this, s)

/** Width of [s] as drawn by [drawFontShadowMono]. */
fun Font.monoWidth(s: String): Int = this.width(Fonts.styledMono(s))

fun Font.sansWidth(s: String): Int = this.width(Fonts.styledSans(s))

fun GuiGraphicsExtractor.drawFontShadowSans(
    tr: Font,
    s: String,
    x: Float,
    y: Float,
    color: Int,
) {
    val pose = pose()
    pose.pushMatrix()
    pose.translate(x, y)
    this.text(tr, Fonts.styledSans(s), 0, 0, color, true)
    pose.popMatrix()
}

/** As [drawFontShadow], but pinned to JetBrains — see [Fonts.styledMono]. */
fun GuiGraphicsExtractor.drawFontShadowMono(
    tr: Font,
    s: String,
    x: Int,
    y: Int,
    color: Int,
) {
    this.text(tr, Fonts.styledMono(s), x, y, color, Fonts.shadows)
}

fun GuiGraphicsExtractor.drawFontShadow(
    tr: Font,
    s: String,
    x: Int,
    y: Int,
    color: Int,
) {
    this.text(tr, Fonts.styled(s), x, y, color, Fonts.shadows)
}

fun GuiGraphicsExtractor.drawFontText(
    tr: Font,
    s: String,
    x: Int,
    y: Int,
    color: Int,
    shadow: Boolean,
) {
    this.text(tr, Fonts.styled(s), x, y, color, shadow && Fonts.shadows)
}

fun GuiGraphicsExtractor.drawCenteredFontShadow(
    tr: Font,
    s: String,
    centerX: Int,
    y: Int,
    color: Int,
) {
    this.centeredText(tr, Fonts.styled(s), centerX, y, color)
}
