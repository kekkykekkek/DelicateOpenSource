package dev.delicate.command.commands

import com.mojang.blaze3d.Blaze3D
import dev.delicate.command.Command
import java.net.URI

class DiscordCommand : Command("discord", "Join the Delicate Discord", ".discord") {
    override fun execute(args: List<String>) {
        val invite = "https://discord.gg/9jJ4WQMMdU"
        net.minecraft.util.Util.getPlatform().openUri(URI(invite))
        chat("§aOpening Discord invite...")
    }
}
