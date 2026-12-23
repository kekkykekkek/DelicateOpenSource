package dev.delicate.util.anticheat

import dev.delicate.event.EventBus
import dev.delicate.event.events.PacketReceiveEvent
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket

/**
 * The game version the server really runs, from the vanilla data pack it names during configuration ("1.21.4" through
 * ViaVersion). Each login or proxy transfer configures anew, so it is cleared as one begins.
 */
object ServerVersion {
    /** The server's game version, or null when it has named none in this configuration. */
    @Volatile
    var game: String? = null
        private set

    fun init() {
        // Netty thread, in the connection's own order, so a configuration's packs always follow its clear.
        EventBus.on<PacketReceiveEvent> { event ->
            when (val packet = event.packet) {
                is ClientboundLoginFinishedPacket, is ClientboundStartConfigurationPacket -> game = null
                is ClientboundSelectKnownPacks -> game = packet.knownPacks().firstOrNull { it.isVanilla && it.id() == "core" }?.version()
                else -> {}
            }
        }
    }

    /**
     * Whether the server restarts the attack strength after a click that succeeds with a swing, as 26.3 does. Older
     * ones restart it only for a swing packet, so there the client's timer must not restart. An unknown version counts
     * as one that does: a missed restart costs two thirds of a hit, a needless one a recharge.
     */
    fun restartsOnClicks(): Boolean = restartsOnClicks(game)

    fun restartsOnClicks(version: String?): Boolean {
        val match = version?.let { VERSION.find(it) } ?: return true
        val major = match.groupValues[1].toIntOrNull() ?: return true
        val minor = match.groupValues[2].toIntOrNull() ?: return true
        return major > FIRST_MAJOR || (major == FIRST_MAJOR && minor >= FIRST_MINOR)
    }

    /** 26.3, the first version whose use handlers restart the attack strength. */
    private const val FIRST_MAJOR = 26
    private const val FIRST_MINOR = 3

    private val VERSION = Regex("""^(\d+)\.(\d+)""")
}
