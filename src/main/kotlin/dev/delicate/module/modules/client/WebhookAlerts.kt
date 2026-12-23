package dev.delicate.module.modules.client

import dev.delicate.command.CommandManager
import dev.delicate.event.events.BaseFoundEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.ConnectionDisconnectEvent
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.StashFoundEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.event.events.VisualRangeEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.mixin.accessor.DisconnectedScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.ServerQueue
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.webhook.Alert
import dev.delicate.util.webhook.Destination
import dev.delicate.util.webhook.WebhookSender
import dev.delicate.util.webhook.Webhooks
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import java.util.UUID
import kotlin.math.floor

/**
 * Sends alerts to a Discord webhook or Telegram chat: stashes and bases found, players seen, totem pops, deaths,
 * disconnects and 2b2t's queue. Credentials are sealed when saved, never shown in full and left out of share codes.
 */
class WebhookAlerts :
    Module(
        name = "WebhookAlerts",
        description = "Sends stashes, bases, players in range, pops, deaths, disconnects and the queue to Discord or Telegram",
        category = Category.CLIENT,
    ) {
    val page = pages(PAGE_SETUP, PAGE_ALERTS)

    private val sendTo = enum("Send To", SERVICES, DISCORD, "Where alerts go").on(page, PAGE_SETUP)
    private val discordUrl =
        text(
            "Discord URL",
            "The webhook's address, from a channel's Edit Channel > Integrations > Webhooks. Paste it in; it is sealed when " +
                "saved and never shown or shared",
            "",
            URL_MAX,
            secret = true,
        ).on(page, PAGE_SETUP) { sendTo.value != TELEGRAM }
    private val telegramToken =
        text("Telegram Token", "Your bot's token from @BotFather. Sealed when saved and never shown or shared", "", TOKEN_MAX, secret = true)
            .on(page, PAGE_SETUP) { sendTo.value != DISCORD }
    private val telegramChat =
        text("Telegram Chat", "The chat the bot posts in: its number, or @name for a channel", "", CHAT_MAX)
            .on(page, PAGE_SETUP) { sendTo.value != DISCORD }
    private val showAccount = bool("Show Account", "Name your account under each alert, to tell alts apart", true).on(page, PAGE_SETUP)
    private val showServer = bool("Show Server", "Name the server under each alert", true).on(page, PAGE_SETUP)
    private val coordinates = bool("Coordinates", "Include coordinates in stash, base and death alerts", true).on(page, PAGE_SETUP)

    private val stashes = bool("Stashes", "A stash StashFinder logs; it needs StashFinder on", true).on(page, PAGE_ALERTS)
    private val bases = bool("Bases", "A base BaseFinder finds, with its score and clues; it needs BaseFinder on", true).on(page, PAGE_ALERTS)
    private val visualRange =
        enum(
            "Visual Range",
            RANGE_ROLES,
            RANGE_ENEMIES,
            "Players coming into view; it needs VisualRange on. Strangers is everyone but friends",
        ).on(page, PAGE_ALERTS)
    private val logouts =
        bool("Logouts", "Also when one of them logs out in view", true).on(page, PAGE_ALERTS) { visualRange.value != RANGE_OFF }
    private val cooldown =
        int("Cooldown", "Seconds before the same player raises another visual range alert", 60, 0, 600)
            .on(page, PAGE_ALERTS) { visualRange.value != RANGE_OFF }
    private val yourPops = bool("Your Pops", "When you pop a totem, with how many you have left", true).on(page, PAGE_ALERTS)
    private val otherPops = enum("Other Pops", POP_ROLES, POPS_ENEMIES, "Other players' pops you see").on(page, PAGE_ALERTS)
    private val yourDeaths = bool("Your Deaths", "When you die: the death message, and where", true).on(page, PAGE_ALERTS)
    private val playerDeaths = enum("Player Deaths", DEATH_ROLES, DEATHS_ENEMIES, "Other players dying in view, with their pops").on(page, PAGE_ALERTS)
    private val disconnects = bool("Disconnects", "When you are disconnected, and why", true).on(page, PAGE_ALERTS)
    private val queue = bool("Queue", "When you get through 2b2t's queue", true).on(page, PAGE_ALERTS)
    private val queueAt =
        int("Queue At", "Also when your place in the queue first reaches this; 0 is off", 10, 0, 500).on(page, PAGE_ALERTS) { queue.value }

    private val lastRangeAlert = HashMap<UUID, Long>()
    private var handledScreen: DisconnectedScreen? = null
    private var lastServer = ""
    private var wasQueued = false
    private var nearSent = false
    private var selfPopTicks = 0
    private var selfPopTotal = 0

    /** The setup problem last reported, so a bad address is said once, not with every alert. */
    private var reported: String? = null

    /** Until when a successful send is said in chat, after `.webhook test`. */
    @Volatile
    private var testUntil = 0L

    override fun onRegister() {
        WebhookSender.listener =
            WebhookSender.Listener { destination, ok, problem ->
                if (!ok) {
                    mc.execute { CommandManager.chat("$TAG${destination.label} $problem") }
                } else if (System.currentTimeMillis() < testUntil) {
                    mc.execute { CommandManager.chat("$TAG${destination.label} took the test alert.") }
                }
            }
    }

    override fun onEnable() {
        lastRangeAlert.clear()
        handledScreen = mc.gui.screen() as? DisconnectedScreen
        wasQueued = ServerQueue.inQueue
        nearSent = false
        selfPopTicks = 0
        reported = null
        if (destinations().isEmpty()) {
            CommandManager.chat("$TAG§rSet ${if (sendTo.value == TELEGRAM) "Telegram Token and Telegram Chat" else "Discord URL"} on the Setup page.")
        }

        onEvent<StashFoundEvent> { event ->
            if (!stashes.value) return@onEvent
            val where = if (coordinates.value) "\nAt ${event.x}, ${event.y}, ${event.z} in the ${dimensionName(event.dimension)}" else ""
            send("Stash found", "Score ${event.score}: ${event.contents}$where", STASH_COLOR)
        }

        onEvent<BaseFoundEvent> { event ->
            if (!bases.value) return@onEvent
            val where = if (coordinates.value) "\nAt ${event.x}, ${event.y}, ${event.z} in the ${dimensionName(event.dimension)}" else ""
            send("Base found", "Score ${event.score}: ${event.summary}$where", BASE_COLOR)
        }

        onEvent<VisualRangeEvent> { event -> onVisualRange(event) }

        onEvent<TotemPopEvent> { event ->
            val self = mc.player ?: return@onEvent
            if (event.player === self || event.player.uuid == self.uuid) {
                if (!yourPops.value) return@onEvent
                // The used totem leaves the inventory a moment later: count what is left once it has.
                selfPopTicks = SELF_POP_DELAY
                selfPopTotal = event.total
                return@onEvent
            }
            if (!popsWanted(event.player.uuid)) return@onEvent
            send("${event.player.name.string} popped", "${popWord(event.total)} so far", colorFor(event.player.uuid, POP_COLOR))
        }

        onEvent<EntityDeathEvent> { event ->
            val dead = event.entity as? Player ?: return@onEvent
            val self = mc.player ?: return@onEvent
            if (dead.uuid == self.uuid || !deathWanted(dead.uuid)) return@onEvent
            val pops = PopTracker.count(dead.uuid)
            send("${dead.name.string} died", if (pops > 0) "After ${popWord(pops)}" else "", colorFor(dead.uuid, DEATH_COLOR))
        }

        // The death message comes in a packet, off the game thread; read it and where you are back on the game thread.
        onEvent<PacketReceiveEvent> { event ->
            val packet = event.packet as? ClientboundPlayerCombatKillPacket ?: return@onEvent
            if (!yourDeaths.value) return@onEvent
            val message = packet.message().string
            mc.execute {
                val self = mc.player ?: return@execute
                if (packet.playerId() != self.id) return@execute
                val dimension = mc.level?.dimension()?.identifier()?.toString().orEmpty()
                val where = if (coordinates.value) "\nAt ${floor(self.x).toInt()}, ${floor(self.y).toInt()}, ${floor(self.z).toInt()} in the ${dimensionName(dimension)}" else ""
                send("You died", message.ifBlank { "No death message" } + where, DEATH_COLOR)
            }
        }

        onEvent<ClientTickEvent> { tick() }

        onEvent<ConnectionDisconnectEvent> {
            wasQueued = false
            nearSent = false
        }
    }

    override fun onDisable() {
        WebhookSender.clear()
    }

    private fun tick() {
        mc.currentServer?.let { lastServer = it.ip }

        if (selfPopTicks > 0 && --selfPopTicks == 0) {
            val self = mc.player
            val left = self?.let { player -> (0 until player.inventory.containerSize).sumOf { slot -> player.inventory.getItem(slot).takeIf { it.`is`(Items.TOTEM_OF_UNDYING) }?.count ?: 0 } }
            val leftText = if (left == null) "" else "; $left left"
            send("You popped a totem", "${popWord(selfPopTotal)} this session$leftText", POP_COLOR)
        }

        val screen = mc.gui.screen() as? DisconnectedScreen
        if (screen != null && screen !== handledScreen) {
            handledScreen = screen
            if (disconnects.value) {
                @Suppress("CAST_NEVER_SUCCEEDS")
                val reason = (screen as DisconnectedScreenAccessor).delicateDetails().reason().string
                send("Disconnected", reason.ifBlank { "No reason given" }, DISCONNECT_COLOR)
            }
        }

        if (!queue.value) return
        if (ServerQueue.inQueue) {
            wasQueued = true
            val place = ServerQueue.position
            if (queueAt.value > 0 && place in 1..queueAt.value && !nearSent) {
                nearSent = true
                send("Nearly through the queue", "Place $place", QUEUE_COLOR)
            }
        } else if (wasQueued) {
            wasQueued = false
            nearSent = false
            // Leaving the queue by being disconnected is not getting through it.
            if (mc.level != null && mc.gui.screen() !is DisconnectedScreen) send("Through the queue", "You're in", QUEUE_COLOR)
        }
    }

    private fun onVisualRange(event: VisualRangeEvent) {
        val logout = event.kind == VisualRangeEvent.Kind.LOGOUT
        if (event.kind == VisualRangeEvent.Kind.LEAVE || (logout && !logouts.value)) return
        if (!rangeWanted(event.uuid)) return
        if (!logout) {
            val now = System.currentTimeMillis()
            if (now - (lastRangeAlert[event.uuid] ?: 0L) < cooldown.value * MS) return
            lastRangeAlert[event.uuid] = now
        }
        val what =
            when (event.kind) {
                VisualRangeEvent.Kind.RETURN -> "logged back in"
                VisualRangeEvent.Kind.LOGOUT -> "logged out"
                else -> "came into view"
            }
        val title = if (EnemyManager.isEnemy(event.uuid)) "Enemy ${event.name} $what" else "${event.name} $what"
        send(title, "${event.distance} blocks ${event.bearing}", colorFor(event.uuid, PLAYER_COLOR))
    }

    /** Sends a test alert to every destination set up; false, with the reason said, when there is none. */
    fun sendTest(): Boolean {
        reported = null
        if (destinations().isEmpty()) return false
        testUntil = System.currentTimeMillis() + TEST_WINDOW_MS
        send("Test alert", "WebhookAlerts can reach you.", TEST_COLOR)
        return true
    }

    /** What is set up, for `.webhook`, without showing the address or the token. */
    fun status(): String {
        val discord = if (sendTo.value != TELEGRAM) "Discord ${if (discordUrl.value.isBlank()) "§cnot set" else "§a${discordUrl.format()}"}" else null
        val telegram = if (sendTo.value != DISCORD) "Telegram ${if (telegramToken.value.isBlank()) "§cnot set" else "§a${telegramToken.format()}"}" else null
        val waiting = WebhookSender.waiting()
        return listOfNotNull(discord, telegram).joinToString("§7, ") + "§7; ${if (enabled) "§aon" else "§coff"}§7" + if (waiting > 0) ", $waiting waiting" else ""
    }

    private fun send(
        title: String,
        body: String,
        color: Int,
    ) {
        val alert = Alert(title, body, color, footer())
        for (destination in destinations()) WebhookSender.send(destination, alert)
    }

    /** Where alerts go now. A setting that can't work is said once, until it changes. */
    private fun destinations(): List<Destination> {
        val out = ArrayList<Destination>(2)
        val problems = ArrayList<String>(2)
        if (sendTo.value != TELEGRAM) {
            val url = discordUrl.value.trim()
            Webhooks.discordProblem(url)?.let(problems::add) ?: out.add(Destination.Discord(url))
        }
        if (sendTo.value != DISCORD) {
            val token = telegramToken.value.trim()
            val chat = telegramChat.value.trim()
            Webhooks.telegramProblem(token, chat)?.let(problems::add) ?: out.add(Destination.Telegram(token, chat))
        }
        val problem = problems.joinToString("; ").ifEmpty { null }
        if (problem != null && problem != reported) CommandManager.chat("$TAG§r${problem.replaceFirstChar { it.uppercase() }}.")
        reported = problem
        return out
    }

    private fun footer(): String {
        val parts = ArrayList<String>(2)
        if (showAccount.value) parts.add(mc.user.name)
        if (showServer.value) (mc.currentServer?.ip ?: lastServer).takeIf { it.isNotEmpty() }?.let(parts::add)
        return parts.joinToString(" · ")
    }

    private fun rangeWanted(uuid: UUID): Boolean = when (visualRange.value) {
        RANGE_ENEMIES -> EnemyManager.isEnemy(uuid)
        RANGE_STRANGERS -> !FriendManager.isFriend(uuid)
        RANGE_EVERYONE -> true
        else -> false
    }

    private fun popsWanted(uuid: UUID): Boolean = when (otherPops.value) {
        POPS_ENEMIES -> EnemyManager.isEnemy(uuid)
        POPS_FRIENDS_ENEMIES -> EnemyManager.isEnemy(uuid) || FriendManager.isFriend(uuid)
        POPS_EVERYONE -> true
        else -> false
    }

    private fun deathWanted(uuid: UUID): Boolean = when (playerDeaths.value) {
        DEATHS_ENEMIES -> EnemyManager.isEnemy(uuid)
        DEATHS_EVERYONE -> true
        else -> false
    }

    private fun colorFor(
        uuid: UUID,
        otherwise: Int,
    ): Int = when {
        EnemyManager.isEnemy(uuid) -> ENEMY_COLOR
        FriendManager.isFriend(uuid) -> FRIEND_COLOR
        else -> otherwise
    }

    private fun popWord(count: Int) = if (count == 1) "1 pop" else "$count pops"

    private fun dimensionName(id: String) = when (id.substringAfter(':')) {
        "the_nether" -> "Nether"
        "the_end" -> "End"
        "overworld", "" -> "Overworld"
        else -> id.substringAfter(':')
    }

    private companion object {
        const val PAGE_SETUP = "Setup"
        const val PAGE_ALERTS = "Alerts"
        const val TAG = "§5[WebhookAlerts] §r"

        val SERVICES = listOf("Discord", "Telegram", "Both")
        const val DISCORD = 0
        const val TELEGRAM = 1

        val RANGE_ROLES = listOf("Off", "Enemies", "Strangers", "Everyone")
        const val RANGE_OFF = 0
        const val RANGE_ENEMIES = 1
        const val RANGE_STRANGERS = 2
        const val RANGE_EVERYONE = 3

        val POP_ROLES = listOf("Off", "Enemies", "Friends & Enemies", "Everyone")
        const val POPS_ENEMIES = 1
        const val POPS_FRIENDS_ENEMIES = 2
        const val POPS_EVERYONE = 3

        val DEATH_ROLES = listOf("Off", "Enemies", "Everyone")
        const val DEATHS_ENEMIES = 1
        const val DEATHS_EVERYONE = 2

        const val URL_MAX = 256
        const val TOKEN_MAX = 96
        const val CHAT_MAX = 48
        const val MS = 1000L
        const val SELF_POP_DELAY = 3
        const val TEST_WINDOW_MS = 30_000L

        const val STASH_COLOR = 0x9B59B6
        const val BASE_COLOR = 0x1ABC9C
        const val PLAYER_COLOR = 0xE67E22
        const val ENEMY_COLOR = 0xE74C3C
        const val FRIEND_COLOR = 0x2ECC71
        const val POP_COLOR = 0xF1C40F
        const val DEATH_COLOR = 0x992D22
        const val DISCONNECT_COLOR = 0x95A5A6
        const val QUEUE_COLOR = 0x3498DB
        const val TEST_COLOR = 0x5865F2
    }
}
