package dev.delicate.hud.parts

import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.util.ServerStats
import dev.delicate.util.oneDecimal
import dev.delicate.util.twoDecimals
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.player.Player
import kotlin.math.sqrt

/** The stat readout: frame rate, server health, ping and the rest. */
class InfoPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "info",
        displayName = "Info",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.BOTTOM,
        offsetX = 4,
        offsetY = 4,
    ) {
    private val showFps = bool("FPS", "Show the frame rate", true, prefix = false)
    private val showTps = bool("TPS", "Show the server tick rate", true, prefix = false)
    private val showTickTime = bool("Tick Time", "Show how long ago the server last ticked", false, prefix = false)
    private val showPlayers = bool("Players", "Show the online player count", false, prefix = false)
    private val showSpeed = bool("Speed", "Show how fast you are moving", false, prefix = false)
    private val speedUnit =
        enum("Speed Unit", listOf("Blocks/s", "km/h"), 0, "Which unit the speed row uses", prefix = false)
    private val showPing = bool("Ping", "Show your latency to the server", true, prefix = false)
    private val showBrand = bool("Server Brand", "Show what the server reports itself as", false, prefix = false)
    private val showSession = bool("Session Time", "Show how long you have been in this world", false, prefix = false)

    private val rows = Rows()

    /** Reset whenever the world goes away, so the timer measures this session and not the client. */
    private var sessionStart = 0L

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

        if (showFps.value) rows.add("FPS", mc.fps.toString())

        if (showTps.value) {
            if (ServerStats.hasData) {
                val tps = ServerStats.tps
                rows.add("TPS", oneDecimal(tps), valueArgb = ramp(1f - (tps / 20f)))
            } else {
                rows.add("TPS", NO_VALUE)
            }
        }

        if (showTickTime.value) {
            val value = if (ServerStats.hasData) "${twoDecimals(ServerStats.secondsSinceLastTick)}s" else NO_VALUE
            rows.add("Tick", value)
        }

        if (showPlayers.value) rows.add("Players", (mc.connection?.onlinePlayers?.size ?: 0).toString())

        if (showSpeed.value) {
            val player = mc.player
            if (player == null) {
                rows.add("Speed", NO_VALUE)
            } else {
                val blocks = horizontalSpeed(player)
                // A block is a metre, so km/h is just the blocks-per-second figure scaled.
                val text = if (speedUnit.value == 1) "${oneDecimal(blocks * 3.6f)} km/h" else oneDecimal(blocks)
                rows.add("Speed", text)
            }
        }

        if (showPing.value) {
            val ping = ping()
            if (ping < 0) {
                rows.add("Ping", NO_VALUE)
            } else {
                // Past a quarter of a second your hits land a tick late, so that is where red is.
                rows.add("Ping", "${ping}ms", valueArgb = ramp(ping / 250f))
            }
        }

        if (showBrand.value) rows.add("Server", mc.connection?.serverBrand() ?: NO_VALUE)

        if (showSession.value) rows.add("Session", sessionTime())
    }

    private fun ping(): Int {
        val player = mc.player ?: return -1
        return mc.connection?.getPlayerInfo(player.uuid)?.latency ?: -1
    }

    private fun sessionTime(): String {
        if (mc.level == null) {
            sessionStart = 0L
            return NO_VALUE
        }
        if (sessionStart == 0L) sessionStart = System.currentTimeMillis()

        val seconds = (System.currentTimeMillis() - sessionStart) / 1000L
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        return if (h > 0) "$h:${pad(m)}:${pad(s)}" else "$m:${pad(s)}"
    }

    private fun pad(v: Long) = if (v < 10L) "0$v" else v.toString()

    private fun horizontalSpeed(player: Player): Float {
        val dx = player.x - player.xo
        val dz = player.z - player.zo
        return (sqrt(dx * dx + dz * dz) * 20.0).toFloat()
    }
}
