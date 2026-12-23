package dev.delicate.config

import com.google.gson.JsonParser
import net.minecraft.client.Minecraft
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodySubscriber
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Short share codes such as 7K2Q-X9MD for configs kept on the share server (share-server/). The server receives only
 * what a full code carries, which excludes text settings. Calls run off the game thread and answer on it.
 */
object ShareCloud {
    const val DEFAULT_URL = "https://share.delicateclient.dev"

    /** The longest full code that is shared, fetched, pasted or imported: 256 KiB, the server's own limit too. */
    const val MAX_CODE_CHARS = 262_144

    /** Where the server is: Delicate's own, unless a tester set the hidden shareServer global setting. */
    val baseUrl: String get() = GlobalSettings.shareServer.ifBlank { DEFAULT_URL }

    /** Hands a finished call back to the game thread; tests run it in place. */
    @Volatile
    internal var post: (Runnable) -> Unit = { Minecraft.getInstance().execute(it) }

    /** Crockford's base32, as the server hands codes out. */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CODE_LENGTH = 8

    /** What the server says back to an upload or a delete is small; anything longer is cut off unread. */
    private const val MAX_REPLY_CHARS = 16 * 1024
    private val TOKEN = Regex("[A-Za-z0-9_-]{32}")
    private val TIMEOUT: Duration = Duration.ofSeconds(10)

