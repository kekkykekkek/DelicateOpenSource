package dev.delicate.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Delete keys for codes shared from this PC, as {"7K2QX9MD": "<key>"} in [file]. `.config unshare` needs them. An
 * unreadable file counts as empty; writes are atomic.
 */
class ShareTokens(
    private val file: File,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    @Synchronized
    fun put(
        code: String,
        token: String,
    ) {
        val all = read()
        all[code] = token
        write(all)
    }

    @Synchronized
    fun get(code: String): String? = read()[code]

    @Synchronized
    fun remove(code: String) {
        val all = read()
        if (all.remove(code) != null) write(all)
    }

    @Synchronized
    fun codes(): List<String> = read().keys.toList()

    /** Moves the keys in [old], the previous location, into this file and deletes [old]. A key already here wins. */
    @Synchronized
    fun adopt(old: File) {
        if (!old.isFile || old.absoluteFile == file.absoluteFile) return
        val moved = ShareTokens(old).read()
        if (moved.isNotEmpty()) {
            val all = read()
            for ((code, token) in moved) all.putIfAbsent(code, token)
            write(all)
        }
        old.delete()
    }

    private fun read(): LinkedHashMap<String, String> {
        val all = LinkedHashMap<String, String>()
        if (!file.isFile) return all
        val obj = runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull() ?: return all
        for ((code, token) in obj.entrySet()) {
            if (token.isJsonPrimitive && token.asJsonPrimitive.isString) all[code] = token.asString
        }
        return all
    }

    private fun write(all: Map<String, String>) {
        val obj = JsonObject()
        for ((code, token) in all) obj.addProperty(code, token)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(gson.toJson(obj))
        // Only this user can read the keys, where the file system knows owners (not on Windows, which keeps it per user anyway).
        runCatching { Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------")) }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
