package dev.delicate.util.world.basefinder

import com.google.gson.GsonBuilder
import dev.delicate.DelicateMod
import dev.delicate.util.world.ServerStorage
import java.io.File

/** One server's saved bases, as `config/delicate/basefinder/<server>/bases.json` holds them. Gson fills it by reflection. */
class SavedBases(
    var version: Int = 1,
    var server: String = "",
    var nextId: Int = 1,
    var bases: MutableList<SavedArea> = ArrayList(),
    /** Spawners and trial spawners you went near, as BlockPos longs, so you never count your own visit as a player's. */
    var nearSpawners: LongArray = LongArray(0),
)

class SavedArea(
    var id: Int = 0,
    var dimension: String = "",
    var announcedAt: Long = 0L,
    var peakScore: Int = 0,
    var waypoint: String = "",
    var chunks: MutableList<SavedChunk> = ArrayList(),
)

class SavedChunk(
    var x: Int = 0,
    var z: Int = 0,
    var blocks: MutableMap<String, Int> = LinkedHashMap(),
    var blocksProof: MutableMap<String, Int> = LinkedHashMap(),
    var entities: MutableMap<String, Int> = LinkedHashMap(),
    var entitiesProof: MutableMap<String, Int> = LinkedHashMap(),
    var blockBox: IntArray = IntArray(0),
    var entityBox: IntArray = IntArray(0),
    var firstSeen: Long = 0L,
    var lastSeen: Long = 0L,
)

/**
 * Reads and writes the bases found on each server. Only announced bases are saved; candidates are rebuilt from what the
 * server sends. Writes go through [ServerStorage].
 */
object BaseStore {
    const val KIND = "basefinder"
    private const val FILE = "bases.json"

    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun file(server: String): File = File(ServerStorage.folder(KIND, server), FILE)

    /** What was saved for [server], or an empty record. A file that cannot be read is set aside, not written over. */
    fun load(server: String): SavedBases {
        ServerStorage.flush()
        val file = file(server)
        if (!file.exists()) return SavedBases(server = server)
        return runCatching { gson.fromJson(file.readText(), SavedBases::class.java) ?: SavedBases(server = server) }
            .map { fixNulls(it, server) }
            .getOrElse {
                val broken = File(file.parentFile, "$FILE.broken")
                val kept =
                    runCatching {
                        broken.delete()
                        file.renameTo(broken)
                    }.getOrDefault(false)
                DelicateMod.logger.warn("[BaseFinder] could not read ${file.path}: ${it.message}${if (kept) "; kept it as ${broken.name}" else ""}")
                SavedBases(server = server)
            }
    }

    /** Hands [data], already copied off the client thread's areas, to the writer thread. */
    fun save(data: SavedBases) = ServerStorage.submit {
        ServerStorage.writeAtomically(file(data.server)) { it.write(gson.toJson(data).toByteArray()) }
    }

    /** Gson leaves fields missing from an older file null, whatever Kotlin says. */
    @Suppress("SENSELESS_COMPARISON")
    private fun fixNulls(
        data: SavedBases,
        server: String,
    ): SavedBases {
        if (data.server == null || data.server.isEmpty()) data.server = server
        if (data.bases == null) data.bases = ArrayList()
        if (data.nearSpawners == null) data.nearSpawners = LongArray(0)
        data.bases.removeAll { it == null || it.chunks == null || it.dimension == null }
        for (area in data.bases) {
            if (area.waypoint == null) area.waypoint = ""
            area.chunks.removeAll { it == null }
            for (chunk in area.chunks) {
                if (chunk.blocks == null) chunk.blocks = LinkedHashMap()
                if (chunk.blocksProof == null) chunk.blocksProof = LinkedHashMap()
                if (chunk.entities == null) chunk.entities = LinkedHashMap()
                if (chunk.entitiesProof == null) chunk.entitiesProof = LinkedHashMap()
                if (chunk.blockBox == null) chunk.blockBox = IntArray(0)
                if (chunk.entityBox == null) chunk.entityBox = IntArray(0)
            }
        }
        return data
    }

    fun toSaved(area: Area): SavedArea = SavedArea(
        id = area.id,
        dimension = area.dimension,
        announcedAt = area.announcedAt,
        peakScore = area.peakScore,
        waypoint = area.waypoint,
        chunks =
        area.chunks.values.mapTo(ArrayList()) { record ->
            SavedChunk(
                x = record.x,
                z = record.z,
                blocks = record.blocks.toMap(strictOnly = false),
                blocksProof = record.blocks.toMap(strictOnly = true),
                entities = record.entities.toMap(strictOnly = false),
                entitiesProof = record.entities.toMap(strictOnly = true),
                blockBox = record.blockBox.toArray(),
                entityBox = record.entityBox.toArray(),
                firstSeen = record.firstSeen,
                lastSeen = record.lastSeen,
            )
        },
    )

    fun fromSaved(saved: SavedArea): Area {
        val area = Area(saved.id, saved.dimension)
        area.announced = true
        area.announcedAt = saved.announcedAt
        area.peakScore = saved.peakScore
        area.waypoint = saved.waypoint
        for (chunk in saved.chunks) {
            val record = ChunkRecord(chunk.x, chunk.z)
            record.blocks = ClueTally.fromMaps(chunk.blocks, chunk.blocksProof)
            record.entities = ClueTally.fromMaps(chunk.entities, chunk.entitiesProof)
            record.blockBox.include(BlockBox.of(chunk.blockBox))
            record.entityBox.include(BlockBox.of(chunk.entityBox))
            record.firstSeen = chunk.firstSeen
            record.lastSeen = chunk.lastSeen
            area.chunks[record.key] = record
        }
        return area
    }
}
