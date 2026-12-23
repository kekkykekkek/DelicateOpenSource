package dev.delicate.account

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.authlib.minecraft.UserApiService
import com.mojang.authlib.services.MinecraftServicesDiscoveryService
import com.mojang.util.UndashedUuid
import dev.delicate.DelicateMod
import dev.delicate.mixin.accessor.MinecraftSessionAccessor
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.User
import net.minecraft.client.multiplayer.ProfileKeyPairManager
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment
import net.minecraft.client.multiplayer.chat.report.ReportingContext
import net.minecraft.core.UUIDUtil
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Optional
import java.util.UUID

/**
 * A saved login: an offline name, a pasted session token, or a Microsoft refresh token. [locked] keeps a sealed token
 * this computer cannot open, so it is written back unchanged.
 */
class Account(
    val type: Type,
    val name: String,
    val uuid: UUID,
    val token: String,
    val locked: String = "",
) {
    enum class Type { OFFLINE, SESSION, MICROSOFT }
}

/** Saved accounts and switching the game's session between them; kept in their own file, outside config profiles and share codes. */
object AccountManager {
    private val file: File = FabricLoader.getInstance().configDir.resolve("delicate").resolve("accounts.json").toFile()
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).build() }
    private val validName = Regex("[A-Za-z0-9_]{3,16}")

    val accounts = ArrayList<Account>()
    private var loaded = false

    /** Tokens saved in the clear, from before they were sealed, are sealed in the file the moment it is read. */
    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        var plain = false
        val unopened = ArrayList<String>()
        runCatching {
            val root = JsonParser.parseString(file.readText()).asJsonObject
            for (element in root.getAsJsonArray("accounts")) {
                val o = element.asJsonObject
                val name = o["name"].asString
                val stored = o["token"]?.asString ?: ""
                plain = plain || SecretStore.isPlain(stored)
                val token = SecretStore.open(stored)
                if (token == null) unopened.add(name)
                accounts.add(Account(Account.Type.valueOf(o["type"].asString), name, UUID.fromString(o["uuid"].asString), token ?: "", if (token == null) stored else ""))
            }
        }.onFailure { DelicateMod.logger.warn("Could not read accounts.json", it) }
        if (unopened.isNotEmpty()) {
            DelicateMod.logger.warn("The saved sign-ins of {} were sealed on another computer or Windows account and cannot be opened here", unopened.joinToString())
        }
        if (plain) save()
    }

    /** Written whole and moved into place, tokens sealed, so a crash mid-write leaves the old file rather than half a new one. */
    private fun save() {
        val list = JsonArray()
        for (account in accounts) {
            list.add(
                JsonObject().apply {
                    addProperty("type", account.type.name)
                    addProperty("name", account.name)
                    addProperty("uuid", account.uuid.toString())
                    val stored = if (account.token.isNotEmpty()) SecretStore.seal(account.token) else account.locked
                    if (stored.isNotEmpty()) addProperty("token", stored)
                },
            )
        }
        runCatching {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(JsonObject().apply { add("accounts", list) }))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { DelicateMod.logger.error("Could not save accounts.json", it) }
    }

    /** Null when added, otherwise why not. */
    fun addOffline(name: String): String? {
        val clean = name.trim()
        if (!validName.matches(clean)) return "A name is 3 to 16 letters, digits or underscores"
        if (accounts.any { it.type == Account.Type.OFFLINE && it.name.equals(clean, ignoreCase = true) }) return "$clean is already saved"
        accounts.add(Account(Account.Type.OFFLINE, clean, UUIDUtil.createOfflinePlayerUUID(clean), ""))
        save()
        return null
    }

    /** Looks the token's profile up off the main thread; [done] runs on the main thread with null, or why it failed. */
    fun addSession(
        token: String,
        done: (String?) -> Unit,
    ) {
        val clean = token.trim().removePrefix("Bearer").trim()
        if (clean.isEmpty()) {
            done("Paste a session token first")
            return
        }
        val request =
            HttpRequest
                .newBuilder(URI(PROFILE_URL))
                .header("Authorization", "Bearer $clean")
                .timeout(TIMEOUT)
                .GET()
                .build()
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete { response, error ->
            var failure: String? =
                when {
                    error != null -> "Could not reach Mojang: ${error.message}"
                    response.statusCode() == HTTP_UNAUTHORIZED -> "That token is not valid, or has expired"
                    response.statusCode() == HTTP_NOT_FOUND -> "That account does not own Minecraft"
                    response.statusCode() != HTTP_OK -> "Mojang answered ${response.statusCode()}"
                    else -> null
                }
            var account: Account? = null
            if (failure == null) {
                runCatching {
                    val o = JsonParser.parseString(response.body()).asJsonObject
                    account = Account(Account.Type.SESSION, o["name"].asString, UndashedUuid.fromStringLenient(o["id"].asString), clean)
                }.onFailure { failure = "Could not read the profile Mojang sent" }
            }
            DelicateMod.mc.execute {
                account?.let { added ->
                    accounts.removeIf { it.type == Account.Type.SESSION && it.uuid == added.uuid }
                    accounts.add(added)
                    save()
                }
                done(failure)
            }
        }
    }

    /** Keeps a finished Microsoft sign-in, replacing an older one for the same profile. */
    fun addMicrosoft(result: MicrosoftAuth.Result): Account {
        val account = Account(Account.Type.MICROSOFT, result.name, result.uuid, result.refreshToken)
        accounts.removeIf { it.type == Account.Type.MICROSOFT && it.uuid == result.uuid }
        accounts.add(account)
        save()
        return account
    }

    /** A Microsoft account signs in afresh from its refresh token first; [done] runs on the main thread with null, or why it failed. */
    fun loginMicrosoft(
        account: Account,
        done: (String?) -> Unit,
    ) {
        if (account.token.isEmpty()) {
            done(LOCKED)
            return
        }
        MicrosoftAuth.refresh(account.token).whenComplete { result, error ->
            DelicateMod.mc.execute {
                if (error != null) {
                    done(MicrosoftAuth.describe(error))
                    return@execute
                }
                val fresh = addMicrosoft(result)
                applySession(fresh.name, fresh.uuid, result.minecraftToken, offline = false)
                done(null)
            }
        }
    }

    fun remove(account: Account) {
        accounts.remove(account)
        save()
    }

    /**
     * Switches the game's session to an offline or session-token [account]; Microsoft ones go through [loginMicrosoft].
     * Null once switched, otherwise why not.
     */
    fun login(account: Account): String? {
        val offline = account.type == Account.Type.OFFLINE
        if (!offline && account.token.isEmpty()) return LOCKED
        applySession(account.name, account.uuid, if (offline) OFFLINE_TOKEN else account.token, offline)
        return null
    }

    /** Servers joined from now on see this profile, and chat is signed with its keys. */
    private fun applySession(
        name: String,
        uuid: UUID,
        token: String,
        offline: Boolean,
    ) {
        val mc = DelicateMod.mc
        val user = User(name, uuid, token, Optional.empty(), Optional.empty())
        val api =
            if (offline) {
                UserApiService.OFFLINE
            } else {
                runCatching { MinecraftServicesDiscoveryService.create(mc.proxy, false, SharedConstants.getCurrentVersion().id()).createUserApiService(token) }.getOrDefault(UserApiService.OFFLINE)
            }

        @Suppress("CAST_NEVER_SUCCEEDS")
        val session = mc as MinecraftSessionAccessor
        session.delicateSetUser(user)
        session.delicateSetUserApiService(api)
        session.delicateSetProfileKeyPairManager(
            if (offline) ProfileKeyPairManager.EMPTY_KEY_MANAGER else ProfileKeyPairManager.create(api, user, mc.gameDirectory.toPath()),
        )
        session.delicateSetReportingContext(ReportingContext.create(ReportEnvironment.local(), api))
    }

    fun isCurrent(account: Account): Boolean = DelicateMod.mc.user.profileId == account.uuid

    private const val LOCKED =
        "Its saved token was sealed on another computer or Windows account and cannot be opened here: sign in or add it again"
    private const val PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile"
    private const val OFFLINE_TOKEN = "0"
    private const val HTTP_OK = 200
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_NOT_FOUND = 404
    private val TIMEOUT: Duration = Duration.ofSeconds(10)
}
