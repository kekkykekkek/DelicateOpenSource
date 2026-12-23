package dev.delicate.util.world

import dev.delicate.DelicateMod
import dev.delicate.util.ServerQueue
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Where data belonging to one server is kept, with one background thread that writes it. Writes run in order and each
 * replaces its file atomically.
 */
object ServerStorage {
    private val writer =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "delicate-server-save").apply { isDaemon = true } }

    private val unsafe = Regex("[^A-Za-z0-9._-]")

    /**
     * The server you are on, as its data is filed: the address without the default port, every 2b2t name as `2b2t.org`,
     * or `sp:` and a singleplayer world's name.
     */
    fun key(): String {
        val mc = Minecraft.getInstance()
        mc.currentServer?.ip?.takeIf { it.isNotBlank() }?.let { return normalize(it) }
        mc.singleplayerServer?.worldData?.levelName?.let { return "sp:$it" }
        return "unknown"
    }

    fun normalize(address: String): String {
        val text = address.trim().lowercase(Locale.ROOT)
        if (ServerQueue.isTwoBeeTwoTee(text)) return TWO_B
        val (host, port) =
            when {
                text.startsWith("[") -> text.substringBefore(']') + "]" to text.substringAfter("]:", "")
                text.count { it == ':' } == 1 -> text.substringBefore(':') to text.substringAfter(':')
                else -> text to ""
            }
        val name = host.trimEnd('.')
        return if (port.isEmpty() || port == DEFAULT_PORT) name else "$name:$port"
    }

    /** [text] as a file or folder name on every system. */
    fun fileName(text: String): String = text.replace(unsafe, "_")

    /** `config/delicate/<kind>/<server>`, made if missing. */
    fun folder(
        kind: String,
        server: String = key(),
    ): File {
        val folder =
            FabricLoader
                .getInstance()
                .configDir
                .resolve("delicate")
                .resolve(kind)
                .resolve(fileName(server))
                .toFile()
        folder.mkdirs()
        return folder
    }

    /** Runs [task] on the writer thread, after every write handed in before it. */
    fun submit(task: () -> Unit): Future<*> = writer.submit { runCatching(task).onFailure { DelicateMod.logger.error("[ServerStorage] a save failed", it) } }

    /** Waits up to [millis] for [task], so a disconnect or a quit does not drop it. */
    fun await(
        task: Future<*>,
        millis: Long = WAIT_MILLIS,
    ) {
        runCatching { task.get(millis, TimeUnit.MILLISECONDS) }
            .onFailure { DelicateMod.logger.warn("[ServerStorage] a save is still running after $millis ms") }
    }

    /** Waits for every write handed in so far, so a read sees the newest file. */
    fun flush() = await(submit {})

    /** Writes into a file beside [file] and moves it over [file], so a crash mid-write leaves the old file. */
    fun writeAtomically(
        file: File,
        write: (OutputStream) -> Unit,
    ) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.outputStream().use(write)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private const val TWO_B = "2b2t.org"
    private const val DEFAULT_PORT = "25565"
    private const val WAIT_MILLIS = 5_000L
}
