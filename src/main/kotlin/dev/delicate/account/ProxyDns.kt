package dev.delicate.account

import dev.delicate.DelicateMod
import net.minecraft.client.multiplayer.resolver.AddressCheck
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress
import net.minecraft.client.multiplayer.resolver.ServerAddress
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Resolves server names through the active proxy (DNS over HTTPS to Cloudflare), so lookups don't leak from this
 * machine. Keeps vanilla's order and checks: the name, then its `_minecraft._tcp` SRV record on the default port, each
 * against Mojang's blocklist.
 */
internal object ProxyDns {
    private class Cached(
        val message: ByteArray,
        val until: Long,
    )

    private val cache = ConcurrentHashMap<String, Cached>()

    /** [address] resolved as vanilla's `ServerNameResolver.resolveAddress` does, but through [proxy]. */
    fun resolve(
        proxy: ProxyEntry,
        address: ServerAddress,
        check: AddressCheck,
    ): Optional<ResolvedServerAddress> {
        val first = locate(proxy, address.host, address.port)
        if ((first != null && !check.isAllowed(first)) || !check.isAllowed(address)) return Optional.empty()
        if (literal(address.host) || address.port != DEFAULT_PORT) return Optional.ofNullable(first)
        val srv =
            runCatching { DnsMessage.srv(lookup(proxy, "_minecraft._tcp.${address.host}", DnsMessage.TYPE_SRV)) }
                .onFailure { DelicateMod.logger.warn("[Proxy] could not look up the SRV record of {} through {}: {}", address.host, proxy.label, it.message) }
                .getOrNull() ?: return Optional.ofNullable(first)
        // Vanilla keeps the record's trailing dot, so the handshake names "connect.2b2t.org." as it would without a proxy.
        return Optional.ofNullable(locate(proxy, "${srv.target.trimEnd('.')}.", srv.port)).filter(check::isAllowed)
    }

    /** [host]'s address, an IPv4 one first; null when it has none, or the lookup failed. */
    private fun locate(
        proxy: ProxyEntry,
        host: String,
        port: Int,
    ): ResolvedServerAddress? {
        // A literal needs no lookup, and InetAddress parses one without asking anyone.
        if (literal(host)) return ResolvedServerAddress.from(InetSocketAddress(InetAddress.getByName(host), port))
        return runCatching {
            val bytes =
                DnsMessage.addresses(lookup(proxy, host, DnsMessage.TYPE_A), DnsMessage.TYPE_A).firstOrNull()
                    ?: DnsMessage.addresses(lookup(proxy, host, DnsMessage.TYPE_AAAA), DnsMessage.TYPE_AAAA).firstOrNull()
                    ?: return null
            // Carries the name, so the handshake still tells the server which name was joined.
            ResolvedServerAddress.from(InetSocketAddress(InetAddress.getByAddress(host, bytes), port))
        }.onFailure { DelicateMod.logger.warn("[Proxy] could not look up {} through {}: {}", host, proxy.label, it.message) }.getOrNull()
    }

    /** The DNS answer for [name] and [type]; one for a name that does not exist simply has no answers. */
    private fun lookup(
        proxy: ProxyEntry,
        name: String,
        type: Int,
    ): ByteArray {
        val key = "${proxy.label} $type $name"
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { it.until > now }?.let { return it.message }
        val message = ask(proxy, DnsMessage.query(ThreadLocalRandom.current().nextInt(ID_LIMIT), name, type))
        cache[key] = Cached(message, now + CACHE_MS)
        return message
    }

