package dev.delicate.util.webhook

import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Delivers alerts off the game thread, one queue per destination. Messages that pile up are merged into one. A 429
 * waits as long as asked, network failures and 5xx are retried a few times, and any other refusal is dropped and
 * reported once.
 */
object WebhookSender {
    /** One POST of a JSON body; tests swap it for a stub. */
    fun interface Transport {
        fun post(
            url: String,
            json: String,
        ): Reply
    }

    /** The service's answer: its status, its body, and how long it asked to wait when it said 429. */
    class Reply(
        val status: Int,
        val body: String = "",
        val retryAfterMs: Long? = null,
    )

    /** How an alert fared, for whoever wants to say so: a test command, or chat after a failure. */
    fun interface Listener {
        fun delivered(
            destination: Destination,
            ok: Boolean,
            problem: String?,
        )
    }

    @Volatile
    internal var transport: Transport = HttpTransport

    /** Called on the delivery thread after each send. */
    @Volatile
    var listener: Listener? = null

    /** Shortest wait between two messages to one destination. */
    @Volatile
    internal var gapMs = DEFAULT_GAP_MS

    private val lock = ReentrantLock()

    /** Signalled whenever a lane gains an alert or a send finishes. */
    private val changed = lock.newCondition()
    private val lanes = LinkedHashMap<String, Lane>()
    private var worker: Thread? = null

    private class Lane(
        val destination: Destination,
    ) {
        val pending = ArrayDeque<Alert>()
        var readyAt = 0L
        var failures = 0
        var dropped = 0
    }

    /** Queues [alert] for [destination]; a full queue drops it and says so in the next message. */
    fun send(
        destination: Destination,
        alert: Alert,
    ) {
        lock.withLock {
            val lane = lanes.getOrPut(destination.key) { Lane(destination) }
            if (lane.pending.size >= MAX_PENDING) {
                lane.dropped++
                return
            }
            lane.pending.addLast(alert)
            if (worker?.isAlive != true) {
                worker = Thread(::run, "Delicate Webhooks").apply { isDaemon = true }.also { it.start() }
            }
            changed.signalAll()
        }
    }

    /** Alerts waiting in every queue. */
    fun waiting(): Int = lock.withLock { lanes.values.sumOf { it.pending.size } }

    /** Drops everything waiting, as when the module is switched off. */
    fun clear() {
        lock.withLock {
            lanes.clear()
            changed.signalAll()
        }
    }

    /** What one message carries: the alerts taken from a lane, and how many it had dropped before them. */
    private class Batch(
        val lane: Lane,
        val alerts: List<Alert>,
        val dropped: Int,
    ) {
        fun all(): List<Alert> = if (dropped == 0) alerts else listOf(Alert("Alerts dropped", "$dropped alerts came faster than they could be sent", DROPPED_COLOR)) + alerts
    }

    private fun run() {
        while (true) deliver(next() ?: return)
    }

    private fun next(): Batch? = lock.withLock { nextLocked() }

