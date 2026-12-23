package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.TickEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.ChatGuard
import dev.delicate.util.ServerQueue
import dev.delicate.util.SpamText
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.player.LocalPlayer
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong
import kotlin.random.Random

/** Says things in chat on a timer: Delicate's own lines, your own, or a text file's. */
class Spam :
    Module(
        name = "Spam",
        description = "Sends chat messages on a timer: Delicate's own lines, your own, or the lines of a text file",
        category = Category.MISC,
    ) {
    private val page = pages(PAGE_MESSAGES, PAGE_TIMING, PAGE_EXTRAS)

    private val mode =
        enum(
            "Mode",
            BUILT_IN.keys.toList() + listOf(MODE_RANDOM, MODE_CUSTOM, MODE_FILE),
            0,
            "One set of Delicate's lines, Random for all of them, Custom for your own, or File for a text file's",
        ).on(page, PAGE_MESSAGES)
    private val messages =
        text(
            "Messages",
            "Your messages, separated by |. {player} is you; {random_player}, {random_friend} and {random_nonfriend} " +
                "are someone online. One that starts with / is sent as a command",
            "Delicate on top | delicateclient.dev",
            MAX_MESSAGES,
        ).on(page, PAGE_MESSAGES) { mode.current == MODE_CUSTOM }
    private val fileName =
        text("File", "Text file in config/delicate/spam, one message per line; read again when it changes", "spam.txt", 64)
            .on(page, PAGE_MESSAGES) { mode.current == MODE_FILE }
    private val order =
        enum("Order", listOf(ORDER_RANDOM, ORDER_LIST), 0, "Pick each message at random, or go down the list").on(page, PAGE_MESSAGES)
    private val avoidRepeat =
        bool("Avoid Repeats", "Never send the same message twice in a row", true).on(page, PAGE_MESSAGES) { order.current == ORDER_RANDOM }
    private val whisper =
        bool("Whisper", "Send each message to one random player with /msg instead of to everyone. Friends are left out", false)
            .on(page, PAGE_MESSAGES)
    private val style =
        enum(
            "Style",
            SpamText.STYLES,
            0,
            "Rewrite each message: Leet swaps letters for digits, and Random Case or Spaced gets past filters that block repeats",
        ).on(page, PAGE_MESSAGES)
    private val onTwoBeeTwoTee =
        bool("On 2b2t", "Send on 2b2t too, whose rules can mute or ban an account for automated chat", false).on(page, PAGE_MESSAGES)

    private val delay = float("Delay", "Seconds between messages", 5f, 1f, 300f).on(page, PAGE_TIMING)
    private val randomDelay = bool("Random Delay", "Vary each wait a little", true).on(page, PAGE_TIMING)
    private val variation =
        float("Variation", "Most each wait may vary by, in percent", 20f, 0f, 50f).on(page, PAGE_TIMING) { randomDelay.value }
    private val joinDelay =
        int("Join Delay", "Seconds to wait after joining a server or respawning before the first message", 5, 0, 60).on(page, PAGE_TIMING)
    private val pauseInScreens =
        bool("Pause In Screens", "Pause while a menu, the chat box or another screen is open", true).on(page, PAGE_TIMING)
    private val disableOnLeave =
        bool("Disable On Leave", "Switch off when you leave or lose the server, so it does not start up on the next one", true)
            .on(page, PAGE_TIMING)
    private val split =
        bool("Split Long", "Send a message too long for chat in parts, instead of cutting it off at 256 characters", false)
            .on(page, PAGE_TIMING)
    private val splitLength =
        int("Split Length", "Most characters in each part", SpamText.CHAT_LIMIT, MIN_SPLIT, SpamText.CHAT_LIMIT)
            .on(page, PAGE_TIMING) { split.value }
    private val splitDelay = float("Split Delay", "Seconds between the parts", 1f, 1f, 10f).on(page, PAGE_TIMING) { split.value }

    private val useRandomSuffix =
        bool("Random Suffix", "Add random letters to the end, past filters that block repeated messages", false).on(page, PAGE_EXTRAS)
    private val suffixLength = int("Suffix Length", "Random characters to add", 5, 1, 32).on(page, PAGE_EXTRAS) { useRandomSuffix.value }
    private val suffixCapitals =
        bool("Suffix Capitals", "Use capital letters in the suffix too", true).on(page, PAGE_EXTRAS) { useRandomSuffix.value }
    private val addHashTag = bool("#Delicate", "Add #Delicate to each message", false).on(page, PAGE_EXTRAS)
    private val addDiscord = bool("Discord Link", "Add Delicate's Discord invite to each message", false).on(page, PAGE_EXTRAS)

    /** Parts of the current message still to go: chat text, or a command with its leading /. */
    private val pending = ArrayDeque<String>()
    private var nextSendNanos = 0L
    private var lastPicked = -1
    private var listIndex = 0

    private var fileLines: List<String> = emptyList()
    private var fileStamp = 0L

    override fun onEnable() {
        pending.clear()
        lastPicked = -1
        listIndex = 0
        fileStamp = 0L
        nextSendNanos = System.nanoTime() + nextWait()
        ChatGuard.warnIfHeld(this, onTwoBeeTwoTee.value)

        onEvent<TickEvent> { event -> tick(event.mc) }
    }

    override fun onDisable() {
        pending.clear()
    }

    override fun onReset(reason: ResetReason) {
        pending.clear()
        if (reason == ResetReason.DISCONNECT && enabled && disableOnLeave.value) disable()
    }

    private fun tick(mc: Minecraft) {
        val player = mc.player ?: return
        val connection = mc.connection ?: return
        if (mc.level == null || !player.isAlive || player.isSleeping) return
        if (pauseInScreens.value && mc.gui.screen() != null) return
        // Nothing said in 2b2t's queue reaches anyone.
        if (ServerQueue.inQueue || player.tickCount < joinDelay.value * TICKS_PER_SECOND) return
        if (!ChatGuard.allows(this, onTwoBeeTwoTee.value)) return

        val now = System.nanoTime()
        if (now < nextSendNanos) return

        if (pending.isEmpty()) {
            val pool = pool() ?: return
            compose(pool, player)?.let { pending.addAll(it) }
        }
        pending.removeFirstOrNull()?.let { send(connection, it) }
        nextSendNanos = now + if (pending.isNotEmpty()) (splitDelay.value * NANOS_PER_SECOND).roundToLong() else nextWait()
    }

    /** The lines Mode picks from, or null after saying why there are none, which also switches Spam off. */
    private fun pool(): List<String>? {
        val lines =
            when (mode.current) {
                MODE_CUSTOM -> SpamText.messages(messages.value)
                MODE_FILE -> fileLines() ?: return null
                MODE_RANDOM -> ALL_MESSAGES
                else -> BUILT_IN[mode.current] ?: ALL_MESSAGES
            }
        if (lines.isNotEmpty()) return lines
        stop(if (mode.current == MODE_FILE) "${fileName.value} has no messages in it" else "Messages is empty")
        return null
    }

    /** The file's messages, read again only once the file changes. */
    private fun fileLines(): List<String>? {
        val folder = FabricLoader.getInstance().configDir.resolve("delicate").resolve("spam").toFile().apply { mkdirs() }
        // A bare name, so the setting cannot reach outside the folder.
        val file = File(folder, File(fileName.value).name)
        if (!file.isFile) {
            stop("put a text file at §f${file.path}§c, one message per line")
            return null
        }
        val stamp = file.lastModified() * 31 + file.length()
        if (stamp != fileStamp) {
            fileLines = runCatching { SpamText.lines(file.readText()) }.getOrElse {
                stop("could not read ${file.name}: ${it.message}")
                return null
            }
            fileStamp = stamp
        }
        return fileLines
    }

    /** The next message as the parts to send, or null when a placeholder in it has nobody to stand for. */
    private fun compose(
        pool: List<String>,
        player: LocalPlayer,
    ): List<String>? {
        val raw = pool[pick(pool.size)]
        val names = placeholders(player)
        // A command goes as written: styling or tags would break it.
        if (raw.startsWith("/")) return listOf((SpamText.fill(raw, names) ?: return null).take(SpamText.CHAT_LIMIT))

        var body = SpamText.fill(SpamText.style(raw, style.current), names) ?: return null
        if (addHashTag.value) body += " #Delicate"
        if (addDiscord.value) body += " $DISCORD_INVITE"
        if (useRandomSuffix.value) body += " " + SpamText.suffix(suffixLength.value, suffixCapitals.value)

        val prefix = if (whisper.value) "/msg ${strangers(player).randomOrNull() ?: return null} " else ""
        val room = SpamText.CHAT_LIMIT - prefix.length
        val parts = if (split.value) SpamText.split(body, minOf(splitLength.value, room)) else listOf(body.trim().take(room))
        return parts.map { prefix + it }
    }

    private fun pick(size: Int): Int {
        val index =
            when {
                order.current == ORDER_LIST -> (listIndex % size).also { listIndex = it + 1 }

                avoidRepeat.value && size > 1 && lastPicked in 0 until size ->
                    Random.nextInt(size - 1).let { if (it >= lastPicked) it + 1 else it }

                else -> Random.nextInt(size)
            }
        lastPicked = index
        return index
    }

    private fun placeholders(player: LocalPlayer): Map<String, () -> String?> {
        val online = others(player)
        return mapOf(
            "player" to { player.gameProfile.name },
            "random_player" to { online.randomOrNull()?.second },
            "random_friend" to { online.filter { FriendManager.isFriend(it.first) }.randomOrNull()?.second },
            "random_nonfriend" to { strangers(player).randomOrNull() },
        )
    }

    /** Everyone else in the tab list, as uuid and name. */
    private fun others(player: LocalPlayer): List<Pair<UUID, String>> = player.connection.onlinePlayers.mapNotNull { info ->
        val id = info.profile.id ?: return@mapNotNull null
        val name = info.profile.name ?: return@mapNotNull null
        if (id == player.uuid) null else id to name
    }

    private fun strangers(player: LocalPlayer): List<String> = others(player).filter { !FriendManager.isFriend(it.first) }.map { it.second }

    private fun send(
        connection: ClientPacketListener,
        line: String,
    ) {
        if (line.startsWith("/")) connection.sendCommand(line.substring(1)) else connection.sendChat(line)
    }

    private fun stop(why: String) {
        CommandManager.chat("§cSpam: $why")
        disable()
    }

    /** Nanoseconds to the next message: Delay, give or take Variation, and never under a second. */
    private fun nextWait(): Long {
        val spread = if (randomDelay.value) variation.value / 100.0 else 0.0
        val factor = if (spread > 0.0) Random.nextDouble(1.0 - spread, 1.0 + spread) else 1.0
        val ms = (delay.value * 1000.0 * factor).roundToLong().coerceAtLeast(MIN_GAP_MS)
        return ms * NANOS_PER_MS
    }

    private companion object {
        const val PAGE_MESSAGES = "Messages"
        const val PAGE_TIMING = "Timing"
        const val PAGE_EXTRAS = "Extras"

        const val MODE_RANDOM = "Random"
        const val MODE_CUSTOM = "Custom"
        const val MODE_FILE = "File"

        const val ORDER_RANDOM = "Random"
        const val ORDER_LIST = "In Order"

        const val MAX_MESSAGES = 1024
        const val MIN_SPLIT = 16

        /** The vanilla server kicks for chat faster than about one message a second, so no gap is shorter. */
        const val MIN_GAP_MS = 1000L
        const val NANOS_PER_MS = 1_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val TICKS_PER_SECOND = 20

        const val DISCORD_INVITE = "discord.gg/9jJ4WQMMdU"

        val BUILT_IN =
            linkedMapOf(
                "Default" to
                    listOf(
                        "You cant beat Delicate",
                        "Kids crying because of Delicate",
                        "You cannot hide from Delicate",
                        "Other clients arent safe from Delicate",
                    ),
                "Gloat" to
                    listOf(
                        "Look a good player! He must be using Delicate",
                        "Nothing personal, Delicate just does it better",
                        "Delicate will help you! whoops i meant kill lel",
                        "Playing vanilla or using other clients suck! just get Delicate",
                    ),
                "Excuse" to
                    listOf(
                        "im not hacking, im just beta testing the anti-cheat with Delicate",
                        "I dont hack, i just have a good Delicate config",
                        "Bro, i dont use hacks! I just have a Delicate gaming chair",
                        "Cheating? i think you will find im lagging with Delicate lel",
                    ),
                "Honour" to
                    listOf(
                        "DELICATE ON TOP",
                        "DELICATE NEVER MISSES",
                        "I SOLD MY LIVER TO DELICATE",
                        "DELICATE OWNS ME AND ALL.",
                    ),
                "Delicate" to
                    listOf(
                        "Hi my name is \"{player}\" and i am an average Delicate Enjoyer",
                        "Did you know that \"{player}\" is a Delicate user?",
                        "Guess what? \"{player}\" is a Delicate user and theres nothing you can do about it :0",
                        "Say it louder: \"{player}\" uses Delicate",
                    ),
            )

        val ALL_MESSAGES = BUILT_IN.values.flatten()
    }
}
