package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.plugin.api.PluginChat
import org.slf4j.LoggerFactory

class ChatImpl(
    private val id: String,
) : PluginChat {
    private var lastSend = Long.MIN_VALUE

    override fun send(message: String) {
        val text = message.trim()
        require(text.isNotEmpty() && text.length <= 256) { "messages are 1-256 characters" }
        require(text.none { it < ' ' || it == '\u007f' || it == '§' }) { "no control or formatting characters" }
        // - Delicate's own commands stay the user's
        require(!text.startsWith(CommandManager.PREFIX)) { "plugins cannot run Delicate commands" }
        val now = System.nanoTime()
        check(lastSend == Long.MIN_VALUE || now - lastSend >= 1_000_000_000L) { "at most one message a second" }
        val connection = DelicateMod.mc.connection ?: return
        lastSend = now
        logger.info("Plugin {} sent: {}", id, text)
        if (text.startsWith("/")) connection.sendCommand(text.substring(1)) else connection.sendChat(text)
    }

    private companion object {
        val logger = LoggerFactory.getLogger("Delicate/Plugins")
    }
}
