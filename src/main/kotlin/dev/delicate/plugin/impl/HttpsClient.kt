package dev.delicate.plugin.impl

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class HttpResponse(
    val status: Int,
    val body: ByteArray,
)

/**
 * HTTP/1.1 over TLS to an address checked first:
 * - connects to the very IP that passed [NetPolicy.isPublic]
 * - verifies the certificate against the host name
 * - never follows redirects, sends no cookies
 */
object HttpsClient {
    const val MAX_BODY = 1024 * 1024
    const val TIMEOUT_MS = 10_000
    private const val MAX_HEADERS = 32 * 1024

    fun request(
        method: String,
        uri: URI,
        body: ByteArray?,
        contentType: String?,
        resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): HttpResponse {
        val host = uri.host.lowercase()
        val addresses = resolve(host)
        require(addresses.isNotEmpty() && addresses.all { NetPolicy.isPublic(it) }) { "$host resolves to a private address" }
        require(contentType == null || contentType.none { it < ' ' }) { "bad content type" }
        val deadline = System.nanoTime() + TIMEOUT_MS * 1_000_000L

        Socket().use { raw ->
            raw.connect(InetSocketAddress(addresses.first(), 443), TIMEOUT_MS)
            raw.soTimeout = TIMEOUT_MS
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
            ssl.use {
                val params = ssl.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                params.serverNames = listOf(SNIHostName(host))
                ssl.sslParameters = params
                ssl.startHandshake()

                val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                val head =
                    buildString {
                        append("$method $path HTTP/1.1\r\n")
                        append("Host: $host\r\n")
                        append("User-Agent: Delicate-Plugin\r\n")
                        append("Accept: */*\r\n")
                        append("Accept-Encoding: identity\r\n")
                        append("Connection: close\r\n")
                        if (body != null) {
                            append("Content-Type: ${contentType ?: "text/plain; charset=utf-8"}\r\n")
                            append("Content-Length: ${body.size}\r\n")
                        }
                        append("\r\n")
                    }
                val out = ssl.outputStream
                out.write(head.toByteArray(Charsets.US_ASCII))
                if (body != null) out.write(body)
                out.flush()
                return readResponse(ssl.inputStream, deadline)
            }
        }
    }

    fun readResponse(
        input: InputStream,
        deadline: Long = Long.MAX_VALUE,
    ): HttpResponse {
        val headers = readHead(input)
        val lines = headers.split("\r\n")
        val status =
            lines
                .first()
                .split(' ')
                .getOrNull(1)
                ?.toIntOrNull()
                ?.takeIf { it in 100..599 }
                ?: throw IllegalStateException("malformed status line")
        val fields =
            lines.drop(1).filter { ':' in it }.associate {
                it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
            }
        val chunked = fields["transfer-encoding"]?.lowercase()?.contains("chunked") == true
        val length = fields["content-length"]?.toLongOrNull()
        if (length != null && length > MAX_BODY) throw IllegalStateException("response is larger than 1 MB")
        val body =
            when {
                chunked -> readChunked(input, deadline)
                length != null -> readExactly(input, length.toInt(), deadline)
                else -> readToEnd(input, deadline)
            }
        return HttpResponse(status, body)
    }

    private fun readHead(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var match = 0
        val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (match < 4) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("connection closed before the headers ended")
            out.write(b)
            match = if (b.toByte() == end[match]) {
                match + 1
            } else if (b.toByte() == end[0]) {
                1
            } else {
                0
            }
            if (out.size() > MAX_HEADERS) throw IllegalStateException("headers are too large")
        }
        return out.toString(Charsets.ISO_8859_1).removeSuffix("\r\n\r\n")
    }

    private fun readLine(input: InputStream): String {
        val out = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("connection closed mid-line")
            if (b == '\n'.code) return out.toString().removeSuffix("\r")
            out.append(b.toChar())
            if (out.length > 1024) throw IllegalStateException("line is too long")
        }
    }

    private fun readChunked(
        input: InputStream,
        deadline: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            checkDeadline(deadline)
            val size = readLine(input).substringBefore(';').trim().toIntOrNull(16) ?: throw IllegalStateException("bad chunk size")
            if (size < 0 || out.size().toLong() + size > MAX_BODY) throw IllegalStateException("response is larger than 1 MB")
            if (size == 0) {
                while (readLine(input).isNotEmpty()) checkDeadline(deadline)
                return out.toByteArray()
            }
            out.write(readExactly(input, size, deadline))
            readLine(input)
        }
    }

    private fun readExactly(
        input: InputStream,
        size: Int,
        deadline: Long,
    ): ByteArray {
        val buf = ByteArray(size)
        var off = 0
        while (off < size) {
            checkDeadline(deadline)
            val n = input.read(buf, off, size - off)
            if (n < 0) throw IllegalStateException("connection closed mid-body")
            off += n
        }
        return buf
    }

    private fun readToEnd(
        input: InputStream,
        deadline: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            checkDeadline(deadline)
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > MAX_BODY) throw IllegalStateException("response is larger than 1 MB")
        }
    }

    private fun checkDeadline(deadline: Long) {
        if (System.nanoTime() > deadline) throw IllegalStateException("timed out")
    }
}
