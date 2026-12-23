package dev.delicate.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.module.Faults
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.util.input.Keys
import net.fabricmc.loader.api.FabricLoader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Configs as share codes: one line of text that can be pasted into Discord, a forum post or a file,
 * and imported with a click.
 */
object ConfigShare {
    const val PREFIX = "DLC1:"

    /** The share server deletes a config nobody has loaded for 180 days; players are told when they share. */
    const val EXPIRY = "Codes nobody loads for 180 days are deleted."
    const val FORMAT = 1

    /** Nor does a config inflate past this; anything that does is refused unread. */
    private const val MAX_JSON_BYTES = 4 * 1024 * 1024

    class Options(
        /** Module names to share; null shares the whole config. */
        val modules: Collection<Module>? = null,
        val binds: Boolean = false,
    )

    class Exported(
        val code: String,
        val modules: Int,
        val settings: Int,
    )

    fun export(options: Options = Options()): Exported {
        val root = JsonObject()
        root.addProperty("format", FORMAT)
        root.addProperty("client", "Delicate")
        // Marks the binds as SDL scancodes, so older clients that use GLFW codes convert them.
        root.addProperty("keys", Keys.SDL_FORMAT)

        val full = options.modules == null
        root.addProperty("scope", if (full) "full" else "partial")

        val scope = options.modules ?: ModuleManager.modules
        val modulesObj = JsonObject()
        var settingCount = 0
        for (module in scope) {
            val mObj = JsonObject()
            mObj.addProperty("enabled", module.enabled)
            if (options.binds) mObj.addProperty("key", module.key)

            val settingsObj = JsonObject()
            for (setting in module.settings) {
                if (!ImportPlan.shareable(setting, options.binds) || setting.isDefault) continue
                SettingCodec.write(settingsObj, setting)
                settingCount++
            }
            if (settingsObj.size() > 0) mObj.add("settings", settingsObj)
            modulesObj.add(ConfigManager.moduleKey(module), mObj)
        }
        root.add("modules", modulesObj)

        // The HUD layout belongs to a whole setup, or to the HUD module that owns it.
        if (full || scope.any { it.name == "HUD" }) root.add("hud", ConfigManager.hudJson())

        return Exported(PREFIX + encode(root.toString()), scope.size, settingCount)
    }

    /** What a code became once applied: the profile it was saved as, and the one in use before, which is still saved. */
    class Applied(
        val profile: String,
        val previous: String,
        val modules: Int,
        val settings: Int,
    )

    /** The one import waiting to be applied, shown to the player as its preview. */
    private var pending: Pending? = null

    /**
     * Reads and fully checks [source], fetching a short code first, and keeps it as the pending import. Nothing changes
     * until [apply]. [done] runs on the game thread.
     */
    fun prepare(
        source: ImportSource,
        done: (Result<Pending>) -> Unit,
    ) {
        pending = null
        val text =
            try {
                when (source) {
                    is ImportSource.ShortCode -> null
                    is ImportSource.SharedFile -> readShared(source.name)
                    is ImportSource.Clipboard -> DelicateMod.mc.keyboardHandler.clipboard
                    is ImportSource.Pasted -> source.text
                }
            } catch (e: Exception) {
                return done(Result.failure(IllegalArgumentException("could not read ${(source as? ImportSource.SharedFile)?.name ?: "it"}")))
            }
        val inner = if (source is ImportSource.ShortCode) source else ImportSource.pasted(text.orEmpty())
        if (inner is ImportSource.ShortCode) {
            val pretty = ShareCloud.pretty(inner.code)
            val profile =
                when (source) {
                    is ImportSource.SharedFile -> source.name
                    is ImportSource.Clipboard -> source.profile ?: pretty
                    else -> pretty
                }
            ShareCloud.download(inner.code) { fetched -> done(fetched.mapCatching { pend(source, it, profile) }) }
            return
        }
        val profile =
            when (source) {
                is ImportSource.SharedFile -> source.name
                is ImportSource.Clipboard -> source.profile ?: "shared"
                else -> "shared"
            }
        done(runCatching { pend(source, text.orEmpty(), profile) })
    }

    private fun readShared(name: String): String {
        val file = File(sharedDir, "$name.txt")
        require(file.length() <= ShareCloud.MAX_CODE_CHARS + 1024) { "too long to be a config" }
        return file.readText()
    }

