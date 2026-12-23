package dev.delicate.kit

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

/** The saved kits and the one in use, kept in their own file: a kit is the same whichever config profile is loaded. */
object KitManager {
    private val kits = LinkedHashMap<String, Kit>()
    private val file: File = FabricLoader.getInstance().configDir.resolve("delicate").resolve("kits.json").toFile()
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val NAME = Regex("[A-Za-z0-9_-]{1,32}")

    private var currentName: String? = null

    fun all(): List<Kit> = kits.values.toList()

    fun names(): List<String> = kits.values.map { it.name }

    fun find(name: String): Kit? = kits[name.lowercase()]

    /** The kit ChestStealer and Regear fill you back up to, or null when none is picked. */
    fun current(): Kit? = currentName?.let { kits[it] }

    /** Letters, digits, dashes and underscores: a name is one word of a command. */
    fun validName(name: String): Boolean = NAME.matches(name)

    /** Saves [kit] over any kit of the same name and picks it. */
    fun put(kit: Kit) {
        kits[kit.name.lowercase()] = kit
        currentName = kit.name.lowercase()
        save()
    }

    fun remove(name: String): Boolean {
        val key = name.lowercase()
        if (kits.remove(key) == null) return false
        if (currentName == key) currentName = null
        save()
        return true
    }

    /** False when there is no kit called [from], or one called [to] already. */
    fun rename(
        from: String,
        to: String,
    ): Boolean {
        val old = kits[from.lowercase()] ?: return false
        if (to.lowercase() != from.lowercase() && to.lowercase() in kits) return false
        val wasCurrent = currentName == from.lowercase()
        // Rebuilt in the same order, so the list does not shuffle on a rename.
        val entries = kits.values.map { if (it === old) Kit(to, old.slots) else it }
        kits.clear()
        entries.forEach { kits[it.name.lowercase()] = it }
        if (wasCurrent) currentName = to.lowercase()
        save()
        return true
    }

    /** Picks the kit called [name], or none for null. False when there is no such kit. */
    fun use(name: String?): Boolean {
        if (name != null && name.lowercase() !in kits) return false
        currentName = name?.lowercase()
        save()
        return true
    }

    /** Reads the kits. A file that will not read is copied aside first, so the next save does not write over what it held. */
    fun load() {
        kits.clear()
        currentName = null
        if (!file.exists()) return
        val root = runCatching { JsonParser.parseString(file.readText()).asJsonObject }.getOrNull()
        if (root == null) {
            runCatching { ConfigBackups.keepDamaged(file) }.onFailure { DelicateMod.logger.error("[Kits] Could not copy the damaged kits.json", it) }
            DelicateMod.logger.warn("[Kits] kits.json would not read; starting with no kits")
            return
        }
        val saved = runCatching { root.getAsJsonObject("kits") }.getOrNull()
        saved?.entrySet()?.forEach { (name, element) ->
            if (!validName(name)) return@forEach
            val slots = readSlots(element)
            if (slots.isNotEmpty()) kits[name.lowercase()] = Kit(name, slots)
        }
        currentName = runCatching { root.get("current")?.asString?.lowercase() }.getOrNull()?.takeIf { it in kits }
    }

    private fun readSlots(element: JsonElement): Map<Int, KitItem> {
        val slots = LinkedHashMap<Int, KitItem>()
        val entries = runCatching { element.asJsonArray }.getOrNull() ?: return slots
        entries.forEach { entry ->
            val obj = runCatching { entry.asJsonObject }.getOrNull() ?: return@forEach
            val slot = runCatching { obj.get("slot").asInt }.getOrNull() ?: return@forEach
            val id = runCatching { obj.get("item").asString }.getOrNull() ?: return@forEach
            val potion = runCatching { obj.get("potion")?.asString }.getOrNull()
            if (slot in Kit.ALL && id.isNotBlank()) slots[slot] = KitItem(id, potion)
        }
        return slots
    }

    private fun toJson(): JsonObject {
        val root = JsonObject()
        current()?.let { root.addProperty("current", it.name) }
        val saved = JsonObject()
        kits.values.forEach { kit ->
            val entries = JsonArray()
            kit.slots.toSortedMap().forEach { (slot, item) ->
                val obj = JsonObject()
                obj.addProperty("slot", slot)
                obj.addProperty("item", item.id)
                item.potion?.let { obj.addProperty("potion", it) }
                entries.add(obj)
            }
            saved.add(kit.name, entries)
        }
        root.add("kits", saved)
        return root
    }

    /** Written whole and moved into place, so a crash mid-write leaves the old file rather than half a new one. */
    private fun save() {
        runCatching {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(toJson()))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { DelicateMod.logger.error("[Kits] Could not save kits.json", it) }
    }
}
