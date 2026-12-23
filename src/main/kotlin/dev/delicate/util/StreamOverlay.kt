package dev.delicate.util

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import dev.delicate.DelicateMod
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import org.lwjgl.sdl.SDLVideo
import org.lwjgl.system.MemoryStack
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingUtilities

/**
 * A small always-on-top window that Windows leaves out of screen capture, so only you see it. It never takes focus or
 * clicks.
 */
object StreamOverlay {
    private val windows = System.getProperty("os.name", "").startsWith("Windows")

    private var window: JWindow? = null
    private var panel: Panel? = null
    private var failed = false
    private var last: State? = null

    private data class State(
        val lines: List<String>,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val corner: Int,
        val size: Int,
    )

    /** Shows [lines] in [corner] (0 top left, 1 top right, 2 bottom left, 3 bottom right) of the game window [handle]. */
    fun show(
        handle: Long,
        lines: List<String>,
        corner: Int,
        size: Int,
    ) {
        if (failed) return
        val state =
            MemoryStack.stackPush().use { stack ->
                val x = stack.mallocInt(1)
                val y = stack.mallocInt(1)
                val w = stack.mallocInt(1)
                val h = stack.mallocInt(1)
                val pw = stack.mallocInt(1)
                val ph = stack.mallocInt(1)
                SDLVideo.SDL_GetWindowPosition(handle, x, y)
                SDLVideo.SDL_GetWindowSize(handle, w, h)
                SDLVideo.SDL_GetWindowSizeInPixels(handle, pw, ph)
                // SDL may count position and size in scaled units; bring them to real pixels.
                val toPixels = if (w[0] > 0 && pw[0] > 0) pw[0].toDouble() / w[0] else 1.0
                State(lines, (x[0] * toPixels).toInt(), (y[0] * toPixels).toInt(), pw[0], ph[0], corner, size)
            }
        if (state == last) return
        last = state
        SwingUtilities.invokeLater { update(state) }
    }

    /**
     * Lets AWT open real windows. Minecraft starts it headless and the first AWT class loaded fixes that for the
     * session, so this must run first. Never on macOS, where AWT conflicts with the game's window.
     */
    fun allowWindows() {
        if (System.getProperty("os.name", "").startsWith("Mac")) return
        System.setProperty("java.awt.headless", "false")
        // A window left open keeps AWT's thread alive and the game hangs on quit.
        ClientLifecycleEvents.CLIENT_STOPPING.register { hide() }
    }

    /** Closes the window outright, not just out of sight: a hidden one still holds AWT open. */
    fun hide() {
        if (last == null) return
        last = null
        SwingUtilities.invokeLater {
            window?.dispose()
            window = null
            panel = null
        }
    }

    private fun update(state: State) {
        val win = window ?: create() ?: return
        val view = panel ?: return
        view.lines = state.lines
        view.font = Font(Font.SANS_SERIF, Font.BOLD, state.size)
        val metrics = view.getFontMetrics(view.font)
        val pad = state.size / 2
        val width = state.lines.maxOf { metrics.stringWidth(it) } + pad * 2
        val height = metrics.height * state.lines.size + pad * 2
        view.preferredSize = Dimension(width, height)
        win.setSize(width, height)

        // The game window is in real pixels; Swing counts scaled ones on a display set above 100%.
        val scale = win.graphicsConfiguration.defaultTransform.scaleX.takeIf { it > 0 } ?: 1.0
        val left = (state.x / scale).toInt()
        val top = (state.y / scale).toInt()
        val right = ((state.x + state.width) / scale).toInt()
        val bottom = ((state.y + state.height) / scale).toInt()
        val px = if (state.corner == 1 || state.corner == 3) right - width - MARGIN else left + MARGIN
        val py = if (state.corner >= 2) bottom - height - MARGIN else top + MARGIN
        win.setLocation(px, py)
        view.repaint()
        if (!win.isVisible) {
            win.isVisible = true
            if (windows) hideFromCapture(win)
        }
    }

    private fun create(): JWindow? = try {
        check(!GraphicsEnvironment.isHeadless()) { "desktop windows are off in this game (macOS, or AWT started headless)" }
        val win = JWindow()
        win.isAlwaysOnTop = true
        win.focusableWindowState = false
        win.type = java.awt.Window.Type.UTILITY
        val view = Panel()
        win.contentPane = view
        val _ = runCatching { win.background = Color(0, 0, 0, 0) }
        window = win
        panel = view
        win
    } catch (e: Throwable) {
        failed = true
        DelicateMod.logger.warn("StreamerMode overlay could not open", e)
        null
    }

    /** Leaves the window out of screen capture and lets clicks pass through it to the game. */
    private fun hideFromCapture(win: JWindow) {
        try {
            val hwnd = HWND(Native.getWindowPointer(win))
            val user32 = User32.INSTANCE
            val style = user32.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE)
            user32.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, style or WS_EX_LAYERED or WS_EX_TRANSPARENT or WS_EX_NOACTIVATE)
            if (!Affinity.INSTANCE.SetWindowDisplayAffinity(hwnd, WDA_EXCLUDEFROMCAPTURE)) {
                // Before Windows 10 2004 only black-out exists; better a black box on stream than the numbers.
                Affinity.INSTANCE.SetWindowDisplayAffinity(hwnd, WDA_MONITOR)
            }
        } catch (e: Throwable) {
            DelicateMod.logger.warn("StreamerMode could not hide the overlay from capture", e)
        }
    }

    @Suppress("FunctionName")
    private interface Affinity : StdCallLibrary {
        fun SetWindowDisplayAffinity(
            hWnd: HWND,
            dwAffinity: Int,
        ): Boolean

        companion object {
            val INSTANCE: Affinity = Native.load("user32", Affinity::class.java, W32APIOptions.DEFAULT_OPTIONS)
        }
    }

    private class Panel : JPanel() {
        var lines: List<String> = emptyList()

        init {
            isOpaque = false
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.color = BACKGROUND
            g2.fillRoundRect(0, 0, width, height, ARC, ARC)
            g2.font = font
            val metrics = g2.fontMetrics
            val pad = font.size / 2
            var y = pad + metrics.ascent
            for ((i, line) in lines.withIndex()) {
                g2.color = if (i == 0) Color.WHITE else SECONDARY
                g2.drawString(line, pad, y)
                y += metrics.height
            }
        }
    }

    private const val MARGIN = 8
    private const val ARC = 10
    private val BACKGROUND = Color(16, 16, 20, 190)
    private val SECONDARY = Color(170, 170, 184)

    private const val WS_EX_LAYERED = 0x00080000
    private const val WS_EX_TRANSPARENT = 0x00000020
    private const val WS_EX_NOACTIVATE = 0x08000000
    private const val WDA_MONITOR = 0x01
    private const val WDA_EXCLUDEFROMCAPTURE = 0x11
}
