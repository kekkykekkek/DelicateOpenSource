package dev.delicate.command.commands

import com.mojang.blaze3d.platform.NativeImage
import dev.delicate.DelicateMod
import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.command.Suggest
import dev.delicate.event.EventBus
import dev.delicate.event.events.TickEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.projectile.EyeOfEnder
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.MapItem
import net.minecraft.world.level.material.MapColor
import net.minecraft.world.phys.Vec3
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class SpectateCommand : Command("spectate", "Watch the game from another player's eyes, client-side", ".spectate <player|off>", "view") {
    override fun suggest(args: List<String>) = if (args.size == 1) listOf("off") + Suggest.players() else emptyList()

    override fun execute(args: List<String>) {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        val name = args.firstOrNull()
        if (name == null || name.equals("off", ignoreCase = true)) {
            mc.setCameraEntity(player)
            chat("§7Back to your own view")
            return
        }
        val target = mc.level?.players()?.firstOrNull { it.name.string.equals(name, ignoreCase = true) } ?: return error("§f$name §cis not in render distance")
        mc.setCameraEntity(target)
        chat("§aWatching §f${target.name.string}§a, §f.spectate off§a to stop")
    }
}

class SaveMapCommand : Command("savemap", "Save the held map as a PNG image", ".savemap [scale 1-8]", "mapsave") {
    override fun execute(args: List<String>) {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        val level = mc.level ?: return
        val scale = args.firstOrNull()?.let { it.toIntOrNull() ?: return error("§f$it §cis not a scale") } ?: 1
        if (scale !in 1..MAX_SCALE) return error("Scale goes from 1 to $MAX_SCALE")
        val stack = listOf(player.mainHandItem, player.offhandItem).firstOrNull { it.`is`(Items.FILLED_MAP) } ?: return error("Hold a filled map")
        val data = MapItem.getSavedData(stack, level) ?: return error("This map has not loaded yet")
        val id = stack.get(DataComponents.MAP_ID)?.id ?: 0

        val image = NativeImage(MAP_SIZE * scale, MAP_SIZE * scale, true)
        image.use {
            for (y in 0 until MAP_SIZE) {
                for (x in 0 until MAP_SIZE) {
                    val argb = MapColor.getColorFromPackedId(data.colors[x + y * MAP_SIZE].toInt() and BYTE_MASK)
                    for (dy in 0 until scale) for (dx in 0 until scale) image.setPixel(x * scale + dx, y * scale + dy, argb)
                }
            }
            val folder = File(mc.gameDirectory, "screenshots/maps").apply { mkdirs() }
            val file = File(folder, "map_${id}_${LocalDateTime.now().format(STAMP)}.png")
            runCatching { image.writeToFile(file) }
                .onSuccess { chat("§aSaved map §f#$id §ato §f${file.name}") }
                .onFailure { error("Could not save the map: ${it.message}") }
        }
    }

    private companion object {
        const val MAP_SIZE = 128
        const val MAX_SCALE = 8
        const val BYTE_MASK = 0xFF
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }
}

class LocateCommand : Command("locate", "Find a stronghold from two eye of ender throws, or read where a held map or lodestone compass points", ".locate <stronghold|map|lodestone|cancel>") {
    override val subcommands = listOf("stronghold", "map", "lodestone", "cancel")

    override fun execute(args: List<String>) {
        val player = DelicateMod.mc.player ?: return
        when (args.firstOrNull()?.lowercase()) {
            "stronghold", "eye" -> EyeTriangulation.start()
            "cancel", "stop" -> EyeTriangulation.stop("§7Stopped watching for eyes of ender")
            "map" -> fromMap(listOf(player.mainHandItem, player.offhandItem).firstOrNull { it.has(DataComponents.MAP_DECORATIONS) })
            "lodestone", "compass" -> fromCompass(listOf(player.mainHandItem, player.offhandItem).firstOrNull { it.has(DataComponents.LODESTONE_TRACKER) })
            else -> error("Usage: $usage")
        }
    }

