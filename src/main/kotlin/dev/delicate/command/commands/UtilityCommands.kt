package dev.delicate.command.commands

import com.mojang.blaze3d.Blaze3D
import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Tooltips
import net.fabricmc.loader.api.FabricLoader
import java.net.URI

class ClearCommand : Command("clear", "Clear the chat box", ".clear") {
    override fun execute(args: List<String>) {
        // false keeps the sent-message history, so the up arrow still works.
        DelicateMod.mc.gui.chat.clearMessages(false)
    }
}

class FolderCommand : Command("folder", "Open Delicate's config folder", ".folder", "openfolder") {
    override fun execute(args: List<String>) {
        val dir = FabricLoader.getInstance().configDir.resolve("delicate")
        dir.toFile().mkdirs()
        net.minecraft.util.Util.getPlatform().openPath(dir)
    }
}

class NameMcCommand : Command("namemc", "Open a player's NameMC page in your browser", ".namemc <player>") {
    override fun execute(args: List<String>) {
        val name = args.getOrNull(0) ?: return error("Usage: $usage")
        if (!name.matches(Regex("[A-Za-z0-9_]{1,16}"))) return error("§f$name§c is not a Minecraft name")
        net.minecraft.util.Util.getPlatform().openUri(URI("https://namemc.com/profile/$name"))
    }
}

/** Sends a line to chat exactly as written, so a message can start with the prefix. */
class SayCommand : Command("say", "Send a chat message as written, prefix and all", ".say <message>") {
    override fun execute(args: List<String>) {
        val text = args.joinToString(" ")
        if (text.isBlank()) return error("Usage: $usage")
        val connection = DelicateMod.mc.connection ?: return error("Not connected")
        if (text.startsWith("/")) connection.sendCommand(text.drop(1)) else connection.sendChat(text)
    }
}

/** Opens the preview of the shulker box or ender chest in your hand. */
class PeekCommand : Command("peek", "Preview the shulker or ender chest you are holding", ".peek") {
    override fun execute(args: List<String>) {
        val tooltips = ModuleManager.get<Tooltips>() ?: return
        val mc = DelicateMod.mc
        mc.execute { if (!tooltips.peekHeld()) error("Hold a shulker box, or an ender chest you have opened this session") }
    }
}
