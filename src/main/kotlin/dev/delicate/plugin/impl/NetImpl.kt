package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.api.HttpResult
import dev.delicate.plugin.api.PluginNet
import dev.delicate.plugin.guard.Budget
import org.slf4j.LoggerFactory
import java.util.concurrent.Executors

class NetImpl(
    private val ctx: PluginContextImpl,
    private val hosts: List<String>,
) : PluginNet {
    private var inFlight = 0
    private val started = ArrayDeque<Long>()

    override fun get(
        url: String,
        callback: (HttpResult) -> Unit,
    ) = start("GET", url, null, null, callback)

    override fun post(
        url: String,
        body: String,
        contentType: String,
        callback: (HttpResult) -> Unit,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        require(bytes.size <= HttpsClient.MAX_BODY) { "request body is larger than 1 MB" }
        start("POST", url, bytes, contentType, callback)
    }

    private fun start(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        callback: (HttpResult) -> Unit,
    ) {
        val uri = NetPolicy.check(url, hosts)
        val now = System.nanoTime()
        while (started.isNotEmpty() && now - started.first() > 60_000_000_000L) started.removeFirst()
        check(started.size < MAX_PER_MINUTE) { "at most $MAX_PER_MINUTE requests a minute" }
        check(inFlight < MAX_IN_FLIGHT) { "at most $MAX_IN_FLIGHT requests at once" }
        started.addLast(now)
        inFlight++
        logger.info("Plugin {} {} {}", ctx.id, method, uri.host)

        executor.execute {
            val result =
                try {
                    val response = HttpsClient.request(method, uri, body, contentType)
                    HttpResult(response.status, response.body.toString(Charsets.UTF_8), null)
                } catch (e: Exception) {
                    HttpResult(0, "", Names.clean(e.message ?: e.javaClass.simpleName).take(200))
                }
            DelicateMod.mc.execute {
                inFlight--
                if (!ctx.handle.closed) ctx.call(Budget.TICK) { callback(result) }
            }
        }
    }

    private companion object {
        const val MAX_IN_FLIGHT = 4
        const val MAX_PER_MINUTE = 60
        val logger = LoggerFactory.getLogger("Delicate/Plugins")
        val executor =
            Executors.newFixedThreadPool(4) { r -> Thread(r, "Delicate-PluginNet").apply { isDaemon = true } }
    }
}
