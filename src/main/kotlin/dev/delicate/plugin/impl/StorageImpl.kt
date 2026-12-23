package dev.delicate.plugin.impl

import dev.delicate.plugin.api.PluginStorage
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One JSON file per plugin, written at most every [FLUSH_NANOS]. */
class StorageImpl(
    private val file: File,
    private val clock: () -> Long = System::nanoTime,
) : PluginStorage {
    private val values = LinkedHashMap<String, String>()
    private var size = 0L
    private var dirty = false
    private var lastFlush = clock()

    init {
        if (file.isFile && file.length() <= MAX_CHARS * 4) {
            try {
                json.decodeFromString<Map<String, String>>(file.readText()).forEach { (k, v) -> values[k] = v }
                size = values.entries.sumOf { (k, v) -> (k.length + v.length).toLong() }
            } catch (e: Exception) {
                logger.warn("Could not read {}", file, e)
            }
        }
    }

    override fun get(key: String): String? = values[key]

    override fun put(
        key: String,
        value: String,
    ) {
        require(key.length in 1..MAX_KEY) { "keys are 1-$MAX_KEY characters" }
        val old = values[key]
        val next = size - (old?.let { key.length + it.length } ?: 0) + key.length + value.length
        require(next <= MAX_CHARS) { "storage is limited to $MAX_CHARS characters" }
        if (old == value) return
        values[key] = value
        size = next
        dirty = true
    }

    override fun remove(key: String) {
        val old = values.remove(key) ?: return
        size -= key.length + old.length
        dirty = true
    }

    override fun keys(): List<String> = values.keys.toList()

    fun flushIfDue() {
        if (dirty && clock() - lastFlush >= FLUSH_NANOS) flush()
    }

    fun flush() {
        lastFlush = clock()
        if (!dirty) return
        dirty = false
        try {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(values as Map<String, String>))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            logger.warn("Could not write {}", file, e)
        }
    }

    companion object {
        const val MAX_CHARS = 1_000_000L
        const val MAX_KEY = 128
        const val FLUSH_NANOS = 2_000_000_000L
        private val json = Json
        private val logger = LoggerFactory.getLogger("Delicate/Plugins")
    }
}
