package dev.delicate.friend

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import dev.delicate.config.ConfigBackups
import net.fabricmc.loader.api.FabricLoader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class FriendEntry(
    val uuid: UUID,
    val lastName: String,
)

/**
 * Players by UUID with their last seen name, stored beside the config profiles so that loading a profile never changes
 * the list.
 */
class PlayerList(
    fileName: String,
    /** How the log names this list. */
    private val label: String,
) {
    private val players = linkedMapOf<UUID, String>()
    private val file: File = FabricLoader.getInstance().configDir.resolve("delicate").resolve(fileName).toFile()
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun all(): List<FriendEntry> = players.entries
        .map { (uuid, lastName) -> FriendEntry(uuid, lastName) }
        .sortedBy { it.lastName.lowercase() }

    /** Lists [uuid] under [lastName], or renames it there. True when it was not listed before. */
    fun add(
        uuid: UUID,
        lastName: String,
    ): Boolean {
        val isNew = uuid !in players
        players[uuid] = lastName
        save()
        return isNew
    }

    fun remove(uuid: UUID): Boolean = (players.remove(uuid) != null).also { if (it) save() }

    fun findByName(name: String): FriendEntry? = all().firstOrNull { it.lastName.equals(name, ignoreCase = true) }

    operator fun contains(uuid: UUID): Boolean = uuid in players

    fun clear() {
        players.clear()
        save()
    }

    /**
     * Reads the list. If it is missing or unreadable it is rebuilt from [legacy], the lists config profiles used to
     * carry; a damaged file is copied aside first.
     */
    fun load(legacy: () -> List<JsonElement?> = { emptyList() }) {
        players.clear()
        if (file.exists()) {
            val saved = runCatching { JsonParser.parseString(file.readText()) }.getOrNull()
            if (saved != null) {
                merge(saved)
                return
            }
            runCatching { ConfigBackups.keepDamaged(file) }.onFailure { DelicateMod.logger.error("[$label] Could not copy the damaged ${file.name}", it) }
            DelicateMod.logger.warn("[$label] ${file.name} would not read; starting again from what the config profiles held")
        }
        legacy().forEach { merge(it) }
        save()
    }

    /** Adds every player in [element] that is not already listed. */
    private fun merge(element: JsonElement?) {
        val arr = runCatching { element?.asJsonArray }.getOrNull() ?: return
        arr.forEach { item ->
            val obj = runCatching { item.asJsonObject }.getOrNull() ?: return@forEach
            val uuid = runCatching { UUID.fromString(obj.get("uuid")?.asString ?: return@forEach) }.getOrNull() ?: return@forEach
            val name =
                obj
                    .get("lastName")
                    ?.asString
                    ?.trim()
                    .orEmpty()
            if (name.isNotEmpty()) players.putIfAbsent(uuid, name)
        }
    }

    fun toJson(): JsonArray {
        val arr = JsonArray()
        all().forEach { entry ->
            val obj = JsonObject()
            obj.addProperty("uuid", entry.uuid.toString())
            obj.addProperty("lastName", entry.lastName)
            arr.add(obj)
        }
        return arr
    }

    /** Written whole and moved into place, so a crash mid-write leaves the old list rather than half a new one. */
    private fun save() {
        runCatching {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(toJson()))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { DelicateMod.logger.error("[$label] Could not save ${file.name}", it) }
    }
}