    private fun pend(
        source: ImportSource,
        text: String,
        profile: String,
    ): Pending {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("nothing to import: copy a share code first")
        if (PREFIX !in trimmed) throw IllegalArgumentException("that is not a share code (a short one looks like 7K2Q-X9MD)")
        val plan = ImportPlan.build(decode(trimmed), ModuleManager.modules) { kind, id -> EntityListSetting.isKnown(kind, id) }
        return Pending(source, Pending.idOf(trimmed), plan, ImportPreview.of(plan, profile), profile, System.currentTimeMillis()).also { pending = it }
    }

    /** The pending import a confirm for [source] (and [id], when given) is for, or null when there is none or it is too old. */
    fun confirm(
        source: ImportSource,
        id: String?,
        now: Long = System.currentTimeMillis(),
    ): Pending? = pending?.takeIf { it.matches(source, id, now) }

    fun cancel() {
        pending = null
    }

    /**
     * Applies [pending] as a new profile. The current profile is saved first, saving is held off meanwhile, and any
     * failure rolls everything back.
     */
    fun apply(pending: Pending): Result<Applied> {
        val plan = pending.plan
        val previous = ConfigManager.activeName()
        ConfigManager.save(previous)
        val before = ConfigManager.snapshot()
        val name = uniqueProfile(pending.profile, ConfigManager.list(), ConfigManager::isReserved)
        try {
            ConfigManager.applyingImport {
                for (change in plan.changes) {
                    val module = change.module
                    for (setting in module.settings) if (ImportPlan.shareable(setting, change.withBinds)) setting.reset()
                    for ((setting, value) in change.values) {
                        check(SettingCodec.read(setting, value, plan.sdl)) { "${module.name} / ${setting.name} did not load" }
                    }
                    change.key?.let { module.key = Binds.load(it, plan.sdl) }
                    // Settings first: onEnable reads them.
                    when (change.enabled) {
                        true -> if (!module.enabled) module.enable()
                        false -> if (module.enabled) module.disable()
                        null -> {}
                    }
                }
                plan.hud?.let(ConfigManager::applyHud)
                plan.legacy?.let(ConfigManager::readBlockLists)
            }
            if (!ConfigManager.save(name)) throw IllegalStateException("could not save as $name")
        } catch (t: Throwable) {
            val _ = runCatching { ConfigManager.restore(before) }.onFailure { val _ = runCatching { Faults.report("Config import rollback", it) } }
            // Faults rethrows what the JVM itself ran out of; the setup is back as it was either way.
            if (t !is VirtualMachineError) Faults.report("Config import", t)
            return Result.failure(IllegalStateException("applying it failed (${t.javaClass.simpleName}); your setup is as it was"))
        }
        if (this.pending === pending) this.pending = null
        return Result.success(Applied(name, previous, plan.changes.size, plan.settingCount))
    }

    /** Where `.config export` writes codes as files, one code per file. */
    val sharedDir: File get() = FabricLoader.getInstance().configDir.resolve("delicate").resolve("shared").toFile()