    /** Seconds a whole request may take, body included: the request timeout alone stops at the headers. Tests shorten it. */
    @Volatile
    internal var deadlineSeconds = 15L

    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build() }

    private val worker =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "Delicate Share").apply { isDaemon = true }
        }

    private val inFlight = AtomicInteger()

    /** Whether a share or a fetch is on its way. */
    val busy: Boolean get() = inFlight.get() > 0

    /** A config on the server: its pretty code, and the key that takes it down, which only the upload that stored it gets. */
    class Shared(
        val code: String,
        token: String?,
    ) {
        val token: String? = token?.takeIf { TOKEN.matches(it) }
    }

    /**
     * The code in [text] as the server stores it, or null. Only the XXXX-XXXX form counts, so a profile name is never
     * read as a code. O reads as 0, and I or L as 1.
     */
    fun parseShortCode(text: String): String? {
        val typed = text.trim()
        if (typed.length != CODE_LENGTH + 1 || typed[CODE_LENGTH / 2] != '-') return null
        val code =
            typed
                .filterIndexed { i, _ -> i != CODE_LENGTH / 2 }
                .uppercase()
                .map {
                    when (it) {
                        'O' -> '0'
                        'I', 'L' -> '1'
                        else -> it
                    }
                }.joinToString("")
        return code.takeIf { it.all { c -> c in ALPHABET } }
    }

    fun pretty(code: String): String = code.take(4) + "-" + code.drop(4)

    /** A code as the server stores it, from the XXXX-XXXX form or the stored form itself. */
    private fun stored(code: String): String = parseShortCode(code)
        ?: code.takeIf { it.length == CODE_LENGTH && it.all { c -> c in ALPHABET } }
        ?: throw IOException("that is not a share code")

    /** Puts [fullCode] on the server; [done] gets the short code and its delete key, or why not, on the game thread. */
    fun upload(
        fullCode: String,
        done: (Result<Shared>) -> Unit,
    ) = run(done) {
        if (fullCode.length > MAX_CODE_CHARS) throw IOException("too big to share (256 KiB at most)")
        val request = HttpRequest.newBuilder(uri("/v1/configs")).header("Content-Type", "text/plain; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(fullCode))
        val (status, body) = send(request, MAX_REPLY_CHARS)
        if (status !in 200..201) throw IOException(problem(status, body))
        val reply = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
        val code = runCatching { reply?.get("code")?.asString }.getOrNull()?.let(::parseShortCode) ?: throw IOException("the share server sent back no code")
        Shared(pretty(code), runCatching { reply?.get("token")?.asString }.getOrNull())
    }

    /** The full code behind [shortCode]; [done] gets it, or why not, on the game thread. */
    fun download(
        shortCode: String,
        done: (Result<String>) -> Unit,
    ) = run(done) {
        val code = stored(shortCode)
        val (status, body) = send(HttpRequest.newBuilder(uri("/v1/configs/$code")).GET(), MAX_CODE_CHARS)
        if (status != 200) throw IOException(problem(status, body))
        body.trim().takeIf { it.startsWith(ConfigShare.PREFIX) && it.length <= MAX_CODE_CHARS }
            ?: throw IOException("the share server sent back something that is not a config")
    }

    /** Takes [shortCode] off the server with the key its upload gave; [done] gets false when it was already gone. */
    fun delete(
        shortCode: String,
        token: String,
        done: (Result<Boolean>) -> Unit,
    ) = run(done) {
        val code = stored(shortCode)
        val (status, body) = send(HttpRequest.newBuilder(uri("/v1/configs/$code")).header("Authorization", "Bearer $token").DELETE(), MAX_REPLY_CHARS)
        when (status) {
            204 -> true
            404 -> false
            else -> throw IOException(problem(status, body))
        }
    }

    /** Runs [call] off the game thread. [done] always hears back, and [busy] always comes down, whatever goes wrong. */
    private fun <T> run(
        done: (Result<T>) -> Unit,
        call: () -> T,
    ) {
        inFlight.incrementAndGet()
        val released = AtomicBoolean()
        val release = { if (released.compareAndSet(false, true)) inFlight.decrementAndGet() }
        val task =
            Runnable {
                val result =
                    try {
                        Result.success(call())
                    } catch (t: Throwable) {
                        Result.failure(asProblem(t))
                    }
                try {
                    post(
                        Runnable {
                            try {
                                done(result)
                            } finally {
                                release()
                            }
                        },
                    )
                } catch (t: Throwable) {
                    // The game would not take the answer (it is closing), or [done] itself failed in place: nothing waits now.
                    release()
                }
            }
        try {
            worker.execute(task)
        } catch (t: Throwable) {
            release()
            done(Result.failure(IOException("the share went unanswered")))
        }
    }

    private fun asProblem(t: Throwable): IOException = when (t) {
        is IOException -> t
        is InterruptedException -> IOException("the share went unanswered")
        is URISyntaxException -> IOException("the share server address is not right")
        is IllegalArgumentException -> IOException(t.message ?: "the share server address is not right")
        else -> IOException("the share failed (${t.javaClass.simpleName})")
    }

    /** Only HTTPS goes out, so nobody on the way can swap the config; plain HTTP is for a server on this machine. */
    private fun uri(path: String): URI {
        val uri = URI(baseUrl.trimEnd('/') + path)
        val local = uri.host == "127.0.0.1" || uri.host == "localhost" || uri.host == "[::1]"
        require(uri.scheme == "https" || (uri.scheme == "http" && local)) { "the share server has to be on HTTPS" }
        return uri
    }

    /**
     * Collects a body until it holds [limit] bytes, then stops reading and hands back what it has. 1.21.11 runs on
     * Java 21, which lacks BodySubscribers.limiting (Java 25), so this does its job here.
     */
    private fun capped(limit: Int): BodySubscriber<ByteArray> = object : BodySubscriber<ByteArray> {
        private val out = ByteArrayOutputStream()
        private val body = CompletableFuture<ByteArray>()
        private var subscription: Flow.Subscription? = null

        override fun getBody(): CompletionStage<ByteArray> = body

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(item: List<ByteBuffer>) {
            if (body.isDone) return
            for (buffer in item) {
                val take = minOf(buffer.remaining(), limit - out.size())
                val chunk = ByteArray(take)
                buffer.get(chunk)
                out.write(chunk)
                if (out.size() >= limit) {
                    subscription?.cancel()
                    body.complete(out.toByteArray())
                    return
                }
            }
        }

        override fun onError(throwable: Throwable) {
            body.completeExceptionally(throwable)
        }

        override fun onComplete() {
            body.complete(out.toByteArray())
        }
    }

    /** The status and the body, read no further than [cap] bytes: a longer body is refused rather than held. */
    private fun send(
        request: HttpRequest.Builder,
        cap: Int,
    ): Pair<Int, String> {
        val built =
            request
                .timeout(TIMEOUT)
                .header("User-Agent", "Delicate")
                .build()
        val future = http.sendAsync(built) { capped(cap + 1) }
        val response =
            try {
                future.get(deadlineSeconds, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                future.cancel(true)
                throw IOException("the share server took too long")
            } catch (e: ExecutionException) {
                throw IOException("couldn't reach the share server")
            } catch (e: InterruptedException) {
                future.cancel(true)
                throw e
            }
        val bytes = response.body()
        if (bytes.size > cap) throw IOException("the share server sent back something that is not a config")
        return response.statusCode() to bytes.toString(Charsets.UTF_8)
    }

    private fun problem(
        status: Int,
        body: String,
    ): String {
        val said =
            runCatching { JsonParser.parseString(body).asJsonObject.get("error").asString }
                .getOrNull()
                ?.filter { it >= ' ' && it != '§' }
                ?.take(120)
                ?.ifBlank { null }
        return when (status) {
            403 -> "the server refused this PC's delete key"
            404 -> "no config has that code"
            413 -> "too big to share (256 KiB at most)"
            429 -> said ?: "too many shares; try again later"
            503 -> "the share server is busy; try again in a moment"
            507 -> "the share server is full; try again later"
            else -> said ?: "the share server answered $status"
        }
    }
}
