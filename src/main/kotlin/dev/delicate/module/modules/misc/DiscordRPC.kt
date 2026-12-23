package dev.delicate.module.modules.misc

import dev.delicate.DelicateMod
import dev.delicate.event.events.ClientStoppingEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.gui.ClickGui
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.on
import dev.delicate.ui.menu.DelicateMainMenu
import dev.delicate.util.ServerQueue
import dev.delicate.util.ServerStats
import dev.delicate.util.discord.DiscordIpc
import dev.delicate.util.discord.PresenceText
import dev.delicate.util.discord.RichPresence
import net.minecraft.SharedConstants
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.DirectJoinServerScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.ManageServerScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.WinScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.gui.screens.packs.PackSelectionScreen
import net.minecraft.client.gui.screens.worldselection.AbstractGameRulesScreen
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.realms.RealmsScreen
import net.minecraft.world.level.Level
import java.lang.management.ManagementFactory
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Shows what you are doing in Delicate on your Discord profile. */
class DiscordRPC :
    Module(
        name = "DiscordRPC",
        description = "Shows what you're doing in Delicate on your Discord profile",
        category = Category.MISC,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_TEXT, PAGE_IMAGE, PAGE_BUTTONS)

    val mode = enum("Mode", MODES, MODE_AUTO, "Auto describes what you're doing; Custom uses your own lines").on(page, PAGE_GENERAL)
    val showServer = bool("Show Server", "Name the server you're on; off just says Multiplayer", true).on(page, PAGE_GENERAL)
    val showQueue = bool("Show Queue", "Show your 2b2t queue position and estimated wait", true).on(page, PAGE_GENERAL)
    val timer =
        enum(
            "Timer",
            TIMERS,
            TIMER_SERVER,
            "Elapsed time since launching the game, since getting onto the current server, or none",
        ).on(page, PAGE_GENERAL)
    val statusText =
        enum("Status Text", STATUS_TEXTS, 0, "What the member list shows next to your name: the client's name, the second line or the first").on(page, PAGE_GENERAL)
    val cycle = int("Cycle", "Seconds each rotating line stays up", 15, 5, 120).on(page, PAGE_GENERAL)

    private val isAuto get() = mode.value == MODE_AUTO
    private val isCustom get() = mode.value == MODE_CUSTOM

    val dimension = bool("Dimension", "Mention the dimension you're in", true).on(page, PAGE_TEXT) { isAuto }
    val playerCount = bool("Player Count", "Mention how many players are online", true).on(page, PAGE_TEXT) { isAuto }
    val ping = bool("Ping", "Mention your ping", false).on(page, PAGE_TEXT) { isAuto }
    val health = bool("Health", "Mention your health", false).on(page, PAGE_TEXT) { isAuto }

    val menuDetails = text("Menu Details", "First line in the menus. $PLACEHOLDER_HELP", "Delicate {version}").on(page, PAGE_TEXT) { isCustom }
    val menuState = text("Menu State", "Second line in the menus. $PLACEHOLDER_HELP", "{screen}").on(page, PAGE_TEXT) { isCustom }
    val queueDetails = text("Queue Details", "First line in a queue. $PLACEHOLDER_HELP", "In queue for {server}").on(page, PAGE_TEXT) { isCustom }
    val queueState =
        text("Queue State", "Second line in a queue. $PLACEHOLDER_HELP", "Position {queue} | About {eta} left")
            .on(page, PAGE_TEXT) { isCustom }
    val gameDetails = text("Game Details", "First line in game. $PLACEHOLDER_HELP", "Playing on {server}").on(page, PAGE_TEXT) { isCustom }
    val gameState =
        text("Game State", "Second line in game. $PLACEHOLDER_HELP", "In {dimension} | {online} players online")
            .on(page, PAGE_TEXT) { isCustom }
    val order = enum("Order", ORDERS, 0, "How alternatives separated by | take turns").on(page, PAGE_TEXT) { isCustom }

    val image = enum("Image", IMAGES, 0, "The large picture: the Delicate logo, or any image by link").on(page, PAGE_IMAGE)
    val imageUrl =
        text("Image URL", "Direct https link to a PNG, JPEG, WebP or GIF", "", 256)
            .on(page, PAGE_IMAGE) { image.value == IMAGE_URL }
    val head =
        bool("Head", "Your Minecraft head as the small picture. It tells everyone which account you're on", false).on(page, PAGE_IMAGE)

    val button = bool("Button", "A link button under the presence; only other people see it", true).on(page, PAGE_BUTTONS)
    val buttonLabel = text("Button Label", "Text on the button, up to 32 characters", "Delicate Discord", 32).on(page, PAGE_BUTTONS) { button.value }
    val buttonUrl = text("Button URL", "Where the button goes; must start with https://", DISCORD_INVITE, 512).on(page, PAGE_BUTTONS) { button.value }
    val secondButton = bool("Second Button", "Another link button", false).on(page, PAGE_BUTTONS)
    val secondLabel = text("Second Label", "Text on the second button", "", 32).on(page, PAGE_BUTTONS) { secondButton.value }
    val secondUrl = text("Second URL", "Where the second button goes", "", 512).on(page, PAGE_BUTTONS) { secondButton.value }

    private val sessionStart = ManagementFactory.getRuntimeMXBean().startTime / 1000L

    /** Unix seconds you got onto the current server, past any queue. */
    private var serverStart = 0L
    private var wasQueued = false
    private var ticks = 0
    private var lastError: String? = null

    override fun onRegister() {
        onEventPersistent<ClientStoppingEvent> { DiscordIpc.stop() }
    }

    override fun onEnable() {
        ticks = 0
        wasQueued = ServerQueue.inQueue
        serverStart = if (mc.connection != null) nowSeconds() else 0L

        DiscordIpc.start(CLIENT_ID)

        onEvent<ConnectionJoinEvent> { serverStart = nowSeconds() }

        onEvent<ClientTickEvent> {
            // Twice a second is plenty; DiscordIpc sends only on change, and never faster than Discord allows.
            if (ticks++ % UPDATE_TICKS != 0) return@onEvent

            val queued = ServerQueue.inQueue
            if (wasQueued && !queued) serverStart = nowSeconds()
            wasQueued = queued

            try {
                DiscordIpc.update(buildPresence())
            } catch (e: Exception) {
                // Keep the last presence up, and say why once rather than every half second.
                val reason = "${e.javaClass.simpleName}: ${e.message}"
                if (reason != lastError) {
                    lastError = reason
                    DelicateMod.logger.warn("Discord RPC: could not build the presence", e)
                }
            }
        }
    }

    override fun onDisable() {
        DiscordIpc.update(null)
        DiscordIpc.stop()
    }

    private enum class Place { MENU, QUEUE, GAME }

    private fun buildPresence(): RichPresence {
        val player = mc.player
        val place =
            when {
                player == null || mc.level == null -> Place.MENU
                ServerQueue.inQueue && showQueue.value -> Place.QUEUE
                else -> Place.GAME
            }
        val slot = System.currentTimeMillis() / (cycle.value * 1000L)

        val (details, state) =
            if (isCustom) {
                customLines(place, slot)
            } else {
                when (place) {
                    Place.MENU -> "${DelicateMod.NAME} ${DelicateMod.VERSION}" to screenState(mc.gui.screen())
                    Place.QUEUE -> queueDetailsAuto() to queueStateAuto(slot)
                    Place.GAME -> gameDetailsAuto() to gameStateAuto(player!!, slot)
                }
            }

        val start =
            when (timer.value) {
                TIMER_SESSION -> sessionStart

                TIMER_SERVER ->
                    when (place) {
                        Place.MENU -> sessionStart
                        Place.QUEUE -> ServerQueue.since / 1000L
                        Place.GAME -> serverStart.takeIf { it > 0 } ?: sessionStart
                    }

                else -> null
            }

        val buttons = ArrayList<RichPresence.Button>(2)
        if (button.value) buttons += RichPresence.Button(buttonLabel.value, buttonUrl.value)
        if (secondButton.value) buttons += RichPresence.Button(secondLabel.value, secondUrl.value)

        val user = mc.user
        return RichPresence(
            details = details,
            state = state,
            startSeconds = start,
            largeImage = if (image.value == IMAGE_URL && imageUrl.value.isNotBlank()) imageUrl.value else LOGO_ASSET,
            largeText = "${DelicateMod.NAME} ${DelicateMod.VERSION} for Minecraft ${minecraftVersion()}",
            smallImage = if (head.value) "https://mc-heads.net/avatar/${user.profileId}/128" else null,
            smallText = if (head.value) user.name else null,
            buttons = buttons,
            statusDisplay = RichPresence.StatusDisplay.entries[statusText.value],
        )
    }

    private fun customLines(
        place: Place,
        slot: Long,
    ): Pair<String, String> {
        val (detailsLine, stateLine) =
            when (place) {
                Place.MENU -> menuDetails.value to menuState.value
                Place.QUEUE -> queueDetails.value to queueState.value
                Place.GAME -> gameDetails.value to gameState.value
            }
        val random = order.value == ORDER_RANDOM
        return PresenceText.render(detailsLine, slot, random, salt = 1, ::placeholder) to
            PresenceText.render(stateLine, slot, random, salt = 2, ::placeholder)
    }

    private fun queueDetailsAuto(): String = if (showServer.value) "In queue for ${serverName()}" else "Waiting in a queue"

    private fun queueStateAuto(slot: Long): String {
        val position = ServerQueue.position
        if (position <= 0) return "Joining the queue"

        val facts = ArrayList<String>(3)
        facts += "Position $position"
        facts += "About ${PresenceText.duration(ServerQueue.etaSeconds())} left"
        when (ServerQueue.priority) {
            true -> facts += "Priority queue"
            false -> facts += "Regular queue"
            null -> Unit
        }
        // The position always leads; the other facts take turns beside it.
        val extra = facts.drop(1)
        return "${facts[0]} · ${extra[Math.floorMod(slot, extra.size.toLong()).toInt()]}"
    }

    private fun gameDetailsAuto(): String = when {
        mc.hasSingleplayerServer() -> "Playing singleplayer"
        showServer.value -> "Playing on ${serverName()}"
        else -> "Playing multiplayer"
    }

    private fun gameStateAuto(
        player: LocalPlayer,
        slot: Long,
    ): String {
        val screen = mc.gui.screen()
        when {
            player.isDeadOrDying || screen is DeathScreen -> return "Dead"
            screen is ClickGui -> return "Configuring Delicate"
            screen is PauseScreen -> return "In the pause menu"
            player.isFallFlying -> return "Flying through ${dimensionName()}"
        }

        val facts = ArrayList<String>(4)
        if (dimension.value) facts += "In ${dimensionName()}"
        if (playerCount.value && !mc.hasSingleplayerServer()) facts += "${onlineCount()} players online"
        if (ping.value && !mc.hasSingleplayerServer()) facts += "${pingMillis()} ms ping"
        if (health.value) facts += "${healthPoints(player)} health"

        return if (facts.isEmpty()) "Playing" else facts[Math.floorMod(slot, facts.size.toLong()).toInt()]
    }

    /** What the menus you're in are for. List based on Meteor Client's, plus Delicate's own screens. */
    private fun screenState(screen: Screen?): String = when (screen) {
        null -> "Loading"

        is ClickGui -> "Configuring Delicate"

        is DelicateMainMenu, is TitleScreen -> "In the main menu"

        is SelectWorldScreen -> "Choosing a world"

        is CreateWorldScreen, is AbstractGameRulesScreen -> "Creating a world"

        is EditWorldScreen -> "Editing a world"

        is JoinMultiplayerScreen, is DirectJoinServerScreen -> "Choosing a server"

        is ManageServerScreen -> "Adding a server"

        is ConnectScreen -> if (showServer.value && mc.currentServer != null) "Connecting to ${serverName()}" else "Connecting to a server"

        is LevelLoadingScreen, is GenericMessageScreen, is ProgressScreen -> "Loading"

        is DisconnectedScreen -> "Disconnected"

        is PackSelectionScreen -> "Choosing resource packs"

        is WinScreen -> "Reading the credits"

        is RealmsScreen -> "Browsing Realms"

        else ->
            if (screen.javaClass.packageName.startsWith(OPTIONS_PACKAGE)) "In the settings" else "In the menus"
    }

    private fun placeholder(name: String): String? {
        val player = mc.player
        return when (name) {
            "version" -> DelicateMod.VERSION

            "mc" -> minecraftVersion()

            "player" -> mc.user.name

            "server" -> if (mc.hasSingleplayerServer()) {
                "Singleplayer"
            } else if (showServer.value) {
                serverName()
            } else {
                "Multiplayer"
            }

            "screen" -> screenState(mc.gui.screen())

            "dimension" -> dimensionName()

            "x" -> player?.blockX?.toString() ?: "?"

            "y" -> player?.blockY?.toString() ?: "?"

            "z" -> player?.blockZ?.toString() ?: "?"

            "health" -> player?.let { healthPoints(it).toString() } ?: "?"

            "hunger" -> player?.foodData?.foodLevel?.toString() ?: "?"

            "speed" -> player?.let { speedBlocksPerSecond(it) } ?: "?"

            "ping" -> pingMillis().toString()

            "tps" -> if (ServerStats.hasData) "%.1f".format(Locale.ROOT, ServerStats.tps) else "20.0"

            "online" -> onlineCount().toString()

            "fps" -> mc.fps.toString()

            "queue" -> ServerQueue.position.takeIf { it > 0 }?.toString() ?: "?"

            "eta" -> if (ServerQueue.position > 0) PresenceText.duration(ServerQueue.etaSeconds()) else "?"

            "waited" -> if (ServerQueue.inQueue) PresenceText.duration((System.currentTimeMillis() - ServerQueue.since) / 1000L) else "?"

            "priority" ->
                when (ServerQueue.priority) {
                    true -> "Priority"
                    false -> "Regular"
                    null -> "?"
                }

            "modules" -> ModuleManager.modules.count { it.enabled }.toString()

            else -> null
        }
    }

    private fun serverName(): String {
        val address = mc.currentServer?.ip ?: return "a server"
        // Hide a non-default port and the trailing dot some people add; keep the host.
        return address.substringBefore(':').trimEnd('.').lowercase(Locale.ROOT)
    }

    private fun dimensionName(): String {
        val key = mc.level?.dimension() ?: return "the void"
        return when (key) {
            Level.OVERWORLD -> "the Overworld"

            Level.NETHER -> "the Nether"

            Level.END -> "the End"

            else ->
                key.identifier().path.split('_').joinToString(" ") { part ->
                    part.replaceFirstChar { it.titlecase(Locale.ROOT) }
                }
        }
    }

    private fun onlineCount(): Int = mc.connection?.onlinePlayers?.size ?: 0

    private fun pingMillis(): Int {
        val player = mc.player ?: return 0
        return mc.connection?.getPlayerInfo(player.uuid)?.latency ?: 0
    }

    private fun healthPoints(player: LocalPlayer): Int = (player.health + player.absorptionAmount).roundToInt()

    private fun speedBlocksPerSecond(player: LocalPlayer): String {
        val motion = player.deltaMovement
        return "%.1f".format(Locale.ROOT, sqrt(motion.x * motion.x + motion.z * motion.z) * 20.0)
    }

    private fun minecraftVersion(): String = SharedConstants.getCurrentVersion().name()

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L

    companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_TEXT = "Text"
        const val PAGE_IMAGE = "Image"
        const val PAGE_BUTTONS = "Buttons"

        private const val CLIENT_ID = 1461853440073400442L
        private const val LOGO_ASSET = "logo"
        private const val DISCORD_INVITE = "https://discord.gg/9jJ4WQMMdU"
        private const val OPTIONS_PACKAGE = "net.minecraft.client.gui.screens.options"

        /** Ten ticks: half a second between presence rebuilds. */
        private const val UPDATE_TICKS = 10

        private val MODES = listOf("Auto", "Custom")
        private const val MODE_AUTO = 0
        private const val MODE_CUSTOM = 1

        private val TIMERS = listOf("Session", "Server", "Off")
        private const val TIMER_SESSION = 0
        private const val TIMER_SERVER = 1

        private val STATUS_TEXTS = listOf("Client", "State", "Details")

        private val ORDERS = listOf("Sequential", "Random")
        private const val ORDER_RANDOM = 1

        private val IMAGES = listOf("Logo", "URL")
        private const val IMAGE_URL = 1

        private const val PLACEHOLDER_HELP =
            "Placeholders: {player} {server} {version} {mc} {screen} {dimension} {x} {y} {z} {health} {hunger} {speed} " +
                "{ping} {tps} {online} {fps} {queue} {eta} {waited} {priority} {modules}. Separate alternatives with |"
    }
}
