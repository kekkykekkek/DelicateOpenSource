package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import net.minecraft.util.Mth

/** Points you along an exact heading. */
class YawCommand : Command("yaw", "Face an exact yaw, or a compass direction", ".yaw <degrees|n|e|s|w|ne|nw|se|sw>") {
    override val subcommands = listOf("n", "ne", "e", "se", "s", "sw", "w", "nw")

    override fun execute(args: List<String>) {
        val player = DelicateMod.mc.player ?: return error("Not in a world")
        val token = args.getOrNull(0)?.lowercase() ?: return chat("§7Yaw §f${"%.1f".format(Mth.wrapDegrees(player.yRot))}")
        val target = HEADINGS[token] ?: token.toFloatOrNull() ?: return error("Usage: $usage")
        val next = player.yRot + Mth.wrapDegrees(target - player.yRot)
        player.yRot = next
        player.yHeadRot = next
        player.yRotO = next
        chat("§7Yaw set to §f${"%.1f".format(Mth.wrapDegrees(next))}")
    }

    private companion object {
        val HEADINGS =
            mapOf(
                "s" to 0f,
                "south" to 0f,
                "sw" to 45f,
                "w" to 90f,
                "west" to 90f,
                "nw" to 135f,
                "n" to 180f,
                "north" to 180f,
                "ne" to -135f,
                "e" to -90f,
                "east" to -90f,
                "se" to -45f,
            )
    }
}

class PitchCommand : Command("pitch", "Look at an exact pitch", ".pitch <degrees>") {
    override fun execute(args: List<String>) {
        val player = DelicateMod.mc.player ?: return error("Not in a world")
        val value = args.getOrNull(0)?.toFloatOrNull() ?: return chat("§7Pitch §f${"%.1f".format(player.xRot)}")
        val next = value.coerceIn(-90f, 90f)
        player.xRot = next
        player.xRotO = next
        chat("§7Pitch set to §f${"%.1f".format(next)}")
    }
}
