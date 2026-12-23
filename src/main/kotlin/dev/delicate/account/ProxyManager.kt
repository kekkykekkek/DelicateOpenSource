package dev.delicate.account

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelPromise
import io.netty.util.ReferenceCountUtil
import net.fabricmc.loader.api.FabricLoader
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.ArrayDeque
import java.util.Base64

/**
 * A saved proxy for server connections. [locked] keeps a sealed password this computer cannot open, so it is written
 * back unchanged.
 */
class ProxyEntry(
    val type: Type,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val locked: String = "",
) {
    enum class Type { SOCKS5, HTTP }

    val label: String get() = "${type.name.lowercase()}://$host:$port"
}

/** Saved proxies and the one, if any, that server connections go through. */
object ProxyManager {
    private val file: File = FabricLoader.getInstance().configDir.resolve("delicate").resolve("proxies.json").toFile()
    private val gson = GsonBuilder().setPrettyPrinting().create()

    val proxies = ArrayList<ProxyEntry>()
    var active: ProxyEntry? = null
        private set
    private var loaded = false

    /** Passwords saved in the clear, from before they were sealed, are sealed in the file the moment it is read. */
    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        var plain = false
        runCatching {
            val root = JsonParser.parseString(file.readText()).asJsonObject
            for (element in root.getAsJsonArray("proxies")) {
                val o = element.asJsonObject
                val stored = o["password"]?.asString ?: ""
                plain = plain || SecretStore.isPlain(stored)
                val password = SecretStore.open(stored)
                val entry =
                    ProxyEntry(
                        ProxyEntry.Type.valueOf(o["type"].asString),
                        o["host"].asString,
                        o["port"].asInt,
                        o["username"]?.asString ?: "",
                        password ?: "",
                        if (password == null) stored else "",
                    )
                if (password == null) DelicateMod.logger.warn("The saved password of proxy {} was sealed on another computer or Windows account", entry.label)
                proxies.add(entry)
            }
            val index = root["active"]?.asInt ?: -1
            active = proxies.getOrNull(index)
            active?.let { DelicateMod.logger.info("Server connections go through ${it.label}") }
        }.onFailure { DelicateMod.logger.warn("Could not read proxies.json", it) }
        if (plain) save()
    }

    /** Written whole and moved into place, passwords sealed, so a crash mid-write leaves the old file rather than half a new one. */
    private fun save() {
        val list = JsonArray()
        for (proxy in proxies) {
            list.add(
                JsonObject().apply {
                    addProperty("type", proxy.type.name)
                    addProperty("host", proxy.host)
                    addProperty("port", proxy.port)
                    if (proxy.username.isNotEmpty()) addProperty("username", proxy.username)
                    val stored = if (proxy.password.isNotEmpty()) SecretStore.seal(proxy.password) else proxy.locked
                    if (stored.isNotEmpty()) addProperty("password", stored)
                },
            )
        }
        val root =
            JsonObject().apply {
                add("proxies", list)
                addProperty("active", proxies.indexOf(active))
            }
        runCatching {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(root))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { DelicateMod.logger.error("Could not save proxies.json", it) }
    }

    /** Null when added, otherwise why not. */
    fun add(
        type: ProxyEntry.Type,
        address: String,
        username: String,
        password: String,
    ): String? {
        val text = address.trim()
        val colon = text.lastIndexOf(':')
        if (colon <= 0) return "Write the address as host:port"
        val host = text.substring(0, colon).removePrefix("[").removeSuffix("]")
        val port = text.substring(colon + 1).toIntOrNull()
        if (host.isBlank() || port == null || port !in 1..MAX_PORT) return "Write the address as host:port, port 1 to $MAX_PORT"
        proxies.add(ProxyEntry(type, host, port, username.trim(), password))
        save()
        return null
    }

    fun remove(proxy: ProxyEntry) {
        proxies.remove(proxy)
        if (active === proxy) active = null
        save()
    }

    /** Routes server connections through [proxy] from now on; null connects directly. */
    fun use(proxy: ProxyEntry?) {
        active = proxy
        save()
    }

    /**
     * The proxy a lookup of [host] goes through, or null to resolve it directly: no proxy in use, or [host] is this
     * machine.
     */
    fun proxyFor(host: String): ProxyEntry? {
        val proxy = active ?: return null
        val name = host.lowercase().removePrefix("[").removeSuffix("]")
        if (name == "localhost" || name.endsWith(".localhost") || name == "::1" || name.startsWith("127.")) return null
        return proxy
    }

    /** `Connection.connect`'s socket connect: through the active proxy, except to this machine. */
    fun connect(
        bootstrap: Bootstrap,
        address: InetAddress,
        port: Int,
        direct: () -> ChannelFuture,
    ): ChannelFuture {
        val proxy = active
        if (proxy == null || address.isLoopbackAddress) return direct()
        val inner = bootstrap.config().handler()
        val target = InetSocketAddress(address, port)
        bootstrap.handler(
            object : ChannelInitializer<Channel>() {
                override fun initChannel(channel: Channel) {
                    channel.pipeline().addLast(inner)
                    channel.pipeline().addFirst(HANDLER_NAME, ProxyHandshake(proxy, target))
                }
            },
        )
        return bootstrap.connect(proxy.host, proxy.port)
    }

    private const val HANDLER_NAME = "delicate_proxy"
    private const val MAX_PORT = 65535
}

