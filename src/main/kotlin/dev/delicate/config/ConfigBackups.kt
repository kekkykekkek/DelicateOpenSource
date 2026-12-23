package dev.delicate.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Copies of each config profile from earlier sessions, and a damaged file kept aside rather than saved over. */
internal object ConfigBackups {
    /** Sessions kept per profile, newest first: `backups/<name>.1.json` to `<name>.3.json`. */
    const val KEEP = 3

    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    /** Profiles already copied this session: once each, so the copies span sessions rather than the last few minutes. */
    private val taken = HashSet<String>()

    fun folder(dir: File): File = File(dir, "backups")

    /** The parsed file, or null when it is missing or will not read. */
    fun read(file: File): JsonObject? {
        if (!file.isFile) return null
        return runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull()
    }

    /**
     * Before [file] is first replaced this session, last session's version becomes backup 1 and older ones move down.
     * An unreadable file is not backed up.
     */
    @Synchronized
    fun beforeReplace(
        dir: File,
        name: String,
        file: File,
    ) {
        if (name in taken || read(file) == null) return
        taken.add(name)
        val folder = folder(dir).apply { mkdirs() }
        File(folder, "$name.$KEEP.json").delete()
        for (n in KEEP - 1 downTo 1) {
            val older = File(folder, "$name.$n.json")
            if (older.exists()) Files.move(older.toPath(), File(folder, "$name.${n + 1}.json").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        Files.copy(file.toPath(), File(folder, "$name.1.json").toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    /** The newest backup of [name] that still reads, or null. */
    fun newest(
        dir: File,
        name: String,
    ): JsonObject? = (1..KEEP).firstNotNullOfOrNull { read(File(folder(dir), "$name.$it.json")) }

    /** Copies a damaged [file] beside itself, under a name no profile list picks up, and gives back the copy. */
    fun keepDamaged(file: File): File {
        val copy = File(file.parentFile, "${file.name}.damaged-${LocalDateTime.now().format(STAMP)}")
        Files.copy(file.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return copy
    }
}
