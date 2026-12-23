package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.ui.menu.DelicateMainMenu
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.chat.Component

class ConnectCommand : Command("connect", "Join a server by address", ".connect <address>", "join") {
    override fun execute(args: List<String>) {
        val address = args.getOrNull(0) ?: return error("Usage: $usage")
        if (!ServerAddress.isValidAddress(address)) return error("§f$address§c is not a server address")
        val mc = DelicateMod.mc
        mc.execute {
            mc.connection?.connection?.disconnect(Component.literal("Switching server"))
            val data = ServerData(address, address, ServerData.Type.OTHER)
            ConnectScreen.startConnecting(DelicateMainMenu(), mc, ServerAddress.parseString(address), data, false, null)
        }
    }
}

class DisconnectCommand : Command("disconnect", "Leave the server", ".disconnect [reason]", "dc") {
    override fun execute(args: List<String>) {
        val connection = DelicateMod.mc.connection ?: return error("Not connected")
        val reason = args.joinToString(" ").ifBlank { "Disconnected" }
        connection.connection.disconnect(Component.literal(reason))
    }
}
