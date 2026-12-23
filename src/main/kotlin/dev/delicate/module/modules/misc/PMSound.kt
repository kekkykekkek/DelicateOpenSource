package dev.delicate.module.modules.misc

import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.Whispers
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.Holder
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents

/** Plays a sound when someone messages you privately, so a whisper is not lost in a busy chat. */
class PMSound :
    Module(
        name = "PMSound",
        description = "Plays a sound when someone sends you a private message",
        category = Category.MISC,
    ) {
    private val sound = enum("Sound", listOf(SOUND_PLING, SOUND_ORB, SOUND_CHIME, SOUND_CLICK), 0, "What to play")
    private val volume = float("Volume", "How loud", 1f, 0.1f, 2f)
    private val pitch = float("Pitch", "How high", 1f, 0.5f, 2f)
    private val friendsOnly = bool("Friends Only", "Only for messages from friends", false)

    /** Called by `MixinChatComponent` for every line that reaches the chat box. */
    fun heard(message: Component) {
        if (!enabled) return
        val sender = Whispers.senderOf(message.string) ?: return
        val self = mc.player
        if (self != null && sender.equals(self.gameProfile.name, ignoreCase = true)) return
        if (friendsOnly.value && FriendManager.findByName(sender) == null) return
        mc.soundManager.play(SimpleSoundInstance.forUI(Holder.direct(event()), pitch.value, volume.value))
    }

    private fun event(): SoundEvent = when (sound.current) {
        SOUND_ORB -> SoundEvents.EXPERIENCE_ORB_PICKUP
        SOUND_CHIME -> SoundEvents.AMETHYST_BLOCK_CHIME
        SOUND_CLICK -> SoundEvents.UI_BUTTON_CLICK.value()
        else -> SoundEvents.NOTE_BLOCK_PLING.value()
    }

    private companion object {
        const val SOUND_PLING = "Pling"
        const val SOUND_ORB = "Orb"
        const val SOUND_CHIME = "Chime"
        const val SOUND_CLICK = "Click"
    }
}
