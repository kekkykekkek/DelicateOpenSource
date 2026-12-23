package dev.delicate.module.modules.world

import dev.delicate.DelicateMod
import dev.delicate.util.world.ServerStorage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One server's chunks in one dimension, kept gzipped as `config/delicate/newchunks/<server>/<dimension>.bin`: a header,
 * the new and old chunk keys, dated chunks, the edges of your own flights and the chunks Vote called new. The later
 * blocks each have their own marker, so files from older and newer builds both read.
 */
internal object NewChunksFile {
    class Data(
        val fresh: LongArray,
        val old: LongArray,
        /** Dated chunks and their [dev.delicate.util.world.ChunkEra] codes, index for index. */
        val eraKeys: LongArray = LongArray(0),
        val eraCodes: ByteArray = ByteArray(0),
        /** Land the server made around you without sending it: see [dev.delicate.util.world.FlightEdges]. */
        val edges: LongArray = LongArray(0),
        /** Chunks Vote called new, drawn when Palette Mode is Vote. */
        val voted: LongArray = LongArray(0),
    )

    fun of(
        server: String,
        dimension: String,
    ): File = File(ServerStorage.folder("newchunks", server), "${ServerStorage.fileName(dimension)}.bin")

    /** Null when there is no file. One that cannot be read is set aside as `.broken`, kept for a look, and the dimension starts afresh. */
    fun read(file: File): Data? {
        if (!file.exists()) return null
        return runCatching {
            // The file's own stream closes even when the gzip header is bad, or Windows keeps it locked against the rename below.
            file.inputStream().use { read(it) }
        }.getOrElse {
            val broken = File(file.parentFile, "${file.name}.broken")
            val kept =
                runCatching {
                    broken.delete()
                    file.renameTo(broken)
                }.getOrDefault(false)
            DelicateMod.logger.warn("[NewChunks] could not read {} ({}); {}", file.path, it.message, if (kept) "kept it as ${broken.name}" else "left it")
            null
        }
    }

    /** The file's bytes, gzipped as on disk. */
    fun read(raw: InputStream): Data {
        val input = DataInputStream(BufferedInputStream(GZIPInputStream(raw)))
        check(input.readInt() == MAGIC) { "not a NewChunks file" }
        val version = input.readInt()
        check(version == VERSION) { "unknown version $version" }
        val fresh = readKeys(input)
        val old = readKeys(input)
        // Anything else after a block, from a later build, is left unread rather than costing the chunks before it.
        if (marker(input) != ERA_MAGIC) return Data(fresh, old)
        val (eraKeys, eraCodes) = readEras(input)
        if (marker(input) != EDGE_MAGIC) return Data(fresh, old, eraKeys, eraCodes)
        val edges = readKeys(input)
        val voted = if (marker(input) == VOTE_MAGIC) readKeys(input) else LongArray(0)
        return Data(fresh, old, eraKeys, eraCodes, edges, voted)
    }

    /** Keeps at most [cap] keys of each kind, those nearest chunk [centerX], [centerZ]; nothing to keep removes the file. */
    fun write(
        file: File,
        data: Data,
        cap: Int,
        centerX: Int,
        centerZ: Int,
    ) {
        val fresh = nearest(data.fresh, cap, centerX, centerZ)
        val old = nearest(data.old, cap, centerX, centerZ)
        val eraOrder = nearestOrder(data.eraKeys, cap, centerX, centerZ)
        val edges = nearest(data.edges, cap, centerX, centerZ)
        val voted = nearest(data.voted, cap, centerX, centerZ)
        if (fresh.isEmpty() && old.isEmpty() && eraOrder.isEmpty() && edges.isEmpty() && voted.isEmpty()) {
            file.delete()
            return
        }
        val eraKeys = LongArray(eraOrder.size) { data.eraKeys[eraOrder[it]] }
        val eraCodes = ByteArray(eraOrder.size) { data.eraCodes[eraOrder[it]] }
        ServerStorage.writeAtomically(file) { stream -> write(stream, fresh, old, eraKeys, eraCodes, edges, voted) }
    }

    /** The file's bytes, gzipped as on disk. */
    fun write(
        stream: OutputStream,
        fresh: LongArray,
        old: LongArray,
        eraKeys: LongArray,
        eraCodes: ByteArray,
        edges: LongArray = LongArray(0),
        voted: LongArray = LongArray(0),
    ) {
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(stream))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            writeKeys(out, fresh)
            writeKeys(out, old)
            out.writeInt(ERA_MAGIC)
            out.writeInt(eraKeys.size)
            for (i in eraKeys.indices) {
                out.writeLong(eraKeys[i])
                out.writeByte(eraCodes[i].toInt())
            }
            out.writeInt(EDGE_MAGIC)
            writeKeys(out, edges)
            out.writeInt(VOTE_MAGIC)
            writeKeys(out, voted)
        }
    }

    /** The next block's marker, or 0 where the file ends, as files from before that block do. */
    private fun marker(input: DataInputStream): Int = try {
        input.readInt()
    } catch (_: EOFException) {
        0
    }

    /** The dated chunks, after their marker. */
    private fun readEras(input: DataInputStream): Pair<LongArray, ByteArray> {
        val count = input.readInt()
        check(count in 0..MAX_KEYS) { "a count of $count" }
        val keys = LongArray(count)
        val codes = ByteArray(count)
        for (i in 0 until count) {
            keys[i] = input.readLong()
            codes[i] = input.readByte()
        }
        return keys to codes
    }

    private fun readKeys(input: DataInputStream): LongArray {
        val count = input.readInt()
        check(count in 0..MAX_KEYS) { "a count of $count" }
        return LongArray(count) { input.readLong() }
    }

    private fun writeKeys(
        out: DataOutputStream,
        keys: LongArray,
    ) {
        out.writeInt(keys.size)
        for (key in keys) out.writeLong(key)
    }

    private fun nearest(
        keys: LongArray,
        cap: Int,
        centerX: Int,
        centerZ: Int,
    ): LongArray {
        if (keys.size <= cap) return keys
        val order = nearestOrder(keys, cap, centerX, centerZ)
        return LongArray(order.size) { keys[order[it]] }
    }

    /** The indices of the [cap] keys nearest the centre: distance in the high half and the index in the low half, so one sort orders them. */
    private fun nearestOrder(
        keys: LongArray,
        cap: Int,
        centerX: Int,
        centerZ: Int,
    ): IntArray {
        if (keys.size <= cap) return IntArray(keys.size) { it }
        val order =
            LongArray(keys.size) { i ->
                val dx = ((keys[i] shr 32).toInt() - centerX).toLong()
                val dz = (keys[i].toInt() - centerZ).toLong()
                ((dx * dx + dz * dz).coerceAtMost(Int.MAX_VALUE.toLong()) shl 32) or i.toLong()
            }
        order.sort()
        return IntArray(cap) { (order[it] and 0xFFFFFFFFL).toInt() }
    }

    /** "DCNK". */
    private const val MAGIC = 0x44434E4B
    private const val VERSION = 1

    /** "ERAS": the dated chunks follow. */
    private const val ERA_MAGIC = 0x45524153

    /** "EDGE": the edges of your own flights follow, after the dated chunks. */
    private const val EDGE_MAGIC = 0x45444745

    /** "VOTE": the chunks Vote called new follow, after the edges. */
    private const val VOTE_MAGIC = 0x564F5445

    /** The most Max Saved keeps of a kind; a larger count means a damaged file. */
    const val MAX_KEYS = 5_000_000
}
