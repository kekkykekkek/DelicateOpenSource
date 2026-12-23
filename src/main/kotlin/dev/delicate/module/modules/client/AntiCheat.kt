package dev.delicate.module.modules.client

import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.CheckFlag
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.GrimSelfCheck
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.anticheat.PacketLedger
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket

/** The server rules every module obeys. */
class AntiCheat :
    Module(
        name = "AntiCheat",
        description = "Server rules every module obeys: Grim and NoCheatPlus checks, 2b2t's packet limiter and a self-check",
        category = Category.CLIENT,
        bindable = false,
    ) {
    val page = enum("Page", listOf(PAGE_GENERAL, PAGE_MINING, PAGE_SWING, PAGE_LIMITER, PAGE_CHECK), 0, "Which group of settings to show")

    val detectTwoBeeTwoTee =
        bool(
            "Detect 2b2t",
            "On 2b2t, play by its rules: keep under its packet limiter and send mid-air placements the Paper way, " +
                "whatever those pages say. Works with this module off too",
            true,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val twoBeeTwoTee =
        bool(
            "Always 2b2t",
            "Play by 2b2t's rules wherever you are, for 2b2t through a proxy such as ZenithProxy, whose address is not 2b2t's",
            false,
        ).alias("2b2t").visibleWhen { page.current == PAGE_GENERAL }

    val detectSixBeeSixTee =
        bool(
            "Detect 6b6t",
            "On 6b6t, which refuses hits through walls, AutoCrystal hits and places only what you can see. Works with this " +
                "module off too",
            true,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val noServerSlot =
        bool(
            "No Server Slot",
            "When the server moves your hotbar slot, keep the one you chose and tell the server so at the next tick",
            false,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val noCheatPlus =
        bool(
            "NoCheatPlus",
            "The server runs NoCheatPlus as well as or instead of Grim. Keeps attacks, block places, clicks and " +
                "right-clicks under its rate checks, hits inside the reach it shrinks after long hits, and never hits, " +
                "places or clicks through a wall or places against air",
            false,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val experimental =
        bool(
            "Experimental Checks",
            "The server runs Grim's experimental checks (off in Grim's default config). Limits you to one " +
                "block, one entity and one kind of action per tick, and orders slot changes before actions",
            false,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val strictDirection =
        enum(
            "Strict Direction",
            listOf(DIRECTION_OFF, DIRECTION_NCP, DIRECTION_GRIM),
            2,
            "Which block faces may be clicked. Grim: only faces the eye can see (PositionPlace). NCP: the same, and every " +
                "placement aimed first. Off: any face, for servers that check neither",
        ).visibleWhen { page.current == PAGE_GENERAL }

    val placements =
        enum(
            "Placements",
            listOf(PLACEMENTS_VANILLA, PLACEMENTS_PAPER),
            0,
            "How the server takes a block placed in mid-air. Paper servers such as 2b2t need it clicked from the offhand; " +
                "AirPlace and Base Air set to Auto follow this",
        ).visibleWhen { page.current == PAGE_GENERAL }

    val aimedPlacements =
        bool(
            "Aim Placements",
            "Place at once only when the look the server holds covers the block, otherwise aim first, whatever " +
                "a module's mode. A look packet outside the tick is an extra movement tick to Grim",
            true,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val raytraceAttacks =
        bool(
            "Raytrace Attacks",
            "Only attack when the look the server holds meets the target (Grim Hitboxes and Reach)",
            true,
        ).visibleWhen { page.current == PAGE_GENERAL }

    val mining =
        enum(
            "Mining",
            listOf(MINING_GRIM, MINING_VANILLA, MINING_STRICT),
            0,
            "Grim spends the slack in FastBreak's balances: shorter pauses and earlier finishes, never past the " +
                "margin. Vanilla keeps vanilla timing. Strict is Vanilla and also swings every tick",
        ).visibleWhen { page.current == PAGE_MINING }

    val breakMargin =
        float(
            "Break Margin",
            "Share of Grim's one-second FastBreak balance Grim mining may use. 0.85 is aggressive but stays " +
                "within Grim's threshold (150 ms headroom); 0.6 is conservative. Packet loss or server lag " +
                "eats into the remaining margin",
            0.85f,
            0.1f,
            0.95f,
        ).visibleWhen { page.current == PAGE_MINING && mining.current == MINING_GRIM }

    val swingHit =
        bool("Swing Hit", "Send the punch after a hit, as vanilla does. Off flags Grim PacketOrderB", true)
            .visibleWhen { page.current == PAGE_SWING }

    val miningSwing =
        bool("Mining Swing", "Swing every tick a block is being dug, as vanilla does (Grim NoSwingBreak)", true)
            .visibleWhen { page.current == PAGE_SWING && mining.current != MINING_STRICT }

    val limiter =
        bool(
            "Limiter",
            "Keep interaction packets under a sliding window, for servers that kick for too many. On by itself on " +
                "2b2t (Detect 2b2t). Defaults are Lambda's 2b2t-tuned limits",
            false,
        ).visibleWhen { page.current == PAGE_LIMITER }

    val window =
        int("Window", "Length of the sliding window, ms", 310, 50, 2000)
            .visibleWhen { page.current == PAGE_LIMITER && limiting }

    val interacts =
        int("Interacts", "Placements, item uses and entity interactions per window", 9, 1, 40)
            .visibleWhen { page.current == PAGE_LIMITER && limiting }

    val attacks =
        int("Attacks", "Attacks per window. 0 leaves attacks unlimited", 0, 0, 40)
            .visibleWhen { page.current == PAGE_LIMITER && limiting }

    val actions =
        int("Actions", "Digs, offhand swaps, drops and item releases per window", 59, 1, 200)
            .visibleWhen { page.current == PAGE_LIMITER && limiting }

    val inventory =
        int("Inventory", "Inventory clicks per window", 5, 1, 40)
            .visibleWhen { page.current == PAGE_LIMITER && limiting }

    /** The limiter is on, chosen here or by 2b2t's rules, so its limits are worth showing. */
    private val limiting: Boolean get() = limiter.value || AntiCheatConfig.limiter

    val selfCheck =
        bool(
            "Self Check",
            "Run Grim's packet checks, and NoCheatPlus's when that is on, on everything Delicate sends and list what " +
                "would flag. For testing modules",
            false,
        ).visibleWhen { page.current == PAGE_CHECK }

    val showExperimental =
        bool("Show Experimental", "Also list Grim's experimental checks", true)
            .visibleWhen { page.current == PAGE_CHECK && selfCheck.value }

    val alerts =
        bool("Alerts", "Action-bar line when a check trips", true)
            .visibleWhen { page.current == PAGE_CHECK && selfCheck.value }

    val hudX = int("Hud X", "Left edge of the readout", 4, 0, 800).visibleWhen { page.current == PAGE_CHECK }
    val hudY = int("Hud Y", "Top edge of the readout", 160, 0, 600).visibleWhen { page.current == PAGE_CHECK }

    private val lastAlert = HashMap<String, Long>()

    override fun onEnable() {
        apply()
        GrimSelfCheck.clearFlags()
        NcpModel.clearFlags()

        onEvent<PreTickEvent> { apply() }

        GrimSelfCheck.listener = { flag -> alert("Grim", flag) }
        NcpModel.listener = { flag -> alert("NCP", flag) }

        onEvent<PacketSendEvent> { event -> filterSwing(event) }
        onEvent<PacketReceiveEvent> { event -> keepSlot(event) }

        onEvent<RenderHudEvent> { event ->
            val lines = hudLines()
            if (lines.isEmpty()) return@onEvent

            var y = hudY.value
            for ((text, color) in lines) {
                event.context.drawFontShadow(mc.font, text, hudX.value, y, color)
                y += mc.font.lineHeight + 1
            }
        }
    }

    override fun onDisable() {
        AntiCheatConfig.restoreDefaults()
        GrimSelfCheck.enabled = false
        GrimSelfCheck.listener = null
        NcpModel.selfCheck = false
        NcpModel.listener = null
        lastAlert.clear()
    }

    private fun apply() {
        AntiCheatConfig.experimental = experimental.value
        AntiCheatConfig.ncp = noCheatPlus.value
        AntiCheatConfig.direction =
            when (strictDirection.current) {
                DIRECTION_OFF -> AntiCheatConfig.Direction.OFF
                DIRECTION_NCP -> AntiCheatConfig.Direction.NCP
                else -> AntiCheatConfig.Direction.GRIM
            }
        AntiCheatConfig.aimedPlacements =
            aimedPlacements.value || AntiCheatConfig.ncp || AntiCheatConfig.direction == AntiCheatConfig.Direction.NCP
        AntiCheatConfig.paperChoice = placements.current == PLACEMENTS_PAPER || twoBeeTwoTee.value
        // NoCheatPlus's NoSwing cancels a second hit without a swing.
        AntiCheatConfig.hitSwing = swingHit.value || AntiCheatConfig.ncp
        AntiCheatConfig.noServerSlot = noServerSlot.value
        AntiCheatConfig.raytraceAttacks = raytraceAttacks.value

        AntiCheatConfig.mining =
            when (mining.current) {
                MINING_VANILLA -> AntiCheatConfig.Mining.VANILLA
                MINING_STRICT -> AntiCheatConfig.Mining.STRICT
                else -> AntiCheatConfig.Mining.GRIM
            }
        AntiCheatConfig.breakMargin = breakMargin.value
        AntiCheatConfig.miningSwing = miningSwing.value || mining.current == MINING_STRICT

        AntiCheatConfig.limiterChoice = limiter.value || twoBeeTwoTee.value
        AntiCheatConfig.limitWindowMs = window.value
        AntiCheatConfig.interactLimit = interacts.value
        AntiCheatConfig.attackLimit = attacks.value
        AntiCheatConfig.actionLimit = actions.value
        AntiCheatConfig.inventoryLimit = inventory.value

        GrimSelfCheck.enabled = selfCheck.value
        NcpModel.selfCheck = selfCheck.value && AntiCheatConfig.ncp
    }

    /** What the last non-swing packet was, so the swing after it can be told apart. */
    private var lastAction = SwingKind.NONE

    private enum class SwingKind { NONE, PLACE, HIT, MINE }

    /**
     * Swing Hit: the punch goes out right after its hit, so it is dropped there. 26.3 sends nothing after a place or
     * use, so a placement only marks the next punch as not a hit's.
     */
    private fun filterSwing(event: PacketSendEvent) {
        when (val packet = event.packet) {
            is ServerboundAttackPacket -> lastAction = SwingKind.HIT

            is ServerboundUseItemOnPacket, is ServerboundUseItemPacket -> lastAction = SwingKind.PLACE

            is ServerboundPlayerActionPacket ->
                if (packet.action in DIG_ACTIONS) lastAction = SwingKind.MINE

            is ServerboundPunchPacket ->
                if (lastAction == SwingKind.HIT && !AntiCheatConfig.hitSwing) event.cancelled = true
        }
    }

    /** No Server Slot: the server's slot change is dropped, and the slot we hold goes back to it inside the next tick. */
    private fun keepSlot(event: PacketReceiveEvent) {
        if (!AntiCheatConfig.noServerSlot || event.packet !is ClientboundSetHeldSlotPacket) return
        event.cancelled = true
        mc.execute {
            ActionScheduler.submit(this) {
                val player = mc.player ?: return@submit
                player.connection.send(ServerboundSetCarriedItemPacket(player.inventory.selectedSlot))
            }
        }
    }

    private fun alert(
        anticheat: String,
        flag: CheckFlag,
    ) {
        if (!alerts.value) return
        if (flag.experimental && !showExperimental.value) return

        val key = "$anticheat ${flag.check}"
        val now = System.currentTimeMillis()
        if (now - (lastAlert[key] ?: 0L) < ALERT_INTERVAL_MS) return
        lastAlert[key] = now

        val tag = if (flag.experimental) " (experimental)" else ""
        mc.player?.sendOverlayMessage(Component.literal("§c$anticheat §f${flag.check}$tag §7${flag.detail}"))
    }

    private fun hudLines(): List<Pair<String, Int>> {
        val lines = ArrayList<Pair<String, Int>>()

        if (AntiCheatConfig.limiter) {
            lines += "Limiter  ${usage(PacketLedger.Category.INTERACT, interacts.value)} interact  " +
                "${usage(PacketLedger.Category.ATTACK, attacks.value)} attack  " +
                "${usage(PacketLedger.Category.ACTION, actions.value)} action  " +
                "${usage(PacketLedger.Category.INVENTORY, inventory.value)} inventory" to COLOR_DIM
        }

        if (!selfCheck.value) return lines

        val shown = GrimSelfCheck.flags.values.filter { showExperimental.value || !it.experimental }
        val total = shown.sumOf { it.count }

        lines += "Grim self-check  ${if (total == 0) "clean" else "$total flags"}" to if (total == 0) COLOR_OK else COLOR_HEAD

        if (mining.current == MINING_GRIM) {
            lines += "  FastBreak  delay ${"%.0f".format(FastBreakModel.delayBalance)}  break ${"%.0f".format(FastBreakModel.breakBalance)} / 1000" to COLOR_DIM
        }

        for (flag in shown.sortedByDescending { it.lastAt }.take(MAX_LINES)) {
            val color = if (flag.experimental) COLOR_EXPERIMENTAL else COLOR_BAD
            lines += "  ${flag.check} ×${flag.count}  §7${flag.detail}" to color
        }

        if (AntiCheatConfig.ncp) {
            val ncpTotal = NcpModel.flags.values.sumOf { it.count }
            lines += "NCP self-check  ${if (ncpTotal == 0) "clean" else "$ncpTotal flags"}" to if (ncpTotal == 0) COLOR_OK else COLOR_HEAD
            lines += "  Reach  ${"%.0f".format(NcpModel.reachMod * 100)}% of 4.02" to COLOR_DIM
            for (flag in NcpModel.flags.values.sortedByDescending { it.lastAt }.take(MAX_LINES)) {
                lines += "  ${flag.check} ×${flag.count}  §7${flag.detail}" to COLOR_BAD
            }
        }

        return lines
    }

    private fun usage(
        category: PacketLedger.Category,
        limit: Int,
    ): String = "${PacketLedger.used(category)}/${if (limit <= 0) "∞" else limit}"

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_MINING = "Mining"
        const val PAGE_SWING = "Swing"

        const val DIRECTION_OFF = "Off"
        const val DIRECTION_NCP = "NCP"
        const val DIRECTION_GRIM = "Grim"

        const val PLACEMENTS_VANILLA = "Vanilla"
        const val PLACEMENTS_PAPER = "Paper"

        val DIG_ACTIONS =
            setOf(
                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
            )
        const val PAGE_LIMITER = "Limiter"
        const val PAGE_CHECK = "Self Check"

        const val MINING_GRIM = "Grim"
        const val MINING_VANILLA = "Vanilla"
        const val MINING_STRICT = "Strict"

        const val ALERT_INTERVAL_MS = 1000L
        const val MAX_LINES = 10

        const val COLOR_HEAD = 0xFFFFFFFF.toInt()
        const val COLOR_OK = 0xFF80FF80.toInt()
        const val COLOR_DIM = 0xFF9A9A9A.toInt()
        const val COLOR_BAD = 0xFFFF5555.toInt()
        const val COLOR_EXPERIMENTAL = 0xFFFFD24A.toInt()
    }
}
