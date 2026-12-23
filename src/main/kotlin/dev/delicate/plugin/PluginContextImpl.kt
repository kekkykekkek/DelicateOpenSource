package dev.delicate.plugin

import dev.delicate.plugin.api.PluginChat
import dev.delicate.plugin.api.PluginCommands
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginEvents
import dev.delicate.plugin.api.PluginLog
import dev.delicate.plugin.api.PluginModules
import dev.delicate.plugin.api.PluginNet
import dev.delicate.plugin.api.PluginPackets
import dev.delicate.plugin.api.PluginPlayer
import dev.delicate.plugin.api.PluginStorage
import dev.delicate.plugin.api.PluginWorld
import dev.delicate.plugin.guard.Budget
import dev.delicate.plugin.guard.GuardedPlugin
import dev.delicate.plugin.guard.PluginGuard
import dev.delicate.plugin.impl.ChatImpl
import dev.delicate.plugin.impl.CommandsImpl
import dev.delicate.plugin.impl.EventsImpl
import dev.delicate.plugin.impl.ModulesImpl
import dev.delicate.plugin.impl.NetImpl
import dev.delicate.plugin.impl.PacketsImpl
import dev.delicate.plugin.impl.PlayerImpl
import dev.delicate.plugin.impl.StorageImpl
import dev.delicate.plugin.impl.WorldImpl
import java.io.File

enum class LogLevel { INFO, WARN, ERROR }

class PluginContextImpl(
    override val id: String,
    val handle: PluginHandle,
    sink: (id: String, level: LogLevel, message: String) -> Unit,
    private val guard: GuardedPlugin? = null,
    private val granted: Set<PluginPermission> = emptySet(),
    private val dataDir: File? = null,
    private val netHosts: List<String> = emptyList(),
    clock: () -> Long = System::nanoTime,
) : PluginContext {
    override val log: PluginLog = RateLimitedLog(id, sink, clock)

    private var modulesImpl: ModulesImpl? = null
    private var commandsImpl: CommandsImpl? = null
    private var storageImpl: StorageImpl? = null
    private var eventsImpl: EventsImpl? = null
    private var worldImpl: WorldImpl? = null
    private var playerImpl: PlayerImpl? = null
    private var packetsImpl: PacketsImpl? = null
    private var chatImpl: ChatImpl? = null
    private var netImpl: NetImpl? = null

    override val events: PluginEvents
        get() = eventsImpl ?: EventsImpl(this).also { eventsImpl = it }

    override val world: PluginWorld
        get() {
            need(PluginPermission.WORLD_READ)
            return worldImpl ?: WorldImpl().also { worldImpl = it }
        }

    override val player: PluginPlayer
        get() {
            need(PluginPermission.PLAYER_CONTROL)
            return playerImpl ?: PlayerImpl(this).also { playerImpl = it }
        }

    override val packets: PluginPackets
        get() {
            need(PluginPermission.PACKETS_MODIFY)
            return packetsImpl ?: PacketsImpl().also { packetsImpl = it }
        }

    override val chat: PluginChat
        get() {
            need(PluginPermission.CHAT_SEND)
            return chatImpl ?: ChatImpl(id).also { chatImpl = it }
        }

    override val net: PluginNet
        get() {
            need(PluginPermission.NET)
            return netImpl ?: NetImpl(this, netHosts).also { netImpl = it }
        }

    fun has(permission: PluginPermission) = permission in granted

    override val modules: PluginModules
        get() {
            need(PluginPermission.MODULES)
            return modulesImpl ?: ModulesImpl(this).also { modulesImpl = it }
        }

    override val commands: PluginCommands
        get() {
            need(PluginPermission.COMMANDS)
            return commandsImpl ?: CommandsImpl(this).also { commandsImpl = it }
        }

    override val storage: PluginStorage
        get() {
            need(PluginPermission.STORAGE)
            storageImpl?.let { return it }
            val dir = dataDir ?: error("no storage here")
            return StorageImpl(File(dir, "$id.json")).also {
                storageImpl = it
                handle.onClose { it.flush() }
            }
        }

    /** Runs plugin code under this plugin's guard. */
    fun <T> call(
        budget: Budget,
        block: () -> T,
    ): T? = guard?.let { PluginGuard.call(it, budget, block) }

    /** Once a tick, from the host. */
    fun tick() {
        storageImpl?.flushIfDue()
    }

    fun need(permission: PluginPermission) {
        if (permission !in granted) throw SecurityException("needs permission \"${permission.id}\"")
    }
}

/** - 20 lines a second, sanitized, then silence */
private class RateLimitedLog(
    private val id: String,
    private val sink: (String, LogLevel, String) -> Unit,
    private val clock: () -> Long,
) : PluginLog {
    private var windowStart = Long.MIN_VALUE
    private var count = 0

    override fun info(message: String) = write(LogLevel.INFO, message)

    override fun warn(message: String) = write(LogLevel.WARN, message)

    override fun error(message: String) = write(LogLevel.ERROR, message)

    private fun write(
        level: LogLevel,
        message: String,
    ) {
        val now = clock()
        if (windowStart == Long.MIN_VALUE || now - windowStart >= 1_000_000_000L) {
            windowStart = now
            count = 0
        }
        count++
        if (count == LIMIT + 1) sink(id, LogLevel.WARN, "too many log lines, dropping the rest of this second")
        if (count > LIMIT) return
        sink(id, level, sanitize(message))
    }

    companion object {
        const val LIMIT = 20
        const val MAX_LENGTH = 500

        fun sanitize(text: String): String = text
            .take(MAX_LENGTH)
            .map { if (it < ' ' || it == '\u007f' || it == '§') ' ' else it }
            .joinToString("")
    }
}
