package dev.delicate.util

import net.minecraft.client.resources.sounds.AbstractSoundInstance
import net.minecraft.client.resources.sounds.Sound
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundManager
import net.minecraft.client.sounds.WeighedSoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.valueproviders.ConstantFloat
import net.minecraft.world.phys.Vec3

/**
 * A sound from a file on disk ([SoundFiles]), which names its own [Sound] as the game's list has no entry for it.
 * Played [at] a place in the world, or without one straight into the player's ears.
 */
class FileSoundInstance(
    entry: SoundFiles.Entry,
    source: SoundSource,
    loudness: Float,
    tone: Float,
    at: Vec3?,
) : AbstractSoundInstance(entry.id, source, SoundInstance.createUnseededRandom()) {
    private val file =
        Sound(entry.id, ConstantFloat.of(1f), ConstantFloat.of(1f), 1, Sound.Type.FILE, entry.stream, false, ATTENUATION_BLOCKS)

    init {
        volume = loudness
        pitch = tone
        if (at == null) {
            relative = true
            attenuation = SoundInstance.Attenuation.NONE
        } else {
            x = at.x
            y = at.y
            z = at.z
        }
    }

    private var events: WeighedSoundEvents? = null

    // The sound is kept where the base class keeps what it resolved, as the engine reads it back through getSound.
    override fun resolve(manager: SoundManager): WeighedSoundEvents {
        val resolved = events ?: WeighedSoundEvents(identifier, null).also { it.addSound(file) }
        events = resolved
        sound = file
        return resolved
    }

    private companion object {
        /** How far away a sound at full volume can still be heard, as for the game's own sounds. */
        const val ATTENUATION_BLOCKS = 16
    }
}
