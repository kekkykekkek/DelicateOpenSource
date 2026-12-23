package dev.delicate.plugin

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.event.EventBus
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.hud.HudPart
import dev.delicate.module.Module
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.guard.Budget
import dev.delicate.plugin.guard.GuardedPlugin
import dev.delicate.plugin.guard.PluginGuard
import dev.delicate.plugin.impl.PluginRuntime
import dev.delicate.plugin.verify.JarReader
import dev.delicate.plugin.verify.PluginPipeline
import dev.delicate.plugin.verify.PluginRejected
import dev.delicate.plugin.verify.PreparedPlugin
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.ModMetadata
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.network.chat.Component
import org.objectweb.asm.ClassReader
import java.io.ByteArrayInputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.jar.JarFile
import java.util.zip.ZipInputStream

/**
 * Finds plugins, loads them, and takes them back out again.
 *
 * Plugins arrive two ways and are the same thing once loaded:
 * - a jar in `delicate/plugins/`, written in Java or Kotlin. Loaded, unloaded and reloaded while the game runs.
 *   No mixins. Its main class decides its [PluginAccess]: full, or sandboxed (checked before it runs and held to
 *   the permissions it lists). Either kind runs only once the user approved that build; see [admitted].
 * - a Fabric mod declaring a `delicate` entrypoint. Fabric handles its mixins, dependencies and load order;
 *   Delicate only registers what it contributes.
 *
 * Nothing a plugin does is trusted: a plugin that throws while loading is marked [PluginState.FAILED] with the
 * reason on its row, its half-finished registrations are taken back, and the client carries on.
 */
object PluginManager {
    val directory: Path = FabricLoader.getInstance().gameDir.resolve("delicate").resolve("plugins")

    private val logger = DelicateMod.logger

    val plugins = mutableListOf<PluginContainer>()

    val loaded: List<PluginContainer> get() = plugins.filter { it.state == PluginState.LOADED }

    /** Bumped whenever the plugin list or a plugin's state changes, for GUI caches. */
    var revision: Int = 0
        private set

    /** Copies of loaded jars; a jar is never run in place, so a new build can be dropped over it while it runs. */
    private val copies: Path = FabricLoader.getInstance().gameDir.resolve("delicate").resolve("cache").resolve("plugins")

    private val prefsFile: Path get() = directory.resolve("plugins.json")

    /** Ids the user unloaded, kept unloaded across restarts. */
    private val disabled = LinkedHashSet<String>()

    /** What the user approved, per plugin: the build (its SHA-256) and what it was allowed. */
    private val approvals by lazy { PluginApprovals(directory.resolve("approved.json").toFile()) }