    private fun fromMap(stack: ItemStack?) {
        val decorations = stack?.get(DataComponents.MAP_DECORATIONS)?.decorations()
        if (decorations.isNullOrEmpty()) return error("Hold an explorer or treasure map")
        for (entry in decorations.values) {
            val kind = entry.type().unwrapKey().map { it.identifier().path.replace('_', ' ') }.orElse("marker")
            chat("§d$kind §7at §f${entry.x().roundToInt()}, ${entry.z().roundToInt()}")
        }
    }

    private fun fromCompass(stack: ItemStack?) {
        val target = stack?.get(DataComponents.LODESTONE_TRACKER)?.target()?.orElse(null) ?: return error("Hold a lodestone compass that points somewhere")
        val pos = target.pos()
        chat("§dLodestone §7at §f${pos.x}, ${pos.y}, ${pos.z} §7in §f${target.dimension().identifier().path}")
    }
}

/** Two eye of ender flights from different spots cross where the stronghold is. */
private object EyeTriangulation {
    private class Flight(
        val id: Int,
        val start: Vec3,
        var ticks: Int = 0,
    )

    private val lines = ArrayList<Pair<Vec3, Vec3>>()
    private val seen = HashSet<Int>()
    private var flight: Flight? = null
    private var active = false

    fun start() {
        if (!active) EventBus.on<TickEvent>(this) { tick() }
        active = true
        lines.clear()
        seen.clear()
        flight = null
        CommandManager.chat("§7Throw an eye of ender, walk a few hundred blocks to the side, then throw another")
    }

    fun stop(message: String) {
        if (active) EventBus.unsubscribeAll(this)
        active = false
        flight = null
        CommandManager.chat(message)
    }

    private fun tick() {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        val level = mc.level ?: return stop("§7Stopped watching for eyes of ender")
        val current = flight
        if (current == null) {
            val eye = level.getEntitiesOfClass(EyeOfEnder::class.java, player.boundingBox.inflate(SPAWN_RADIUS)).firstOrNull { it.id !in seen } ?: return
            seen.add(eye.id)
            flight = Flight(eye.id, eye.position())
            return
        }
        val eye = level.getEntity(current.id) as? EyeOfEnder
        current.ticks++
        if (eye == null || current.ticks < TRACK_TICKS) {
            if (eye == null) flight = null
            return
        }
        flight = null
        val direction = eye.position().subtract(current.start).multiply(1.0, 0.0, 1.0)
        if (direction.length() < MIN_TRAVEL) return
        lines.add(current.start to direction.normalize())
        if (lines.size == 1) {
            CommandManager.chat("§7First throw logged. Move sideways from its line and throw again")
            return
        }
        solve()
    }

    private fun solve() {
        val (p1, d1) = lines[lines.size - 2]
        val (p2, d2) = lines[lines.size - 1]
        val cross = d1.x * d2.z - d1.z * d2.x
        if (abs(cross) < MIN_ANGLE) {
            lines.removeAt(lines.size - 1)
            CommandManager.chat("§eThe two throws point the same way; move further to the side and throw again")
            return
        }
        val t = ((p2.x - p1.x) * d2.z - (p2.z - p1.z) * d2.x) / cross
        if (t < 0) {
            lines.removeAt(lines.size - 1)
            CommandManager.chat("§eThe throws cross behind you; throw again from another spot")
            return
        }
        val x = p1.x + d1.x * t
        val z = p1.z + d1.z * t
        val player = DelicateMod.mc.player
        val away = player?.let { sqrt((it.x - x) * (it.x - x) + (it.z - z) * (it.z - z)).roundToInt() }
        stop("§aStronghold near §f${x.roundToInt()}, ${z.roundToInt()}${away?.let { " §7($it blocks away, nether ${(x / NETHER_SCALE).roundToInt()}, ${(z / NETHER_SCALE).roundToInt()})" } ?: ""}")
    }

    private const val SPAWN_RADIUS = 3.0
    private const val TRACK_TICKS = 12
    private const val MIN_TRAVEL = 0.5
    private const val MIN_ANGLE = 0.05
    private const val NETHER_SCALE = 8.0
}
