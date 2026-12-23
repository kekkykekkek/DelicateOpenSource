package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ChatGameLines
import dev.delicate.util.ChatGames
import dev.delicate.util.ChatGuard
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.Style
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.world.item.ItemStack
import java.util.Optional
import kotlin.random.Random

/** Answers the chat games some servers run, a moment after the question, unless someone else gets there first. */
class AutoChatGames :
    Module(
        name = "AutoChatGames",
        description = "Answers a server's chat games: type the word, unscramble, sums, backwards words and missing letters",
        category = Category.MISC,
    ) {
    private val type = bool("Type", "Answer games that ask you to be the first to type a word", true)
    private val unscramble =
        bool("Unscramble", "Answer unscrambles, from Minecraft's own names, common words and answers seen in earlier games", true)
    private val math = bool("Math", "Answer sums", true)
    private val reverse = bool("Reverse", "Answer games that ask for a word backwards", true)
    private val fill =
        bool(
            "Fill",
            "Answer games that hide some of a word's letters (W__t), when only one known word fits. For servers whose words " +
                "are Minecraft names: with everyday English words it often guesses wrong",
            false,
        )
    private val delay = int("Delay", "Milliseconds to wait before answering: an instant answer gives you away", 1500, 0, 10000)
    private val randomDelay = int("Random Delay", "Up to this many milliseconds more, different every time", 1000, 0, 5000)
    private val notify = bool("Notify", "Say in your own chat what was answered", true)
    private val onTwoBeeTwoTee = bool("On 2b2t", "Answer on 2b2t too, whose rules can mute or ban an account for automated chat", false)

    private val lines = ChatGameLines()
    private var pending: ChatGames.Answer? = null
    private var sendAt = 0L
    private var words: ChatGames.Words? = null

    override fun onEnable() {
        pending = null
        lines.clear()
        ChatGuard.warnIfHeld(this, onTwoBeeTwoTee.value)
        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundSystemChatPacket ?: return@onEvent
            if (packet.overlay()) return@onEvent
            val text = packet.content().string
            val hover = tooltips(packet.content())
            // When it arrived, not when the client thread gets to it: a game's word can follow its question in the same burst.
            val at = System.currentTimeMillis()
            // On the client thread, not the network one the packet arrived on.
            mc.execute { read(text, hover, at) }
        }
        onEvent<TickEvent> { answerIfDue() }
    }

    override fun onDisable() {
        pending = null
        lines.clear()
    }

    /** Every tooltip text in [message], once each: some games show their word only there, not in the line itself. */
    private fun tooltips(message: Component): List<String> {
        val found = LinkedHashSet<String>()
        message.visitUnbounded(
            FormattedText.StyledContentConsumer<Unit> { style, _ ->
                (style.hoverEvent as? HoverEvent.ShowText)?.value()?.string?.takeIf { it.isNotBlank() }?.let(found::add)
                Optional.empty()
            },
            Style.EMPTY,
        )
        return found.toList()
    }

    private fun read(
        text: String,
        hover: List<String>,
        at: Long,
    ) {
        val known = words()
        ChatGames.revealed(text)?.let(known::add)
        val answer = lines.read(text, hover, games(), known, at)
        if (answer != null) {
            pending = answer
            sendAt = System.currentTimeMillis() + delay.value + Random.nextInt(randomDelay.value + 1)
            return
        }
        // Someone else got there first, or time ran out: an answer now would only be noise.
        if (pending != null && ChatGames.ended(text)) pending = null
    }

    private fun answerIfDue() {
        val answer = pending ?: return
        if (System.currentTimeMillis() < sendAt) return
        pending = null
        if (!ChatGuard.allows(this, onTwoBeeTwoTee.value)) return
        val connection = mc.connection ?: return
        connection.sendChat(answer.text)
        if (notify.value) CommandManager.chat("§5[AutoChatGames] §ranswered §f${answer.text} §7(${answer.game.name.lowercase()})")
    }

    private fun games(): Set<ChatGames.Game> = buildSet {
        if (type.value) add(ChatGames.Game.TYPE)
        if (unscramble.value) add(ChatGames.Game.UNSCRAMBLE)
        if (math.value) add(ChatGames.Game.MATH)
        if (reverse.value) add(ChatGames.Game.REVERSE)
        if (fill.value) add(ChatGames.Game.FILL)
    }

    /** Item, block and mob names, in the game's language and as their ids, whole and word by word, and common words. */
    private fun words(): ChatGames.Words {
        words?.let { return it }
        val known = ChatGames.Words(ChatGames.COMMON_WORDS)

        fun name(text: String) {
            known.add(text)
            text.split(' ', '_').filter { it.length >= MIN_PART }.forEach(known::add)
        }
        for (item in BuiltInRegistries.ITEM) {
            name(ItemStack(item).hoverName.string)
            name(BuiltInRegistries.ITEM.getKey(item).path)
        }
        for (type in BuiltInRegistries.ENTITY_TYPE) {
            name(type.description.string)
            name(BuiltInRegistries.ENTITY_TYPE.getKey(type).path)
        }
        words = known
        return known
    }

    private companion object {
        /** The shortest part of a name that is learnt as a word of its own. */
        const val MIN_PART = 3
    }
}