/** Opens the tunnel through a SOCKS5 or HTTP proxy, holding the game's packets until it is open. */
private class ProxyHandshake(
    private val proxy: ProxyEntry,
    private val target: InetSocketAddress,
) : ChannelDuplexHandler() {
    private enum class Stage { GREETING, AUTH, CONNECT, HTTP, OPEN }

    private var stage = if (proxy.type == ProxyEntry.Type.SOCKS5) Stage.GREETING else Stage.HTTP
    private var received: ByteBuf? = null
    private val held = ArrayDeque<Pair<Any, ChannelPromise>>()

    override fun channelActive(ctx: ChannelHandlerContext) {
        if (proxy.type == ProxyEntry.Type.SOCKS5) {
            val methods = if (proxy.username.isNotEmpty()) byteArrayOf(SOCKS, 2, NO_AUTH, USER_PASS) else byteArrayOf(SOCKS, 1, NO_AUTH)
            ctx.writeAndFlush(Unpooled.wrappedBuffer(methods))
        } else {
            val where = "${target.address.hostAddress.let { if (target.address is Inet6Address) "[$it]" else it }}:${target.port}"
            val request = StringBuilder("CONNECT $where HTTP/1.1\r\nHost: $where\r\n")
            if (proxy.username.isNotEmpty()) {
                val credentials = Base64.getEncoder().encodeToString("${proxy.username}:${proxy.password}".toByteArray(StandardCharsets.UTF_8))
                request.append("Proxy-Authorization: Basic $credentials\r\n")
            }
            request.append("\r\n")
            ctx.writeAndFlush(Unpooled.copiedBuffer(request, StandardCharsets.US_ASCII))
        }
        ctx.fireChannelActive()
    }

    override fun write(
        ctx: ChannelHandlerContext,
        msg: Any,
        promise: ChannelPromise,
    ) {
        if (stage == Stage.OPEN) ctx.write(msg, promise) else held.add(msg to promise)
    }

    override fun flush(ctx: ChannelHandlerContext) {
        if (stage == Stage.OPEN) ctx.flush()
    }

    override fun channelRead(
        ctx: ChannelHandlerContext,
        msg: Any,
    ) {
        if (stage == Stage.OPEN || msg !is ByteBuf) {
            ctx.fireChannelRead(msg)
            return
        }
        val buffer = received ?: ctx.alloc().buffer().also { received = it }
        buffer.writeBytes(msg)
        msg.release()
        try {
            var more = true
            while (more) more = stage != Stage.OPEN && advance(ctx, buffer)
        } catch (e: IOException) {
            fail(ctx, e)
        }
    }

    /** Reads the proxy's next answer from [buffer]; false until all of it has arrived. */
    private fun advance(
        ctx: ChannelHandlerContext,
        buffer: ByteBuf,
    ): Boolean {
        when (stage) {
            Stage.GREETING -> {
                if (buffer.readableBytes() < 2) return false
                if (buffer.readByte() != SOCKS) throw IOException("not a SOCKS5 proxy")
                when (buffer.readByte()) {
                    NO_AUTH -> sendConnect(ctx)
                    USER_PASS -> sendAuth(ctx)
                    else -> throw IOException("accepts none of the offered login methods")
                }
            }

            Stage.AUTH -> {
                if (buffer.readableBytes() < 2) return false
                buffer.skipBytes(1)
                if (buffer.readByte() != SUCCESS) throw IOException("refused the username or password")
                sendConnect(ctx)
            }

            Stage.CONNECT -> {
                if (buffer.readableBytes() < SOCKS_HEADER) return false
                val start = buffer.readerIndex()
                val reply = buffer.getByte(start + 1)
                val length =
                    when (buffer.getByte(start + 3)) {
                        ATYP_IPV4 -> SOCKS_HEADER + IPV4_BYTES + 2
                        ATYP_IPV6 -> SOCKS_HEADER + IPV6_BYTES + 2
                        ATYP_DOMAIN -> SOCKS_HEADER + 1 + (buffer.getByte(start + SOCKS_HEADER).toInt() and BYTE_MASK) + 2
                        else -> throw IOException("sent an unreadable reply")
                    }
                if (reply != SUCCESS) throw IOException(socksError(reply.toInt()))
                if (buffer.readableBytes() < length) return false
                buffer.skipBytes(length)
                open(ctx, buffer)
            }

            Stage.HTTP -> {
                val text = buffer.toString(buffer.readerIndex(), buffer.readableBytes(), StandardCharsets.ISO_8859_1)
                val end = text.indexOf("\r\n\r\n")
                if (end < 0) {
                    if (text.length > MAX_HTTP_HEADER) throw IOException("sent an over-long answer")
                    return false
                }
                val status = text.substringBefore("\r\n")
                if (status.split(' ').getOrNull(1) != "200") throw IOException("answered \"$status\"")
                buffer.skipBytes(end + HTTP_END.length)
                open(ctx, buffer)
            }

            Stage.OPEN -> return false
        }
        return true
    }

    private fun sendAuth(ctx: ChannelHandlerContext) {
        val user = proxy.username.toByteArray(StandardCharsets.UTF_8)
        val pass = proxy.password.toByteArray(StandardCharsets.UTF_8)
        val out = Unpooled.buffer(3 + user.size + pass.size)
        out.writeByte(1)
        out.writeByte(user.size)
        out.writeBytes(user)
        out.writeByte(pass.size)
        out.writeBytes(pass)
        ctx.writeAndFlush(out)
        stage = Stage.AUTH
    }

    private fun sendConnect(ctx: ChannelHandlerContext) {
        val address = target.address.address
        val out = Unpooled.buffer(SOCKS_HEADER + address.size + 2)
        out.writeByte(SOCKS.toInt())
        out.writeByte(1)
        out.writeByte(0)
        out.writeByte(if (address.size == IPV4_BYTES) ATYP_IPV4.toInt() else ATYP_IPV6.toInt())
        out.writeBytes(address)
        out.writeShort(target.port)
        ctx.writeAndFlush(out)
        stage = Stage.CONNECT
    }

    /** The tunnel is up: the held packets go out, anything the server already sent goes on, and this handler leaves. */
    private fun open(
        ctx: ChannelHandlerContext,
        buffer: ByteBuf,
    ) {
        stage = Stage.OPEN
        while (held.isNotEmpty()) {
            val (msg, promise) = held.poll()
            ctx.write(msg, promise)
        }
        ctx.flush()
        received = null
        if (buffer.isReadable) ctx.fireChannelRead(buffer) else buffer.release()
        ctx.pipeline().remove(this)
    }

    private fun fail(
        ctx: ChannelHandlerContext,
        cause: IOException,
    ) {
        stage = Stage.OPEN
        released()
        ctx.fireExceptionCaught(IOException("Proxy ${proxy.label} ${cause.message}"))
        ctx.close()
    }

    override fun handlerRemoved(ctx: ChannelHandlerContext) {
        released()
    }

    private fun released() {
        received?.release()
        received = null
        while (held.isNotEmpty()) {
            val (msg, promise) = held.poll()
            ReferenceCountUtil.release(msg)
            promise.tryFailure(IOException("Proxy connection closed"))
        }
    }

    private fun socksError(code: Int): String = when (code) {
        2 -> "is not allowed to reach that server"
        3 -> "says the network is unreachable"
        4 -> "says the server is unreachable"
        5 -> "was refused by the server"
        6 -> "timed out reaching the server"
        else -> "failed to connect (SOCKS error $code)"
    }

    private companion object {
        const val SOCKS: Byte = 5
        const val NO_AUTH: Byte = 0
        const val USER_PASS: Byte = 2
        const val SUCCESS: Byte = 0
        const val ATYP_IPV4: Byte = 1
        const val ATYP_DOMAIN: Byte = 3
        const val ATYP_IPV6: Byte = 4
        const val SOCKS_HEADER = 4
        const val IPV4_BYTES = 4
        const val IPV6_BYTES = 16
        const val BYTE_MASK = 0xFF
        const val MAX_HTTP_HEADER = 8192
        const val HTTP_END = "\r\n\r\n"
    }
}
