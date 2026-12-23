package dev.delicate.command.commands

import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.util.BaritoneBridge
import dev.delicate.util.waypoint.Waypoint
import dev.delicate.util.waypoint.WaypointManager
import net.minecraft.core.BlockPos
import kotlin.math.roundToInt

class WaypointCommand :
    Command(
        "waypoint",
        "Save, list and path to positions",
        ".waypoint <add|del|list|goto|show|hide|color|clear> [name] [x y z]",
        "wp",
    ) {
    override val subcommands = listOf("add", "del", "list", "goto", "show", "hide", "color", "clear")

    override fun suggest(args: List<String>): List<String> {
        if (args.size != 2) return super.suggest(args)
        return when (args[0].lowercase()) {
            "del", "delete", "remove", "rm", "goto", "g", "show", "hide", "color", "colour" -> WaypointManager.all().map { it.name }
            else -> emptyList()
        }
    }

    override fun execute(args: List<String>) {
        when (args.firstOrNull()?.lowercase() ?: "list") {
            "list", "l" -> list()
            "add", "set", "a" -> add(args.drop(1))
            "del", "delete", "remove", "rm" -> delete(args.drop(1))
            "goto", "g" -> goto(args.drop(1))
            "show" -> setVisible(args.drop(1), true)
            "hide" -> setVisible(args.drop(1), false)
            "color", "colour" -> recolor(args.drop(1))
            "clear" -> clear()
            else -> error("Unknown action — use §fadd§c, §fdel§c, §flist§c, §fgoto§c, §fshow§c, §fhide§c, §fcolor§c or §fclear")
        }
    }

    private fun list() {
        val player = DelicateMod.mc.player
        val waypoints = player?.let { WaypointManager.sorted(it.position()) } ?: WaypointManager.all()

        if (waypoints.isEmpty()) {
            chat("§7No waypoints on §f${WaypointManager.placeName()}§7. Add one with §f.wp add <name>")
            return
        }

        chat("§5Waypoints §7on ${WaypointManager.placeName()} §8(${waypoints.size})")
        waypoints.forEach { waypoint ->
            val distance =
                player?.let { " §8${it.position().distanceTo(waypoint.center()).roundToInt()}m" } ?: ""
            val dimension = WaypointManager.dimensionName(waypoint.dimension)
            val state = if (waypoint.visible) "§a●" else "§8●"
            chat(" $state §f${waypoint.name} §7${waypoint.x}, ${waypoint.y}, ${waypoint.z} §8$dimension$distance")
        }
    }

    private fun add(args: List<String>) {
        val name = args.firstOrNull() ?: return error("Usage: .wp add <name> [x y z]")
        val player = DelicateMod.mc.player ?: return error("Join a world first")

        val pos =
            if (args.size >= 4) {
                val x = args[1].toIntOrNull()
                val y = args[2].toIntOrNull()
                val z = args[3].toIntOrNull()
                if (x == null || y == null || z == null) return error("Coordinates must be whole numbers")
                BlockPos(x, y, z)
            } else {
                player.blockPosition()
            }

        val existing = WaypointManager.find(name) != null
        val waypoint = WaypointManager.add(name, pos)
        val verb = if (existing) "moved" else "saved"
        chat("§5$verb §f${waypoint.name} §7at §f${pos.x}, ${pos.y}, ${pos.z} §7in ${WaypointManager.dimensionName(waypoint.dimension)}")
    }

    private fun delete(args: List<String>) {
        val waypoint = resolve(args) ?: return
        WaypointManager.remove(waypoint)
        chat("§5deleted §f${waypoint.name}")
    }

    private fun goto(args: List<String>) {
        val waypoint = resolve(args) ?: return
        if (!BaritoneBridge.isAvailable) return error("Baritone is not installed")

        val viewer = WaypointManager.dimension()
        val target = WaypointManager.renderPos(waypoint, viewer, true)
            ?: return error("§f${waypoint.name}§c is in the ${WaypointManager.dimensionName(waypoint.dimension)}")

        val x = target.x.roundToInt()
        val z = target.z.roundToInt()
        if (BaritoneBridge.execute("goto $x ${waypoint.y} $z")) {
            chat("§5pathing to §f${waypoint.name} §7($x, ${waypoint.y}, $z)")
        } else {
            error("Baritone rejected the path")
        }
    }

    private fun setVisible(
        args: List<String>,
        visible: Boolean,
    ) {
        val waypoint = resolve(args) ?: return
        waypoint.visible = visible
        WaypointManager.touch()
        chat("§f${waypoint.name} §7is now ${if (visible) "§ashown" else "§8hidden"}")
    }

    private fun recolor(args: List<String>) {
        val waypoint = resolve(args) ?: return
        val hex = args.getOrNull(1) ?: return error("Usage: .wp color <name> <rrggbb>")

        val rgb = hex.removePrefix("#").toIntOrNull(16)
        if (rgb == null || rgb !in 0..0xFFFFFF) return error("§f$hex§c is not a colour like §fff8800")

        waypoint.color = rgb
        WaypointManager.touch()
        chat("§f${waypoint.name} §7is now §f#${"%06X".format(rgb)}")
    }

    private fun clear() {
        val removed = WaypointManager.removeAll { true }
        if (removed == 0) chat("§7Nothing to clear") else chat("§5cleared §f$removed §7waypoints")
    }

    /** The waypoint the first argument names, reporting the two ways that can fail. */
    private fun resolve(args: List<String>): Waypoint? {
        val name = args.firstOrNull()
        if (name == null) {
            error("Name the waypoint — see §f.wp list")
            return null
        }

        val waypoint = WaypointManager.find(name)
        if (waypoint == null) error("No waypoint called §f$name")
        return waypoint
    }
}
