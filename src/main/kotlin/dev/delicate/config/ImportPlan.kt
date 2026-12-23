package dev.delicate.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import dev.delicate.gui.HudEditor
import dev.delicate.module.Module
import dev.delicate.module.ModuleNames
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.ListKind
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import kotlin.math.roundToInt

/** Why a share code will not import; the message is shown to the player as it is. */
class ImportProblem(
    message: String,
) : IllegalArgumentException(message)

/**
 * A share code, fully parsed and checked against this build: which modules it changes and what it leaves out. [build]
 * never touches a module; ConfigShare.apply carries it out.
 */
class ImportPlan(
    val changes: List<ModuleChange>,
    /** The code's HUD layout, cleaned, or null when it has none. */
    val hud: JsonObject?,
    /** The code's modules beside its old-style Search/XRay block lists, for [ConfigManager.readBlockLists]; null without them. */
    val legacy: JsonObject?,
    /** Module names this build does not have. */
    val unknown: List<String>,
    /** Modules a code never changes ([GUARDED]) that it named. */
    val guarded: List<String>,
    /** "Module / Setting" for every value that did not fit; that setting stays at its default. */
    val refused: List<String>,
    /** Ids in lists that this build does not have, left out. */
    val droppedIds: Int,
    /** The code's "keys" tag: "sdl" for SDL scancodes, this build's tag, or null for older GLFW codes. */
    val keyFormat: String?,
) {
    class ModuleChange(
        val module: Module,
        /** On or off, or null to leave it as it is. */
        val enabled: Boolean?,
        /** The toggle bind, or null to leave it. */
        val key: Int?,
        val values: List<Pair<Setting<*>, JsonElement>>,
        /** Whether the code carries binds: then keybind settings are part of what is reset and set. */
        val withBinds: Boolean,
    )

    /** Whether any change carries binds. */
    val binds: Boolean get() = changes.any { it.withBinds }

    /** Every value the plan sets. */
    val settingCount: Int get() = changes.sumOf { it.values.size }

    companion object {
        /**
         * Modules that chat or log out on your behalf. A share code never enables or changes them; every module that
         * sends through ChatGuard belongs here.
         */
        val GUARDED = setOf("Announcer", "AntiAFK", "AutoChatGames", "AutoEZ", "AutoReply", "Spam", "AutoLog")

        const val HUD_OFFSET_LIMIT = 8_192

        private val LEGACY_LISTS = listOf("searchBlocks", "xrayBlocks")

        /** Whether a setting travels in a shared config: text never does, keybinds only with the binds. */
        fun shareable(
            setting: Setting<*>,
            binds: Boolean,
        ): Boolean = when (setting) {
            is StringSetting -> false
            is KeybindSetting -> binds
            else -> true
        }

        /** Checks the whole code in [root] against [modules]. Throws only [ImportProblem], and changes nothing. */
        fun build(
            root: JsonObject,
            modules: List<Module>,
            known: (ListKind, String) -> Boolean,
        ): ImportPlan = try {
            plan(root, modules, known)
        } catch (problem: ImportProblem) {
            throw problem
        } catch (e: Exception) {
            throw ImportProblem("the code is damaged")
        } catch (e: StackOverflowError) {
            throw ImportProblem("the code is damaged")
        }

        private fun damaged(what: String) = ImportProblem("the code is damaged (${ChatText.shownName(what)})")

        private fun isText(elem: JsonElement) = elem.isJsonPrimitive && elem.asJsonPrimitive.isString

        private fun plan(
            root: JsonObject,
            modules: List<Module>,
            known: (ListKind, String) -> Boolean,
        ): ImportPlan {
            val format = root.get("format")?.let(SettingCodec::exactInt) ?: throw ImportProblem("not a Delicate config")
            if (root.get("client")?.takeIf(::isText)?.asString != "Delicate") throw ImportProblem("not a Delicate config")
            if (format > ConfigShare.FORMAT) throw ImportProblem("made by a newer Delicate (format $format); update to import it")

            val modulesObj = root.get("modules")?.takeIf { it.isJsonObject }?.asJsonObject ?: throw ImportProblem("the code has no modules in it")
            for ((name, entry) in modulesObj.entrySet()) {
                if (!entry.isJsonObject) throw damaged(name)
                entry.asJsonObject.get("settings")?.let { if (!it.isJsonObject) throw damaged(name) }
            }
            root.get("hud")?.let { if (!it.isJsonObject) throw damaged("HUD layout") }
            for (key in LEGACY_LISTS) root.get(key)?.let { if (!it.isJsonArray) throw damaged(key) }

            // Which entry speaks for each module: its current name beats an old one, and the first entry beats a repeat.
            val unknown = ArrayList<String>()
            val guarded = ArrayList<String>()
            val chosen = LinkedHashMap<Module, String>()
            for (name in modulesObj.keySet()) {
                val module = ModuleNames.find(modules, name)
                when {
                    module == null -> unknown.add(name)
                    module.name in GUARDED -> if (module.name !in guarded) guarded.add(module.name)
                    module !in chosen || name == module.name -> chosen[module] = name
                }
            }

            val refused = ArrayList<String>()
            var dropped = 0
            val changes =
                chosen.map { (module, name) ->
                    val entry = modulesObj.getAsJsonObject(name)
                    val label = ChatText.shownName(module.name)
                    val withBinds = entry.has("key")
                    val enabled =
                        entry.get("enabled")?.let {
                            if (it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) it.asBoolean else null.also { refused.add("$label / on-off") }
                        }
                    val key = entry.get("key")?.let { SettingCodec.exactInt(it) ?: null.also { refused.add("$label / Bind") } }
                    val values = ArrayList<Pair<Setting<*>, JsonElement>>()
                    entry.getAsJsonObject("settings")?.let { settingsObj ->
                        for (setting in module.settings) {
                            val value = SettingCodec.find(settingsObj, setting) ?: continue
                            val checked = if (setting is KeybindSetting && !withBinds) null else SettingCodec.check(setting, value, known)
                            if (checked is Checked.Ok) {
                                values.add(setting to checked.value)
                                dropped += checked.droppedIds
                            } else {
                                refused.add("$label / ${ChatText.shownName(setting.name)}")
                            }
                        }
                    }
                    ModuleChange(module, enabled, key, values, withBinds)
                }

            val hud =
                root.getAsJsonObject("hud")?.let { saved ->
                    val (cleaned, droppedHud) = cleanHud(saved)
                    droppedHud.forEach { refused.add("HUD / ${ChatText.shownName(it)}") }
                    cleaned
                }

            val lists = LEGACY_LISTS.filter { root.has(it) }
            val legacy =
                if (lists.isEmpty()) {
                    null
                } else {
                    JsonObject().apply {
                        add("modules", modulesObj.deepCopy())
                        for (key in lists) {
                            val kept = JsonArray()
                            for (id in root.getAsJsonArray(key)) {
                                val text = id.takeIf(::isText)?.asString
                                val keep = text != null && text.length <= SettingCodec.MAX_ID_CHARS && kept.size() < SettingCodec.MAX_LIST_ENTRIES && known(ListKind.BLOCKS, text)
                                if (keep) kept.add(text) else dropped++
                            }
                            add(key, kept)
                        }
                    }
                }

            val keyFormat = root.get("keys")?.takeIf(::isText)?.asString
            return ImportPlan(changes, hud, legacy, unknown, guarded, refused, dropped, keyFormat)
        }

        /**
         * [hud] made safe to apply: sizes clamped, offsets limited to ±[HUD_OFFSET_LIMIT], anchors kept only as text.
         * Absent fields stay absent; malformed elements are dropped and their ids returned.
         */
        fun cleanHud(hud: JsonObject): Pair<JsonObject, List<String>> {
            val cleaned = JsonObject()
            val dropped = ArrayList<String>()
            for ((id, elem) in hud.entrySet()) {
                val element = cleanElement(elem)
                if (element == null) dropped.add(id) else cleaned.add(id, element)
            }
            return cleaned to dropped
        }

        private fun cleanElement(elem: JsonElement): JsonObject? {
            if (!elem.isJsonObject) return null
            val saved = elem.asJsonObject
            val out = JsonObject()
            for (anchor in listOf("anchorH", "anchorV")) saved.get(anchor)?.takeIf(::isText)?.let { out.add(anchor, it) }
            saved.get("scale")?.let { value ->
                val scale = number(value) ?: return null
                out.addProperty("scale", if (scale.isFinite()) scale.coerceIn(HudEditor.MIN_SCALE.toDouble(), HudEditor.MAX_SCALE.toDouble()).toFloat() else 1f)
            }
            for (offset in listOf("offsetX", "offsetY")) {
                val value = saved.get(offset) ?: continue
                out.addProperty(offset, whole(number(value) ?: return null, -HUD_OFFSET_LIMIT, HUD_OFFSET_LIMIT))
            }
            // Profiles from before anchors kept plain positions from the top left.
            for (legacy in listOf("x", "y")) {
                val value = saved.get(legacy) ?: continue
                out.addProperty(legacy, whole(number(value) ?: return null, 0, HUD_OFFSET_LIMIT))
            }
            return out
        }

        private fun number(elem: JsonElement): Double? = if (elem.isJsonPrimitive && elem.asJsonPrimitive.isNumber) elem.asDouble else null

        private fun whole(
            value: Double,
            min: Int,
            max: Int,
        ): Int = if (value.isNaN()) 0.coerceIn(min, max) else value.coerceIn(min.toDouble(), max.toDouble()).roundToInt()
    }
}
