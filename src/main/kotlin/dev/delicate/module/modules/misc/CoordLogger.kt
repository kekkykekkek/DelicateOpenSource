package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.ConnectionDisconnectEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.fabricmc.loader.api.FabricLoader
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.floor

/** Writes down where you were when you died or left. */
class CoordLogger :
    Module(
        name = "CoordLogger",
        description = "Logs your coordinates when you die or disconnect",
        category = Category.MISC,
    ) {
    private val deaths = bool("Deaths", "Log where you die", true)
    private val disconnects = bool("Disconnects", "Log where you were when you left or were kicked", true)
    private val chat = bool("Chat", "Also say the coordinates in chat on death", true)
    private val clipboard = bool("Clipboard", "Copy the coordinates of a death to the clipboard", false)

    private var wasDead = false
    private var lastServer = "singleplayer"
    private var lastDimension = ""
    private var lastX = 0
    private var lastY = 0
    private var lastZ = 0
    private var hasPosition = false

    override fun onEnable() {
        wasDead = false
        hasPosition = false

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            val dead = player.isDeadOrDying
            if (!dead) {
                lastX = floor(player.x).toInt()
                lastY = floor(player.y).toInt()
                lastZ = floor(player.z).toInt()
                lastDimension = level.dimension().identifier().toString()
                lastServer = event.mc.currentServer?.ip ?: "singleplayer"
                hasPosition = true
            } else if (!wasDead && deaths.value) {
                val here = "$lastX $lastY $lastZ"
                log("death", here)
                if (chat.value) CommandManager.chat("§cDied at §f$here §7(${dimensionName(lastDimension)})")
                if (clipboard.value) event.mc.keyboardHandler.clipboard = here
                lastDeath = "$here (${dimensionName(lastDimension)}, $lastServer)"
            }
            wasDead = dead
        }

        onEvent<ConnectionDisconnectEvent> {
            if (disconnects.value && hasPosition) log("disconnect", "$lastX $lastY $lastZ")
            hasPosition = false
        }
    }

    private fun log(
        kind: String,
        coords: String,
    ) {
        val line = "${LocalDateTime.now().format(STAMP)}  $kind  $lastServer  $lastDimension  $coords\n"
        val _ = runCatching {
            FILE.parentFile?.mkdirs()
            FILE.appendText(line)
        }
    }

    private fun dimensionName(id: String) = when (id) {
        "minecraft:the_nether" -> "Nether"
        "minecraft:the_end" -> "End"
        "minecraft:overworld" -> "Overworld"
        else -> id
    }

    companion object {
        private val FILE: File = FabricLoader.getInstance().configDir.resolve("delicate/coords.log").toFile()
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        /** The last death this session, for the deathcoords command. */
        var lastDeath: String? = null
            private set
    }
}
