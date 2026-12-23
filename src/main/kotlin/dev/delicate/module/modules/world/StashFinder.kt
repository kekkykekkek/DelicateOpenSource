package dev.delicate.module.modules.world

import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.StashFoundEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ServerQueue
import dev.delicate.util.input.Keys
import dev.delicate.util.world.ServerStorage
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.BeaconBlockEntity
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.entity.CrafterBlockEntity
import net.minecraft.world.level.block.entity.DispenserBlockEntity
import net.minecraft.world.level.block.entity.EnderChestBlockEntity
import net.minecraft.world.level.block.entity.HopperBlockEntity
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.chunk.LevelChunk
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Finds player stashes from the storage in chunks the server sends you. */
class StashFinder :
    Module(
        name = "StashFinder",
        description = "Scores loaded chunks for storage density and logs likely stashes",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    /** Every parameter carries a default so Kotlin emits a no-arg constructor. */
    class Stash(
        var dimension: String = "",
        var x: Int = 0,
        var y: Int = 0,
        var z: Int = 0,
        var score: Int = 0,
        var chests: Int = 0,
        var shulkers: Int = 0,
        var hoppers: Int = 0,
        var furnaces: Int = 0,
        var special: Int = 0,
        var chunks: Int = 1,
        var firstSeen: Long = 0L,
        var lastSeen: Long = 0L,
        /** The server it was found on, as [ServerStorage.key] files it; blank for one saved before servers were kept. */
        var server: String = "",
    ) {
        /** Chunk keys already folded in, so a re-sent chunk cannot inflate the totals. */
        var seenChunks: MutableSet<Long> = HashSet()

        fun distanceTo(ox: Int, oz: Int): Double {
            val dx = (x - ox).toDouble()
            val dz = (z - oz).toDouble()
            return sqrt(dx * dx + dz * dz)
        }
    }

    private val minScore = int("Min Score", "Weighted score a chunk must reach before it counts as a stash", 12, 1, 200)

    private val mergeDistance =
        int(
            "Merge Distance",
            "Hits within this many blocks of a known stash are folded into it. Chunk scores accumulate, so this " +
                "does not need to be large",
            64,
            16,
            2048,
        )

    private val notify = bool("Chat Notify", "Announce new stashes in chat", true)

    private val alertSound = bool("Alert Sound", "Play a ping when a new stash is found", true)

    private val exportXaero = bool("Xaero Export", "Also write Xaero's Minimap waypoint files, one per dimension", true)

    private val shulkerWeight = int("Shulker Weight", "Score per shulker box", 6, 0, 20)

    private val chestWeight = int("Chest Weight", "Score per chest, trapped chest or barrel", 2, 0, 20)

    private val hopperWeight = int("Hopper Weight", "Score per hopper, dispenser or dropper. Sorting means a real base", 3, 0, 20)

    private val furnaceWeight = int("Furnace Weight", "Score per furnace, smoker or blast furnace", 1, 0, 20)

    private val specialWeight =
        int("Special Weight", "Score per beacon, brewing stand, crafter or ender chest. Rare outside a lived-in base", 4, 0, 20)

    private val stashes = ArrayList<Stash>()
    private val lock = Any()

    /** Serialises the file writes: [save] runs on the saver thread and on the main thread. */
    private val saveLock = Any()

    @Volatile
    private var dirty = false

    private var saver: java.util.concurrent.ScheduledExecutorService? = null

    override fun onEnable() {
        load()
        startSaver()

        onEvent<ChunkLoadEvent> { event -> onChunk(event.chunk) }
    }

    override fun onDisable() {
        stopSaver()
        if (dirty) save()
    }

    override fun onReset(reason: ResetReason) {
        if (dirty) save()
    }

    /** Saving is debounced onto a single background thread. */
    private fun startSaver() {
        stopSaver()

        val executor =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "delicate-stashfinder-save").apply { isDaemon = true }
            }

        executor.scheduleWithFixedDelay({
            if (dirty) {
                val _ = runCatching { save() }
            }
        }, 5, 5, TimeUnit.SECONDS)

        saver = executor
    }

    private fun stopSaver() {
        val executor = saver ?: return
        saver = null

        executor.shutdown()
        val _ = runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private fun onChunk(chunk: LevelChunk) {
        if (ServerQueue.inQueue) return
        val dimension = chunk.level.dimension().identifier().toString()

        var chests = 0
        var shulkers = 0
        var hoppers = 0
        var furnaces = 0
        var special = 0

        var sumX = 0L
        var sumY = 0L
        var sumZ = 0L
        var counted = 0

        for ((pos, be) in chunk.blockEntities) {
            when (be) {
                is ShulkerBoxBlockEntity -> shulkers++

                is ChestBlockEntity, is BarrelBlockEntity -> chests++

                is HopperBlockEntity, is DispenserBlockEntity -> hoppers++

                is AbstractFurnaceBlockEntity -> furnaces++

                is BeaconBlockEntity,
                is BrewingStandBlockEntity,
                is CrafterBlockEntity,
                is EnderChestBlockEntity,
                -> special++

                else -> continue
            }

            sumX += pos.x
            sumY += pos.y
            sumZ += pos.z
            counted++
        }

        if (counted == 0) return

        val score =
            shulkers * shulkerWeight.value +
                chests * chestWeight.value +
                hoppers * hopperWeight.value +
                furnaces * furnaceWeight.value +
                special * specialWeight.value

        if (score < minScore.value) return

        record(
            server = ServerStorage.key(),
            dimension = dimension,
            chunkKey = ChunkPos.pack(chunk.pos.x, chunk.pos.z),
            x = (sumX / counted).toInt(),
            y = (sumY / counted).toInt(),
            z = (sumZ / counted).toInt(),
            score = score,
            chests = chests,
            shulkers = shulkers,
            hoppers = hoppers,
            furnaces = furnaces,
            special = special,
        )
    }

    private fun record(
        server: String,
        dimension: String,
        chunkKey: Long,
        x: Int,
        y: Int,
        z: Int,
        score: Int,
        chests: Int,
        shulkers: Int,
        hoppers: Int,
        furnaces: Int,
        special: Int,
    ) {
        val now = System.currentTimeMillis()
        var announce: Stash? = null

        synchronized(lock) {
            val existing =
                stashes.firstOrNull {
                    it.server == server && it.dimension == dimension && it.distanceTo(x, z) <= mergeDistance.value
                }

            if (existing != null) {
                existing.lastSeen = now
                dirty = true

                if (!existing.seenChunks.add(chunkKey)) return

                val n = existing.chunks
                existing.x = ((existing.x.toLong() * n + x) / (n + 1)).toInt()
                existing.y = ((existing.y.toLong() * n + y) / (n + 1)).toInt()
                existing.z = ((existing.z.toLong() * n + z) / (n + 1)).toInt()
                existing.chunks = n + 1

                existing.chests += chests
                existing.shulkers += shulkers
                existing.hoppers += hoppers
                existing.furnaces += furnaces
                existing.special += special
                existing.score += score
                return
            }

            val stash =
                Stash(
                    dimension = dimension,
                    x = x,
                    y = y,
                    z = z,
                    score = score,
                    chests = chests,
                    shulkers = shulkers,
                    hoppers = hoppers,
                    furnaces = furnaces,
                    special = special,
                    chunks = 1,
                    firstSeen = now,
                    lastSeen = now,
                    server = server,
                )
            stash.seenChunks.add(chunkKey)

            stashes.add(stash)
            dirty = true
            announce = stash
        }

        announce?.let { onFound(it) }
    }

    private fun onFound(stash: Stash) {
        val parts = ArrayList<String>(5)
        if (stash.chests > 0) parts.add("${stash.chests} chests")
        if (stash.shulkers > 0) parts.add("${stash.shulkers} shulkers")
        if (stash.hoppers > 0) parts.add("${stash.hoppers} hoppers")
        if (stash.furnaces > 0) parts.add("${stash.furnaces} furnaces")
        if (stash.special > 0) parts.add("${stash.special} special")
        val contents = parts.joinToString(", ")

        if (notify.value) announce("Stash at ${stash.x}, ${stash.y}, ${stash.z} — score ${stash.score} ($contents)")
        EventBus.post(StashFoundEvent(stash.x, stash.y, stash.z, stash.dimension, stash.score, contents))

        if (alertSound.value) {
            mc.player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 0.7f, 1.4f)
        }
    }

    /** Stashes of the server you are on, and those saved before servers were kept, best first. */
    fun snapshot(): List<Stash> {
        val server = ServerStorage.key()
        return synchronized(lock) { stashes.filter { belongs(it, server) }.sortedByDescending { it.score } }
    }

    fun count(): Int = snapshot().size

    /** Clears what [snapshot] shows; other servers' stashes stay. */
    fun clearAll(): Int {
        val server = ServerStorage.key()
        val removed: Int
        synchronized(lock) {
            val before = stashes.size
            stashes.removeIf { belongs(it, server) }
            removed = before - stashes.size
            dirty = true
        }
        save()
        return removed
    }

    private fun belongs(
        stash: Stash,
        server: String,
    ) = stash.server == server || stash.server.isEmpty()

    private fun folder(): File {
        val folder =
            FabricLoader
                .getInstance()
                .configDir
                .resolve("delicate")
                .resolve("stashes")
                .toFile()
        folder.mkdirs()
        return folder
    }

    private fun load() {
        val file = File(folder(), "stashes.json")
        if (!file.exists()) return

        runCatching {
            val type = object : TypeToken<List<Stash>>() {}.type
            val loaded: List<Stash>? = GSON.fromJson(file.readText(), type)

            synchronized(lock) {
                stashes.clear()
                loaded?.forEach {
                    @Suppress("SENSELESS_COMPARISON")
                    if (it.seenChunks == null) it.seenChunks = HashSet()
                    @Suppress("SENSELESS_COMPARISON")
                    if (it.server == null) it.server = ""
                    stashes.add(it)
                }
            }
        }.onFailure {
            // Set aside, so the next save does not write over the stashes it held.
            val broken = File(folder(), "stashes.json.broken")
            val kept =
                runCatching {
                    broken.delete()
                    file.renameTo(broken)
                }.getOrDefault(false)
            DelicateMod.logger.warn("[StashFinder] could not read stashes.json: ${it.message}${if (kept) "; kept it as ${broken.name}" else ""}")
        }
    }

    private fun save() {
        synchronized(saveLock) {
            dirty = false
            val snapshot = synchronized(lock) { ArrayList(stashes) }

            runCatching {
                ServerStorage.writeAtomically(File(folder(), "stashes.json")) { it.write(GSON.toJson(snapshot).toByteArray()) }
            }.onFailure {
                dirty = true
                DelicateMod.logger.warn("[StashFinder] could not write stashes.json: ${it.message}")
            }

            if (exportXaero.value) writeXaero(snapshot)
        }
    }

    /**
     * Xaero keeps one waypoint file per server and dimension, so each server gets its own folder:
     * `stashes/<server>/xaero-dim%0.txt`. Stashes saved before servers were recorded are skipped.
     */
    private fun writeXaero(snapshot: List<Stash>) {
        runCatching {
            val byPlace = snapshot.filter { it.server.isNotEmpty() }.groupBy { it.server to it.dimension }

            for ((place, entries) in byPlace) {
                val (server, dimension) = place
                val file = File(ServerStorage.folder("stashes", server), "xaero-${xaeroSuffix(dimension)}.txt")

                val text =
                    buildString {
                        appendLine("#StashFinder waypoints for $dimension on $server")
                        appendLine("#dimension:${xaeroDimensionId(dimension)}")

                        for (stash in entries.sortedByDescending { it.score }) {
                            val name = "Stash-${stash.score}"
                            append("waypoint:")
                            append(name).append(':')
                            append('S').append(':')
                            append(stash.x).append(':')
                            append(stash.y).append(':')
                            append(stash.z).append(':')
                            append(colorFor(stash.score)).append(':')
                            append("false").append(':')
                            append('0').append(':')
                            append("gui.xaero_default").append(':')
                            append("false").append(':')
                            append('0').append(':')
                            append("false").append(':')
                            appendLine("false")
                        }
                    }

                file.writeText(text)
            }
        }.onFailure {
            DelicateMod.logger.warn("[StashFinder] could not write Xaero waypoints: ${it.message}")
        }
    }

    /** Xaero's own folder naming, so the files can be dropped straight in. */
    private fun xaeroSuffix(dimension: String) = when (dimension) {
        "minecraft:overworld" -> "dim%0"
        "minecraft:the_nether" -> "dim%-1"
        "minecraft:the_end" -> "dim%1"
        else -> dimension.substringAfter(':').replace(Regex("[^A-Za-z0-9_-]"), "_")
    }

    private fun xaeroDimensionId(dimension: String) = when (dimension) {
        "minecraft:overworld" -> 0
        "minecraft:the_nether" -> -1
        "minecraft:the_end" -> 1
        else -> 0
    }

    /** Warmer colours for richer stashes, so the map reads at a glance. */
    private fun colorFor(score: Int) = when {
        score >= 200 -> 4
        score >= 100 -> 6
        score >= 50 -> 14
        score >= 25 -> 11
        else -> 7
    }

    private fun announce(message: String) {
        mc.player?.sendSystemMessage(Component.literal("§8[§5StashFinder§8] §r$message"))
    }

    fun describe(stash: Stash): String {
        val age = (System.currentTimeMillis() - stash.firstSeen) / 1000.0 / 3600.0
        val dimension = stash.dimension.substringAfter(':')
        val unplaced = if (stash.server.isEmpty()) " §8server not recorded" else ""
        return "§f${stash.x}, ${stash.y}, ${stash.z} §7[$dimension] §rscore §f${stash.score}§r " +
            "over §f${stash.chunks}§r chunk${if (stash.chunks == 1) "" else "s"} §8(${age.roundToInt()}h ago)$unplaced"
    }

    companion object {
        private val GSON = GsonBuilder().setPrettyPrinting().create()
    }
}
