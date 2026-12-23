package dev.delicate.util.discord

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import java.io.Closeable
import java.io.IOException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Talks to the local Discord client over its IPC pipe, on one background thread. */
object DiscordIpc {
    enum class Status { STOPPED, SEARCHING, CONNECTED }

    @Volatile
    var status = Status.STOPPED
        private set

    /** Display name of the Discord account connected to, once READY arrives. */
    @Volatile
    var userName: String? = null
        private set

    private val desired = AtomicReference<RichPresence?>()

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var applicationId = 0L

    /** Connects (and keeps reconnecting) as [appId]. Safe to call again with the same id. */
    @Synchronized
    fun start(appId: Long) {
        if (running && appId == applicationId) return
        stop()

        applicationId = appId
        running = true
        thread =
            Thread({ run(appId) }, "Delicate Discord IPC").apply {
                isDaemon = true
                start()
            }
    }

    /** Clears the presence and disconnects. Waits briefly so a quick restart cannot race the clear. */
    @Synchronized
    fun stop() {
        val current = thread ?: return
        running = false
        current.interrupt()
        val _ = runCatching { current.join(STOP_WAIT_MS) }
        thread = null
    }

    /** The presence to show, or null to show none. Sent when it changes and the rate limit allows. */
    fun update(presence: RichPresence?) {
        desired.set(presence)
    }

    private fun run(appId: Long) {
        var backoff = MIN_BACKOFF_MS
        var loggedUnavailable = false

        while (running) {
            status = Status.SEARCHING
            val transport = Transport.open()

            if (transport == null) {
                if (!loggedUnavailable) {
                    DelicateMod.logger.info("Discord RPC: Discord is not running, retrying in the background")
                    loggedUnavailable = true
                }
                if (!pause(backoff)) break
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }

            try {
                Session(transport, appId).run()
                backoff = MIN_BACKOFF_MS
            } catch (e: IOException) {
                if (running) DelicateMod.logger.info("Discord RPC: connection lost ({}), reconnecting", e.message)
            } catch (e: Exception) {
                DelicateMod.logger.warn("Discord RPC: unexpected error, reconnecting", e)
            } finally {
                val _ = runCatching { transport.close() }
                userName = null
            }

            loggedUnavailable = false
            if (running && !pause(backoff)) break
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }

        status = Status.STOPPED
        userName = null
    }

    /** Sleeps unless stopped first; false when the thread should exit. */
    private fun pause(millis: Long): Boolean {
        try {
            Thread.sleep(millis)
        } catch (_: InterruptedException) {
            return running
        }
        return running
    }

