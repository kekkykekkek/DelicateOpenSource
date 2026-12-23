package dev.delicate.module.modules.misc

import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.client.resources.sounds.SoundInstance

/** Mutes the sounds you name, wherever they come from. */
class SoundBlocker :
    Module(
        name = "SoundBlocker",
        description = "Mutes the sounds you list by id",
        category = Category.MISC,
    ) {
    private val sounds =
        text(
            "Sounds",
            "Sound ids or parts of them, separated by commas, e.g. entity.generic.explode, totem, wither.spawn",
            "entity.wither.spawn,entity.ender_dragon.death,entity.lightning_bolt.thunder",
            512,
        )
    private val allExplosions = bool("Explosions", "Mute every explosion, whatever the list says", false)
    private val allTotems = bool("Totems", "Mute totem pops", false)

    private var parsedFrom = ""
    private var parts: List<String> = emptyList()

    fun mutes(sound: SoundInstance): Boolean {
        if (!enabled) return false
        val id = sound.identifier.toString()
        if (allExplosions.value && "explode" in id) return true
        if (allTotems.value && "totem" in id) return true
        refresh()
        return parts.any { it in id }
    }

    private fun refresh() {
        val raw = sounds.value
        if (raw == parsedFrom) return
        parsedFrom = raw
        parts = raw.split(',', ';').map { it.trim().lowercase().removePrefix("minecraft:") }.filter { it.isNotEmpty() }
    }
}
