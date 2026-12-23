package dev.delicate.plugin.guard

import org.slf4j.LoggerFactory

/** Strike and disable state of one plugin. */
class GuardedPlugin(
    val id: String,
    private val clock: () -> Long = System::nanoTime,
    private val onDisable: (reason: String) -> Unit = {},
) {
    var disabled = false
        private set
    var disableReason: String? = null
        private set

    private val strikeTimes = ArrayDeque<Long>()
    private val _log = ArrayDeque<String>()
    val log: List<String> get() = _log.toList()

    fun strike(
        reason: String,
        fatal: Boolean = false,
    ) {
        if (disabled) return
        record(reason)
        logger.warn("Plugin {}: {}", id, reason)
        val now = clock()
        strikeTimes.addLast(now)
        while (strikeTimes.isNotEmpty() && now - strikeTimes.first() > STRIKE_WINDOW_NANOS) strikeTimes.removeFirst()
        if (fatal || strikeTimes.size >= MAX_STRIKES) disable(if (fatal) reason else "$MAX_STRIKES failures within 60 s")
    }

    fun disable(reason: String) {
        if (disabled) return
        disabled = true
        disableReason = reason
        record("disabled: $reason")
        logger.warn("Plugin {} disabled: {}", id, reason)
        onDisable(reason)
    }

    private fun record(line: String) {
        _log.addLast(line.take(300).map { if (it < ' ' || it == '§') ' ' else it }.joinToString(""))
        if (_log.size > LOG_SIZE) _log.removeFirst()
    }

    companion object {
        const val MAX_STRIKES = 3
        const val STRIKE_WINDOW_NANOS = 60_000_000_000L
        private const val LOG_SIZE = 20
        private val logger = LoggerFactory.getLogger("Delicate/PluginGuard")
    }
}
