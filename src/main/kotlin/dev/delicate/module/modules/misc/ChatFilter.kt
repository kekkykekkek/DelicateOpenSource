package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Drops spam before it ever reaches the chat window. */
class ChatFilter :
    Module(
        name = "ChatFilter",
        description = "Hides duplicate, spammed and advertising chat messages",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val stack = bool("Stack", "Fold a repeated message into the earlier line with a count, instead of hiding it", true)
    val stackDepth =
        int("Stack Depth", "How many of the newest lines a repeat may fold into", 3, 1, 20).visibleWhen { stack.value }
    val duplicates = bool("Duplicates", "Hide a message repeated within the window", true).visibleWhen { !stack.value }
    val window = int("Window", "Seconds a message counts as a repeat", 20, 1, 300).visibleWhen { !stack.value }

    val rateLimit = bool("Rate Limit", "Hide messages from one player flooding chat", true)
    val maxPerWindow = int("Max Messages", "Messages one player may send per window", 4, 1, 20)
    val rateWindow = int("Rate Window", "Seconds the message allowance covers", 10, 1, 120)

    val ads = bool("Ads", "Hide messages carrying links and invites", true)
    val gibberish = bool("Gibberish", "Hide messages that are mostly repeated characters", true)
    val antiClear = bool("Anti Clear", "Hide the blank lines servers send to wipe the chat", true)
    val words =
        text("Words", "Hide messages containing any of these, separated by commas. Write one as /pattern/ for a regex", "", 256)

    val report = bool("Report", "Say how many were hidden, once a minute", true)

    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val senderTimes = ConcurrentHashMap<UUID, ArrayDeque<Long>>()

    private val hidden = AtomicInteger(0)
    private var lastReport = 0L

    private val adMarkers =
        listOf(
            "discord.gg",
            "discord.com/invite",
            "http://",
            "https://",
            "www.",
            ".gg/",
            "join my",
            "youtube.com",
            "youtu.be",
        )

    override fun onEnable() {
        lastSeen.clear()
        senderTimes.clear()
        hidden.set(0)
        lastReport = System.currentTimeMillis()

        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet

            val content: String
            val sender: UUID?

            when (packet) {
                is ClientboundPlayerChatPacket -> {
                    content = packet.body().content()
                    sender = packet.sender()
                }

                is ClientboundDisguisedChatPacket -> {
                    content = packet.message().string
                    sender = null
                }

                is ClientboundSystemChatPacket -> {
                    if (packet.overlay()) return@onEvent
                    content = packet.content().string
                    sender = null
                }

                else -> return@onEvent
            }

            if (!shouldHide(content, sender)) return@onEvent

            event.cancelled = true
            hidden.incrementAndGet()
        }

        onEvent<TickEvent> {
            if (!report.value || hidden.get() == 0) return@onEvent

            val now = System.currentTimeMillis()
            if (now - lastReport < REPORT_INTERVAL_MS) return@onEvent

            lastReport = now
            val count = hidden.getAndSet(0)
            CommandManager.chat("§7ChatFilter hid §f$count§7 messages")
        }
    }

    private fun shouldHide(
        raw: String,
        sender: UUID?,
    ): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return antiClear.value
        if (blocked(text)) return true

        val now = System.currentTimeMillis()
        val normalized = text.lowercase()

        if (ads.value && adMarkers.any { normalized.contains(it) }) return true
        if (gibberish.value && isGibberish(text)) return true

        if (duplicates.value && !stack.value) {
            val previous = lastSeen[normalized]
            lastSeen[normalized] = now

            if (previous != null && now - previous < window.value * 1000L) return true

            if (lastSeen.size > MAX_TRACKED) {
                val cutoff = now - window.value * 1000L
                lastSeen.entries.removeAll { it.value < cutoff }
            }
        }

        if (rateLimit.value && sender != null) {
            val times = senderTimes.getOrPut(sender) { ArrayDeque() }
            val cutoff = now - rateWindow.value * 1000L

            synchronized(times) {
                while (times.isNotEmpty() && times.first() < cutoff) times.removeFirst()

                if (times.size >= maxPerWindow.value) return true
                times.addLast(now)
            }
        }

        return false
    }

    private var wordsKey: String? = null
    private var wordPatterns: List<Regex> = emptyList()

    /** Whether [text] holds one of the Words, matched without case; a bad /regex/ is skipped. */
    private fun blocked(text: String): Boolean {
        val source = words.value
        if (source.isBlank()) return false
        if (source != wordsKey) {
            wordsKey = source
            wordPatterns =
                source.split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { word ->
                    if (word.length > 2 && word.startsWith('/') && word.endsWith('/')) {
                        runCatching { Regex(word.substring(1, word.length - 1), RegexOption.IGNORE_CASE) }.getOrNull()
                    } else {
                        Regex(Regex.escape(word), RegexOption.IGNORE_CASE)
                    }
                }
        }
        return wordPatterns.any { it.containsMatchIn(text) }
    }

    /**
     * Catches the "aaaaaaaaaaaa" and keyboard-mash shape of spam by looking at how few distinct
     * characters carry the message.
     */
    private fun isGibberish(text: String): Boolean {
        if (text.length < GIBBERISH_MIN_LENGTH) return false

        val distinct = text.lowercase().filter { !it.isWhitespace() }.toSet().size
        return distinct <= text.length / GIBBERISH_RATIO
    }

    /** A line this module put in the chat box: what it said before decoration, and how many times. */
    private class Stacked(
        val shown: Component,
        val raw: String,
        val count: Int,
    )

    // Main thread only: the chat box adds messages there.
    private val stacked = ArrayDeque<Stacked>()
    private var refreshChat = false

    /**
     * Folds [message] into an identical line among the newest few, removing that line from
     * [history] and returning how many times the text has now been said.
     */
    fun fold(
        message: Component,
        history: MutableList<GuiMessage>,
    ): Int {
        if (!enabled || !stack.value) return 1
        val raw = message.string.trim()
        if (raw.isEmpty()) return 1

        val depth = minOf(stackDepth.value, history.size)
        for (i in 0 until depth) {
            val line = history[i]
            val previous = stacked.firstOrNull { it.shown === line.content() } ?: continue
            if (previous.raw != raw) continue
            history.removeAt(i)
            stacked.remove(previous)
            refreshChat = true
            return previous.count + 1
        }
        return 1
    }

    /** Remembers the line that went into the chat box, so a later repeat can find it. */
    fun remember(
        shown: Component,
        message: Component,
        count: Int,
    ) {
        if (!enabled || !stack.value) return
        stacked.addFirst(Stacked(shown, message.string.trim(), count))
        while (stacked.size > MAX_STACKED) stacked.removeLast()
    }

    /** True once after a fold, when the chat box's wrapped lines must be rebuilt. */
    fun takeRefresh(): Boolean {
        val refresh = refreshChat
        refreshChat = false
        return refresh
    }

    override fun onDisable() = clear()

    override fun onReset(reason: ResetReason) = clear()

    private fun clear() {
        stacked.clear()
        lastSeen.clear()
        senderTimes.clear()
        hidden.set(0)
    }

    private companion object {
        const val REPORT_INTERVAL_MS = 60_000L
        const val MAX_TRACKED = 512
        const val MAX_STACKED = 32

        const val GIBBERISH_MIN_LENGTH = 12
        const val GIBBERISH_RATIO = 6
    }
}
