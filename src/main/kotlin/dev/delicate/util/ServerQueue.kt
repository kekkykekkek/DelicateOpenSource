package dev.delicate.util

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PacketReceiveEvent
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ClientboundTabListPacket
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToLong

/** Whether you are waiting in 2b2t's queue, and where. */
object ServerQueue : Resettable {
    @Volatile
    var inQueue = false
        private set

    /** 1-based position, or 0 before the server has said. */
    @Volatile
    var position = 0
        private set

    /** Null until the footer says either way. */
    @Volatile
    var priority: Boolean? = null
        private set

    /** Epoch millis the current wait began. */
    @Volatile
    var since = 0L
        private set

    private val chatPosition = Regex("position in queue:\\s*(\\d+)", RegexOption.IGNORE_CASE)

    fun init() {
        EventBus.on<PacketReceiveEvent>(EventBus.Priority.LOWEST) { event -> onPacket(event) }
    }

    /** Seconds left, from ZenithProxy's default fit of 2b2t's queue speed (199 * position^0.84). */
    fun etaSeconds(): Long = if (position <= 0) 0 else (ETA_FACTOR * position.toDouble().pow(ETA_POWER)).roundToLong()

    private fun onPacket(event: PacketReceiveEvent) {
        if (event.cancelled) return

        when (val packet = event.packet) {
            is ClientboundTabListPacket -> {
                if (!onTwoBeeTwoTee()) return

                val header = packet.header().string.lowercase(Locale.ROOT)
                val queued = QUEUE_MARKERS.any { header.contains(it) }
                if (queued) {
                    enter()
                } else if (inQueue) {
                    leave()
                }

                val footer = packet.footer().string.lowercase(Locale.ROOT)
                when {
                    footer.contains("has priority status") -> priority = true
                    footer.contains("purchase priority queue") -> priority = false
                }
            }

            is ClientboundSetSubtitleTextPacket -> {
                if (!inQueue) return
                val text = packet.text().string
                val after = text.substringAfterLast(':', "").trim()
                after.toIntOrNull()?.takeIf { it > 0 }?.let { position = it }
            }

            is ClientboundSystemChatPacket -> {
                val match = chatPosition.find(packet.content().string) ?: return
                enter()
                position = match.groupValues[1].toIntOrNull() ?: position
            }
        }
    }

    private fun enter() {
        if (inQueue) return
        inQueue = true
        since = System.currentTimeMillis()
    }

    private fun leave() {
        inQueue = false
        position = 0
        since = 0L
    }

    /** Whether the server you are on is 2b2t. */
    fun onTwoBeeTwoTee(): Boolean = isTwoBeeTwoTee(Minecraft.getInstance().currentServer?.ip ?: return false)

    /** 2b2t.org itself or one of its own names, such as connect.2b2t.org; not a name that merely ends the same, such as not2b2t.org. */
    fun isTwoBeeTwoTee(address: String): Boolean {
        val host = address.substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
        return host == HOST || host.endsWith(".$HOST")
    }

    override fun onReset(reason: ResetReason) {
        if (reason != ResetReason.DISCONNECT) return
        leave()
        priority = null
    }

    private val QUEUE_MARKERS = listOf("2b2t is full", "pending", "in queue")

    private const val HOST = "2b2t.org"

    private const val ETA_FACTOR = 199.0
    private const val ETA_POWER = 0.84
}
