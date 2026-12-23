package dev.delicate.util

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.resources.sounds.Sound
import net.minecraft.client.sounds.JOrbisAudioStream
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceProvider
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Optional

/**
 * Sound files in `config/delicate/sounds`, played through the game's own sound engine so volume, distance and direction
 * work as usual. Each file gets an id under `delicate:custom/`, resolved by `MixinSoundBufferLibrary`.
 */
object SoundFiles {
    /** One playable file: what the engine knows it by, and whether it is long enough to stream. */
    class Entry(
        val file: File,
        val id: Identifier,
        val stream: Boolean,
    )

    private const val EXTENSION = ".ogg"
    private const val NAMESPACE = "delicate"
    private const val FOLDER = "custom/"

    /** Longer files are streamed as they play, rather than decoded whole into memory first. */
    private const val STREAM_BYTES = 1L shl 20

    /** No sound effect is this big; the cap keeps a whole album from being decoded into memory. */
    private const val MAX_BYTES = 32L shl 20

    private val dir: File =
        FabricLoader
            .getInstance()
            .configDir
            .resolve("delicate")
            .resolve("sounds")
            .toFile()

    /** File name to entry, for the files that read as Ogg Vorbis. */
    @Volatile
    private var entries: Map<String, Entry> = emptyMap()

    /** The path the engine opens to the file behind it; read on the engine's loading threads. */
    @Volatile
    private var files: Map<Identifier, File> = emptyMap()

    /** What the last scan found wrong with files, one line each, for the player to read. */
    @Volatile
    var problems: List<String> = emptyList()
        private set

    /** The folder's names, sizes and times as the last [refresh] read them, and as the last look saw them. */
    private var scanned = 0L
    private var lastLook = 0L

    init {
        refresh()
    }

    fun folder(): File = dir

    /** Every playable file, by file name, as the last [refresh] found them. */
    fun names(): List<String> = entries.keys.toList()

    fun entry(name: String): Entry? = entries[name]

    /**
     * Re-reads the folder when its files changed, once they have stayed the same between two looks, so a file still
     * being copied is not read half-written. True when it re-read.
     */
    @Synchronized
    fun refreshIfSettled(): Boolean {
        val now = signature(listing())
        val settled = now == lastLook
        lastLook = now
        if (now == scanned || !settled) return false
        refresh()
        return true
    }

    /** Re-reads the folder: new files appear, removed ones go, and a changed file is read afresh on its next play. */
    @Synchronized
    fun refresh() {
        if (!dir.isDirectory) dir.mkdirs()
        val found = listing()
        scanned = signature(found)
        lastLook = scanned

        val nextEntries = LinkedHashMap<String, Entry>()
        val nextFiles = HashMap<Identifier, File>()
        val issues = ArrayList<String>()
        for (file in found) {
            if (file.length() > MAX_BYTES) {
                issues += "${file.name} is over ${MAX_BYTES shr 20} MB, so it was left out"
                continue
            }
            val channels = channelsOf(file)
            if (channels == null) {
                issues += "${file.name} is not Ogg Vorbis, so it was left out. Opus, or an MP3 or WAV renamed to .ogg, " +
                    "will not play: export it as Ogg Vorbis"
                continue
            }
            if (channels > 1) {
                issues += "${file.name} is stereo, so it plays at full volume wherever it happens. Save it as mono to hear it " +
                    "from where it is"
            }
            val id = idFor(file)
            nextEntries[file.name] = Entry(file, id, file.length() > STREAM_BYTES)
            nextFiles[Sound.SOUND_LISTER.idToFile(id)] = file
        }
        entries = nextEntries
        files = nextFiles
        problems = issues
    }

    /** [delegate], but opening this folder's files for the ids handed out here. */
    fun provider(delegate: ResourceProvider): ResourceProvider = Provider(delegate)

    private class Provider(
        private val delegate: ResourceProvider,
    ) : ResourceProvider {
        override fun getResource(id: Identifier): Optional<Resource> = delegate.getResource(id)

        // The engine reads every sound file through this, on its own loading threads.
        override fun open(id: Identifier): InputStream {
            val file = files[id] ?: return delegate.open(id)
            return BufferedInputStream(FileInputStream(file))
        }
    }

    private fun listing(): List<File> = dir
        .listFiles { f: File -> f.isFile && f.name.endsWith(EXTENSION, ignoreCase = true) }
        .orEmpty()
        .sortedBy { it.name.lowercase() }

    /** Changes whenever a file in [files] is added, taken out, renamed, resized or saved again. */
    private fun signature(files: List<File>): Long {
        var hash = 1L
        for (file in files) {
            hash = hash * STAMP_MIX + file.name.hashCode()
            hash = hash * STAMP_MIX + file.length()
            hash = hash * STAMP_MIX + file.lastModified()
        }
        return hash
    }

    /** The file's channel count, or null when it does not decode as Ogg Vorbis. */
    private fun channelsOf(file: File): Int? = runCatching {
        BufferedInputStream(FileInputStream(file)).use { input -> JOrbisAudioStream(input).use { it.format.channels } }
    }.getOrNull()

    /**
     * An id from the file's name, size and time. A changed file gets a new id, so the engine reads it afresh instead of
     * using its cached copy.
     */
    private fun idFor(file: File): Identifier {
        val name =
            buildString {
                for (c in file.name.dropLast(EXTENSION.length).lowercase()) {
                    append(if (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-') c else '_')
                }
            }
        val stamp = (file.lastModified() * STAMP_MIX + file.length()).toULong().toString(STAMP_RADIX)
        return Identifier.fromNamespaceAndPath(NAMESPACE, "$FOLDER$name-$stamp")
    }

    private const val STAMP_MIX = 31L
    private const val STAMP_RADIX = 36
}
