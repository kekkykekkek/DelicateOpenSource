package dev.delicate.util.notebot

import net.minecraft.world.level.block.state.properties.NoteBlockInstrument
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.util.TreeMap
import kotlin.math.roundToInt

/** One note: an instrument (null when any will do) and a pitch from 0 to 24. */
data class Note(
    val instrument: NoteBlockInstrument?,
    val level: Int,
)

/** Notes keyed by game tick from the start of the song. */
class Song(
    val title: String,
    val notes: TreeMap<Int, MutableList<Note>>,
) {
    val lastTick: Int get() = if (notes.isEmpty()) 0 else notes.lastKey()

    /** Every distinct note the song needs, so each gets a block of its own. */
    fun distinct(anyInstrument: Boolean): Set<Note> = notes.values.flatten().map { if (anyInstrument) it.copy(instrument = null) else it }.toCollection(LinkedHashSet())

    fun withoutInstruments(): Song {
        val stripped = TreeMap<Int, MutableList<Note>>()
        for ((tick, list) in notes) stripped[tick] = list.map { it.copy(instrument = null) }.distinct().toMutableList()
        return Song(title, stripped)
    }
}

/** Reads Note Block Studio projects (.nbs) and `tick:note[:instrument]` text songs. */
object SongLoader {
    private const val NBS_KEY_OFFSET = 33

    private val NBS_INSTRUMENTS =
        arrayOf(
            NoteBlockInstrument.HARP, NoteBlockInstrument.BASS, NoteBlockInstrument.BASEDRUM, NoteBlockInstrument.SNARE,
            NoteBlockInstrument.HAT, NoteBlockInstrument.GUITAR, NoteBlockInstrument.FLUTE, NoteBlockInstrument.BELL,
            NoteBlockInstrument.CHIME, NoteBlockInstrument.XYLOPHONE, NoteBlockInstrument.IRON_XYLOPHONE, NoteBlockInstrument.COW_BELL,
            NoteBlockInstrument.DIDGERIDOO, NoteBlockInstrument.BIT, NoteBlockInstrument.BANJO, NoteBlockInstrument.PLING,
        )

    fun load(file: File): Song = if (file.extension.equals("nbs", ignoreCase = true)) nbs(file) else text(file)

    private fun text(file: File): Song {
        val notes = TreeMap<Int, MutableList<Note>>()
        var title = file.nameWithoutExtension
        for (line in file.readLines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("// Name: ")) title = trimmed.removePrefix("// Name: ")
            if (trimmed.isEmpty() || trimmed.startsWith("//")) continue
            val parts = trimmed.split(':')
            val tick = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val level = parts.getOrNull(1)?.toIntOrNull() ?: continue
            val instrument = parts.getOrNull(2)?.toIntOrNull()?.let { NoteBlockInstrument.entries.getOrNull(it) } ?: NoteBlockInstrument.HARP
            add(notes, tick, Note(instrument, level))
        }
        return Song(title, notes)
    }

    // https://opennbs.org/nbs: little-endian throughout, version 0 is the classic header.
    private fun nbs(file: File): Song {
        val notes = TreeMap<Int, MutableList<Note>>()
        DataInputStream(file.inputStream().buffered()).use { input ->
            var length = input.short()
            var version = 0
            if (length == 0) {
                version = input.readUnsignedByte()
                input.readUnsignedByte()
                if (version >= 3) length = input.short()
            }
            input.short()
            val title = input.string()
            input.string()
            input.string()
            input.string()
            val tempo = input.short() / 100f
            input.readUnsignedByte()
            input.readUnsignedByte()
            input.readUnsignedByte()
            repeat(5) { input.int() }
            input.string()
            if (version >= 4) {
                input.readUnsignedByte()
                input.readUnsignedByte()
                input.short()
            }

            val ticksPerSongTick = 20.0 / tempo.coerceAtLeast(0.01f)
            var songTick = -1.0
            while (true) {
                val jump = input.short()
                if (jump == 0) break
                songTick += jump
                while (true) {
                    if (input.short() == 0) break
                    val instrument = input.readUnsignedByte()
                    val key = input.readUnsignedByte()
                    if (version >= 4) {
                        input.readUnsignedByte()
                        input.readUnsignedByte()
                        input.short()
                    }
                    val inst = NBS_INSTRUMENTS.getOrNull(instrument) ?: continue
                    add(notes, (songTick * ticksPerSongTick).roundToInt(), Note(inst, inRange(key - NBS_KEY_OFFSET)))
                }
            }
            return Song(title.ifBlank { file.nameWithoutExtension }, notes)
        }
    }

    /** Note blocks span two octaves; anything outside is moved by octaves until it fits. */
    private fun inRange(level: Int): Int {
        var l = level
        while (l < 0) l += 12
        while (l > 24) l -= 12
        return l
    }

    private fun add(
        notes: TreeMap<Int, MutableList<Note>>,
        tick: Int,
        note: Note,
    ) {
        val list = notes.getOrPut(tick) { ArrayList() }
        if (note !in list) list.add(note)
    }

    private fun DataInputStream.short(): Int = readUnsignedByte() or (readUnsignedByte() shl 8)

    private fun DataInputStream.int(): Int = readUnsignedByte() or (readUnsignedByte() shl 8) or (readUnsignedByte() shl 16) or (readUnsignedByte() shl 24)

    private fun DataInputStream.string(): String {
        val length = int()
        if (length < 0 || length > available()) throw EOFException("Bad string length $length")
        val bytes = ByteArray(length)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8).replace('\r', ' ')
    }
}