    /** The code on the clipboard, shared or saved to [file] too; the returned line says what happened. */
    fun shareToClipboard(
        options: Options = Options(),
        file: String? = null,
    ): String {
        val exported = export(options)
        if (exported.code.length > ShareCloud.MAX_CODE_CHARS) return "§c${tooBig(exported.code)}"
        DelicateMod.mc.keyboardHandler.clipboard = exported.code
        val what = describe(exported)
        if (file == null) return "§5Share code§r copied: $what, ${exported.code.length} characters. Paste it anywhere; import with §f.config import"
        val clean = file.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "config" }
        sharedDir.mkdirs()
        val target = File(sharedDir, "$clean.txt")
        target.writeText(exported.code)
        return "§5Exported§r $what to §fshared/${target.name}§r (also copied)"
    }

    /** How a share went: the short code (pretty) or why not, the long code, and whether this PC can take the short one down. */
    class ShareResult(
        val code: String?,
        val longCode: String,
        val what: String,
        val problem: String?,
        val canTakeDown: Boolean,
    )

    /**
     * Delete keys for codes shared from this PC; see [ShareTokens]. Kept outside config/ because people send each other
     * that folder. Keys an older build kept there are moved on first use.
     */
    private val tokens by lazy {
        val loader = FabricLoader.getInstance()
        ShareTokens(loader.gameDir.resolve(".delicate").resolve("share-tokens.json").toFile()).also { keys ->
            runCatching { keys.adopt(loader.configDir.resolve("delicate").resolve("share-tokens.json").toFile()) }
        }
    }

    private fun describe(exported: Exported) = "${exported.modules} module${if (exported.modules == 1) "" else "s"}, ${exported.settings} changed setting${if (exported.settings == 1) "" else "s"}"

    private fun tooBig(code: String) = "this config is too big to share (${(code.length + 1023) / 1024} KiB of 256 KiB); share fewer modules with ${CommandManager.PREFIX}config share <modules>"

    /**
     * Uploads the config and copies its short code, keeping the delete key on this PC. If the server is unreachable the
     * full code is copied instead. [done] runs on the game thread.
     */
    fun share(
        options: Options = Options(),
        done: (ShareResult) -> Unit,
    ) {
        val exported = export(options)
        val what = describe(exported)
        if (exported.code.length > ShareCloud.MAX_CODE_CHARS) return done(ShareResult(null, exported.code, what, tooBig(exported.code), false))
        ShareCloud.upload(exported.code) { result ->
            result
                .onSuccess { shared ->
                    val stored = ShareCloud.parseShortCode(shared.code)
                    if (stored != null) shared.token?.let { val _ = runCatching { tokens.put(stored, it) } }
                    DelicateMod.mc.keyboardHandler.clipboard = shared.code
                    val canTakeDown = shared.token != null || (stored != null && runCatching { tokens.get(stored) }.getOrNull() != null)
                    done(ShareResult(shared.code, exported.code, what, null, canTakeDown))
                }.onFailure { e ->
                    DelicateMod.mc.keyboardHandler.clipboard = exported.code
                    done(ShareResult(null, exported.code, what, e.message ?: "the share failed", false))
                }
        }
    }

    /** The chat line for [result]: the code is public, and how to take it down. */
    fun shareLine(result: ShareResult): String {
        val code = result.code
        if (code == null) {
            if (result.longCode.length > ShareCloud.MAX_CODE_CHARS) return "§c${result.problem}"
            return "§cCould not share online: ${result.problem}.§r The full code is copied instead (${result.what}, ${result.longCode.length} characters)"
        }
        val first = "§5Share code §f$code§r copied (${result.what}). §7It is public: anyone with the code can load this config. $EXPIRY"
        return if (result.canTakeDown) {
            "$first §f${CommandManager.PREFIX}config unshare $code§7 takes it down."
        } else {
            "$first This config was shared before, so this PC cannot take the code down."
        }
    }

    /** Takes [shortCode] (as the server stores it) off the server with this PC's delete key; [done] gets the line to show. */
    fun unshare(
        shortCode: String,
        done: (ok: Boolean, line: String) -> Unit,
    ) {
        val pretty = ShareCloud.pretty(shortCode)
        val token =
            runCatching { tokens.get(shortCode) }.getOrNull()
                ?: return done(false, "§cThis PC has no delete key for §f$pretty§c; only the PC that shared it can take it down.")
        ShareCloud.delete(shortCode, token) { result ->
            result
                .onSuccess { removed ->
                    val _ = runCatching { tokens.remove(shortCode) }
                    done(true, if (removed) "§5Removed §f$pretty§r: the code no longer loads." else "§f$pretty§7 was already gone.")
                }.onFailure { done(false, "§cCould not take §f$pretty§c down: ${it.message}") }
        }
    }

    /** The codes this PC can take down, as XXXX-XXXX. */
    fun sharedCodes(): List<String> = runCatching { tokens.codes() }.getOrDefault(emptyList()).map(ShareCloud::pretty)

    internal fun encode(json: String): String {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray())
    }

    /** The config in [code], refused unread when the text is longer than one share code can be. */
    internal fun decode(code: String): JsonObject {
        val text = code.trim()
        require(text.length <= ShareCloud.MAX_CODE_CHARS) { "too long to be a config" }
        val start = text.indexOf(PREFIX)
        require(start >= 0) { "no config code found (it starts with $PREFIX)" }
        val body = text.substring(start + PREFIX.length).filterNot { it.isWhitespace() }

        val packed =
            runCatching { Base64.getUrlDecoder().decode(body) }.getOrNull()
                ?: throw IllegalArgumentException("the code is damaged; copy all of it")

        val json = ByteArrayOutputStream()
        runCatching {
            GZIPInputStream(ByteArrayInputStream(packed)).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    json.write(buffer, 0, read)
                    require(json.size() <= MAX_JSON_BYTES) { "too large to be a config" }
                }
            }
        }.onFailure { throw IllegalArgumentException(it.message?.takeIf { m -> "config" in m } ?: "the code is damaged; copy all of it") }

        return runCatching { JsonParser.parseString(json.toString(Charsets.UTF_8)).asJsonObject }.getOrNull()
            ?: throw IllegalArgumentException("the code is damaged; copy all of it")
    }
}
