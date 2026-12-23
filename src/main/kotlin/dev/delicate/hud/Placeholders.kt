package dev.delicate.hud

import dev.delicate.DelicateMod
import dev.delicate.util.ServerStats
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Live values for `{name}` style placeholders in user-written text. */
object Placeholders {
    private val pattern = Regex("\\{([a-z_]+)}")
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    private val values: Map<String, () -> String?> =
        linkedMapOf(
            "name" to { DelicateMod.mc.player?.name?.string },
            "fps" to { DelicateMod.mc.fps.toString() },
            "ping" to { ping()?.toString() },
            "tps" to { if (ServerStats.hasData) "%.1f".format(ServerStats.tps) else null },
            "server" to { DelicateMod.mc.currentServer?.ip ?: "singleplayer" },
            "players" to { DelicateMod.mc.connection?.onlinePlayers?.size?.toString() },
            "x" to { shown { it.x } },
            "y" to { shown { it.y } },
            "z" to { shown { it.z } },
            "nx" to { otherDimension { it.x } },
            "nz" to { otherDimension { it.z } },
            "dimension" to { dimension() },
            "biome" to { biome() },
            "speed" to { speed() },
            "health" to { DelicateMod.mc.player?.let { (it.health + it.absorptionAmount).roundToInt().toString() } },
            "food" to { DelicateMod.mc.player?.foodData?.foodLevel?.toString() },
            "totems" to { count(Items.TOTEM_OF_UNDYING) },
            "crystals" to { count(Items.END_CRYSTAL) },
            "gapples" to { count(Items.ENCHANTED_GOLDEN_APPLE) },
            "obsidian" to { count(Items.OBSIDIAN) },
            "xp" to { count(Items.EXPERIENCE_BOTTLE) },
            "time" to { LocalTime.now().format(clock) },
            "day" to { DelicateMod.mc.level?.let { (it.overworldClockTime / TICKS_PER_DAY).toString() } },
        )

    /** Every placeholder name, for a setting's description. */
    val names: String = values.keys.joinToString(" ") { "{$it}" }

    /** [text] with each known placeholder filled in; unknown ones are left as typed, and missing values read "-". */
    fun expand(text: String): String {
        if ('{' !in text) return text
        return pattern.replace(text) { match ->
            val value = values[match.groupValues[1]] ?: return@replace match.value
            value() ?: "-"
        }
    }

    private fun ping(): Int? {
        val mc = DelicateMod.mc
        val player = mc.player ?: return null
        return mc.connection?.getPlayerInfo(player.uuid)?.latency
    }

    /** A coordinate as the Coords part would show it: [HIDDEN] while Coords hides them, shifted by its fake offset, the camera's in Freecam. */
    private fun shown(axis: (Vec3) -> Double): String? {
        if (DelicateMod.mc.player == null) return null
        val pos = CoordsPrivacy.shown() ?: return HIDDEN
        return floor(axis(pos)).toInt().toString()
    }

    /** The paired coordinate in the other of the Overworld and the Nether. */
    private fun otherDimension(axis: (Vec3) -> Double): String? {
        val mc = DelicateMod.mc
        if (mc.player == null) return null
        val level = mc.level ?: return null
        val here = axis(CoordsPrivacy.shown() ?: return HIDDEN)
        return when (level.dimension()) {
            Level.NETHER -> (here * NETHER_SCALE).toInt().toString()
            Level.OVERWORLD -> (here / NETHER_SCALE).toInt().toString()
            else -> null
        }
    }

    private fun dimension(): String? = when (DelicateMod.mc.level?.dimension()) {
        null -> null
        Level.OVERWORLD -> "Overworld"
        Level.NETHER -> "Nether"
        Level.END -> "End"
        else -> DelicateMod.mc.level?.dimension()?.identifier()?.path
    }

    private fun biome(): String? {
        val mc = DelicateMod.mc
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        return level.getBiome(player.blockPosition()).unwrapKey().map { key ->
            key.identifier().path.split('_').joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
        }.orElse(null)
    }

    private fun speed(): String? {
        val player = DelicateMod.mc.player ?: return null
        val dx = player.x - player.xo
        val dz = player.z - player.zo
        return "%.1f".format(sqrt(dx * dx + dz * dz) * TICKS_PER_SECOND)
    }

    private fun count(item: Item): String? {
        val player = DelicateMod.mc.player ?: return null
        var total = 0
        for (stack in player.inventory.nonEquipmentItems) if (stack.`is`(item)) total += stack.count
        if (player.offhandItem.`is`(item)) total += player.offhandItem.count
        return total.toString()
    }

    /** What a coordinate placeholder reads while the Coords part hides them. */
    private const val HIDDEN = "?"
    private const val NETHER_SCALE = 8.0
    private const val TICKS_PER_SECOND = 20.0
    private const val TICKS_PER_DAY = 24000L
}
