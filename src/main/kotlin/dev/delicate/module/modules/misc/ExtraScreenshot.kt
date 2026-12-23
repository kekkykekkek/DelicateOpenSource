package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ImageClipboard
import net.fabricmc.loader.api.FabricLoader
import java.io.File

/** Copies each screenshot you take to the clipboard as a picture, ready to paste into Discord or anything else. */
class ExtraScreenshot :
    Module(
        name = "ExtraScreenshot",
        description = "Copies each screenshot you take to the clipboard as a picture, ready to paste",
        category = Category.MISC,
    ) {
    private val deleteFile = bool("Delete File", "Remove the file from the screenshots folder once it is copied", false)
    private val notify = bool("Notify", "Say in chat when a screenshot has been copied", true)

    /** Screenshots from before this was switched on are left alone. */
    private var since = 0L
    private val seen = HashSet<String>()
    private var ticks = 0

    override fun onEnable() {
        since = System.currentTimeMillis()
        seen.clear()
        ticks = 0
        // Checked here rather than by asking ImageClipboard, which would load the desktop classes on the game's thread.
        if (System.getProperty("os.name", "").startsWith("Mac")) {
            CommandManager.chat("§5[ExtraScreenshot] §cCopying pictures is not possible on macOS")
            disable()
            return
        }

        onEvent<ClientTickEvent> {
            if (++ticks % POLL_TICKS == 0) poll()
        }
    }

    private fun poll() {
        val folder = FabricLoader.getInstance().gameDir.resolve("screenshots").toFile()
        val now = System.currentTimeMillis()
        val fresh =
            folder.listFiles { file ->
                file.isFile && file.name.endsWith(".png") && file.lastModified() >= since && file.name !in seen
            } ?: return
        for (file in fresh) {
            // The game writes the file in the background; give it a moment to finish.
            if (now - file.lastModified() < SETTLE_MS) continue
            seen.add(file.name)
            copy(file)
        }
    }

    private fun copy(file: File) {
        val delete = deleteFile.value
        val tell = notify.value
        Thread({
            val result = runCatching { ImageClipboard.copy(file) }
            if (result.isSuccess && delete) file.delete()
            mc.execute {
                val error = result.exceptionOrNull()
                when {
                    error != null -> CommandManager.chat("§5[ExtraScreenshot] §cCould not copy ${file.name}: ${error.message ?: error.javaClass.simpleName}")
                    tell -> CommandManager.chat("§5[ExtraScreenshot] §7Copied §f${file.name}§7 to the clipboard")
                }
            }
        }, "Delicate screenshot copy").apply { isDaemon = true }.start()
    }

    private companion object {
        const val POLL_TICKS = 10
        const val SETTLE_MS = 400L
    }
}
