package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.notebot.Note
import dev.delicate.util.notebot.Song
import dev.delicate.util.notebot.SongLoader
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningMath
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.NoteBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import java.io.File
import kotlin.random.Random

/** Tunes nearby note blocks to a song, then plays it on them. */
class Notebot :
    Module(
        name = "Notebot",
        description = "Plays .nbs and text songs from config/delicate/songs on nearby note blocks",
        category = Category.MISC,
    ) {
    val song = text("Song", "File in config/delicate/songs to play", "song.nbs", 128)
    private val exact = bool("Exact Instruments", "Only use a note block whose instrument matches the note; off plays every note on any block", false)
    private val rotate = bool("Rotate", "Look at each block before hitting or tuning it", true)
    private val tuneDelay = int("Tune Delay", "Ticks between tuning clicks", 2, 1, 10)
    private val maxChord = int("Max Chord", "Most notes struck in one tick; the rest of a chord is dropped. Always 1 under AntiCheat Experimental Checks (Grim MultiBreak)", 4, 1, 12)
    private val loop = bool("Loop", "Start the song again when it ends", false)
    private val render = bool("Render", "Box the note blocks in use: red until tuned, green when ready", true)
    private val verbose = bool("Verbose", "Report missing notes and progress in chat", true)

    private enum class Stage { TUNE, VERIFY, PLAY }

    private var loaded: Song? = null
    private var stage = Stage.TUNE
    private val assigned = LinkedHashMap<Note, BlockPos>()
    private val clicksLeft = LinkedHashMap<BlockPos, Int>()
    private val aimPoints = HashMap<BlockPos, Vec3>()
    private var lastStruck: BlockPos? = null
    private var lastStruckAtMove = -1L
    private var cooldown = 0
    private var verifyTicks = 0
    private var retries = 0
    private var tick = 0

    override fun onEnable() {
        val player = mc.player ?: return disable()
        if (player.abilities.instabuild) {
            CommandManager.chat("§cNotebot needs survival or adventure: creative breaks note blocks on the first hit")
            return disable()
        }
        val file = File(songsFolder(), song.value)
        val parsed =
            runCatching { SongLoader.load(file) }.getOrElse {
                CommandManager.chat("§cNotebot could not read §f${file.name}§c: ${it.message}")
                return disable()
            }
        loaded = if (exact.value) parsed else parsed.withoutInstruments()
        if (!assign()) return disable()
        stage = Stage.TUNE
        retries = 0
        tick = 0
        computeClicks()

        onEvent<PreTickEvent> { onTick() }
        onEvent<RenderWorldEvent> { event ->
            if (!render.value || event.phase != RenderPhase.END_MAIN) return@onEvent
            val level = mc.level ?: return@onEvent
            event.ctx.draw {
                for ((note, pos) in assigned) {
                    val tuned = level.getBlockState(pos).let { it.`is`(Blocks.NOTE_BLOCK) && it.getValue(NoteBlock.NOTE) == note.level }
                    BoxStyle.draw(this, AABB(pos), if (tuned) 0x55FF77 else 0xFF4444, 0.9f)
                }
            }
        }
    }

    override fun onDisable() {
        lastStruck = null
        aimPoints.clear()
        assigned.clear()
        clicksLeft.clear()
        loaded = null
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
    }

    private fun onTick() {
        val player = mc.player ?: return
        if (player.abilities.instabuild) return disable()
        holdSafeItem()
        when (stage) {
            Stage.TUNE -> tune()

            Stage.VERIFY -> {
                if (--verifyTicks > 0) return
                computeClicks()
                if (clicksLeft.isEmpty()) {
                    stage = Stage.PLAY
                    tick = 0
                    if (verbose.value) CommandManager.chat("§dNotebot §7playing §f${loaded?.title}")
                } else if (++retries > MAX_RETRIES) {
                    CommandManager.chat("§cNotebot could not tune ${clicksLeft.size} block(s); the server is not keeping up")
                    disable()
                } else {
                    stage = Stage.TUNE
                }
            }

            Stage.PLAY -> play()
        }
    }

    private fun tune() {
        if (clicksLeft.isEmpty()) {
            stage = Stage.VERIFY
            verifyTicks = VERIFY_TICKS
            return
        }
        if (--cooldown > 0) return
        val (pos, left) = clicksLeft.entries.first()
        // A point of its own on each top face: identical turns between clicks flag Grim's DuplicateRotPlace.
        val point = aimPoints.getOrPut(pos) { Vec3(pos.x + 0.2 + Random.nextDouble(0.6), pos.y + 1.0, pos.z + 0.2 + Random.nextDouble(0.6)) }
        val hit = BlockHitResult(point, Direction.UP, pos, false)
        if (rotate.value && !aimedAt(hit.location)) return
        mc.gameMode?.useItemOn(mc.player ?: return, InteractionHand.MAIN_HAND, hit)
        if (left <= 1) clicksLeft.remove(pos) else clicksLeft[pos] = left - 1
        cooldown = tuneDelay.value
    }

    private fun play() {
        val song = loaded ?: return
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (tick > song.lastTick) {
            if (!loop.value) {
                if (verbose.value) CommandManager.chat("§dNotebot §7finished §f${song.title}")
                disable()
                return
            }
            tick = 0
        }

        // Strict Grim allows one dig start per tick (MultiBreak) on a block the last look covered (RotationBreak).
        val strict = AntiCheatConfig.experimental
        val notes = song.notes[tick].orEmpty().take(if (strict) 1 else maxChord.value)
        var struck = 0
        for (note in notes) {
            val pos = assigned[note] ?: continue
            if (!player.isWithinBlockInteractionRange(pos, 0.0) || !level.getBlockState(pos).`is`(Blocks.NOTE_BLOCK)) continue
            if (strict && !strictAllows(player, pos)) continue
            strike(pos)
            lastStruck = pos
            lastStruckAtMove = PacketLedger.movementPackets
            struck++
        }
        if (struck > 0) Interactions.swingAttack(player)

        // Aim one tick ahead, so the look is already on the server when the next note is struck.
        if (rotate.value) {
            val next = song.notes.ceilingEntry(tick + 1)?.value?.firstNotNullOfOrNull { assigned[it] }
            if (next != null) aim(Vec3.atCenterOf(next).add(0.0, 0.5, 0.0))
        }
        tick++
    }

    /**
     * Grim resets MultiBreak only on a movement packet, which vanilla skips on still ticks, so a different block waits
     * for one. RotationBreak checks the last rotation sent.
     */
    private fun strictAllows(
        player: net.minecraft.client.player.LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        if (pos != lastStruck && PacketLedger.movementPackets == lastStruckAtMove) return false
        if (!rotate.value) return true
        return Interactions.lookMeets(player, PacketLedger.lastYaw, PacketLedger.lastPitch, AABB(pos), player.blockInteractionRange())
    }

    /** A vanilla tap: START on the visible face, then ABORT, so the next START never finds a dig open. */
    private fun strike(pos: BlockPos) {
        val gameMode = mc.gameMode ?: return
        val player = mc.player ?: return
        val level = mc.level ?: return
        gameMode.startDestroyBlock(pos, BlockBreaker.bestFace(level, player, pos))
        gameMode.stopDestroyBlock()
    }

    private fun aimedAt(point: Vec3): Boolean {
        aim(point)
        return RotationManager.isSettled(this) && RotationManager.owns(this)
    }

    private fun aim(point: Vec3) {
        val player = mc.player ?: return
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, point)
        RotationManager.submit(this, yaw, pitch, AIM_PRIORITY, speed = 180f, silent = true)
    }

    /** Strikes with something that cannot break a note block in one hit; an Efficiency axe would. */
    private fun holdSafeItem() {
        val player = mc.player ?: return
        val level = mc.level ?: return
        val pos = assigned.values.firstOrNull() ?: return
        val state = level.getBlockState(pos)
        val held = player.inventory.selectedSlot
        if (MiningMath.progressWith(player, level, pos, state, player.inventory.getItem(held)) < 1f) return
        val safe = (0..8).firstOrNull { MiningMath.progressWith(player, level, pos, state, player.inventory.getItem(it)) < 1f } ?: return
        InventoryManager.requestSlot(this, safe, SLOT_PRIORITY)
    }

    /** Gives every note the song needs a block of its own, preferring blocks already at that pitch. */
    private fun assign(): Boolean {
        val song = loaded ?: return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        assigned.clear()

        val free = ArrayList<BlockPos>()
        val reach = player.blockInteractionRange().toInt() + 1
        val origin = player.blockPosition()
        for (pos in BlockPos.betweenClosed(origin.offset(-reach, -reach, -reach), origin.offset(reach, reach, reach))) {
            val state = level.getBlockState(pos)
            if (!state.`is`(Blocks.NOTE_BLOCK) || !player.isWithinBlockInteractionRange(pos, 0.0)) continue
            if (!state.getValue(NoteBlock.INSTRUMENT).worksAboveNoteBlock() && !level.getBlockState(pos.above()).isAir) continue
            free.add(pos.immutable())
        }
        if (free.isEmpty()) {
            CommandManager.chat("§cNotebot found no playable note block in reach (one needs air above it)")
            return false
        }

        val needed = song.distinct(!exact.value).toMutableList()
        fun instrumentOf(pos: BlockPos) = level.getBlockState(pos).getValue(NoteBlock.INSTRUMENT)
        fun levelOf(pos: BlockPos) = level.getBlockState(pos).getValue(NoteBlock.NOTE)
        fun fits(
            note: Note,
            pos: BlockPos,
        ) = note.instrument == null || note.instrument == instrumentOf(pos)

        for (note in needed.toList()) {
            val pos = free.firstOrNull { fits(note, it) && levelOf(it) == note.level } ?: continue
            assigned[note] = pos
            free.remove(pos)
            needed.remove(note)
        }
        for (note in needed.toList()) {
            val pos = free.firstOrNull { fits(note, it) } ?: continue
            assigned[note] = pos
            free.remove(pos)
            needed.remove(note)
        }

        if (needed.isNotEmpty() && verbose.value) {
            CommandManager.chat("§eNotebot is ${needed.size} note block(s) short; those notes will be silent")
        }
        if (assigned.isEmpty()) {
            CommandManager.chat("§cNotebot has no note block with a usable instrument")
            return false
        }
        return true
    }

    private fun computeClicks() {
        val level = mc.level ?: return
        clicksLeft.clear()
        for ((note, pos) in assigned) {
            val state = level.getBlockState(pos)
            if (!state.`is`(Blocks.NOTE_BLOCK)) continue
            val current = state.getValue(NoteBlock.NOTE)
            // Each click raises the pitch by one and wraps from 24 back to 0.
            val clicks = (note.level - current + NOTE_COUNT) % NOTE_COUNT
            if (clicks > 0) clicksLeft[pos] = clicks
        }
    }

    companion object {
        private const val NOTE_COUNT = 25
        private const val VERIFY_TICKS = 20
        private const val MAX_RETRIES = 3
        private const val AIM_PRIORITY = 20
        private const val SLOT_PRIORITY = 4

        fun songsFolder(): File = FabricLoader.getInstance().configDir.resolve("delicate").resolve("songs").toFile().apply { mkdirs() }
    }
}
