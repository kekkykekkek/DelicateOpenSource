package dev.delicate.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.command.MacroManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.ClickGui
import dev.delicate.gui.HudEditor
import dev.delicate.gui.Panel
import dev.delicate.gui.windows.WindowLayout
import dev.delicate.module.Faults
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.ModuleNames
import dev.delicate.module.modules.render.Search
import dev.delicate.module.modules.render.XRay
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.module.setting.Setting
import dev.delicate.plugin.PluginContainer
import dev.delicate.plugin.PluginManager
import dev.delicate.util.input.Keys
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.network.chat.Component
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ConfigManager {
    private val dir: File =
        FabricLoader
            .getInstance()
            .configDir
            .resolve("delicate")
            .toFile()
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private var activeConfig = "default"

    /** Single writer thread so saves of the same file stay ordered. */
    private val writer: ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "Delicate-Config").apply { isDaemon = true } }

    private const val SCHEMA_VERSION = 1

    /** Marks a file whose binds are this build's native key codes (GLFW on 1.21.11). A 26.3 file ("sdl") is read as GLFW codes. */
    private const val KEY_FORMAT = Keys.SDL_FORMAT

    private const val AUTOSAVE_INTERVAL_MS = 30_000L

    @Volatile
    private var dirty = false

    private var lastAutosave = System.currentTimeMillis()

    /** Set while a config is applied, so the settings it changes are not taken as edits to save. */
    private var loading = false

    /** A config is being applied: what changes now was not done by hand. */
    val applying: Boolean get() = loading

    /** Delicate's own files beside the profiles: never listed, loaded or saved as one, or loading "accounts" would wipe it. */
    private val RESERVED = setOf("accounts", "proxies", "friends", "enemies", "kits", "share-tokens")

    /** A damaged profile that could not be copied aside: never saved over this session, or nothing of it would be left. */
    private var unsafe: String? = null

    private val NOTICE = SystemToast.SystemToastId(10_000L)

    init {
        Setting.onAnyChange = { if (!loading) markDirty() }
    }

    private fun file(name: String): File = dir.resolve("$name.json")

    fun isReserved(name: String): Boolean = name.lowercase() in RESERVED

    fun activeName(): String = activeConfig

    fun markDirty() {
        dirty = true
    }

    fun saveIfDirty() {
        if (!dirty) return
        save(activeConfig)
    }

    /** Final save on shutdown; waits for the writer so the file is complete before exit. */
    fun saveOnExit() {
        saveIfDirty()
        writer.shutdown()
        runCatching { writer.awaitTermination(3, TimeUnit.SECONDS) }
    }

    fun tickAutosave() {
        if (!dirty) return
        val now = System.currentTimeMillis()
        if (now - lastAutosave < AUTOSAVE_INTERVAL_MS) return
        lastAutosave = now
        save(activeConfig)
    }

    /** Writes config [name] in the background. False when the name belongs to Delicate's own files or to a damaged profile. */
    fun save(name: String = "default"): Boolean {
        if (isReserved(name) || name == unsafe) {
            DelicateMod.logger.warn("[ConfigManager] Not saving config '$name': ${if (isReserved(name)) "the name is Delicate's own file" else "its damaged copy could not be kept"}")
            dirty = false
            return false
        }
        val root = snapshot()

        val f = file(name)
        val json = gson.toJson(root)

        activeConfig = name
        dirty = false
        lastAutosave = System.currentTimeMillis()

        val task =
            Runnable {
                runCatching {
                    f.parentFile?.mkdirs()
                    runCatching { ConfigBackups.beforeReplace(dir, name, f) }.onFailure { DelicateMod.logger.warn("[ConfigManager] Could not back up config '$name'", it) }
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    tmp.writeText(json)
                    Files.move(
                        tmp.toPath(),
                        f.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                }.onFailure { ex ->
                    DelicateMod.logger.error("[ConfigManager] Failed to save config '$name'", ex)
                    // Leave it dirty so the next autosave retries.
                    dirty = true
                }
            }

        runCatching { writer.execute(task) }.onFailure { task.run() }
        return true
    }

    /** Everything [save] writes, as it stands now; [restore] puts it back. */
    fun snapshot(): JsonObject {
        val root = JsonObject()
        root.addProperty("version", SCHEMA_VERSION)
        root.addProperty("keys", KEY_FORMAT)

        // Modules. A plugin that is not loaded keeps what it had, so uninstalling one never costs its settings.
        val modulesObj = JsonObject()
        ModuleManager.modules.forEach { module -> modulesObj.add(moduleKey(module), moduleJson(module)) }
        retainedModules.forEach { (key, saved) -> if (!modulesObj.has(key)) modulesObj.add(key, saved) }
        root.add("modules", modulesObj)
        // Friends live in friends.json now; this copy is only for older builds reading the profile.
        root.add("friends", FriendManager.toJson())
        root.add("globalSettings", GlobalSettings.toJson())
        root.add("macros", MacroManager.toJson())

        // HUD element positions (anchor + offset so they survive window resizes)
        root.add("hud", hudJson().also { hud -> retainedHud.forEach { (key, saved) -> if (!hud.has(key)) hud.add(key, saved) } })

        // What plugins keep for themselves, under their ids.
        root.add("pluginData", JsonObject().also { data -> pluginData.forEach { (id, obj) -> data.add(id, obj) } })

        // Panel positions
        val panelsObj = JsonObject()
        ClickGui.panels.forEach { panel ->
            if (panel.x != Int.MIN_VALUE) panelsObj.add(panel.category.name, panelJson(panel))
        }
        ClickGui.laidOutFor?.takeIf { it != ClickGui.LAYOUT_UNKNOWN }?.let { (scale, width) ->
            panelsObj.addProperty("layoutScale", scale)
            panelsObj.addProperty("layoutWidth", width)
        }
        ClickGui.laidOutTop?.let { panelsObj.addProperty("layoutTop", it) }
        retainedPanels.forEach { (key, saved) -> if (!panelsObj.has(key)) panelsObj.add(key, saved) }
        root.add("panels", panelsObj)
        root.add("windows", WindowLayout.toJson())
        return root
    }

    /** Puts back what [snapshot] took, on the profile in use; an import that failed halfway goes back this way. */
    fun restore(snapshot: JsonObject) = applyRoot(activeConfig, snapshot)

    /** Runs [block] as a config load: the settings it changes are not taken as edits, until it ends however it ends. */
    fun <T> applyingImport(block: () -> T): T {
        loading = true
        try {
            return block()
        } finally {
            loading = false
        }
    }

    fun list(): List<String> {
        if (!dir.exists()) return emptyList()
        return dir
            .listFiles { f -> f.isFile && f.extension == "json" }
            ?.map { it.nameWithoutExtension }
            ?.filterNot { isReserved(it) }
            ?.sorted()
            ?: emptyList()
    }

    /** Each profile's friend list from before friends moved to their own file, for [FriendManager] to merge once. */
    fun friendLists(): List<JsonElement?> = list().map { ConfigBackups.read(file(it))?.get("friends") }

    /** Applies config [name]. False when there is no such config, or it will not read and no backup of it does either. */
    fun load(name: String = "default"): Boolean {
        if (isReserved(name)) return false
        val f = file(name)
        if (!f.exists()) return false
        val root = ConfigBackups.read(f) ?: return recover(name, f)
        applyRoot(name, root)
        return true
    }

    private fun applyRoot(
        name: String,
        root: JsonObject,
    ) {
        loading = true
        try {
            apply(root)
        } finally {
            loading = false
        }
        activeConfig = name
        dirty = false
        lastAutosave = System.currentTimeMillis()
    }

    /**
     * [file] is unreadable: copy it aside, then load the newest readable backup. With no backup the defaults stay, and
     * nothing is saved until something changes.
     */
    private fun recover(
        name: String,
        file: File,
    ): Boolean {
        val copy = runCatching { ConfigBackups.keepDamaged(file) }.onFailure { DelicateMod.logger.error("[ConfigManager] Could not copy damaged config '$name'", it) }.getOrNull()
        if (copy == null) unsafe = name
        val backup = ConfigBackups.newest(dir, name)
        if (backup != null) {
            applyRoot(name, backup)
        } else {
            activeConfig = name
            dirty = false
            lastAutosave = System.currentTimeMillis()
        }
        val kept = copy?.let { "A copy is kept as ${it.name}" } ?: "It could not be copied, so it will not be saved over"
        val outcome = if (backup != null) "the backup from an earlier session is loaded instead" else "there is no backup yet, so settings are at their defaults"
        notice("Config $name could not be read", "$kept; $outcome.")
        return backup != null
    }

    private fun notice(
        title: String,
        detail: String,
    ) {
        DelicateMod.logger.warn("[ConfigManager] $title. $detail")
        val mc = DelicateMod.mc
        mc.execute {
            if (mc.player != null) {
                CommandManager.chat("§c$title.§7 $detail")
            } else {
                SystemToast.add(mc.toastManager, NOTICE, Component.literal(title), Component.literal(detail))
            }
        }
    }

    private fun apply(root: JsonObject) {
        // The file's "keys" tag: this build's GLFW codes, SDL scancodes from 26.3 onwards, or none for older GLFW files.
        val keyFormat = runCatching { root.get("keys")?.asString }.getOrNull()
        loadedKeyFormat = keyFormat

        // Modules, each on its own: one that fails to load is left as it was, and the rest still load.
        root.getAsJsonObject("modules")?.let { modulesObj ->
            ModuleManager.modules.forEach { module ->
                val mObj = ModuleNames.entry(modulesObj, module)?.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                try {
                    loadModule(module, mObj, keyFormat)
                } catch (t: Throwable) {
                    Faults.report(module, t)
                }
            }
        }

        // Entries for plugins that aren't loaded are held until the next save, so uninstalling a plugin for a while
        // keeps its settings.
        retainedModules.clear()
        root.getAsJsonObject("modules")?.let { modulesObj ->
            for ((key, element) in modulesObj.entrySet()) {
                if (PLUGIN_KEY in key && ModuleManager.modules.none { moduleKey(it) == key }) (element as? JsonObject)?.let { retainedModules[key] = it }
            }
        }

        // Plugin data, kept for every plugin this config has seen, and handed to the loaded ones.
        pluginData.clear()
        root.getAsJsonObject("pluginData")?.entrySet()?.forEach { (id, element) -> (element as? JsonObject)?.let { pluginData[id] = it } }
        PluginManager.loaded.forEach { it.data = pluginData(it.info.id) }

        GlobalSettings.loadFromJson(root.get("globalSettings"))
        MacroManager.loadFromJson(root.get("macros"), keyFormat)

        readBlockLists(root)

        // HUD element positions
        retainedHud.clear()
        root.getAsJsonObject("hud")?.let { hud ->
            applyHud(hud)
            for ((key, element) in hud.entrySet()) {
                if (PLUGIN_KEY in key && HudEditor.all.none { it.id == key }) (element as? JsonObject)?.let { retainedHud[key] = it }
            }
        }

        // Panel positions
        retainedPanels.clear()
        root.getAsJsonObject("panels")?.let { panelsObj ->
            ClickGui.panels.forEach { panel ->
                val pObj = panelsObj.getAsJsonObject(panel.category.name)
                if (pObj == null) {
                    // Saved before this category existed, so ColumnLayout places it afresh around the others.
                    panel.x = Int.MIN_VALUE
                    panel.y = Int.MIN_VALUE
                    panel.collapsed = false
                    panel.width = null
                    panel.height = null
                    panel.openAnim = 1f
                    return@forEach
                }
                pObj.get("x")?.asInt?.let { panel.x = it }
                pObj.get("y")?.asInt?.let { panel.y = it }
                panel.collapsed = pObj.get("collapsed")?.asBoolean ?: false
                panel.width = pObj.get("w")?.asInt?.coerceIn(Panel.MIN_WIDTH, Panel.MAX_WIDTH)
                panel.height = pObj.get("h")?.asInt?.coerceAtLeast(0)
                panel.openAnim = if (panel.collapsed) 0f else 1f
            }
            for ((key, element) in panelsObj.entrySet()) {
                if (PLUGIN_KEY in key && ClickGui.panels.none { it.category.name == key }) (element as? JsonObject)?.let { retainedPanels[key] = it }
            }
            // Positions saved without the size they were placed at get laid out again once.
            val scale = panelsObj.get("layoutScale")?.asFloat
            val width = panelsObj.get("layoutWidth")?.asInt
            ClickGui.laidOutFor = if (scale != null && width != null) scale to width else ClickGui.LAYOUT_UNKNOWN
            ClickGui.laidOutTop = panelsObj.get("layoutTop")?.asInt
        }
        WindowLayout.load(root.get("windows"))
    }

    // ---- plugins ----

    /** What the config holds for plugins that are not loaded right now, kept between a load and the next save. */
    private val retainedModules = LinkedHashMap<String, JsonObject>()
    private val retainedHud = LinkedHashMap<String, JsonObject>()
    private val retainedPanels = LinkedHashMap<String, JsonObject>()
    private val pluginData = LinkedHashMap<String, JsonObject>()

    /** The loaded file's key format, for settings applied to a plugin that loads later. */
    private var loadedKeyFormat: String? = null

    /** Plugin keys carry their plugin's id and a colon; the client's own never do. */
    private const val PLUGIN_KEY = ':'

    /** A plugin's modules are stored as `plugin-id:Module`, so a plugin and the client may share a module name. */
    fun moduleKey(module: Module): String = ModuleNames.key(module)

    fun pluginData(id: String): JsonObject = pluginData.getOrPut(id) { JsonObject() }

    /** Gives a plugin that just loaded the settings and places the active config was holding for it. */
    fun applyPlugin(container: PluginContainer) {
        container.modules.forEach { module ->
            val saved = retainedModules.remove(moduleKey(module)) ?: return@forEach
            try {
                loadModule(module, saved, loadedKeyFormat)
            } catch (t: Throwable) {
                Faults.report(module, t)
            }
        }
        (container.parts.map { it.element } + container.elements).forEach { element ->
            retainedHud.remove(element.id)?.let { saved -> applyHud(JsonObject().also { it.add(element.id, saved) }) }
        }
        container.categories.forEach { category ->
            val panel = ClickGui.panels.firstOrNull { it.category === category } ?: return@forEach
            retainedPanels.remove(category.name)?.let { applyPanel(panel, it) }
        }
    }

    private fun panelJson(panel: Panel): JsonObject {
        val pObj = JsonObject()
        pObj.addProperty("x", panel.x)
        pObj.addProperty("y", panel.y)
        if (panel.collapsed) pObj.addProperty("collapsed", true)
        panel.width?.let { pObj.addProperty("w", it) }
        panel.height?.let { pObj.addProperty("h", it) }
        return pObj
    }

    private fun applyPanel(
        panel: Panel,
        pObj: JsonObject,
    ) {
        pObj.get("x")?.asInt?.let { panel.x = it }
        pObj.get("y")?.asInt?.let { panel.y = it }
        panel.collapsed = pObj.get("collapsed")?.asBoolean ?: false
        panel.width = pObj.get("w")?.asInt?.coerceIn(Panel.MIN_WIDTH, Panel.MAX_WIDTH)
        panel.height = pObj.get("h")?.asInt?.coerceAtLeast(0)
        panel.openAnim = if (panel.collapsed) 0f else 1f
    }

    /** Takes a plugin's settings aside before it unloads and its modules stop existing. */
    fun capturePlugin(container: PluginContainer) {
        container.modules.forEach { retainedModules[moduleKey(it)] = moduleJson(it) }
        container.categories.forEach { category ->
            if (category.plugins != setOf(container.info.id)) return@forEach
            val panel = ClickGui.panels.firstOrNull { it.category === category } ?: return@forEach
            if (panel.x != Int.MIN_VALUE) retainedPanels[category.name] = panelJson(panel)
        }
        val hud = hudJson()
        (container.parts.map { it.element } + container.elements).forEach { element ->
            hud.getAsJsonObject(element.id)?.let { retainedHud[element.id] = it }
        }
        markDirty()
    }

    private fun moduleJson(module: Module): JsonObject {
        val mObj = JsonObject()
        mObj.addProperty("enabled", module.enabled)
        mObj.addProperty("key", module.key)
        if (!module.hide.isDefault) mObj.addProperty("drawn", module.drawn)
        val settingsObj = JsonObject()
        module.settings.forEach { SettingCodec.write(settingsObj, it) }
        mObj.add("settings", settingsObj)
        return mObj
    }

    private fun loadModule(
        module: Module,
        mObj: JsonObject,
        keyFormat: String?,
    ) {
        runCatching { mObj.get("key")?.asInt }.getOrNull()?.let { module.key = Binds.load(it, keyFormat) }
        runCatching { mObj.get("drawn")?.asBoolean }.getOrNull()?.let { module.drawn = it } ?: module.hide.reset()

        mObj.getAsJsonObject("settings")?.let { settingsObj ->
            module.settings.forEach { setting ->
                val elem = SettingCodec.find(settingsObj, setting) ?: return@forEach
                readSetting(module, setting, elem, keyFormat)
            }
        }

        runCatching { mObj.get("enabled")?.asBoolean }.getOrNull()?.let { shouldEnable ->
            if (shouldEnable && !module.enabled) {
                module.enable()
            } else if (!shouldEnable && module.enabled) {
                module.disable()
            }
        }
    }

    /** Applies one saved value, warning when it no longer fits the setting. */
    fun readSetting(
        module: Module,
        setting: Setting<*>,
        elem: JsonElement,
        keyFormat: String?,
    ): Boolean {
        val read = SettingCodec.read(setting, elem, keyFormat)
        if (!read) {
            DelicateMod.logger.warn(
                "[ConfigManager] ${module.name} / ${setting.name}: saved value does not fit this setting any more, using the default",
            )
        }
        return read
    }

    /** Where every HUD element sits (anchor and offset, so they survive window resizes) and how big it is. */
    fun hudJson(): JsonObject {
        val hudObj = JsonObject()
        HudEditor.all.forEach { el ->
            val elObj = JsonObject()
            elObj.addProperty("anchorH", el.anchorH.name)
            elObj.addProperty("anchorV", el.anchorV.name)
            elObj.addProperty("offsetX", el.offsetX)
            elObj.addProperty("offsetY", el.offsetY)
            elObj.addProperty("scale", el.scale)
            hudObj.add(el.id, elObj)
        }
        return hudObj
    }

    /** Places the HUD elements [saved] names; a value that is the wrong type or out of bounds never reaches them (see [ImportPlan.cleanHud]). */
    fun applyHud(saved: JsonObject) {
        val hudObj = ImportPlan.cleanHud(saved).first
        HudEditor.all.forEach { el ->
            val elObj = hudObj.getAsJsonObject(el.id) ?: return@forEach
            el.scale = runCatching { elObj.get("scale")?.asFloat }.getOrNull() ?: 1f
            val hName = elObj.get("anchorH")?.asString
            val vName = elObj.get("anchorV")?.asString
            if (hName != null && vName != null) {
                HudEditor.HAnchor.entries
                    .firstOrNull { it.name == hName }
                    ?.let { el.anchorH = it }
                HudEditor.VAnchor.entries
                    .firstOrNull { it.name == vName }
                    ?.let { el.anchorV = it }
                elObj.get("offsetX")?.asInt?.let { el.offsetX = it }
                elObj.get("offsetY")?.asInt?.let { el.offsetY = it }
            } else {
                // Older configs saved an absolute x/y with a left/top anchor.
                elObj.get("x")?.asInt?.let {
                    el.anchorH = HudEditor.HAnchor.LEFT
                    el.offsetX = it.coerceAtLeast(0)
                }
                elObj.get("y")?.asInt?.let {
                    el.anchorV = HudEditor.VAnchor.TOP
                    el.offsetY = it.coerceAtLeast(0)
                }
            }
        }
    }

    /** Search and XRay kept their block lists beside their settings once; a config or code from then still carries them that way. */
    fun readBlockLists(root: JsonObject) {
        ModuleManager.get<Search>()?.let { readLegacyList(root, "searchBlocks", it, it.blocks) }
        ModuleManager.get<XRay>()?.let { readLegacyList(root, "xrayBlocks", it, it.blocks) }
    }

    private fun readLegacyList(
        root: JsonObject,
        key: String,
        module: Module,
        setting: EntityListSetting,
    ) {
        val ids = root.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        val saved =
            root
                .get("modules")
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.let { ModuleNames.entry(it, module) }
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.get("settings")
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
        if (saved != null && SettingCodec.find(saved, setting) != null) return
        // Only ids written as text count, and no more than a list setting takes.
        setting.value =
            ids
                .filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                .take(SettingCodec.MAX_LIST_ENTRIES)
                .mapTo(LinkedHashSet()) { it.asString }
    }
}