    /**
     * Set with `-Ddelicate.plugins.dev=<folder>`: jars there reload when they change. In a dev run they load without
     * approval; in a released client each plugin there is approved once, and its new builds keep that approval.
     */
    val devDirectory: Path? = System.getProperty("delicate.plugins.dev")?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath() }

    private const val FULL_ACCESS = "full"

    /** A run from the client's own source; only then may dev-folder jars skip approval altogether. */
    private val devRun: Boolean by lazy { FabricLoader.getInstance().isDevelopmentEnvironment }

    private var autoReloadOn = false

    /** Reload a jar when a new build of it lands in the folder, load new ones, and drop removed ones. */
    var autoReload: Boolean
        get() = autoReloadOn
        set(value) {
            autoReloadOn = value
            savePrefs()
        }

    /** Discovery and first load, after the config is read; each plugin takes what the config holds for it as it loads. */
    fun init() {
        runCatching { Files.createDirectories(directory) }
            .onFailure { logger.error("[Plugins] Could not create $directory", it) }
        clearCopies()
        loadPrefs()
        PluginRuntime.containerOf = ::byId
        devDirectory?.let { dev ->
            runCatching { Files.createDirectories(dev) }
            logger.warn(if (devRun) "[Plugins] Dev folder $dev: its jars load without approval" else "[Plugins] Dev folder $dev: new builds of approved plugins load without asking again")
        }

        discoverMods()
        discoverFiles()

        startAll()
        EventBus.on<ClientTickEvent>(this) { tick() }

        val ok = plugins.count { it.state == PluginState.LOADED }
        val bad = plugins.count { it.state == PluginState.FAILED }
        val waiting = plugins.count { it.state == PluginState.AWAITING }
        if (plugins.isNotEmpty()) {
            logger.info("[Plugins] $ok loaded${if (bad > 0) ", $bad failed" else ""}${if (waiting > 0) ", $waiting need approval" else ""} from $directory")
        }
    }

    /** Ticks between looks at the folder while [autoReload] is on. */
    private const val WATCH_TICKS = 20

    fun byId(id: String): PluginContainer? = plugins.firstOrNull { it.info.id.equals(id, ignoreCase = true) }

    /** Rescans the folder: unloads file plugins, forgets them, and loads what is there now. Mod plugins keep running. */
    fun reloadAll() {
        plugins.filter { it.source == PluginSource.FILE }.forEach { container ->
            unload(container)
            plugins.remove(container)
        }
        touch()

        discoverFiles()
        startAll()
    }

    /** Loads every pending plugin, dependencies first, except those the user turned off and what depends on them. */
    private fun startAll() {
        order().filter { it.state == PluginState.PENDING }.forEach { container ->
            if (isDisabled(container)) {
                container.state = PluginState.UNLOADED
                touch()
                return@forEach
            }
            val off =
                container.info.depends.firstNotNullOfOrNull { id ->
                    byId(id)?.takeIf { it.state == PluginState.UNLOADED || it.state == PluginState.AWAITING }
                }
            if (off != null) {
                container.state = PluginState.UNLOADED
                container.heldBy = off.info.id
                touch()
                return@forEach
            }
            load(container)
        }
    }

    fun isDisabled(container: PluginContainer): Boolean = disabled.any { it.equals(container.info.id, ignoreCase = true) }

    /** Unloads [container] because the user asked, and keeps it unloaded across restarts. */
    fun disable(container: PluginContainer): List<PluginContainer> {
        val gone = unload(container)
        if (disabled.add(container.info.id)) savePrefs()
        return gone
    }

    /** Loads [container] because the user asked, and forgets that it was turned off. */
    fun enable(container: PluginContainer) {
        if (disabled.removeIf { it.equals(container.info.id, ignoreCase = true) }) savePrefs()
        load(container)
    }

    /** Unloads and loads one plugin; a file plugin is read again from disk. Plugins depending on it reload after it. */
    fun reload(container: PluginContainer): PluginContainer {
        if (disabled.removeIf { it.equals(container.info.id, ignoreCase = true) }) savePrefs()
        val riders = dependents(container)
        unload(container)
        // Reloaded below from their jars, rather than brought back by the load as an unload would.
        riders.forEach { it.heldBy = null }
        val fresh = reloadOne(container)
        riders.forEach(::reloadOne)
        return fresh
    }

    private fun reloadOne(container: PluginContainer): PluginContainer {
        if (container.source != PluginSource.FILE || container.file == null) {
            load(container)
            return container
        }

        plugins.remove(container)
        val fresh = readFile(container.file) ?: return container
        plugins.add(fresh)
        load(fresh)
        return fresh
    }

    /** Loaded plugins that depend on [container], directly or through each other, each after what it depends on. */
    fun dependents(container: PluginContainer): List<PluginContainer> {
        val found = LinkedHashSet<PluginContainer>()

        fun visit(of: PluginContainer) {
            loaded
                .filter { other -> other !in found && other.info.depends.any { it.equals(of.info.id, ignoreCase = true) } }
                .forEach {
                    found.add(it)
                    visit(it)
                }
        }
        visit(container)
        return found.toList()
    }

    fun load(container: PluginContainer) {
        if (container.state == PluginState.LOADED) return
        container.heldBy = null

        PluginApi.incompatibility(container.info.api)?.let {
            fail(container, it)
            return
        }

        PluginApi.minecraftIncompatibility(container.info.minecraft)?.let {
            fail(container, it)
            return
        }

        missingDependency(container)?.let {
            fail(container, "needs plugin \"$it\", which is not loaded")
            return
        }

        if (!admitted(container)) return
        if (container.access == PluginAccess.SANDBOXED) return loadSandboxed(container)

        // A file plugin runs from a fresh copy of its jar each time it loads.
        if (container.source == PluginSource.FILE && container.classLoader == null && container.file != null) {
            try {
                container.classLoader = newLoader(container)
            } catch (t: Throwable) {
                fail(container, "could not be read: ${reason(t)}", t)
                return
            }
        }

        val instance =
            try {
                container.instance ?: construct(container)
            } catch (t: Throwable) {
                fail(container, "could not be created: ${reason(t)}", t)
                return
            }

        container.instance = instance
        instance.container = container
        container.data = ConfigManager.pluginData(container.info.id)

        try {
            instance.onLoad()
        } catch (t: Throwable) {
            container.unregisterAll()
            fail(container, "failed while loading: ${reason(t)}", t)
            return
        }

        loaded(container)
    }

    private fun loaded(container: PluginContainer) {
        container.state = PluginState.LOADED
        container.error = null
        container.reasons = emptyList()
        ConfigManager.applyPlugin(container)
        touch()
        logger.info("[Plugins] Loaded ${container.info.name} ${container.info.version} (${container.access.display.lowercase()})")

        // Plugins this one's unload took down, or that waited for it, come back with it.
        plugins.filter { it.heldBy == container.info.id && it.state == PluginState.UNLOADED }.forEach(::load)
    }

    /** Runs a verified plugin's classes under its guard; all it reaches goes through its [PluginContextImpl]. */
    private fun loadSandboxed(container: PluginContainer) {
        val prepared = container.prepared ?: return fail(container, container.error ?: "was rejected")
        val manifest = prepared.manifest
        val guard = GuardedPlugin(manifest.id)
        val handle = PluginHandle(manifest.id)
        val context = PluginContextImpl(manifest.id, handle, ::sandboxLog, guard, manifest.granted, directory.resolve("data").toFile(), manifest.net)
        container.guard = guard
        container.handle = handle
        container.context = context

        val plugin =
            PluginGuard.call(guard, Budget.LOAD) {
                val made =
                    try {
                        prepared.loader.loadClass(manifest.main).getDeclaredConstructor().newInstance() as Plugin
                    } catch (e: InvocationTargetException) {
                        throw e.targetException
                    }
                made.onLoad(context)
                made
            }
        if (plugin == null) {
            handle.close()
            container.unregisterAll()
            fail(container, "failed while loading: ${guard.log.lastOrNull() ?: "no reason given"}")
            return
        }
        container.sandboxed = plugin
        loaded(container)
    }

    private fun sandboxLog(
        id: String,
        level: LogLevel,
        message: String,
    ) = when (level) {
        LogLevel.INFO -> logger.info("[Plugins] [{}] {}", id, message)
        LogLevel.WARN -> logger.warn("[Plugins] [{}] {}", id, message)
        LogLevel.ERROR -> logger.error("[Plugins] [{}] {}", id, message)
    }

    /**
     * Whether [container] may run. Fabric mods and dev-run jars always may; any other jar needs the user's approval of
     * this build. A sandboxed plugin's new build keeps its approval while it asks for nothing new; a full-access one
     * asks again, unless it is in the dev folder.
     */
    private fun admitted(container: PluginContainer): Boolean {
        if (container.source != PluginSource.FILE || (container.dev && devRun)) return true
        val sha = container.sha256 ?: return false
        val approval = approvals[container.info.id]
        val asked = requested(container)
        val why =
            when {
                approval == null -> "new: it runs once you approve it"

                approval.permissions != asked || approval.net != container.netHosts.sorted() ->
                    if (container.access == PluginAccess.FULL) "it now asks for full access" else "it now asks for different permissions"

                approval.sha256 != sha && container.access == PluginAccess.FULL && !container.dev -> "a new build: it runs once you approve it"

                else -> null
            }
        if (why != null) {
            if (container.state != PluginState.AWAITING) {
                container.state = PluginState.AWAITING
                container.error = why
                container.reasons = listOf(why)
                touch()
                notify("${container.info.name} needs approval", "approve it on the Plugins tab of the ClickGUI")
            }
            return false
        }
        if (approval!!.sha256 != sha) {
            approvals[container.info.id] = approval.copy(sha256 = sha)
            if (!container.dev) notify("${container.info.name} updated", "now ${container.info.version}")
        }
        return true
    }

    /** What [container] asks for, as an approval records it. */
    private fun requested(container: PluginContainer): List<String> = if (container.access == PluginAccess.FULL) {
        listOf(FULL_ACCESS)
    } else {
        container.permissions.map { it.id }.sorted()
    }

    /** The user approved [container] in the Plugins window: this build, with what it asks for, may run. */
    fun approve(container: PluginContainer) {
        if (container.state != PluginState.AWAITING) return
        val sha = container.sha256 ?: return
        approvals[container.info.id] = Approval(sha, requested(container), container.netHosts.sorted(), enabled = true)
        if (disabled.removeIf { it.equals(container.info.id, ignoreCase = true) }) savePrefs()
        container.state = PluginState.PENDING
        container.error = null
        container.reasons = emptyList()
        load(container)
    }

    /** A sandboxed plugin its guard gave up on: unloaded and left stopped, with the reason. */
    private fun stopped(
        container: PluginContainer,
        reason: String,
    ) {
        unloadOne(container)
        container.state = PluginState.STOPPED
        container.error = "stopped: $reason"
        container.reasons = listOf("stopped: $reason")
        touch()
        notify("${container.info.name} was stopped", reason)
    }

    private val toastId = SystemToast.SystemToastId(6_000L)

    /** In chat while playing; as a toast in the menus, where chat is not shown. */
    private fun notify(
        title: String,
        message: String,
    ) {
        val mc = Minecraft.getInstance()
        if (mc.player != null) {
            CommandManager.chat("§e${PluginInfo.clean(title)}§7: ${PluginInfo.clean(message)}")
        } else {
            runCatching { SystemToast.add(mc.gui.toastManager(), toastId, Component.literal(PluginInfo.clean(title)), Component.literal(PluginInfo.clean(message))) }
        }
    }

    /**
     * Unloads [container] and, first, every loaded plugin that depends on it, since they run on its classes.
     * Returns everything unloaded, dependents first.
     */
    fun unload(container: PluginContainer): List<PluginContainer> {
        if (container.state != PluginState.LOADED) return emptyList()
        val riders = dependents(container)
        riders.asReversed().forEach {
            unloadOne(it)
            it.heldBy = container.info.id
        }
        unloadOne(container)
        return riders.asReversed() + container
    }

    private fun unloadOne(container: PluginContainer) {
        if (container.state != PluginState.LOADED) return

        // Settings first: once the modules are gone, so is what they held.
        ConfigManager.capturePlugin(container)

        if (container.access == PluginAccess.SANDBOXED) {
            val plugin = container.sandboxed
            val guard = container.guard
            if (plugin != null && guard != null) PluginGuard.call(guard, Budget.TICK) { plugin.onUnload() }
            container.handle?.close()
        } else {
            runCatching { container.instance?.onUnload() }
                .onFailure { logger.error("[Plugins] ${container.info.name} threw while unloading", it) }
        }

        container.unregisterAll()

        release(container)

        container.state = PluginState.UNLOADED
        touch()
        logger.info("[Plugins] Unloaded ${container.info.name}")
    }

    private fun touch() {
        revision++
    }

    private fun fail(
        container: PluginContainer,
        message: String,
        cause: Throwable? = null,
    ) {
        container.state = PluginState.FAILED
        container.error = message
        release(container)
        touch()
        if (cause == null) {
            logger.warn("[Plugins] ${container.info.name} $message")
        } else {
            logger.error("[Plugins] ${container.info.name} $message", cause)
        }
    }

    /** A file plugin's classes, loader and jar copy, let go once it stops running; the next load starts fresh. */
    private fun release(container: PluginContainer) {
        if (container.access == PluginAccess.SANDBOXED) {
            container.sandboxed = null
            container.handle = null
            container.context = null
            // The verified bytes stay; the classes go with their loader.
            container.prepared = container.prepared?.let { PreparedPlugin(it.manifest, it.sha256, it.loader.fresh()) }
            return
        }
        if (container.source != PluginSource.FILE) return
        container.instance = null
        runCatching { container.classLoader?.close() }
        container.classLoader = null
        container.copy?.let { runCatching { Files.deleteIfExists(it) } }
        container.copy = null
    }

    /** The message on a throwable, or its class when it has none (NPEs, NoClassDefFoundError). */
    private fun reason(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    private fun construct(container: PluginContainer): DelicatePlugin {
        val loader = container.classLoader ?: javaClass.classLoader
        val clazz = Class.forName(container.info.mainClass, true, loader)
        if (!DelicatePlugin::class.java.isAssignableFrom(clazz)) {
            throw PluginException("${container.info.mainClass} does not extend DelicatePlugin")
        }

        // A Kotlin `object` has no usable constructor; its single instance is INSTANCE.
        val singleton = runCatching { clazz.getDeclaredField("INSTANCE").also { it.isAccessible = true }.get(null) }.getOrNull()
        val instance = singleton ?: clazz.getDeclaredConstructor().also { it.isAccessible = true }.newInstance()
        return instance as DelicatePlugin
    }

    private fun missingDependency(container: PluginContainer): String? = container.info.depends.firstOrNull { needed ->
        plugins.none { it.info.id.equals(needed, ignoreCase = true) && it.state == PluginState.LOADED }
    }

    /** Dependencies before dependents. A cycle or a missing dependency is left to [load] to report. */
    private fun order(): List<PluginContainer> {
        val pending = plugins.toMutableList()
        val sorted = ArrayList<PluginContainer>(pending.size)
        val placed = HashSet<String>()

        while (pending.isNotEmpty()) {
            val ready =
                pending.filter { container ->
                    container.info.depends.none { needed ->
                        pending.any { it.info.id.equals(needed, ignoreCase = true) } && !placed.contains(needed.lowercase())
                    }
                }
            // A dependency cycle: nothing is ready, so take the rest in discovery order.
            if (ready.isEmpty()) {
                sorted.addAll(pending)
                break
            }
            ready.forEach {
                sorted.add(it)
                placed.add(it.info.id.lowercase())
            }
            pending.removeAll(ready)
        }
        return sorted
    }

    // ---- discovery ----

    private fun discoverFiles() {
        discoverFiles(directory, dev = false)
        devDirectory?.let { discoverFiles(it, dev = true) }
    }

    private fun discoverFiles(
        folder: Path,
        dev: Boolean,
    ) {
        jars(folder).sortedBy { it.name }.forEach { file ->
            if (plugins.any { it.file == file }) return@forEach
            readFile(file, dev)?.let { plugins.add(it) }
        }
    }

    private fun jars(folder: Path): List<File> = folder
        .toFile()
        .listFiles { file: File -> file.isFile && file.extension.equals("jar", ignoreCase = true) }
        ?.toList()
        .orEmpty()

    /**
     * Reads one jar and prepares a container without running any of its code: manifest, hash and, for a sandboxed
     * plugin, the class check, so a rejection shows before anything loads.
     */
    private fun readFile(
        file: File,
        dev: Boolean = file.toPath().parent != directory,
    ): PluginContainer? {
        val bytes =
            try {
                if (file.length() > JarReader.MAX_JAR_BYTES) throw PluginException("is larger than ${JarReader.MAX_JAR_BYTES / 1024 / 1024} MB")
                file.readBytes()
            } catch (t: Throwable) {
                logger.warn("[Plugins] Skipping ${file.name}: ${reason(t)}")
                return null
            }
        val info =
            try {
                JarFile(file).use { jar ->
                    val entry =
                        jar.getJarEntry(PluginInfo.FILE_NAME)
                            ?: throw PluginException("has no ${PluginInfo.FILE_NAME}, so it is not a Delicate plugin")
                    jar.getInputStream(entry).use(PluginInfo::read)
                }
            } catch (t: Throwable) {
                logger.warn("[Plugins] Skipping ${file.name}: ${reason(t)}")
                return null
            }

        byId(info.id)?.let { existing ->
            logger.warn("[Plugins] Skipping ${file.name}: id \"${info.id}\" is already used by ${existing.file?.name ?: existing.info.name}")
            return null
        }

        val access = accessOf(bytes, info.mainClass)
        val container =
            PluginContainer(info, PluginSource.FILE, file, null, access, dev).also {
                it.stamp = stamp(file)
                it.sha256 = sha256(bytes)
            }
        if (access == PluginAccess.SANDBOXED) {
            try {
                container.prepared = PluginPipeline.prepare(bytes)
            } catch (e: PluginRejected) {
                container.state = PluginState.FAILED
                container.reasons = e.reasons
                container.error = "rejected: ${container.reasons.firstOrNull() ?: "no reason given"}"
                logger.warn("[Plugins] ${info.name} was rejected:\n  ${container.reasons.joinToString("\n  ")}")
            }
        }
        return container
    }

    /** Sandboxed when the main class extends the sandbox's `Plugin`, through any of the jar's own classes. */
    private fun accessOf(
        jar: ByteArray,
        mainClass: String,
    ): PluginAccess {
        val classes = HashMap<String, ByteArray>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(jar)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name.endsWith(".class")) classes[entry.name.removeSuffix(".class")] = zip.readNBytes(JarReader.MAX_ENTRY_BYTES)
                }
            }
        }
        var name = mainClass.replace('.', '/')
        repeat(16) {
            val bytes = classes[name] ?: return PluginAccess.FULL
            val parent = runCatching { ClassReader(bytes).superName }.getOrNull() ?: return PluginAccess.FULL
            if (parent == SANDBOX_BASE) return PluginAccess.SANDBOXED
            name = parent
        }
        return PluginAccess.FULL
    }

    private const val SANDBOX_BASE = "dev/delicate/plugin/api/Plugin"

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private var copyCount = 0

    /**
     * A loader over a copy of the plugin's jar, named `plugin:<id>` so its frames say whose they are in any stack
     * trace.
     */
    private fun newLoader(container: PluginContainer): URLClassLoader {
        val file = container.file!!
        val info = container.info
        Files.createDirectories(copies)
        val copy = copies.resolve("${info.id}-${++copyCount}-${System.currentTimeMillis()}.jar")
        container.stamp = stamp(file)
        Files.copy(file.toPath(), copy, StandardCopyOption.REPLACE_EXISTING)
        container.copy = copy
        return PluginClassLoader("plugin:${info.id}", copy.toFile(), javaClass.classLoader) {
            info.depends.mapNotNull { id -> byId(id)?.takeIf { it.state == PluginState.LOADED }?.classLoader }
        }
    }

    /** Copies left by the last session, which still held them open when it closed. */
    private fun clearCopies() {
        copies.toFile().listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun stamp(file: File): Long = file.lastModified() * 31 + file.length()

    // ---- the folder, watched ----

    private var watchTicks = 0

    /** Jars that were not plugins, or clashed, at the stamp they had; looked at again only once they change. */
    private val unreadable = HashMap<File, Long>()

    /** New stamps seen once; acted on when the next look finds the same, so a jar still being written is left alone. */
    private val settling = HashMap<File, Long>()

    private fun tick() {
        for (container in plugins.toList()) {
            if (container.state != PluginState.LOADED || container.access != PluginAccess.SANDBOXED) continue
            container.context?.tick()
            val guard = container.guard ?: continue
            if (guard.disabled) stopped(container, guard.disableReason ?: "stopped")
        }
        if (++watchTicks % WATCH_TICKS != 0) return
        if (autoReload) watch(directory, dev = false)
        devDirectory?.let { watch(it, dev = true) }
    }

    private fun watch(
        folder: Path,
        dev: Boolean,
    ) {
        val jars = jars(folder).toSet()

        for (container in plugins.filter { it.source == PluginSource.FILE && it.dev == dev }) {
            val file = container.file ?: continue
            if (file !in jars) {
                settling.remove(file)
                unload(container)
                plugins.remove(container)
                touch()
                CommandManager.chat("§7Removed §f${container.info.name}§7: its jar is gone")
                continue
            }
            val now = stamp(file)
            if (now == container.stamp || !settled(file, now)) continue
            container.stamp = now
            if (container.state == PluginState.UNLOADED) continue
            val fresh = reload(container)
            CommandManager.chat("§7Reloaded §f${fresh.info.name} ${fresh.info.version}§7: ${describe(fresh)}")
        }

        for (file in jars) {
            val now = stamp(file)
            if (plugins.any { it.file == file } || unreadable[file] == now || !settled(file, now)) continue
            val fresh = readFile(file, dev)
            if (fresh == null) {
                unreadable[file] = now
                continue
            }
            plugins.add(fresh)
            touch()
            startAll()
            CommandManager.chat("§7Found §f${fresh.info.name} ${fresh.info.version}§7: ${describe(fresh)}")
        }
    }

    private fun describe(container: PluginContainer): String = when (container.state) {
        PluginState.LOADED -> "loaded"
        PluginState.AWAITING -> "§eneeds approval on the Plugins tab of the ClickGUI"
        else -> "§c${container.error ?: container.state.display.lowercase()}"
    }

    private fun settled(
        file: File,
        stamp: Long,
    ): Boolean {
        if (settling[file] == stamp) {
            settling.remove(file)
            return true
        }
        settling[file] = stamp
        return false
    }

    // ---- choices kept across restarts ----

    private fun loadPrefs() {
        val file = prefsFile.toFile()
        if (!file.isFile) return
        runCatching {
            val json = JsonParser.parseString(file.readText()).asJsonObject
            json.getAsJsonArray("disabled")?.forEach { disabled.add(it.asString) }
            autoReloadOn = json.get("autoReload")?.asBoolean ?: false
        }.onFailure { logger.warn("[Plugins] Could not read $file: ${reason(it)}") }
    }

    private fun savePrefs() {
        val json = JsonObject()
        json.addProperty("autoReload", autoReload)
        json.add("disabled", JsonArray().also { array -> disabled.forEach(array::add) })
        runCatching { Files.writeString(prefsFile, GsonBuilder().setPrettyPrinting().create().toJson(json)) }
            .onFailure { logger.warn("[Plugins] Could not save $prefsFile: ${reason(it)}") }
    }

    // ---- crash reports ----

    /** Delicate's part of a crash report: the version, every plugin, and any whose code is in [cause]'s stack trace. */
    fun crashDetails(cause: Throwable?): String = buildString {
        val all = plugins.toList()
        append("\n\n-- Delicate --\n")
        append("Version: ${DelicateMod.VERSION}\n")
        if (all.isEmpty()) {
            append("Plugins: none\n")
            return@buildString
        }
        append("Plugins:\n")
        all.forEach {
            val from = if (it.source == PluginSource.FILE) it.file?.name else "Fabric mod"
            append("\t${it.info.id} ${it.info.version} (${it.state.display}, ${it.access.display.lowercase()}, $from)\n")
        }
        val suspects = suspects(cause, all)
        if (suspects.isNotEmpty()) append("Plugin code in the stack trace: ${suspects.joinToString { "${it.info.name} ${it.info.version}" }}\n")
    }

    /** Plugins with a frame in [cause] or its causes: by loader name for jars, by package for Fabric-mod plugins. */
    private fun suspects(
        cause: Throwable?,
        all: List<PluginContainer>,
    ): List<PluginContainer> {
        val found = LinkedHashSet<PluginContainer>()
        var t = cause
        var depth = 0
        while (t != null && depth++ < 8) {
            for (frame in t.stackTrace) {
                val loader = frame.classLoaderName
                all.firstOrNull { container ->
                    (loader != null && loader == "plugin:${container.info.id}") ||
                        (container.source == PluginSource.MOD && frame.className.startsWith(container.info.mainClass.substringBeforeLast('.') + "."))
                }?.let(found::add)
            }
            t = t.cause
        }
        return found.toList()
    }

    /** A plugin module threw while [what] ("turning on"); it is left off and the user told. */
    internal fun moduleFailed(
        module: Module,
        what: String,
        cause: Throwable,
    ) {
        val plugin = module.pluginOwner?.let(::byId)?.info?.name ?: module.pluginOwner
        logger.error("[Plugins] $plugin: ${module.name} failed $what", cause)
        CommandManager.chat("§c$plugin: §f${module.name} §cfailed $what §7(${reason(cause)})")
    }

    /** A plugin's HUD part failed to draw [EventBus.FAULT_LIMIT] frames in a row and was switched off. */
    internal fun partFailed(
        part: HudPart,
        cause: Throwable,
    ) {
        val plugin = plugins.firstOrNull { part in it.parts }?.info?.name ?: "A plugin"
        logger.warn("[Plugins] $plugin: HUD part ${part.element.id} kept failing and was switched off")
        CommandManager.chat("§c$plugin: §f${part.element.displayName} §ckept failing to draw and was switched off §7(${reason(cause)})")
    }

    /** Whether [owner], a listener's owner on the bus, belongs to a plugin. */
    internal fun ownsListener(owner: Any?): Boolean = pluginOf(owner) != null

    private fun pluginOf(owner: Any?): PluginContainer? = when (owner) {
        is DelicatePlugin -> plugins.firstOrNull { it.instance === owner }
        is Module -> owner.pluginOwner?.let(::byId)
        is Module.Persistent -> owner.module.pluginOwner?.let(::byId)
        else -> null
    }

    /**
     * A plugin's listener failed [EventBus.FAULT_LIMIT] times in a row and was removed. Switches its module off, on the
     * client thread, and tells the user which plugin it was.
     */
    internal fun listenerRemoved(
        owner: Any?,
        event: String,
        cause: Throwable,
    ) {
        val plugin = pluginOf(owner) ?: return
        val what =
            when (owner) {
                is Module -> owner.name
                is Module.Persistent -> owner.module.name
                else -> "a $event listener"
            }
        Minecraft.getInstance().execute {
            (owner as? Module)?.disable()
            CommandManager.chat("§c${plugin.info.name}: §f$what §ckept failing on $event and was switched off §7(${reason(cause)})")
        }
        logger.warn("[Plugins] ${plugin.info.name}: $what kept failing on $event and was switched off")
    }

    /**
     * Fabric mods that declare `"delicate": ["com.example.Plugin"]` in their entrypoints. Fabric has constructed them
     * by the time we ask, so their container starts with an instance and no class loader of its own.
     */
    private fun discoverMods() {
        val entrypoints =
            runCatching {
                FabricLoader.getInstance().getEntrypointContainers("delicate", DelicatePlugin::class.java)
            }.getOrElse {
                logger.error("[Plugins] Failed to read 'delicate' entrypoints", it)
                return
            }

        entrypoints.forEach { entry ->
            val metadata = entry.provider.metadata
            val instance =
                runCatching { entry.entrypoint }.getOrElse {
                    logger.error("[Plugins] Mod ${metadata.id} has a broken 'delicate' entrypoint", it)
                    return@forEach
                }

            val info = modInfo(metadata, instance.javaClass.name)
            if (byId(info.id) != null) {
                logger.warn("[Plugins] Skipping mod ${metadata.id}: id \"${info.id}\" is already taken")
                return@forEach
            }
            plugins.add(PluginContainer(info, PluginSource.MOD, null, null).also { it.instance = instance })
        }
    }

    private fun modInfo(
        metadata: ModMetadata,
        mainClass: String,
    ): PluginInfo {
        val declaredApi =
            metadata
                .getCustomValue("delicate:api")
                ?.let { runCatching { it.asNumber.toInt() }.getOrNull() }
                ?: PluginApi.VERSION

        return PluginInfo(
            id = metadata.id,
            name = metadata.name?.takeIf { it.isNotBlank() } ?: metadata.id,
            version = metadata.version.friendlyString,
            description = metadata.description ?: "",
            authors = metadata.authors.map { it.name },
            url = metadata.contact.get("sources").orElse(metadata.contact.get("homepage").orElse("")),
            mainClass = mainClass,
            api = declaredApi,
            depends = emptyList(),
        )
    }
}

/**
 * Loads a plugin jar's classes, with the client's own loader as parent.
 *
 * Parent first, so there is one copy of Minecraft, Kotlin and Delicate; then its own jar, then the plugins it
 * [depends][PluginInfo.depends] on. Closing it releases the jar, which Windows needs before it can be overwritten.
 */
private class PluginClassLoader(
    name: String,
    file: File,
    parent: ClassLoader,
    private val dependencies: () -> List<ClassLoader>,
) : URLClassLoader(name, arrayOf(file.toURI().toURL()), parent) {
    override fun findClass(name: String): Class<*> {
        try {
            return super.findClass(name)
        } catch (missing: ClassNotFoundException) {
            for (loader in dependencies()) {
                try {
                    return loader.loadClass(name)
                } catch (_: ClassNotFoundException) {
                }
            }
            throw missing
        }
    }
}
