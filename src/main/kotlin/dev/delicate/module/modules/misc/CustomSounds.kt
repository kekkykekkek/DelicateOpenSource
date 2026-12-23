package dev.delicate.module.modules.misc

import com.mojang.blaze3d.Blaze3D
import dev.delicate.command.CommandManager
import dev.delicate.config.ConfigManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.AttackEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.EntitiesRemovedEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.onChange
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.FileSoundInstance
import dev.delicate.util.SoundFiles
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.crystal.CrystalBlasts
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3

/**
 * Replaces the sound of your hits on players or mobs, and of end crystal explosions, with a game sound or an Ogg Vorbis
 * file from config/delicate/sounds.
 */
class CustomSounds :
    Module(
        name = "CustomSounds",
        description = "Your own sound when you hit a player or mob, and when a crystal explodes: a game sound or an .ogg file from config/delicate/sounds",
        category = Category.MISC,
    ) {
    private val hitSound =
        pick("Hit Sound", "Pling", "Plays when you hit a player or mob, in place of the game's hit sound; Off keeps the game's.")
            .alias("Hit")
    private val players =
        bool("Players", "Play the hit sound when you hit a player", true).visibleWhen { hitSound.current != OFF }
    private val mobs =
        bool("Mobs", "Play the hit sound when you hit a mob or an animal", true).visibleWhen { hitSound.current != OFF }
    private val hitVolume =
        float("Hit Volume", "How loud the hit sound is", 1f, MIN_VOLUME, 1f).alias("Volume").visibleWhen { hitSound.current != OFF }
    private val hitPitch =
        float("Hit Pitch", PITCH_HINT, 1f, MIN_PITCH, MAX_PITCH).alias("Pitch").visibleWhen { hitSound.current != OFF }

    private val crystalSound =
        pick(
            "Crystal Sound",
            "Bell",
            "Plays where an end crystal explodes, in place of the bang; other explosions keep theirs, and Off keeps the game's.",
        ).alias("Explosion")
    private val crystalVolume =
        float("Crystal Volume", "How loud the crystal sound is", 1f, MIN_VOLUME, 1f)
            .alias("Volume")
            .visibleWhen { crystalSound.current != OFF }
    private val crystalPitch =
        float("Crystal Pitch", PITCH_HINT, 1f, MIN_PITCH, MAX_PITCH).alias("Pitch").visibleWhen { crystalSound.current != OFF }

    private val previewing = bool("Preview", "Play a sound as you pick it or move its sliders, so you can hear it", true)
    private val openFolder =
        bool(
            "Open Folder",
            "Opens config/delicate/sounds, where your own Ogg Vorbis files go. New files show up in the lists by themselves " +
                "within a few seconds",
            false,
        )

    /** Where you stood for each hit lately played here: the server sends the game's own hit sounds back from there. */
    private class Hit(
        val ms: Long,
        val at: Vec3,
        val reach: Double,
    )

    private val hits = ArrayDeque<Hit>()
    private val crystals = CrystalBlasts()

    /** The folder's problems last told in chat, so each is told once. */
    private var told: List<String>? = null
    private var listing = false
    private var lastPreviewMs = 0L
    private var ticks = 0

    init {
        watch(hitSound, hitVolume, hitPitch) { preview(hitSound, hitVolume, hitPitch, HIT_SOURCE) }
        watch(crystalSound, crystalVolume, crystalPitch) { preview(crystalSound, crystalVolume, crystalPitch, CRYSTAL_SOURCE) }
    }

    override fun onRegister() {
        // Open Folder works as a button. The folder is looked at every few seconds, on or off, so the lists stay current.
        onEventPersistent<ClientTickEvent> {
            if (openFolder.value) {
                openFolder.value = false
                SoundFiles.folder().mkdirs()
                Blaze3D.openPath(SoundFiles.folder().toPath())
            }
            if (++ticks % RESCAN_TICKS == 0 && SoundFiles.refreshIfSettled()) relist(announce = enabled)
        }
    }

    override fun onEnable() {
        SoundFiles.refresh()
        relist(announce = false)
        told = null
        hits.clear()
        crystals.clear()
        crystals.scan(mc.level)

        onEvent<AttackEvent>(EventBus.Priority.LOWEST) { event -> onAttack(event.player, event.target) }
        onEvent<EntitySpawnEvent> { event -> crystals.spawned(event.entity) }
        onEvent<EntitiesRemovedEvent> { event -> crystals.removed(event.ids) }
        onEvent<ClientTickEvent> {
            crystals.tick(mc.level)
            tellProblems()
        }
    }

    override fun onReset(reason: ResetReason) {
        hits.clear()
        crystals.clear()
        // Crystals of the new world that arrived before the reset are picked up again.
        if (enabled) crystals.scan(mc.level)
    }

    /** Called for every sound the game is about to play: true keeps it quiet, as this module played its own instead. */
    fun replaces(sound: SoundInstance): Boolean {
        if (!enabled) return false
        val id = sound.identifier
        if (id.namespace != GAME_NAMESPACE) return false
        return when {
            id.path == EXPLODE -> crystalBlast(sound)
            id.path.startsWith(ATTACK) -> ownHit(sound)
            else -> false
        }
    }

    /** Your hit on a player or mob, as it is sent: the sound plays at once, without waiting on the server. */
    private fun onAttack(
        attacker: Player,
        target: Entity,
    ) {
        val player = mc.player ?: return
        if (attacker !== player || player.isSpectator || !counts(target)) return
        if (!play(hitSound.current, HIT_SOURCE, hitVolume.value, hitPitch.value, null)) return
        hits.addLast(Hit(System.currentTimeMillis(), player.position(), ECHO_REACH + player.deltaMovement.length() * 2))
        while (hits.size > MAX_HITS) hits.removeFirst()
    }

    private fun counts(target: Entity): Boolean = target.isAlive &&
        when (target) {
            is Player -> players.value && target !== mc.player
            is Mob -> mobs.value
            else -> false
        }

    /** The game's bang, swapped only where an end crystal stood. */
    private fun crystalBlast(sound: SoundInstance): Boolean {
        if (crystalSound.current == OFF || !crystals.isCrystal(sound.x, sound.y, sound.z)) return false
        return play(crystalSound.current, sound.source, crystalVolume.value, crystalPitch.value, Vec3(sound.x, sound.y, sound.z))
    }

    /** The game's hit sound for a hit already played here, coming back from the server from where you stood. */
    private fun ownHit(sound: SoundInstance): Boolean {
        if (hits.isEmpty()) return false
        val now = System.currentTimeMillis()
        val window = (NetworkModel.rttMs() * 2 + ECHO_SLACK_MS).toLong().coerceIn(ECHO_SLACK_MS, ECHO_MAX_MS)
        return hits.any { now - it.ms <= window && it.at.distanceToSqr(sound.x, sound.y, sound.z) <= it.reach * it.reach }
    }

    /** Plays [choice] [at] a place, or into the player's ears for none; false when there is nothing to play. */
    private fun play(
        choice: String,
        source: SoundSource,
        volume: Float,
        pitch: Float,
        at: Vec3?,
    ): Boolean {
        if (choice == OFF) return false
        val instance =
            if (choice.endsWith(EXTENSION, ignoreCase = true)) {
                // A file taken out of the folder since: the game's own sound plays rather than nothing.
                val entry = SoundFiles.entry(choice) ?: return false
                FileSoundInstance(entry, source, volume, pitch, at)
            } else if (at == null) {
                SimpleSoundInstance(
                    event(choice).location(),
                    source,
                    volume,
                    pitch,
                    RandomSource.create(),
                    false,
                    0,
                    SoundInstance.Attenuation.NONE,
                    0.0,
                    0.0,
                    0.0,
                    true,
                )
            } else {
                SimpleSoundInstance(event(choice), source, volume, pitch, RandomSource.create(), at.x, at.y, at.z)
            }
        mc.soundManager.play(instance)
        return true
    }

    /** Lets the player hear a choice as they make it in the GUI, at most a few times a second while a slider moves. */
    private fun preview(
        sound: EnumSetting,
        volume: FloatSetting,
        pitch: FloatSetting,
        source: SoundSource,
    ) {
        if (!previewing.value || listing || ConfigManager.applying || mc.gui.screen() == null) return
        val now = System.currentTimeMillis()
        if (now - lastPreviewMs < PREVIEW_GAP_MS) return
        lastPreviewMs = now
        play(sound.current, source, volume.value, pitch.value, null)
    }

    /** Refills both lists from the folder, keeping what is picked; with [announce], says in chat what came in. */
    private fun relist(announce: Boolean) {
        val before = hitSound.values.toSet()
        listing = true
        try {
            hitSound.replaceValues(options(hitSound.current))
            crystalSound.replaceValues(options(crystalSound.current))
        } finally {
            listing = false
        }
        if (!announce) return
        val added = SoundFiles.names().filter { it !in before }
        if (added.isNotEmpty()) say("Added ${added.joinToString(", ")}")
    }

    private fun tellProblems() {
        val problems = SoundFiles.problems
        if (problems === told || mc.player == null) return
        val before = told.orEmpty()
        for (problem in problems) if (problem !in before) say(problem)
        told = problems
    }

    private fun say(message: String) = CommandManager.chat("§5CustomSounds: §r$message")

    private fun pick(
        name: String,
        default: String,
        description: String,
    ): EnumSetting {
        val options = options(null)
        return enum(name, options, options.indexOf(default).coerceAtLeast(0), "$description $FILES_HINT")
    }

    /**
     * Off, the game's sounds, then every playable file in the folder. A picked file that is gone stays listed, so
     * putting it back restores it.
     */
    private fun options(keep: String?): List<String> {
        val options = ArrayList<String>()
        options += OFF
        options += GAME_SOUNDS
        options += SoundFiles.names()
        if (keep != null && keep.endsWith(EXTENSION, ignoreCase = true) && keep !in options) options += keep
        return options
    }

    private fun event(name: String): SoundEvent = when (name) {
        "Bell" -> SoundEvents.BELL_BLOCK
        "Ding" -> SoundEvents.ARROW_HIT_PLAYER
        "Chime" -> SoundEvents.AMETHYST_BLOCK_CHIME
        "Orb" -> SoundEvents.EXPERIENCE_ORB_PICKUP
        "Bass" -> SoundEvents.NOTE_BLOCK_BASS.value()
        "Bit" -> SoundEvents.NOTE_BLOCK_BIT.value()
        "Anvil" -> SoundEvents.ANVIL_LAND
        "Glass" -> SoundEvents.GLASS.breakSound().orElseThrow().value()
        "Firework" -> SoundEvents.FIREWORK_ROCKET_BLAST
        "Thunder" -> SoundEvents.LIGHTNING_BOLT_THUNDER
        else -> SoundEvents.NOTE_BLOCK_PLING.value()
    }

    private companion object {
        const val OFF = "Off"
        val GAME_SOUNDS = listOf("Pling", "Bell", "Ding", "Chime", "Orb", "Bass", "Bit", "Anvil", "Glass", "Firework", "Thunder")
        const val EXTENSION = ".ogg"
        const val FILES_HINT = "Your own Ogg Vorbis files from config/delicate/sounds (Open Folder) are listed after the game's sounds"
        const val PITCH_HINT = "1 is as recorded; lower is deeper, higher is higher"

        const val GAME_NAMESPACE = "minecraft"
        const val EXPLODE = "entity.generic.explode"
        const val ATTACK = "entity.player.attack."
        val HIT_SOURCE = SoundSource.PLAYERS
        val CRYSTAL_SOURCE = SoundSource.BLOCKS

        const val MIN_VOLUME = 0.05f
        const val MIN_PITCH = 0.5f
        const val MAX_PITCH = 2f

        /** How far from where you hit the server's copy of the hit sound may land, plus how far you moved per tick. */
        const val ECHO_REACH = 2.0

        /** How long after a hit its sound may come back from the server, past twice the round trip. */
        const val ECHO_SLACK_MS = 400L
        const val ECHO_MAX_MS = 2500L
        const val MAX_HITS = 8

        const val RESCAN_TICKS = 40
        const val PREVIEW_GAP_MS = 250L
    }
}