    private class Session(
        private val transport: Transport,
        private val appId: Long,
    ) {
        private val inbound = ByteBuffer.allocate(MAX_FRAME + HEADER).order(ByteOrder.LITTLE_ENDIAN)
        private val sendTimes = ArrayDeque<Long>()
        private var ready = false

        /** JSON of the activity Discord last accepted from us; null means none is set. */
        private var sent: String? = null

        fun run() {
            write(
                OP_HANDSHAKE,
                JsonObject().apply {
                    addProperty("v", 1)
                    addProperty("client_id", appId.toString())
                },
            )
            val readyBy = System.currentTimeMillis() + READY_TIMEOUT_MS

            while (running) {
                pump()

                if (!ready) {
                    if (System.currentTimeMillis() > readyBy) throw IOException("Discord never sent READY")
                } else {
                    sendIfNeeded()
                }

                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }

            // Stopping: take the presence down now rather than when Discord notices the pipe closed.
            if (ready && sent != null) {
                val _ = runCatching { setActivity(null) }
            }
        }

        private fun sendIfNeeded() {
            val activity = desired.get()?.toJson()
            val json = activity?.toString()
            if (json == sent) return

            val now = System.currentTimeMillis()
            while (sendTimes.isNotEmpty() && now - sendTimes.first() >= RATE_WINDOW_MS) sendTimes.removeFirst()
            if (sendTimes.size >= RATE_LIMIT) return
            if (sendTimes.isNotEmpty() && now - sendTimes.last() < MIN_SPACING_MS) return

            setActivity(activity)
            sendTimes.addLast(now)
            sent = json
        }

        private fun setActivity(activity: JsonObject?) {
            val args = JsonObject()
            args.addProperty("pid", ProcessHandle.current().pid())
            if (activity != null) args.add("activity", activity)

            write(
                OP_FRAME,
                JsonObject().apply {
                    addProperty("cmd", "SET_ACTIVITY")
                    add("args", args)
                    addProperty("nonce", UUID.randomUUID().toString())
                },
            )
        }

        /** Reads and handles every complete frame available, without waiting for more. */
        private fun pump() {
            if (transport.readAvailable(inbound) < 0) throw IOException("Discord closed the pipe")

            while (true) {
                inbound.flip()
                if (inbound.remaining() < HEADER) {
                    inbound.compact()
                    return
                }

                val start = inbound.position()
                val opcode = inbound.getInt(start)
                val length = inbound.getInt(start + 4)
                if (length !in 0..MAX_FRAME) throw IOException("Frame length out of range: $length")

                if (inbound.remaining() < HEADER + length) {
                    inbound.compact()
                    return
                }

                val body = ByteArray(length)
                inbound.position(start + HEADER)
                inbound.get(body)
                inbound.compact()

                handle(opcode, String(body, Charsets.UTF_8))
            }
        }

        private fun handle(
            opcode: Int,
            body: String,
        ) {
            when (opcode) {
                OP_FRAME -> {
                    val payload = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return
                    when (payload.get("evt")?.takeIf { it.isJsonPrimitive }?.asString) {
                        "READY" -> {
                            ready = true
                            status = Status.CONNECTED
                            val user = payload.getAsJsonObject("data")?.getAsJsonObject("user")
                            val name =
                                user?.get("global_name")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: user?.get("username")?.takeIf { it.isJsonPrimitive }?.asString
                            userName = name
                            DelicateMod.logger.info("Discord RPC: connected{}", name?.let { " as $it" } ?: "")
                        }

                        "ERROR" -> {
                            val data = payload.getAsJsonObject("data")
                            val message = data?.get("message")?.asString ?: body
                            DelicateMod.logger.warn("Discord RPC: Discord rejected an update: {}", message)
                        }
                    }
                }

                OP_PING -> transport.write(frame(OP_PONG, body.toByteArray(Charsets.UTF_8)))

                OP_CLOSE -> throw IOException("Discord closed the connection: $body")
            }
        }

        private fun write(
            opcode: Int,
            payload: JsonObject,
        ) {
            transport.write(frame(opcode, payload.toString().toByteArray(Charsets.UTF_8)))
        }

        private fun frame(
            opcode: Int,
            body: ByteArray,
        ): ByteArray {
            val buffer = ByteBuffer.allocate(HEADER + body.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(opcode)
            buffer.putInt(body.size)
            buffer.put(body)
            return buffer.array()
        }
    }

    private interface Transport : Closeable {
        fun write(bytes: ByteArray)

        /** Reads what is available now into [buffer] without blocking; -1 once the other end is gone. */
        fun readAvailable(buffer: ByteBuffer): Int

        companion object {
            private val isWindows = System.getProperty("os.name").contains("windows", ignoreCase = true)

            fun open(): Transport? = if (isWindows) openWindows() else openUnix()

            private fun openWindows(): Transport? {
                for (index in 0 until PIPE_COUNT) {
                    val file = runCatching { RandomAccessFile("\\\\.\\pipe\\discord-ipc-$index", "rw") }.getOrNull() ?: continue
                    return WindowsPipe(file)
                }
                return null
            }

            private fun openUnix(): Transport? {
                val roots =
                    listOf("XDG_RUNTIME_DIR", "TMPDIR", "TMP", "TEMP")
                        .mapNotNull { System.getenv(it) }
                        .plus("/tmp")
                        .distinct()

                for (root in roots) {
                    for (sandbox in UNIX_SANDBOXES) {
                        for (index in 0 until PIPE_COUNT) {
                            val path = Path.of(root, sandbox, "discord-ipc-$index")
                            if (!Files.exists(path)) continue

                            val channel = runCatching { SocketChannel.open(StandardProtocolFamily.UNIX) }.getOrNull() ?: continue
                            try {
                                channel.connect(UnixDomainSocketAddress.of(path))
                                channel.configureBlocking(false)
                                return UnixSocket(channel)
                            } catch (_: IOException) {
                                val _ = runCatching { channel.close() }
                            }
                        }
                    }
                }
                return null
            }
        }
    }

    private class WindowsPipe(
        private val file: RandomAccessFile,
    ) : Transport {
        override fun write(bytes: ByteArray) = file.write(bytes)

        override fun readAvailable(buffer: ByteBuffer): Int {
            // On a pipe, length() is the number of bytes waiting; it throws once the pipe breaks.
            val available = file.length()
            if (available <= 0L) return 0

            val slice = buffer.slice().limit(minOf(available, buffer.remaining().toLong()).toInt())
            val read = file.channel.read(slice)
            if (read > 0) buffer.position(buffer.position() + read)
            return read
        }

        override fun close() = file.close()
    }

    private class UnixSocket(
        private val channel: SocketChannel,
    ) : Transport {
        override fun write(bytes: ByteArray) {
            val buffer = ByteBuffer.wrap(bytes)
            val giveUpAt = System.currentTimeMillis() + WRITE_TIMEOUT_MS
            while (buffer.hasRemaining()) {
                if (channel.write(buffer) == 0) {
                    if (System.currentTimeMillis() > giveUpAt) throw IOException("Discord stopped reading")
                    Thread.onSpinWait()
                }
            }
        }

        override fun readAvailable(buffer: ByteBuffer): Int = channel.read(buffer)

        override fun close() = channel.close()
    }

    private const val OP_HANDSHAKE = 0
    private const val OP_FRAME = 1
    private const val OP_CLOSE = 2
    private const val OP_PING = 3
    private const val OP_PONG = 4

    private const val HEADER = 8
    private const val MAX_FRAME = 64 * 1024

    private const val PIPE_COUNT = 10
    private val UNIX_SANDBOXES = listOf("", "app/com.discordapp.Discord", "snap.discord", ".flatpak/dev.vencord.Vesktop/xdg-run")

    private const val POLL_MS = 50L
    private const val READY_TIMEOUT_MS = 10_000L
    private const val WRITE_TIMEOUT_MS = 2_000L
    private const val STOP_WAIT_MS = 500L

    private const val MIN_BACKOFF_MS = 2_000L
    private const val MAX_BACKOFF_MS = 30_000L

    /** Discord: "Clients may only update their game status 5 times per 20 seconds." */
    private const val RATE_LIMIT = 5
    private const val RATE_WINDOW_MS = 20_000L
    private const val MIN_SPACING_MS = RATE_WINDOW_MS / RATE_LIMIT
}
