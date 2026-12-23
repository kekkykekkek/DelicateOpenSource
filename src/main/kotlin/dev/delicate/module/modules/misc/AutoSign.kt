package dev.delicate.module.modules.misc

import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.floor

/** Writes your text on every sign you place, without opening the editor. */
class AutoSign :
    Module(
        name = "AutoSign",
        description = "Fills in every sign you place with your text",
        category = Category.MISC,
    ) {
    private val line1 = text("Line 1", "First line; <name> <date> <time> <coords> are filled in", "<name> was here", 90)
    private val line2 = text("Line 2", "Second line", "<date>", 90)
    private val line3 = text("Line 3", "Third line", "", 90)
    private val line4 = text("Line 4", "Fourth line", "Delicate", 90)

    override fun onEnable() {
        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundOpenSignEditorPacket ?: return@onEvent
            event.cancelled = true
            val lines = listOf(line1, line2, line3, line4).map { fill(it.value).take(MAX_LINE) }
            // Answered from the client thread, where vanilla sends its own.
            mc.execute {
                mc.connection?.send(ServerboundSignUpdatePacket(packet.pos, packet.isFrontText, lines[0], lines[1], lines[2], lines[3]))
            }
        }
    }

    private fun fill(text: String): String {
        val player = mc.player
        return text
            .replace("<name>", player?.gameProfile?.name ?: "")
            .replace("<date>", LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE))
            .replace("<time>", LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")))
            .replace("<coords>", if (player == null) "" else "${floor(player.x).toInt()} ${floor(player.y).toInt()} ${floor(player.z).toInt()}")
    }

    private companion object {
        /** Vanilla's per-line limit on what the server stores. */
        const val MAX_LINE = 384
    }
}
