package dev.delicate.plugin.impl

import java.io.ByteArrayInputStream
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetTest {
    private val hosts = listOf("api.example.com")

    @Test
    fun `urls must be https to a listed host`() {
        NetPolicy.check("https://api.example.com/v1?q=1", hosts)
        NetPolicy.check("https://API.example.com:443/", hosts)
        for (bad in listOf(
            "http://api.example.com/",
            "https://evil.com/",
            "https://api.example.com.evil.com/",
            "https://user:pw@api.example.com/",
            "https://api.example.com:8443/",
            "file:///etc/passwd",
            "not a url",
        )) {
            assertFailsWith<IllegalArgumentException>(bad) { NetPolicy.check(bad, hosts) }
        }
    }

    private fun ip(s: String) = InetAddress.getByName(s)

    @Test
    fun `private and reserved addresses are refused`() {
        for (s in listOf(
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0",
            "224.0.0.1", "255.255.255.255", "198.18.0.1", "::1", "::", "fe80::1", "fd00::1", "::ffff:192.168.1.1",
            "64:ff9b::a00:1", "2002:c0a8:101::1", "2001:db8::1",
        )) {
            assertFalse(NetPolicy.isPublic(ip(s)), s)
        }
        for (s in listOf("1.1.1.1", "8.8.8.8", "2606:4700:4700::1111", "::ffff:1.1.1.1")) assertTrue(NetPolicy.isPublic(ip(s)), s)
    }

    @Test
    fun `a host resolving to a private address is refused before connecting`() {
        val uri = NetPolicy.check("https://api.example.com/", hosts)
        val e =
            assertFailsWith<IllegalArgumentException> {
                HttpsClient.request("GET", uri, null, null) { arrayOf(ip("1.1.1.1"), ip("127.0.0.1")) }
            }
        assertTrue("private" in e.message!!)
    }

    private fun parse(raw: String) = HttpsClient.readResponse(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))

    @Test
    fun `responses are parsed`() {
        val fixed = parse("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhelloEXTRA")
        assertEquals(200, fixed.status)
        assertEquals("hello", fixed.body.decodeToString())

        val chunked = parse("HTTP/1.1 404 Not Found\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x=y\r\nde\r\n0\r\n\r\n")
        assertEquals(404, chunked.status)
        assertEquals("abcde", chunked.body.decodeToString())

        assertEquals("to end", parse("HTTP/1.1 302 Found\r\nLocation: https://x/\r\n\r\nto end").body.decodeToString())
    }

    @Test
    fun `oversized or broken responses fail`() {
        assertFailsWith<IllegalStateException> { parse("HTTP/1.1 200 OK\r\nContent-Length: 99999999\r\n\r\n") }
        assertFailsWith<IllegalStateException> { parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFF\r\n") }
        assertFailsWith<IllegalStateException> { parse("garbage\r\n\r\n") }
        assertFailsWith<IllegalStateException> { parse("HTTP/1.1 200 OK\r\nX: " + "a".repeat(40_000)) }
    }
}
