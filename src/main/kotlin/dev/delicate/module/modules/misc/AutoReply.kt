package dev.delicate.module.modules.misc

import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ChatGuard
import dev.delicate.util.Whispers
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket

/** Answers private messages while you are away. */
class AutoReply :
    Module(
        name = "AutoReply",
        description = "Replies to whispers with a message of your choosing",
        category = Category.MISC,
    ) {
    private val reply = text("Reply", "What to answer with", "I'm AFK right now, I'll get back to you.", 200)
    private val friendReply =
        text("Friend Reply", "What to answer friends with; empty uses Reply", "", 200)
    private val who = enum("Reply To", listOf("Everyone", "Friends", "Others"), 0, "Whose whispers get an answer")
    private val cooldown = int("Cooldown", "Seconds before the same player is answered again", 60, 5, 600)
    private val onTwoBeeTwoTee = bool("On 2b2t", "Reply on 2b2t too, whose rules can mute or ban an account for automated chat", false)

    private val lastReplied = HashMap<String, Long>()

    override fun onEnable() {
        lastReplied.clear()
        ChatGuard.warnIfHeld(this, onTwoBeeTwoTee.value)
        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundSystemChatPacket ?: return@onEvent
            if (packet.overlay()) return@onEvent
            val sender = Whispers.senderOf(packet.content().string) ?: return@onEvent
            val self = mc.player ?: return@onEvent
            if (sender.equals(self.gameProfile.name, ignoreCase = true)) return@onEvent

            val friend = FriendManager.findByName(sender) != null
            when (who.value) {
                1 -> if (!friend) return@onEvent
                2 -> if (friend) return@onEvent
            }

            val text = if (friend && friendReply.value.isNotBlank()) friendReply.value else reply.value
            // On the client thread, not the network one the packet arrived on.
            mc.execute { reply(sender, text) }
        }
    }

    /** A reply held back on 2b2t does not count against the cooldown. */
    private fun reply(
        sender: String,
        text: String,
    ) {
        if (!ChatGuard.allows(this, onTwoBeeTwoTee.value)) return
        val now = System.currentTimeMillis()
        val last = lastReplied[sender.lowercase()]
        if (last != null && now - last < cooldown.value * 1000L) return
        lastReplied[sender.lowercase()] = now
        mc.connection?.sendCommand("msg $sender $text")
    }
}