    /** One DNS-over-HTTPS exchange through a fresh tunnel. */
    private fun ask(
        proxy: ProxyEntry,
        query: ByteArray,
    ): ByteArray {
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(proxy.host, proxy.port), TIMEOUT_MS)
            raw.soTimeout = TIMEOUT_MS
            tunnel(proxy, raw.getInputStream(), raw.getOutputStream())
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, DOH_HOST, DOH_PORT, true) as SSLSocket
            tls.sslParameters =
                tls.sslParameters.apply {
                    // Checks the certificate is the resolver's, so a proxy cannot answer for it.
                    endpointIdentificationAlgorithm = "HTTPS"
                    serverNames = listOf(SNIHostName(DOH_HOST))
                }
            tls.use { socket ->
                socket.startHandshake()
                val head =
                    "POST /dns-query HTTP/1.1\r\nHost: $DOH_HOST\r\nContent-Type: application/dns-message\r\n" +
                        "Accept: application/dns-message\r\nContent-Length: ${query.size}\r\nConnection: close\r\n\r\n"
                val out = socket.getOutputStream()
                out.write(head.toByteArray(StandardCharsets.US_ASCII))
                out.write(query)
                out.flush()
                return body(socket.getInputStream())
            }
        } finally {
            val _ = runCatching { raw.close() }
        }
    }

    /** The proxy's own handshake, opening a tunnel to the resolver; the same as the game's in ProxyHandshake. */
    private fun tunnel(
        proxy: ProxyEntry,
        input: InputStream,
        output: OutputStream,
    ) {
        val data = DataInputStream(input)
        if (proxy.type == ProxyEntry.Type.HTTP) {
            val request = StringBuilder("CONNECT $DOH_IP:$DOH_PORT HTTP/1.1\r\nHost: $DOH_IP:$DOH_PORT\r\n")
            if (proxy.username.isNotEmpty()) {
                val credentials = Base64.getEncoder().encodeToString("${proxy.username}:${proxy.password}".toByteArray(StandardCharsets.UTF_8))
                request.append("Proxy-Authorization: Basic $credentials\r\n")
            }
            output.write(request.append("\r\n").toString().toByteArray(StandardCharsets.US_ASCII))
            output.flush()
            val status = headers(input).substringBefore("\r\n")
            if (status.split(' ').getOrNull(1) != "200") throw IOException("the proxy answered \"$status\"")
            return
        }
        val login = proxy.username.isNotEmpty()
        output.write(if (login) byteArrayOf(SOCKS, 2, 0, USER_PASS) else byteArrayOf(SOCKS, 1, 0))
        output.flush()
        if (data.readByte() != SOCKS) throw IOException("not a SOCKS5 proxy")
        when (data.readByte()) {
            0.toByte() -> {}

            USER_PASS -> {
                val user = proxy.username.toByteArray(StandardCharsets.UTF_8)
                val pass = proxy.password.toByteArray(StandardCharsets.UTF_8)
                output.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
                output.flush()
                data.readByte()
                if (data.readByte() != 0.toByte()) throw IOException("the proxy refused the username or password")
            }

            else -> throw IOException("the proxy accepts none of the offered login methods")
        }
        val ip = InetAddress.getByName(DOH_IP).address
        output.write(byteArrayOf(SOCKS, 1, 0, 1) + ip + byteArrayOf((DOH_PORT shr 8).toByte(), DOH_PORT.toByte()))
        output.flush()
        val reply = ByteArray(4)
        data.readFully(reply)
        if (reply[1] != 0.toByte()) throw IOException("the proxy could not reach the resolver (SOCKS error ${reply[1]})")
        val rest =
            when (reply[3].toInt()) {
                1 -> 4
                4 -> 16
                3 -> data.readUnsignedByte()
                else -> throw IOException("the proxy sent an unreadable reply")
            }
        data.readFully(ByteArray(rest + 2))
    }

    /** The body of an HTTP answer that is 200 and a DNS message. */
    private fun body(input: InputStream): ByteArray {
        val head = headers(input)
        val status = head.substringBefore("\r\n")
        if (status.split(' ').getOrNull(1) != "200") throw IOException("the resolver answered \"$status\"")
        if (head.lineSequence().any { it.startsWith("transfer-encoding:", ignoreCase = true) && it.contains("chunked", ignoreCase = true) }) {
            return chunked(input)
        }
        val length =
            head.lineSequence().firstOrNull { it.startsWith("content-length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toIntOrNull()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (length == null || out.size() < length) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > MAX_BODY) throw IOException("the resolver sent an over-long answer")
        }
        return out.toByteArray()
    }

    /** A chunked body: a hex size line, that many bytes and a line break, until a size of 0. */
    private fun chunked(input: InputStream): ByteArray {
        val data = DataInputStream(input)
        val out = ByteArrayOutputStream()
        while (true) {
            val size = line(input).substringBefore(';').trim().toIntOrNull(HEX) ?: throw IOException("an unreadable chunk size")
            if (size == 0) return out.toByteArray()
            if (out.size() + size > MAX_BODY) throw IOException("the resolver sent an over-long answer")
            val chunk = ByteArray(size)
            data.readFully(chunk)
            out.write(chunk)
            line(input)
        }
    }

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) throw IOException("the connection closed mid-answer")
            if (next == LF.toInt()) return out.toString(StandardCharsets.ISO_8859_1).trimEnd('\r')
            out.write(next)
            if (out.size() > MAX_HEADER) throw IOException("an over-long answer")
        }
    }

    /** Header lines up to the blank one, read a byte at a time so nothing after them is taken. */
    private fun headers(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) throw IOException("the connection closed mid-answer")
            out.write(next)
            val size = out.size()
            if (size >= 4 && out.toByteArray().let { it[size - 4] == CR && it[size - 3] == LF && it[size - 2] == CR && it[size - 1] == LF }) break
            if (size > MAX_HEADER) throw IOException("an over-long answer")
        }
        return out.toString(StandardCharsets.ISO_8859_1)
    }

    /** An IPv4 or IPv6 address written out, which needs no lookup. */
    fun literal(host: String): Boolean = host.contains(':') || host.matches(IPV4)

    private const val DOH_HOST = "cloudflare-dns.com"
    private const val DOH_IP = "1.1.1.1"
    private const val DOH_PORT = 443
    private const val DEFAULT_PORT = 25565
    private const val TIMEOUT_MS = 8_000
    private const val CACHE_MS = 60_000L
    private const val ID_LIMIT = 65536
    private const val BUFFER = 4096
    private const val MAX_BODY = 65536
    private const val MAX_HEADER = 8192
    private const val HEX = 16
    private const val SOCKS: Byte = 5
    private const val USER_PASS: Byte = 2
    private const val CR: Byte = 13
    private const val LF: Byte = 10
    private val IPV4 = Regex("\\d{1,3}(\\.\\d{1,3}){3}")
}
