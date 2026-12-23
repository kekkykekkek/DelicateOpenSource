package dev.delicate.util.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.util.ServerStats
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Latency as combat actions experience it, measured from our own crystal pops where possible and the tab-list ping
 * otherwise, with a confidence that drops on signs of desync.
 */
object NetworkModel : Resettable {
    private val mc get() = Minecraft.getInstance()

    enum class Desync(
        val penalty: Float,
    ) {
        CORRECTION(0.35f),
        STUCK_CRYSTAL(0.1f),
    }

    /** Attack sent to crystal removed: one round trip plus the wait for the server tick. */
    var popDelayMs = Double.NaN
        private set

    var jitterMs = 0.0
        private set

    var confidence = 1f
        private set

    /** When the server last moved us by a position packet. Written on the network thread. */
    @Volatile
    var lastCorrectionMs = 0L
        private set

    private var popSamples = 0

    fun init() {
        EventBus.on<PacketReceiveEvent> { event ->
            if (event.packet is ClientboundPlayerPositionPacket && mc.player != null) {
                lastCorrectionMs = System.currentTimeMillis()
                mc.execute { onDesync(Desync.CORRECTION) }
            }
        }
    }

    fun tick() {
        confidence = (confidence + RECOVERY_PER_TICK).coerceAtMost(1f)
    }

    fun tickMs(): Double = 1000.0 / ServerStats.tps.coerceIn(MIN_TPS, 20f)

    fun tabPingMs(): Long {
        val player = mc.player ?: return 0L
        return (mc.connection?.getPlayerInfo(player.uuid)?.latency ?: 0).toLong().coerceIn(0L, MAX_RTT_MS)
    }

    /** Best estimate of the round trip in ms. */
    fun rttMs(): Double {
        val measured = popDelayMs
        if (popSamples >= MIN_SAMPLES && !measured.isNaN()) return max(0.0, measured - tickMs() / 2)
        return tabPingMs().toDouble()
    }

    /** How long to trust a hit before calling it lost. */
    fun confirmTicks(): Int = (ceil((rttMs() * 2 + jitterMs * 3) / tickMs()).toInt() + CONFIRM_SLACK_TICKS).coerceIn(4, 20)

    fun onPopConfirmed(sentMs: Long) {
        val sample = (System.currentTimeMillis() - sentMs).toDouble()
        if (sample < 0 || sample > MAX_RTT_MS) return
        if (!popDelayMs.isNaN()) jitterMs += (abs(sample - popDelayMs) - jitterMs) * SMOOTHING
        popDelayMs = if (popDelayMs.isNaN()) sample else popDelayMs + (sample - popDelayMs) * SMOOTHING
        popSamples++
    }

    fun onDesync(kind: Desync) {
        confidence = (confidence - kind.penalty).coerceAtLeast(0f)
    }

    override fun onReset(reason: ResetReason) {
        popDelayMs = Double.NaN
        jitterMs = 0.0
        confidence = 1f
        popSamples = 0
        lastCorrectionMs = 0L
    }

    private const val MIN_TPS = 5f
    private const val MAX_RTT_MS = 1000L
    private const val MIN_SAMPLES = 3
    private const val SMOOTHING = 0.2
    private const val RECOVERY_PER_TICK = 0.01f
    private const val CONFIRM_SLACK_TICKS = 3
}
