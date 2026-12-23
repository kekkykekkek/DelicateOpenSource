package dev.delicate.module.modules.misc

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.mixin.accessor.DisconnectedScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.ui.menu.DelicateMainMenu
import dev.delicate.util.input.Keys
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import java.util.Locale
import java.util.WeakHashMap

/** Dials back in after a disconnect, unless the reason says it would only be turned away again; says when, or why not. */
class AutoReconnect :
    Module(
        name = "AutoReconnect",
        description = "Reconnects to the last server after a disconnect",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val delay = int("Delay", "Seconds to wait before reconnecting", 5, 1, 60)
    val attempts = int("Attempts", "Give up after this many tries, 0 to never give up", 5, 0, 50)
    val stopOn =
        text(
            "Stop On",
            "Stay on the disconnect screen when the reason holds one of these words, comma-separated: a ban or a whitelist " +
                "would only turn you away again",
            DEFAULT_STOP,
            MAX_STOP,
        )
    val countdown = bool("Countdown", "Say on the disconnect screen when the next try comes, or why none will", true)

    private var lastServer: ServerData? = null
    private var waited = 0
    private var tries = 0

    /** The disconnect screen being handled, and the Stop On word its reason holds, if any. */
    private var handled: DisconnectedScreen? = null
    private var stoppedBy: String? = null

    /** Disconnect screens already drawn on: a resize runs init again, and listeners must not pile up. */
    private val hooked = WeakHashMap<DisconnectedScreen, Unit>()

    /** The next disconnect was meant (AutoLog's), so it is not dialled back; set until that disconnect screen is left. */
    private var skipping = false
    private var skipSeen = false

    /** Leaves the next disconnect alone without switching this off, so later ones are still dialled back. */
    fun skipNext() {
        skipping = true
        skipSeen = false
    }

    override fun onRegister() {
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen !is DisconnectedScreen || hooked.put(screen, Unit) != null) return@register
            ScreenEvents.afterExtract(screen).register { _, context, _, _, _ ->
                if (enabled && countdown.value && screen === handled) drawStatus(screen, context)
            }
        }
    }

    override fun onEnable() {
        waited = 0
        tries = 0
        skipping = false
        skipSeen = false
        handled = null
        stoppedBy = null

        onEvent<ClientTickEvent> { event ->
            val client = event.mc

            client.currentServer?.let {
                lastServer = it
                tries = 0
            }

            val screen = client.gui.screen() as? DisconnectedScreen
            if (screen == null) {
                waited = 0
                handled = null
                stoppedBy = null
                if (skipSeen) skipping = false
                return@onEvent
            }
            // A new disconnect: read its reason once.
            if (screen !== handled) {
                handled = screen
                stoppedBy = stopWord(screen)
            }

            if (skipping) {
                skipSeen = true
                return@onEvent
            }
            if (stoppedBy != null) return@onEvent

            val server = lastServer ?: return@onEvent
            if (attempts.value != 0 && tries >= attempts.value) return@onEvent

            waited++
            if (waited < delay.value * 20) return@onEvent

            waited = 0
            tries++

            ConnectScreen.startConnecting(
                DelicateMainMenu(),
                client,
                ServerAddress.parseString(server.ip),
                server,
                false,
                null,
            )
        }
    }

    override fun onDisable() {
        waited = 0
        tries = 0
        handled = null
        stoppedBy = null
    }

    /** The first Stop On word in [screen]'s reason, ignoring case, or null to dial back in. */
    fun stopWord(screen: DisconnectedScreen): String? {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val reason = (screen as DisconnectedScreenAccessor).delicateDetails().reason().string.lowercase(Locale.ROOT)
        return stopOn.value.split(',').map { it.trim().lowercase(Locale.ROOT) }.firstOrNull { it.isNotEmpty() && it in reason }
    }

    /** A line above the screen's own text: when the next try comes, or why none will. */
    private fun drawStatus(
        screen: DisconnectedScreen,
        context: GuiGraphicsExtractor,
    ) {
        val server = lastServer
        val line =
            when {
                skipping -> "AutoReconnect: leaving this disconnect alone, as AutoLog asked"

                stoppedBy != null -> "AutoReconnect: not reconnecting, the reason says \"$stoppedBy\" (Stop On)"

                server == null -> return

                attempts.value != 0 && tries >= attempts.value -> "AutoReconnect: gave up after $tries tries"

                else -> {
                    val seconds = ((delay.value * TICKS_PER_SECOND - waited + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND).coerceAtLeast(0)
                    val of = if (attempts.value == 0) "" else " of ${attempts.value}"
                    "AutoReconnect: joining ${server.ip} again in ${seconds}s, try ${tries + 1}$of"
                }
            }
        val font = mc.font
        context.drawFontShadow(font, line, (screen.width - font.fontWidth(line)) / 2, STATUS_Y, if (stoppedBy != null) COLOR_HELD else COLOR_WAIT)
    }

    private companion object {
        /** Bans, whitelists and closed doors on vanilla, Paper and the anarchy servers' own messages. */
        const val DEFAULT_STOP = "banned, blacklisted, whitelist, white-listed, logged in from another location, outdated"
        const val MAX_STOP = 256
        const val TICKS_PER_SECOND = 20
        const val STATUS_Y = 12
        const val COLOR_WAIT = 0xFFB7A6FF.toInt()
        const val COLOR_HELD = 0xFFFF7070.toInt()
    }
}
