package dev.delicate.account

import java.io.ByteArrayOutputStream
import java.io.IOException

/** The DNS wire format, as far as a server lookup needs it: one question out, A, AAAA and SRV answers back. */
internal object DnsMessage {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_SRV = 33

    /** A target and port from an SRV answer, as `_minecraft._tcp` names them. */
    class Srv(
        val target: String,
        val port: Int,
    )

    /** One recursive question for [name] of [type]. */
    fun query(
        id: Int,
        name: String,
        type: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.short(id)
        // Recursion desired, and nothing else set.
        out.short(FLAG_RECURSION)
        out.short(1)
        out.short(0)
        out.short(0)
        out.short(0)
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.isEmpty() || bytes.size > MAX_LABEL) throw IOException("'$name' is not a host name")
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.short(type)
        out.short(CLASS_IN)
        return out.toByteArray()
    }

    /** The data of every answer of [type], in the order sent; empty when the name has none. */
    fun answers(
        message: ByteArray,
        type: Int,
    ): List<Pair<Int, Int>> {
        if (message.size < HEADER) throw IOException("a DNS answer shorter than its header")
        val code = message[3].toInt() and RCODE_MASK
        // NXDOMAIN: the name does not exist, which is an answer, not a failure.
        if (code == RCODE_NAME_ERROR) return emptyList()
        if (code != 0) throw IOException("the DNS server answered with error $code")
        val questions = u16(message, 4)
        val count = u16(message, 6)
        var at = HEADER
        repeat(questions) { at = skipName(message, at) + QUESTION_TAIL }
        val found = ArrayList<Pair<Int, Int>>()
        repeat(count) {
            at = skipName(message, at)
            if (at + RECORD_TAIL > message.size) throw IOException("a DNS answer cut short")
            val recordType = u16(message, at)
            val length = u16(message, at + RECORD_TAIL - 2)
            val data = at + RECORD_TAIL
            if (data + length > message.size) throw IOException("a DNS answer cut short")
            if (recordType == type) found.add(data to length)
            at = data + length
        }
        return found
    }

    /** The addresses in the A or AAAA answers of [message]. */
    fun addresses(
        message: ByteArray,
        type: Int,
    ): List<ByteArray> {
        val size = if (type == TYPE_A) IPV4 else IPV6
        return answers(message, type).filter { it.second == size }.map { (at, length) -> message.copyOfRange(at, at + length) }
    }

    /** The first SRV answer, as vanilla takes it. */
    fun srv(message: ByteArray): Srv? {
        val (at, length) = answers(message, TYPE_SRV).firstOrNull() ?: return null
        if (length < SRV_FIXED + 1) throw IOException("an SRV answer cut short")
        val port = u16(message, at + 4)
        return Srv(readName(message, at + SRV_FIXED), port)
    }

    /** A name at [start], following compression pointers. */
    fun readName(
        message: ByteArray,
        start: Int,
    ): String {
        val labels = ArrayList<String>()
        var at = start
        var jumps = 0
        while (true) {
            if (at >= message.size) throw IOException("a DNS name runs off the end")
            val length = message[at].toInt() and BYTE
            when {
                length == 0 -> return labels.joinToString(".")

                length and POINTER == POINTER -> {
                    if (++jumps > MAX_JUMPS) throw IOException("a DNS name loops")
                    if (at + 1 >= message.size) throw IOException("a DNS name runs off the end")
                    at = ((length and POINTER.inv()) shl 8) or (message[at + 1].toInt() and BYTE)
                }

                else -> {
                    if (at + 1 + length > message.size) throw IOException("a DNS name runs off the end")
                    labels.add(String(message, at + 1, length, Charsets.US_ASCII))
                    at += 1 + length
                }
            }
        }
    }

    /** Where the name at [start] ends, without following its pointers. */
    private fun skipName(
        message: ByteArray,
        start: Int,
    ): Int {
        var at = start
        while (true) {
            if (at >= message.size) throw IOException("a DNS name runs off the end")
            val length = message[at].toInt() and BYTE
            when {
                length == 0 -> return at + 1
                length and POINTER == POINTER -> return at + 2
                else -> at += 1 + length
            }
        }
    }

    private fun u16(
        message: ByteArray,
        at: Int,
    ): Int = ((message[at].toInt() and BYTE) shl 8) or (message[at + 1].toInt() and BYTE)

    private fun ByteArrayOutputStream.short(value: Int) {
        write(value shr 8 and BYTE)
        write(value and BYTE)
    }

    private const val FLAG_RECURSION = 0x0100
    private const val CLASS_IN = 1
    private const val HEADER = 12
    private const val QUESTION_TAIL = 4

    /** Type, class, TTL and data length after a record's name. */
    private const val RECORD_TAIL = 10

    /** Priority, weight and port before an SRV target. */
    private const val SRV_FIXED = 6
    private const val RCODE_MASK = 0x0F
    private const val RCODE_NAME_ERROR = 3
    private const val MAX_LABEL = 63
    private const val MAX_JUMPS = 32
    private const val POINTER = 0xC0
    private const val BYTE = 0xFF
    private const val IPV4 = 4
    private const val IPV6 = 16
}
