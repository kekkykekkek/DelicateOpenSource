package dev.delicate.gui.kit

import dev.delicate.gui.font.Fonts
import dev.delicate.module.Category
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/**
 * Line icons from Delicate's icon font, a subset of Lucide (`licenses/lucide-icons-LICENSE.txt`). As glyphs they are
 * rasterised by [dev.delicate.gui.font.SharpFonts] and stay sharp at every scale. Each fills a [SIZE] by [SIZE] square
 * drawn from its top-left.
 */
object Icons {
    const val SIZE = 9

    const val MOVEMENT = '\uE1B0'
    const val COMBAT = '\uE2B4'

    /** The font has no ghost, and the crosshair is what these modules act on. */
    const val GHOST = '\uE0AC'
    const val EXPLOITS = '\uE20C'
    const val RENDER = '\uE0BA'
    const val PLAYER = '\uE468'
    const val WORLD = '\uE1F3'
    const val MISC = '\uE4B3'
    const val CLIENT = '\uE242'

    const val TAB_MODULES = '\uE0FF'
    const val TAB_WINDOWS = '\uE426'
    const val TAB_WAYPOINTS = '\uE111'
    const val TAB_HUD = '\uE1C1'

    const val CHEVRON_DOWN = '\uE06D'
    const val CHEVRON_RIGHT = '\uE06F'
    const val CHEVRON_LEFT = '\uE06E'
    const val CHEVRON_UP = '\uE070'
    const val SEARCH = '\uE151'
    const val CLOSE = '\uE1B2'
    const val CHECK = '\uE06C'
    const val GRIP = '\uE0EB'
    const val EYE = '\uE0BA'
    const val EYE_OFF = '\uE0BB'
    const val RESET = '\uE148'
    const val MAGNET = '\uE2B5'
    const val GRID = '\uE0E9'
    const val RESIZE = '\uE1C5'
    const val MOVE = '\uE121'
    const val PLUS = '\uE13D'
    const val MINUS = '\uE11C'
    const val KEYBOARD = '\uE284'
    const val SAVE = '\uE14D'
    const val FOLDER = '\uE247'
    const val REFRESH = '\uE145'
    const val SHARE = '\uE156'
    const val DOWNLOAD = '\uE0B2'
    const val UPLOAD = '\uE19E'
    const val TRASH = '\uE18E'
    const val USER_PLUS = '\uE1A2'
    const val USER_MINUS = '\uE1A1'
    const val USERS = '\uE1A4'
    const val NAVIGATE = '\uE123'
    const val PIN = '\uE259'
    const val SETTINGS = '\uE154'
    const val PALETTE = '\uE1DD'
    const val TYPE = '\uE198'
    const val SPARKLES = '\uE412'
    const val INFO = '\uE0F9'
    const val WARNING = '\uE193'
    const val MAXIMIZE = '\uE113'
    const val MINIMIZE = '\uE11B'
    const val COPY = '\uE09E'
    const val LAYERS = '\uE529'
    const val STAR = '\uE176'
    const val LOCK = '\uE10B'
    const val MORE = '\uE0B6'
    const val POWER = '\uE140'
    const val CROSSHAIR = '\uE0AC'
    const val SLIDERS = '\uE29A'
    const val MONITOR = '\uE11D'
    const val SUN = '\uE178'
    const val MOON = '\uE11E'
    const val ZAP = '\uE1B4'
    const val ALIGN_H = '\uE26C'
    const val ALIGN_V = '\uE26D'
    const val POINTER = '\uE1C3'
    const val LIST = '\uE106'

    fun of(category: Category): Char = category.icon

    /** Draws [icon] with its top-left at ([x], [y]). Never shadowed: a line icon's shadow reads as a second stroke. */
    fun draw(
        context: GuiGraphicsExtractor,
        font: Font,
        icon: Char,
        x: Int,
        y: Int,
        color: Int,
    ) {
        context.text(font, Fonts.styledIcon(icon), x, y, color, false)
    }
}
