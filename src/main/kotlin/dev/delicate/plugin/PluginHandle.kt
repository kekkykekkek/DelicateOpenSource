package dev.delicate.plugin

import org.slf4j.LoggerFactory

/** Everything one loaded plugin registered, undone on unload. */
class PluginHandle(
    val id: String,
) {
    private val cleanups = ArrayList<() -> Unit>()

    var closed = false
        private set

    fun onClose(action: () -> Unit) {
        cleanups += action
    }

    fun close() {
        closed = true
        for (action in cleanups.asReversed()) {
            try {
                action()
            } catch (e: Exception) {
                logger.error("Cleanup for plugin {} failed", id, e)
            }
        }
        cleanups.clear()
    }

    private companion object {
        val logger = LoggerFactory.getLogger("Delicate/Plugins")
    }
}
