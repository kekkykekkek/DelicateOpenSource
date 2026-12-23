package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Moves you through blocks in a single step. */
private fun clip(
    dx: Double,
    dy: Double,
    dz: Double,
): Boolean {
    val player = DelicateMod.mc.player ?: return false
    val connection = DelicateMod.mc.connection ?: return false
    val distance = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    if (distance > MAX_CLIP) return false

    // One spare, since the server may already have counted this tick's own packet.
    val packets = (ceil(distance * distance / 100.0).toInt() + 1).coerceIn(1, 5)
    repeat(packets - 1) {
        connection.send(ServerboundMovePlayerPacket.StatusOnly(player.onGround(), player.horizontalCollision))
    }
    val x = player.x + dx
    val y = player.y + dy
    val z = player.z + dz
    connection.send(ServerboundMovePlayerPacket.Pos(x, y, z, player.onGround(), player.horizontalCollision))
    player.setPos(x, y, z)
    return true
}

private const val MAX_CLIP = 22.0

class VClipCommand : Command("vclip", "Move up or down through blocks (not for Grim servers)", ".vclip <blocks>") {
    override fun execute(args: List<String>) {
        val blocks = args.getOrNull(0)?.toDoubleOrNull() ?: return error("Usage: $usage")
        if (abs(blocks) > MAX_CLIP) return error("At most ${MAX_CLIP.toInt()} blocks at a time")
        if (clip(0.0, blocks, 0.0)) chat("§7Clipped §f${"%.1f".format(blocks)} §7blocks") else error("Not in a world")
    }
}

class HClipCommand : Command("hclip", "Move forward, through a wall only if you start inside a block (not for Grim servers)", ".hclip <blocks>") {
    override fun execute(args: List<String>) {
        val blocks = args.getOrNull(0)?.toDoubleOrNull() ?: return error("Usage: $usage")
        if (abs(blocks) > MAX_CLIP) return error("At most ${MAX_CLIP.toInt()} blocks at a time")
        val player = DelicateMod.mc.player ?: return error("Not in a world")
        val yaw = Math.toRadians(player.yRot.toDouble())
        if (clip(-sin(yaw) * blocks, 0.0, cos(yaw) * blocks)) {
            chat("§7Clipped §f${"%.1f".format(blocks)} §7blocks forward")
        }
    }
}
