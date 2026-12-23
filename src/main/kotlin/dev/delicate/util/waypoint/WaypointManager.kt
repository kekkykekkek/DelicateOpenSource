package dev.delicate.util.waypoint

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A marked position. */
data class Waypoint(
    var name: String,
    var x: Int,
    var y: Int,
    var z: Int,
    var dimension: String,
    var color: Int = DEFAULT_COLOR,
    var visible: Boolean = true,
    /** Placed automatically where the player died, and cleaned up when they return. */
    var death: Boolean = false,
    val created: Long = System.currentTimeMillis(),
) {
    fun center(): Vec3 = Vec3(x + 0.5, y.toDouble(), z + 0.5)

    fun pos(): BlockPos = BlockPos(x, y, z)

    companion object {
        const val DEFAULT_COLOR = 0x7744FF
    }
}

/** Every waypoint, kept per server and written to `config/delicate/waypoints.json`. */
object WaypointManager {
    const val OVERWORLD = "minecraft:overworld"
    const val NETHER = "minecraft:the_nether"
    const val END = "minecraft:the_end"

    /** Blocks in the Overworld per block in the Nether. */
    private const val NETHER_RATIO = 8.0

    private val gson = GsonBuilder().setPrettyPrinting().create()

    /** Its own folder, beside the stash list. */
    private val file: File =
        FabricLoader
            .getInstance()
            .configDir
            .resolve("delicate")
            .resolve("waypoints")
            .resolve("waypoints.json")
            .toFile()

    private val byServer = LinkedHashMap<String, MutableList<Waypoint>>()

    /** Set only after a complete, successful parse; [save] refuses to write until then. */
    private var loaded = false

    /** The file exists but could not be parsed. Remembered so a broken file is not re-read on every call. */
    private var loadFailed = false

    private val mc get() = Minecraft.getInstance()

    /** The key the current world's waypoints are stored under: a server's address, or a singleplayer world's name. */
    fun serverKey(): String {
        mc.currentServer?.ip?.takeIf { it.isNotBlank() }?.let { return it.lowercase() }
        mc.singleplayerServer?.worldData?.levelName?.let { return "sp:$it" }
        return "unknown"
    }

    /** [serverKey] as the player knows it: the address, or the world's own name. */
    fun placeName(): String = serverKey().removePrefix("sp:")

    /** The level the player is in, as stored on a waypoint. */
    fun dimension(): String = mc.level?.dimension()?.identifier()?.toString() ?: OVERWORLD

    fun all(): List<Waypoint> = ensureLoaded()[serverKey()]?.toList() ?: emptyList()

    /** Waypoints of the current server, nearest first from [origin]. */
    fun sorted(origin: Vec3): List<Waypoint> = all().sortedBy { it.center().distanceToSqr(origin) }

    fun find(name: String): Waypoint? = all().firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun add(
        name: String,
        pos: BlockPos,
        dimension: String = dimension(),
        color: Int = Waypoint.DEFAULT_COLOR,
        death: Boolean = false,
    ): Waypoint {
        val waypoint = Waypoint(name, pos.x, pos.y, pos.z, dimension, color, death = death)
        val list = ensureLoaded().getOrPut(serverKey()) { mutableListOf() }

        list.removeIf { it.name.equals(name, ignoreCase = true) }
        list.add(waypoint)
        save()
        return waypoint
    }

    fun remove(waypoint: Waypoint): Boolean {
        val removed = ensureLoaded()[serverKey()]?.remove(waypoint) ?: false
        if (removed) save()
        return removed
    }

    fun removeAll(predicate: (Waypoint) -> Boolean): Int {
        val list = ensureLoaded()[serverKey()] ?: return 0
        val before = list.size
        list.removeIf(predicate)
        if (list.size != before) save()
        return before - list.size
    }

    /**
     * Swaps the current server's waypoints matching [predicate] for [added] in one write. Writes nothing when they are
     * already the same. Returns how many were removed.
     */
    fun replace(
        predicate: (Waypoint) -> Boolean,
        added: List<Waypoint>,
    ): Int {
        val list = ensureLoaded().getOrPut(serverKey()) { mutableListOf() }
        val before = list.filter(predicate)
        val same = { a: Waypoint, b: Waypoint ->
            a.name.equals(b.name, ignoreCase = true) && a.x == b.x && a.y == b.y && a.z == b.z && a.dimension == b.dimension && a.color == b.color
        }
        if (before.size == added.size && added.all { wanted -> before.any { same(it, wanted) } }) return 0

        list.removeIf(predicate)
        for (waypoint in added) {
            list.removeIf { it.name.equals(waypoint.name, ignoreCase = true) }
            list.add(waypoint)
        }
        save()
        return before.size
    }

    /** Persists a change made in place, such as a rename or a colour. */
    fun touch() = save()

    /**
     * Where [waypoint] should be drawn for someone standing in [viewer], or null when it belongs to
     * a world they cannot see it from.
     */
    fun renderPos(
        waypoint: Waypoint,
        viewer: String,
        opposite: Boolean,
    ): Vec3? {
        if (waypoint.dimension == viewer) return waypoint.center()
        if (!opposite) return null

        return when {
            waypoint.dimension == OVERWORLD && viewer == NETHER ->
                Vec3(waypoint.x / NETHER_RATIO, waypoint.y.toDouble(), waypoint.z / NETHER_RATIO)

            waypoint.dimension == NETHER && viewer == OVERWORLD ->
                Vec3(waypoint.x * NETHER_RATIO, waypoint.y.toDouble(), waypoint.z * NETHER_RATIO)

            else -> null
        }
    }

    /** "Overworld", "Nether", "End", or the raw id for anything modded. */
    fun dimensionName(id: String): String = when (id) {
        OVERWORLD -> "Overworld"
        NETHER -> "Nether"
        END -> "End"
        else -> id.substringAfter(':').replace('_', ' ')
    }

    private fun ensureLoaded(): LinkedHashMap<String, MutableList<Waypoint>> {
        if (loaded || loadFailed) return byServer

        if (!file.exists()) {
            loaded = true
            return byServer
        }

        runCatching {
            val parsed = LinkedHashMap<String, MutableList<Waypoint>>()
            val text = file.readText()

            if (text.isNotBlank()) {
                val root = JsonParser.parseString(text)
                if (!root.isJsonObject) error("root is not a JSON object")

                root.asJsonObject.entrySet().forEach { (server, element) ->
                    val list = mutableListOf<Waypoint>()
                    element.asJsonArray.forEach { entry ->
                        gson.fromJson(entry, Waypoint::class.java)?.let { list.add(it) }
                    }
                    parsed[server] = list
                }
            }

            byServer.clear()
            byServer.putAll(parsed)
            loaded = true
        }.onFailure {
            loadFailed = true
            DelicateMod.logger.error(
                "[Waypoints] could not read ${file.name}, waypoints will not be saved until it is fixed or removed",
                it,
            )
        }

        return byServer
    }

    private fun save() {
        if (!loaded) {
            DelicateMod.logger.warn("[Waypoints] not writing ${file.name}: it could not be read and would be overwritten")
            return
        }

        runCatching {
            val root = JsonObject()
            byServer.forEach { (server, list) ->
                if (list.isNotEmpty()) root.add(server, gson.toJsonTree(list))
            }

            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(root))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            DelicateMod.logger.error("[Waypoints] could not write ${file.name}", it)
        }
    }
}
