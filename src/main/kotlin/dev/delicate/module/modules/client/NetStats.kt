package dev.delicate.module.modules.client

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.entity.Relative
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

class NetStats :
    Module(
        name = "NetStats",
        description = "Shows the vanilla movement budget, your packet rate and how often the server corrects you",
        category = Category.CLIENT,
        key = Keys.UNKNOWN,
    ) {
    val showHud = bool("Show Hud", "Draw the readout", true)
    val hudX = int("Hud X", "Left edge of the readout", 4, 0, 400)
    val hudY = int("Hud Y", "Top edge of the readout", 120, 0, 400)

    val warnChat = bool("Warn In Chat", "Print a line to the action bar on every correction", false)
    val ignoreJoin = int("Join Grace", "Seconds after joining where corrections are not counted", 3, 0, 30)

    private val movesThisTick = AtomicInteger()
    private val corrections = AtomicInteger()
    private val received = AtomicInteger()

    @Volatile
    private var sentX = 0.0

    @Volatile
    private var sentY = 0.0

    @Volatile
    private var sentZ = 0.0

    @Volatile
    private var haveSent = false

    @Volatile
    private var lastCorrection = -1.0

    @Volatile
    private var lastRelative = false

    @Volatile
    private var pendingWarn = false

    @Volatile
    private var lastKick: String? = null

    private var rawN = 0
    private var effectiveN = 0
    private var peakN = 0
    private var cliffHits = 0
    private var budget = 0f
    private var gliding = false

    private var enabledAt = 0L
    private var seenCorrections = 0

    override fun onEnable() {
        reset()
        enabledAt = System.currentTimeMillis()

        onEvent<PacketSendEvent> { event ->
            val packet = event.packet
            if (packet !is ServerboundMovePlayerPacket) return@onEvent

            movesThisTick.incrementAndGet()

            if (packet.hasPosition()) {
                sentX = packet.getX(0.0)
                sentY = packet.getY(0.0)
                sentZ = packet.getZ(0.0)
                haveSent = true
            }
        }

        onEvent<PacketReceiveEvent> { event ->
            received.incrementAndGet()

            when (val packet = event.packet) {
                is ClientboundPlayerPositionPacket -> onCorrection(packet)
                is ClientboundDisconnectPacket -> lastKick = keyOf(packet.reason())
                else -> Unit
            }
        }

        onEvent<TickEvent> {
            rawN = movesThisTick.getAndSet(0)

            effectiveN =
                if (rawN > CLIFF) {
                    cliffHits++
                    1
                } else {
                    rawN
                }

            if (rawN > peakN) peakN = rawN

            gliding = mc.player?.isFallFlying == true
            budget = (if (gliding) GLIDING_ALLOWANCE else GROUND_ALLOWANCE) * effectiveN

            val total = corrections.get()
            if (total != seenCorrections) {
                seenCorrections = total
                if (warnChat.value && pendingWarn) {
                    pendingWarn = false
                    mc.player?.displayClientMessage(Component.literal("NetStats: correction #$total"), true)
                }
            }
        }

        onEvent<RenderHudEvent> { event ->
            if (!showHud.value) return@onEvent

            val renderer = mc.font
            var y = hudY.value

            for ((line, color) in lines()) {
                event.context.drawFontShadow(renderer, line, hudX.value, y, color)
                y += renderer.lineHeight + 1
            }
        }
    }

    private fun onCorrection(packet: ClientboundPlayerPositionPacket) {
        if (System.currentTimeMillis() - enabledAt < ignoreJoin.value * 1000L) return

        val relatives = packet.relatives()
        lastRelative =
            relatives.contains(Relative.X) ||
            relatives.contains(Relative.Y) ||
            relatives.contains(Relative.Z)

        lastCorrection =
            if (lastRelative || !haveSent) {
                -1.0
            } else {
                val to = packet.change().position()
                val dx = to.x - sentX
                val dy = to.y - sentY
                val dz = to.z - sentZ
                sqrt(dx * dx + dy * dy + dz * dz)
            }

        corrections.incrementAndGet()
        pendingWarn = true
    }

    private fun lines(): List<Pair<String, Int>> {
        val total = corrections.get()
        val minutes = (System.currentTimeMillis() - enabledAt).coerceAtLeast(1L) / 60000.0
        val rate = if (minutes > 0.01) total / minutes else 0.0

        val nColor = if (rawN > CLIFF) C_BAD else C_OK
        val cliffColor = if (cliffHits > 0) C_BAD else C_DIM
        val corrColor = if (total > 0) C_WARN else C_OK

        val out = ArrayList<Pair<String, Int>>(6)
        out += "NetStats" to C_HEAD
        out += "  packets/tick $rawN (n=$effectiveN, peak $peakN)" to nColor
        out += "  budget ${"%.0f".format(budget)} sq  ${if (gliding) "gliding" else "grounded"}" to C_OK
        out += "  cliff hits $cliffHits" to cliffColor

        val corr =
            when {
                total == 0 -> "  corrections 0  (rx ${received.get()})"
                lastCorrection >= 0 -> "  corrections $total (${"%.2f".format(rate)}/min) last ${"%.2f".format(lastCorrection)}b"
                else -> "  corrections $total (${"%.2f".format(rate)}/min) last relative"
            }
        out += corr to corrColor

        lastKick?.let { out += "  last kick $it" to C_BAD }
        return out
    }

    private fun keyOf(text: Component): String {
        val content = text.contents
        if (content is TranslatableContents) return content.key
        return text.string
    }

    private fun reset() {
        movesThisTick.set(0)
        corrections.set(0)
        received.set(0)
        haveSent = false
        lastCorrection = -1.0
        lastRelative = false
        pendingWarn = false
        lastKick = null
        rawN = 0
        effectiveN = 0
        peakN = 0
        cliffHits = 0
        budget = 0f
        seenCorrections = 0
        enabledAt = System.currentTimeMillis()
    }

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) = reset()

    private companion object {
        /** `if (n > 5) n = 1` in `onPlayerMove`. */
        const val CLIFF = 5

        const val GROUND_ALLOWANCE = 100f
        const val GLIDING_ALLOWANCE = 300f

        const val C_HEAD = 0xFFFFFFFF.toInt()
        const val C_OK = 0xFF80FF80.toInt()
        const val C_DIM = 0xFF9A9A9A.toInt()
        const val C_WARN = 0xFFFFD24A.toInt()
        const val C_BAD = 0xFFFF5555.toInt()
    }
}
