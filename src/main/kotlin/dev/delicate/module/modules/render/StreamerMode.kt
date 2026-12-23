package dev.delicate.module.modules.render

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.hud.CoordsPrivacy
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.StreamOverlay
import dev.delicate.util.input.Keys
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.contents.PlainTextContents
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.world.level.Level
import kotlin.math.abs
import kotlin.math.floor

/**
 * Keeps your coordinates off a stream: the game shows none (or fake ones), and a small window hidden from screen
 * capture shows the real ones to you.
 */
class StreamerMode :
    Module(
        name = "StreamerMode",
        description = "Hides your coordinates from a stream or recording and shows the real ones in a window only you can see",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val inGame =
        enum(
            "In Game",
            listOf("Hidden", "Fake"),
            0,
            "What the HUD Coords part and the {x} {y} {z} placeholders show: Hidden, or shifted by a random offset",
        )
    val debugScreen = bool("F3 Screen", "Leave the position, chunk and targeted block lines out of the F3 screen", true)
    val chat = bool("Chat", "Replace numbers in chat that are close to your real X or Z with ????, Baritone and death messages included", true)

    private val overlay =
        bool(
            "Overlay",
            "Show the real coordinates in a small window over the game that screen capture skips on Windows 10 2004 and later. " +
                "Elsewhere, share only the Minecraft window so the overlay stays out. Needs windowed or borderless, not fullscreen",
            true,
        )
    private val corner =
        enum("Corner", listOf("Top Left", "Top Right", "Bottom Left", "Bottom Right"), 0, "Which corner of the game the overlay sits in")
            .visibleWhen { overlay.value }
    private val size = int("Size", "Text size of the overlay", 16, 10, 40).visibleWhen { overlay.value }
    private val paired = bool("Paired", "Also show the matching coordinates in the other dimension", true).visibleWhen { overlay.value }
    private val facing = bool("Facing", "Also show which way you face", true).visibleWhen { overlay.value }

    init {
        inGame.addListener { CoordsPrivacy.reroll() }
    }

    override fun onEnable() {
        CoordsPrivacy.reroll()
        onEvent<ClientTickEvent> { tick() }
    }

    override fun onDisable() = StreamOverlay.hide()

    /** True while the game should show fake coordinates instead of none. */
    fun fakes(): Boolean = enabled && inGame.value == 1

    /** True while the game should show no coordinates at all. */
    fun hides(): Boolean = enabled && inGame.value == 0

    fun hidesDebug(): Boolean = enabled && debugScreen.value

    private fun tick() {
        val player = mc.player
        val level = mc.level
        if (!overlay.value || player == null || level == null || !mc.isWindowActive) {
            StreamOverlay.hide()
            return
        }

        val x = floor(player.x).toInt()
        val y = floor(player.y).toInt()
        val z = floor(player.z).toInt()
        val lines = ArrayList<String>(3)
        lines.add("$x, $y, $z")
        if (paired.value) {
            when (level.dimension()) {
                Level.NETHER -> lines.add("Overworld ${x * 8}, ${z * 8}")
                Level.OVERWORLD -> lines.add("Nether ${x / 8}, ${z / 8}")
                else -> {}
            }
        }
        if (facing.value) {
            val yaw = ((player.yRot % 360f) + 360f) % 360f
            lines.add(FACING[floor(((yaw + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)])
        }

        StreamOverlay.show(mc.window.handle(), lines, corner.value, size.value)
    }

    /** [component] with every number near your real X or Z replaced, or itself when there is nothing to hide. */
    fun mask(component: Component): Component {
        if (!enabled || !chat.value) return component
        val player = mc.player ?: return component
        val level = mc.level ?: return component
        val scale = if (level.dimension() == Level.NETHER) 8.0 else 1.0
        // Where you are in Overworld and Nether figures alike, each with its own scale, so either one is caught.
        val near =
            listOf(player.x * scale, player.z * scale)
                .flatMap { listOf(Spot(it, RADIUS, SAFE), Spot(it / 8.0, RADIUS / 8.0, SAFE / 8.0)) }
                .filter { abs(it.centre) >= it.safe }
        if (near.isEmpty()) return component
        if (!NUMBER.containsMatchIn(component.string)) return component
        return rebuild(component, near)
    }

    private fun rebuild(
        component: Component,
        near: List<Spot>,
    ): Component {
        val rebuilt: MutableComponent =
            when (val contents = component.contents) {
                is PlainTextContents -> Component.literal(maskText(contents.text(), near))

                is TranslatableContents -> {
                    val args =
                        Array(contents.args.size) { i ->
                            when (val arg = contents.args[i]) {
                                is Component -> rebuild(arg, near)
                                is String -> maskText(arg, near)
                                is Number -> if (close(arg.toDouble(), near)) MASK else arg
                                else -> arg
                            }
                        }
                    MutableComponent.create(TranslatableContents(contents.key, contents.fallback, args))
                }

                else -> component.copy().also { it.siblings.clear() }
            }
        rebuilt.setStyle(component.style)
        for (sibling in component.siblings) rebuilt.append(rebuild(sibling, near))
        return rebuilt
    }

    private fun maskText(
        text: String,
        near: List<Spot>,
    ): String = NUMBER.replace(text) { match ->
        val value = match.value.replace(",", "").toDoubleOrNull()
        if (value != null && close(value, near)) MASK else match.value
    }

    private fun close(
        value: Double,
        near: List<Spot>,
    ): Boolean = near.any { abs(value) >= it.safe && abs(value - it.centre) <= it.radius }

    /** A figure of yours, how far either side of it still counts, and how near 0 a number must be to be left alone. */
    private class Spot(
        val centre: Double,
        val radius: Double,
        val safe: Double,
    )

    private companion object {
        /** Overworld numbers this close to 0 are left alone (an eighth of it for Nether ones): spawn gives nothing away. */
        const val SAFE = 1000.0

        /** How far from where you are a number still counts as yours: covers a nearby base or a waypoint you just left. */
        const val RADIUS = 4000.0
        const val MASK = "????"
        val NUMBER = Regex("""-?\d{1,3}(?:,\d{3})+(?:\.\d+)?|-?\d+(?:\.\d+)?""")
        val FACING = arrayOf("South +Z", "South West", "West -X", "North West", "North -Z", "North East", "East +X", "South East")
    }
}
