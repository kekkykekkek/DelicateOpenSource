package dev.delicate.account

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.util.UndashedUuid
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit

/** Microsoft sign-in the way the official launcher does it: a device code, Xbox SISU with a signed device token, then Minecraft's launcher login. */
object MicrosoftAuth {
    /** What the user enters at [uri] to approve the sign-in. */
    class DeviceCode(
        val userCode: String,
        val uri: String,
        internal val deviceCode: String,
        internal val intervalSeconds: Long,
        internal val expiresAt: Long,
    ) {
        /** The approval page with the code already filled in. */
        val directUri: String get() = "$uri?otc=$userCode"
    }

    /** A signed-in Minecraft profile and the Microsoft refresh token that gets it again. */
    class Result(
        val name: String,
        val uuid: UUID,
        val minecraftToken: String,
        val refreshToken: String,
    )

    class AuthException(
        message: String,
    ) : Exception(message)

    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).build() }

    @Volatile private var cancelled = false

    @Volatile private var clockOffset: Duration? = null

    fun cancel() {
        cancelled = true
    }

    /** Asks Microsoft for a code to show the user. */
    fun requestCode(): CompletableFuture<DeviceCode> {
        cancelled = false
        return postForm(DEVICE_CODE_URL, mapOf("client_id" to CLIENT_ID, "scope" to SCOPE, "response_type" to "device_code")).thenApply { o ->
            DeviceCode(
                o["user_code"].asString,
                o["verification_uri"].asString,
                o["device_code"].asString,
                o["interval"]?.asLong ?: DEFAULT_INTERVAL,
                System.currentTimeMillis() + (o["expires_in"]?.asLong ?: DEFAULT_EXPIRY) * MILLIS,
            )
        }
    }

    /** Polls until the user approves [code], then signs in through to Minecraft. */
    fun awaitApproval(code: DeviceCode): CompletableFuture<Result> = poll(code, code.intervalSeconds).thenCompose { tokens -> minecraft(tokens.first, tokens.second) }

    /** Signs in again from a saved refresh token. */
    fun refresh(refreshToken: String): CompletableFuture<Result> = postForm(
        TOKEN_URL,
        mapOf("client_id" to CLIENT_ID, "scope" to SCOPE, "grant_type" to "refresh_token", "refresh_token" to refreshToken),
    ).thenCompose { o -> minecraft(o["access_token"].asString, o["refresh_token"]?.asString ?: refreshToken) }

    private fun poll(
        code: DeviceCode,
        interval: Long,
    ): CompletableFuture<Pair<String, String>> {
        if (cancelled) return CompletableFuture.failedFuture(AuthException("Sign-in cancelled"))
        if (System.currentTimeMillis() > code.expiresAt) return CompletableFuture.failedFuture(AuthException("The code expired; start again"))
        val delayed = CompletableFuture.delayedExecutor(interval, TimeUnit.SECONDS)
        return CompletableFuture.supplyAsync({ }, delayed).thenCompose {
            val body = form(mapOf("client_id" to CLIENT_ID, "grant_type" to "device_code", "device_code" to code.deviceCode))
            http.sendAsync(formRequest(TOKEN_URL, body), HttpResponse.BodyHandlers.ofString()).thenCompose { response ->
                val o = runCatching { JsonParser.parseString(response.body()).asJsonObject }.getOrNull() ?: JsonObject()
                when (val error = o["error"]?.asString) {
                    null -> CompletableFuture.completedFuture(o["access_token"].asString to o["refresh_token"].asString)
                    "authorization_pending" -> poll(code, interval)
                    "slow_down" -> poll(code, interval + SLOW_DOWN_STEP)
                    "authorization_declined", "access_denied" -> CompletableFuture.failedFuture(AuthException("The sign-in was declined"))
                    "expired_token" -> CompletableFuture.failedFuture(AuthException("The code expired; start again"))
                    else -> CompletableFuture.failedFuture(AuthException(o["error_description"]?.asString?.substringBefore('\r') ?: error))
                }
            }
        }
    }

    /** Microsoft token to a device token, SISU's XSTS token, a Minecraft token and the profile. */
    private fun minecraft(
        msToken: String,
        refreshToken: String,
    ): CompletableFuture<Result> {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return offset().thenCompose { deviceToken(keys) }.thenCompose { device ->
            val sisu =
                JsonObject().apply {
                    addProperty("Sandbox", "RETAIL")
                    addProperty("UseModernGamertag", true)
                    addProperty("AppId", CLIENT_ID)
                    addProperty("AccessToken", "t=$msToken")
                    addProperty("DeviceToken", device)
                    add("ProofKey", proofKey(keys))
                    addProperty("RelyingParty", MINECRAFT_RELYING_PARTY)
                }
            postSigned(SISU_URL, sisu, keys, contract = false)
        }.thenCompose { reply ->
            val xsts = reply["AuthorizationToken"].asJsonObject
            val userHash = xsts["DisplayClaims"].asJsonObject["xui"].asJsonArray[0].asJsonObject["uhs"].asString
            val login =
                JsonObject().apply {
                    addProperty("platform", "PC_LAUNCHER")
                    addProperty("xtoken", "XBL3.0 x=$userHash;${xsts["Token"].asString}")
                }
            postJson(MC_LOGIN_URL, login)
        }.thenCompose { mcReply ->
            val mcToken = mcReply["access_token"].asString
            val request = HttpRequest.newBuilder(URI(PROFILE_URL)).header("Authorization", "Bearer $mcToken").timeout(TIMEOUT).GET().build()
            http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply { response ->
                if (response.statusCode() == HTTP_NOT_FOUND) throw AuthException("This Microsoft account does not own Minecraft")
                if (response.statusCode() != HTTP_OK) throw AuthException("Minecraft profile request answered ${response.statusCode()}")
                val o = JsonParser.parseString(response.body()).asJsonObject
                Result(o["name"].asString, UndashedUuid.fromStringLenient(o["id"].asString), mcToken, refreshToken)
            }
        }
    }

    /** An Xbox device token proven by [keys], which SISU needs beside the user's token. */
    private fun deviceToken(keys: KeyPair): CompletableFuture<String> {
        val body =
            JsonObject().apply {
                add(
                    "Properties",
                    JsonObject().apply {
                        addProperty("DeviceType", "Win32")
                        addProperty("Id", "{${UUID.randomUUID()}}")
                        addProperty("AuthMethod", "ProofOfPossession")
                        add("ProofKey", proofKey(keys))
                    },
                )
                addProperty("RelyingParty", "http://auth.xboxlive.com")
                addProperty("TokenType", "JWT")
            }
        return postSigned(DEVICE_URL, body, keys, contract = true).thenApply { it["Token"].asString }
    }

    /** Signatures carry a timestamp Xbox checks, so a wrong local clock is corrected by Microsoft's `Date` header. */
    private fun offset(): CompletableFuture<Duration> {
        clockOffset?.let { return CompletableFuture.completedFuture(it) }
        val request = HttpRequest.newBuilder(URI(LIVE_URL)).timeout(TIMEOUT).GET().build()
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).handle { response, _ ->
            val server = response?.headers()?.firstValue("Date")?.orElse(null)?.let { DateTimeFormatter.RFC_1123_DATE_TIME.parse(it, Instant::from) }
            Duration.between(Instant.now(), server ?: Instant.now()).also { clockOffset = it }
        }
    }

    private fun postSigned(
        url: String,
        body: JsonObject,
        keys: KeyPair,
        contract: Boolean,
    ): CompletableFuture<JsonObject> {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val builder =
            HttpRequest
                .newBuilder(URI(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Signature", signature(URI(url).rawPath, bytes, keys))
                .timeout(TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
        if (contract) builder.header("x-xbl-contract-version", "1")
        return http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString()).thenApply { response ->
            if (response.statusCode() == HTTP_OK) return@thenApply JsonParser.parseString(response.body()).asJsonObject
            throw AuthException(stepError(url, response))
        }
    }

    /** Xbox's request signature: policy 1, a Windows timestamp and an ES256 signature over method, path and body. */
    private fun signature(
        path: String,
        body: ByteArray,
        keys: KeyPair,
    ): String {
        val now = Instant.now().plus(clockOffset ?: Duration.ZERO)
        val stamp = (now.epochSecond + WINDOWS_EPOCH_SECONDS) * FILETIME_PER_SECOND
        val signed = ByteArrayOutputStream()
        DataOutputStream(signed).apply {
            writeInt(1)
            writeByte(0)
            writeLong(stamp)
            writeByte(0)
            write("POST".toByteArray(StandardCharsets.UTF_8))
            writeByte(0)
            write(path.toByteArray(StandardCharsets.UTF_8))
            writeByte(0)
            writeByte(0)
            write(body)
            writeByte(0)
        }
        val ecdsa = Signature.getInstance("SHA256withECDSAinP1363Format").apply { initSign(keys.private) }
        ecdsa.update(signed.toByteArray())
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(1)
            writeLong(stamp)
            write(ecdsa.sign())
        }
        return Base64.getEncoder().encodeToString(header.toByteArray())
    }

    private fun proofKey(keys: KeyPair): JsonObject {
        val point = (keys.public as ECPublicKey).w
        return JsonObject().apply {
            addProperty("kty", "EC")
            addProperty("alg", "ES256")
            addProperty("crv", "P-256")
            addProperty("use", "sig")
            addProperty("x", coordinate(point.affineX))
            addProperty("y", coordinate(point.affineY))
        }
    }

    /** A P-256 coordinate as exactly 32 big-endian bytes, base64url without padding. */
    private fun coordinate(value: BigInteger): String {
        val raw = value.toByteArray()
        val fixed = ByteArray(COORDINATE_BYTES)
        val copy = minOf(raw.size, COORDINATE_BYTES)
        System.arraycopy(raw, raw.size - copy, fixed, COORDINATE_BYTES - copy, copy)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed)
    }

    /** The reason a step failed, readable on screen. */
    fun describe(error: Throwable): String {
        val cause = if (error is CompletionException && error.cause != null) error.cause!! else error
        return (cause as? AuthException)?.message ?: "Sign-in failed: ${cause.message ?: cause.javaClass.simpleName}"
    }

    private fun postForm(
        url: String,
        fields: Map<String, String>,
    ): CompletableFuture<JsonObject> = http.sendAsync(formRequest(url, form(fields)), HttpResponse.BodyHandlers.ofString()).thenApply { response ->
        val o = runCatching { JsonParser.parseString(response.body()).asJsonObject }.getOrNull() ?: throw AuthException("Microsoft answered ${response.statusCode()}")
        o["error"]?.let {
            if (it.asString == "invalid_grant") throw AuthException("Microsoft no longer accepts this sign-in; remove the account and sign in again")
            throw AuthException(o["error_description"]?.asString?.substringBefore('\r') ?: it.asString)
        }
        o
    }

    private fun postJson(
        url: String,
        body: JsonObject,
    ): CompletableFuture<JsonObject> {
        val request =
            HttpRequest
                .newBuilder(URI(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply { response ->
            if (response.statusCode() == HTTP_OK) return@thenApply JsonParser.parseString(response.body()).asJsonObject
            throw AuthException(stepError(url, response))
        }
    }

    private fun stepError(
        url: String,
        response: HttpResponse<String>,
    ): String {
        val body = runCatching { JsonParser.parseString(response.body()).asJsonObject }.getOrNull()
        val xErr = body?.get("XErr")?.asLong ?: response.headers().firstValue("X-Err").orElse(null)?.toLongOrNull()
        return when (xErr) {
            XERR_NO_XBOX -> "This Microsoft account has no Xbox profile; sign in at xbox.com once first"
            XERR_COUNTRY -> "Xbox Live is not available in this account's country"
            XERR_ADULT_CHECK, XERR_ADULT_CHECK_UNDER_18 -> "This account must finish adult verification on xbox.com first"
            XERR_CHILD -> "This is a child account; an adult must add it to a family first"
            else -> "${URI(url).host} answered ${response.statusCode()}"
        }
    }

    private fun formRequest(
        url: String,
        body: String,
    ): HttpRequest = HttpRequest
        .newBuilder(URI(url))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .timeout(TIMEOUT)
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build()

    private fun form(fields: Map<String, String>): String = fields.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }

    /** The Minecraft launcher's own Microsoft client, so no app of our own needs Mojang's approval. */
    private const val CLIENT_ID = "00000000402b5328"
    private const val SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
    private const val LIVE_URL = "https://login.live.com/"
    private const val DEVICE_CODE_URL = "https://login.live.com/oauth20_connect.srf"
    private const val TOKEN_URL = "https://login.live.com/oauth20_token.srf"
    private const val DEVICE_URL = "https://device.auth.xboxlive.com/device/authenticate"
    private const val SISU_URL = "https://sisu.xboxlive.com/authorize"
    private const val MINECRAFT_RELYING_PARTY = "rp://api.minecraftservices.com/"
    private const val MC_LOGIN_URL = "https://api.minecraftservices.com/launcher/login"
    private const val PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile"
    private const val DEFAULT_INTERVAL = 5L
    private const val DEFAULT_EXPIRY = 900L
    private const val SLOW_DOWN_STEP = 5L
    private const val MILLIS = 1000L
    private const val WINDOWS_EPOCH_SECONDS = 11644473600L
    private const val FILETIME_PER_SECOND = 10_000_000L
    private const val COORDINATE_BYTES = 32
    private const val HTTP_OK = 200
    private const val HTTP_NOT_FOUND = 404
    private const val XERR_NO_XBOX = 2148916233L
    private const val XERR_COUNTRY = 2148916235L
    private const val XERR_ADULT_CHECK = 2148916236L
    private const val XERR_ADULT_CHECK_UNDER_18 = 2148916237L
    private const val XERR_CHILD = 2148916238L
    private val TIMEOUT: Duration = Duration.ofSeconds(15)
}