    /** The next lane due and what it has waiting; null once nothing has waited for a while, which ends the thread. */
    private fun nextLocked(): Batch? {
        var idleSince = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            val busy = lanes.values.filter { it.pending.isNotEmpty() }
            val due = busy.firstOrNull { it.readyAt <= now }
            if (due != null) {
                val room = if (due.dropped > 0) Webhooks.MAX_BATCH - 1 else Webhooks.MAX_BATCH
                val alerts = ArrayList<Alert>(room)
                while (alerts.size < room && due.pending.isNotEmpty()) alerts.add(due.pending.removeFirst())
                val batch = Batch(due, alerts, due.dropped)
                due.dropped = 0
                return batch
            }
            if (busy.isEmpty()) {
                if (now - idleSince >= IDLE_EXIT_MS) {
                    worker = null
                    return null
                }
                changed.await(IDLE_EXIT_MS, TimeUnit.MILLISECONDS)
            } else {
                idleSince = now
                changed.await((busy.minOf { it.readyAt } - now).coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun deliver(batch: Batch) {
        val lane = batch.lane
        val destination = lane.destination
        val reply = runCatching { transport.post(destination.url(), destination.payload(batch.all())) }.getOrElse { Reply(NETWORK_ERROR, it.javaClass.simpleName) }
        val now = System.currentTimeMillis()
        var problem: String? = null
        lock.withLock {
            when {
                reply.status in OK_RANGE -> {
                    lane.failures = 0
                    lane.readyAt = now + gapMs
                }

                reply.status == TOO_MANY -> {
                    requeue(batch)
                    lane.readyAt = now + (reply.retryAfterMs ?: RETRY_MS).coerceIn(gapMs, MAX_WAIT_MS)
                }

                reply.status == NETWORK_ERROR || reply.status >= SERVER_ERROR -> {
                    lane.failures++
                    if (lane.failures <= MAX_RETRIES) {
                        requeue(batch)
                        lane.readyAt = now + RETRY_MS * lane.failures
                    } else {
                        lane.failures = 0
                        lane.readyAt = now + gapMs
                        problem = if (reply.status == NETWORK_ERROR) "could not be reached (${reply.body})" else "kept failing (${reply.status})"
                    }
                }

                else -> {
                    lane.readyAt = now + gapMs
                    problem = refusal(destination, reply.status)
                }
            }
            changed.signalAll()
        }
        val finished = reply.status in OK_RANGE || problem != null
        if (finished) {
            val _ = runCatching { listener?.delivered(destination, problem == null, problem) }
        }
    }

    /** Puts [batch] back at the front of its lane, in order, for the next try, with its drop count. */
    private fun requeue(batch: Batch) {
        for (alert in batch.alerts.asReversed()) batch.lane.pending.addFirst(alert)
        batch.lane.dropped += batch.dropped
    }

    /** What a refusal most likely means, without ever naming the address or the token. */
    private fun refusal(
        destination: Destination,
        status: Int,
    ): String = when {
        destination is Destination.Discord && (status == NOT_FOUND || status == UNAUTHORIZED) -> "refused it ($status): the webhook was deleted or the URL is wrong"
        destination is Destination.Telegram && status == UNAUTHORIZED -> "refused it ($status): the bot token is wrong"
        destination is Destination.Telegram && (status == BAD_REQUEST || status == FORBIDDEN) -> "refused it ($status): check the chat, and that the bot was added to it"
        else -> "refused it ($status)"
    }

    /** The JDK's own client: no redirects, short timeouts, a plain agent that says nothing about you. */
    private object HttpTransport : Transport {
        private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build() }

        override fun post(
            url: String,
            json: String,
        ): Reply {
            val request =
                HttpRequest
                    .newBuilder(URI(url))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Delicate")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString())
            val body = response.body().orEmpty()
            return Reply(response.statusCode(), body, if (response.statusCode() == TOO_MANY) retryAfter(response.headers().firstValue("Retry-After").orElse(null), body) else null)
        }

        /** Discord and Telegram each say how long to wait, in the header or in the body. */
        private fun retryAfter(
            header: String?,
            body: String,
        ): Long? {
            header?.toDoubleOrNull()?.let { return (it * MS).toLong() }
            val json = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            val seconds =
                json.get("retry_after")?.asDouble
                    ?: json.getAsJsonObject("parameters")?.get("retry_after")?.asDouble
                    ?: return null
            return (seconds * MS).toLong()
        }
    }

    private val TIMEOUT: Duration = Duration.ofSeconds(10)
    private val OK_RANGE = 200..299
    private const val MS = 1000.0
    private const val NETWORK_ERROR = -1
    private const val BAD_REQUEST = 400
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403
    private const val NOT_FOUND = 404
    private const val TOO_MANY = 429
    private const val SERVER_ERROR = 500
    private const val MAX_PENDING = 50
    private const val MAX_RETRIES = 3
    private const val DEFAULT_GAP_MS = 1_200L
    private const val RETRY_MS = 5_000L
    private const val MAX_WAIT_MS = 60_000L
    private const val IDLE_EXIT_MS = 60_000L
    private const val DROPPED_COLOR = 0x888888
}
