package dev.delicate.config

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareCloudTest {
    private lateinit var stub: HttpServer
    private val requests = AtomicInteger()
    private val lastHeaders = AtomicReference<Headers?>()
    private val lastBody = AtomicReference<String?>()

    @Volatile
    private var answer: (HttpExchange) -> Unit = { reply(it, 404, "") }

    private val token = "abcdefghijklmnopqrstuvwxyz012-_9"

    @BeforeTest
    fun start() {
        ShareCloud.post = { it.run() }
        stub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        stub.createContext("/") { exchange ->
            requests.incrementAndGet()
            lastHeaders.set(exchange.requestHeaders)
            lastBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            answer(exchange)
        }
        stub.start()
        GlobalSettings.shareServer = "http://127.0.0.1:${stub.address.port}"
    }

    @AfterTest
    fun stop() {
        GlobalSettings.shareServer = ""
        stub.stop(0)
    }

    private fun reply(
        exchange: HttpExchange,
        status: Int,
        body: String,
    ) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    private fun <T> await(call: ((Result<T>) -> Unit) -> Unit): Result<T> {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Result<T>>()
        call {
            result.set(it)
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "done was never called")
        return result.get()
    }

    private fun waitUntilIdle() {
        val deadline = System.currentTimeMillis() + 5_000
        while (ShareCloud.busy && System.currentTimeMillis() < deadline) Thread.sleep(10)
    }

    @Test
    fun `the default server is Delicate's own`() {
        GlobalSettings.shareServer = ""
        assertEquals("https://share.delicateclient.dev", ShareCloud.DEFAULT_URL)
        assertEquals(ShareCloud.DEFAULT_URL, ShareCloud.baseUrl)
    }

    @Test
    fun `short codes need the XXXX-XXXX form`() {
        assertEquals("7K2QX9MD", ShareCloud.parseShortCode("7K2Q-X9MD"))
        assertEquals("7K2QX9MD", ShareCloud.parseShortCode(" 7k2q-x9md "))
        assertEquals("7K20X9M1", ShareCloud.parseShortCode("7K2O-X9MI"))
        for (text in listOf("crystals", "CRYSTA1S", "7K2QX9MD", "7K2Q-X9MDX", "7K2Q-X9MU")) {
            assertNull(ShareCloud.parseShortCode(text), text)
        }
    }

    @Test
    fun `a call that fails in any way frees busy`() {
        GlobalSettings.shareServer = "https://bad host"
        val result = await<ShareCloud.Shared> { ShareCloud.upload(ConfigShare.PREFIX + "abc", it) }
        assertTrue(result.isFailure)
        waitUntilIdle()
        assertFalse(ShareCloud.busy)
    }

    @Test
    fun `a body that stalls after the headers ends the call and frees busy`() {
        val release = CountDownLatch(1)
        answer = { exchange ->
            // The headers promise 100 bytes and none ever come.
            exchange.sendResponseHeaders(200, 100)
            release.await(10, TimeUnit.SECONDS)
            exchange.close()
        }
        ShareCloud.deadlineSeconds = 1
        try {
            val started = System.currentTimeMillis()
            val result = await<String> { ShareCloud.download("7K2Q-X9MD", it) }
            assertTrue(result.isFailure, result.toString())
            assertTrue(System.currentTimeMillis() - started < 4_000, "took ${System.currentTimeMillis() - started} ms")
            waitUntilIdle()
            assertFalse(ShareCloud.busy)
        } finally {
            ShareCloud.deadlineSeconds = 15
            release.countDown()
        }
    }

    @Test
    fun `the overall deadline is fifteen seconds`() {
        assertEquals(15L, ShareCloud.deadlineSeconds)
    }

    @Test
    fun `a callback that throws still frees busy`() {
        answer = { reply(it, 500, "") }
        val latch = CountDownLatch(1)
        ShareCloud.upload(ConfigShare.PREFIX + "abc") {
            latch.countDown()
            throw IllegalStateException("a caller's bug")
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "done was never called")
        waitUntilIdle()
        assertFalse(ShareCloud.busy)
    }

    @Test
    fun `codes over 256 KiB never leave the PC`() {
        val result = await<ShareCloud.Shared> { ShareCloud.upload("DLC1:" + "A".repeat(262_140), it) }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("256 KiB"), result.toString())
        assertEquals(0, requests.get())
    }

    @Test
    fun `upload hands back the code and its delete token`() {
        answer = { reply(it, 201, """{"code":"7K2Q-X9MD","token":"$token"}""") }
        val first = await<ShareCloud.Shared> { ShareCloud.upload(ConfigShare.PREFIX + "abc", it) }.getOrThrow()
        assertEquals("7K2Q-X9MD", first.code)
        assertEquals(token, first.token)

        answer = { reply(it, 200, """{"code":"7K2Q-X9MD"}""") }
        val again = await<ShareCloud.Shared> { ShareCloud.upload(ConfigShare.PREFIX + "abc", it) }.getOrThrow()
        assertEquals("7K2Q-X9MD", again.code)
        assertNull(again.token)
    }

    @Test
    fun `a download over the limit is refused unread`() {
        answer = { reply(it, 200, "DLC1:" + "A".repeat(300_000)) }
        val result = await<String> { ShareCloud.download("7K2Q-X9MD", it) }
        assertTrue(result.isFailure, result.toString())
    }

    @Test
    fun `delete sends the token as a bearer header`() {
        answer = { reply(it, 204, "") }
        assertEquals(true, await<Boolean> { ShareCloud.delete("7K2Q-X9MD", token, it) }.getOrThrow())
        assertEquals("Bearer $token", lastHeaders.get()?.getFirst("Authorization"))

        answer = { reply(it, 404, """{"error":"no config has that code"}""") }
        assertEquals(false, await<Boolean> { ShareCloud.delete("7K2Q-X9MD", token, it) }.getOrThrow())

        answer = { reply(it, 403, """{"error":"wrong delete token"}""") }
        val refused = await<Boolean> { ShareCloud.delete("7K2Q-X9MD", token, it) }
        assertEquals("the server refused this PC's delete key", refused.exceptionOrNull()?.message)
    }

    @Test
    fun `requests carry nothing about the player`() {
        answer = { reply(it, 201, """{"code":"7K2Q-X9MD","token":"$token"}""") }
        val code = ConfigShare.PREFIX + "H4sIAAAAAAAA"
        val _ = await<ShareCloud.Shared> { ShareCloud.upload(code, it) }.getOrThrow()
        val headers = lastHeaders.get()!!
        assertEquals("Delicate", headers.getFirst("User-Agent"))
        assertEquals(code, lastBody.get())
        assertFalse(headers.containsKey("Cookie"))
        assertFalse(headers.containsKey("Authorization"))
    }

    @Test
    fun `plain http reaches only this PC`() {
        GlobalSettings.shareServer = "http://example.com"
        val result = await<ShareCloud.Shared> { ShareCloud.upload(ConfigShare.PREFIX + "abc", it) }
        assertEquals("the share server has to be on HTTPS", result.exceptionOrNull()?.message)
        assertEquals(0, requests.get())
    }
}
