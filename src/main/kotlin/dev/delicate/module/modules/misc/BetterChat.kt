package dev.delicate.module.modules.misc

import com.mojang.authlib.GameProfile
import dev.delicate.command.CommandManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NameProtect
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.Holder
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.chat.contents.objects.PlayerSprite
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.item.component.ResolvableProfile
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Optional

class BetterChat :
    Module(
        name = "BetterChat",
        description = "Timestamps, player heads, mention highlights, greentext, a chat suffix, coordinate leak protection and a longer history",
        category = Category.MISC,
    ) {
    val timestamps = bool("Timestamps", "Prefix every line with the time it arrived", true)
    val timeFormat = enum("Time Format", listOf("24h", "12h"), 0, "Clock style of the timestamp")
    val seconds = bool("Seconds", "Add seconds to the timestamp", false).visibleWhen { timestamps.value }
    val heads = bool("Player Heads", "Show the sender's head before their messages", true)
    val greentext = bool("Greentext", "Colour messages that start with > green", true)

    val highlight = bool("Highlight", "Colour your name, and the words below, when someone else writes them", true)
    val highlightWords = text("Highlight Words", "More words to highlight, separated by commas", "", 128).visibleWhen { highlight.value }
    val highlightColor = color("Highlight Color", default = ModColor(255, 200, 60, 255)).visibleWhen { highlight.value }
    val mentionSound = bool("Mention Sound", "Play a sound when a message highlights you", true).visibleWhen { highlight.value }

    val coordProtect = bool("Coord Protect", "Hold messages that look like coordinates until sent twice", false)
    val confirmSeconds = int("Confirm Window", "Seconds a held message can be resent to confirm it", 10, 3, 60)

    val suffix = bool("Suffix", "Append text to your chat messages", false)
    val suffixText = text("Suffix Text", "What gets appended", " | delicate", 64)

    val history = int("History", "Lines the chat keeps, where vanilla keeps 100", 1000, 100, 10000)
    val keepHistory = bool("Keep History", "Keep the chat when you leave a server", true)

    private var held: String? = null
    private var heldAt = 0L

    /** Signed chat's senders, as Fabric hands them over just before the line reaches the chat box. */
    private val senders = ArrayDeque<Pair<Component, GameProfile>>()

    private val patterns = HashMap<String, Regex>()

    override fun onRegister() {
        ClientReceiveMessageEvents.CHAT.register { message, _, sender, _, _ ->
            if (sender != null) {
                senders.addLast(message to sender)
                while (senders.size > MAX_SENDERS) senders.removeFirst()
            }
        }
        ClientSendMessageEvents.ALLOW_CHAT.register { message -> allow(message) }
        ClientSendMessageEvents.ALLOW_COMMAND.register { command -> allow(command) }
        ClientSendMessageEvents.MODIFY_CHAT.register { message -> withSuffix(message) }
    }

    override fun onDisable() {
        held = null
    }

    /** [message] as the chat box will show it; [original] is the line as it arrived, before NameProtect. */
    fun decorate(
        message: Component,
        original: Component,
    ): Component {
        if (!enabled) return message

        val sender = senderOf(original)
        val self = mc.player?.gameProfile
        val fromSelf = self != null && sender?.id == self.id

        var out = message
        if (greentext.value) out = greentext(out)
        // NameProtect has already put its alias where your name was, so the mention is read off [original].
        val mention = if (highlight.value && !fromSelf) mentionPattern() else null
        if (mention != null && mention.containsMatchIn(original.string)) {
            out = highlighted(out, mentionPattern(protectAlias()) ?: mention)
            if (mentionSound.value) mc.soundManager.play(SimpleSoundInstance.forUI(Holder.direct(SoundEvents.EXPERIENCE_ORB_PICKUP), MENTION_PITCH, 1f))
        }
        if (heads.value && sender != null && !disguised(sender)) {
            out = Component.empty().append(Component.`object`(PlayerSprite(ResolvableProfile.createResolved(sender), true))).append(" ").append(out)
        }
        if (timestamps.value) {
            val stamp = Component.literal("[${timeNow()}] ").withStyle(ChatFormatting.DARK_GRAY)
            // Empty parent stops the stamp colour leaking.
            out = Component.empty().append(stamp).append(out)
        }
        return out
    }

    /** Who wrote a chat line: Fabric's sender for signed chat, else the name in a leading <Name>, looked up in the tab list. */
    private fun senderOf(message: Component): GameProfile? {
        senders.firstOrNull { it.first === message }?.let {
            senders.remove(it)
            return it.second
        }
        val text = message.string
        if (!text.startsWith("<")) return null
        val close = text.indexOf('>')
        if (close !in 2..MAX_NAME + 1) return null
        val name = text.substring(1, close)
        return mc.connection?.getPlayerInfo(name)?.profile
    }

    /** NameProtect is hiding who this is, so their head must not give them away. */
    private fun disguised(profile: GameProfile): Boolean {
        val protect = ModuleManager.get<NameProtect>() ?: return false
        return protect.active() && protect.chat.value && protect.nameFor(profile.id) != null
    }

    /** [message] with every match of [pattern] recoloured, keeping each part's click and hover. */
    private fun highlighted(
        message: Component,
        pattern: Regex,
    ): Component {
        val color = TextColor.fromRgb(highlightColor.value.rgb)
        val out = Component.empty()
        message.visitUnbounded(
            FormattedText.StyledContentConsumer<Unit> { style, text ->
                var last = 0
                for (match in pattern.findAll(text)) {
                    if (match.range.first > last) out.append(Component.literal(text.substring(last, match.range.first)).withStyle(style))
                    out.append(Component.literal(match.value).withStyle(style.withColor(color).withBold(true)))
                    last = match.range.last + 1
                }
                if (last < text.length) out.append(Component.literal(text.substring(last)).withStyle(style))
                Optional.empty()
            },
            Style.EMPTY,
        )
        return out
    }

    /** Your name, [alias] when given, and the highlight words, as whole words. */
    private fun mentionPattern(alias: String? = null): Regex? {
        val name = mc.player?.gameProfile?.name ?: return null
        val words = (listOfNotNull(name, alias) + highlightWords.value.split(',')).map { it.trim() }.filter { it.isNotEmpty() }
        val key = words.joinToString("\u0000")
        return patterns.getOrPut(key) {
            if (patterns.size >= MAX_PATTERNS) patterns.clear()
            Regex("(?<![A-Za-z0-9_])(" + words.joinToString("|") { Regex.escape(it) } + ")(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
        }
    }

    /** NameProtect's stand-in for your name, while it is replacing it in chat. */
    private fun protectAlias(): String? {
        val protect = ModuleManager.get<NameProtect>() ?: return null
        return if (protect.active() && protect.chat.value && protect.self.value) protect.alias.value else null
    }

    private fun timeNow(): String {
        val format =
            when {
                timeFormat.value == 1 && seconds.value -> TWELVE_HOUR_SECONDS
                timeFormat.value == 1 -> TWELVE_HOUR
                seconds.value -> TWENTY_FOUR_HOUR_SECONDS
                else -> TWENTY_FOUR_HOUR
            }
        return LocalTime.now().format(format)
    }

    // Rebuilt from plain text; hover and click dropped.
    private fun greentext(message: Component): Component {
        val text = message.string
        val bodyStart = bodyStart(text)
        if (bodyStart < 0 || bodyStart >= text.length || text[bodyStart] != '>') return message

        val head = text.substring(0, bodyStart)
        val body = text.substring(bodyStart)
        return Component
            .empty()
            .append(Component.literal(head))
            .append(Component.literal(body).withStyle(ChatFormatting.GREEN))
    }

    private fun bodyStart(text: String): Int {
        if (text.startsWith("<")) {
            val close = text.indexOf("> ")
            if (close > 0) return close + 2
        }
        val colon = text.indexOf(": ")
        if (colon in 1..MAX_PREFIX) return colon + 2
        return 0
    }

    private fun allow(text: String): Boolean {
        if (!enabled || !coordProtect.value) return true
        if (text.startsWith(CommandManager.PREFIX)) return true
        if (!looksLikeCoords(text)) return true

        val now = System.currentTimeMillis()
        if (text == held && now - heldAt < confirmSeconds.value * 1000L) {
            held = null
            return true
        }

        held = text
        heldAt = now
        CommandManager.chat("§eThat looks like coordinates. Send it again within §f${confirmSeconds.value}s§e to confirm.")
        return false
    }

    private fun withSuffix(message: String): String {
        if (!enabled || !suffix.value) return message
        val tail = suffixText.value
        if (tail.isEmpty() || message.endsWith(tail)) return message
        if (message.length + tail.length > CHAT_LIMIT) return message
        return message + tail
    }

    private fun looksLikeCoords(text: String): Boolean = TRIPLE.containsMatchIn(text) || PAIR.containsMatchIn(text) || LABELLED.containsMatchIn(text)

    private companion object {
        val TWENTY_FOUR_HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val TWELVE_HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a")
        val TWENTY_FOUR_HOUR_SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val TWELVE_HOUR_SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm:ss a")

        const val MAX_SENDERS = 16
        const val MAX_NAME = 16
        const val MENTION_PITCH = 1.4f
        const val MAX_PATTERNS = 8

        const val CHAT_LIMIT = 256
        const val MAX_PREFIX = 24

        // Three or more digits: skips "lvl 30", catches coords.
        const val NUM = "-?\\d{3,}(?:\\.\\d+)?"
        const val SEP = "\\s*[, ]\\s*"
        const val EDGE_L = "(?<![\\w.])"
        const val EDGE_R = "(?![\\w.])"

        val TRIPLE = Regex("$EDGE_L$NUM$SEP-?\\d{1,3}(?:\\.\\d+)?$SEP$NUM$EDGE_R")

        val PAIR = Regex("$EDGE_L$NUM$SEP$NUM$EDGE_R")

        val LABELLED = Regex("\\b[xz]\\s*[:=]\\s*-?\\d{2,}", RegexOption.IGNORE_CASE)
    }
}
