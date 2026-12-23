package dev.delicate.util.player

import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.SettingGroup
import dev.delicate.module.setting.on
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.state.BlockState

/** SpeedMine's settings, in the order the GUI lists them, each on its page. */
class SpeedMineSettings(
    module: Module,
) : SettingGroup(module) {
    private val page = pages(PAGE_GENERAL, PAGE_REBREAK, PAGE_RENDER)

    private val mode =
        enum(
            "Mode",
            listOf("Damage", "Packet"),
            MODE_PACKET,
            "Damage speeds up ordinary mining; Packet mines a clicked block in the background and finishes it with your best tool",
        ).on(page, PAGE_GENERAL)

    val noCooldown =
        bool(
            "No Cooldown",
            "Clear the pause between finished breaks, as far as the AntiCheat mining profile allows",
            true,
        ).on(page, PAGE_GENERAL) { mode.value == MODE_DAMAGE }

    val multiplier =
        float(
            "Multiplier",
            "Scale on mining speed. On the Grim mining profile it is capped to what FastBreak " +
                "tolerates; Vanilla and Strict ignore it",
            1.4f,
            1f,
            5f,
        ).on(page, PAGE_GENERAL) { mode.value == MODE_DAMAGE }

    private val swap =
        enum(
            "Swap",
            listOf("Auto", "Hold", "Off"),
            0,
            "Auto switches to the best tool a tick before the finish and back after; Hold keeps it in hand the whole dig; Off uses whatever you hold",
        ).on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val inventoryTools =
        bool(
            "Inventory Tools",
            "Finish with the best tool anywhere in your inventory, swapped into your hand by a click and back after. " +
                "Grim refuses inventory clicks while you move, so you stop for a tick",
            false,
        ).on(page, PAGE_GENERAL) { mode.value == MODE_PACKET && swap.value != SWAP_OFF }
    val doubleMine =
        bool(
            "Double Mine",
            "Mine two blocks and break both in the same tick: click or queue a second block and the first is parked on the " +
                "server's own timer, with nothing in hand that would finish it, while the second digs; the tool comes back " +
                "for the tick that breaks both. One dig packet a tick (Grim MultiBreak); on Grim the hand-over spends " +
                "FastBreak balance, so it waits until that is safe",
            false,
        ).on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val silent =
        bool(
            "Silent",
            "Hold the tool on the server only, swing by packet and aim silently: your hotbar, hand and camera stay where " +
                "they are. With experimental Grim checks the tool swap falls back to a visible one",
            true,
        ).on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val rotate =
        bool(
            "Rotate",
            "Look at the block for starts and finishes you did not click yourself. A rebreak looks only where the look is " +
                "checked: NoCheatPlus and Grim's experimental checks",
            true,
        )
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val queueSize =
        int("Queue", "Blocks to line up; clicking past a full queue replaces the oldest", 1, 1, 4)
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val progressTarget =
        float(
            "Progress",
            "Break progress to finish at (the server accepts 0.7). On the Grim profile an early finish spends FastBreak " +
                "balance, which Double Mine's hand-over also needs; Vanilla and Strict wait for the whole block",
            0.8f,
            0.7f,
            1f,
        )
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val tpsSync =
        bool("TPS Sync", "Wait longer while the server runs slow, as its dig counts server ticks", true)
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val clickReset =
        bool("Click Reset", "Clicking the block being dug again cancels it", true)
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    val pauseUsing =
        bool("Pause Using", "Wait to finish while you eat or drink; a switch would interrupt it", true)
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    private val filter =
        enum(
            "Filter",
            listOf(FILTER_ANY, FILTER_ONLY, FILTER_EXCEPT),
            0,
            "Which blocks Packet mode takes, from your clicks and from AutoMine: any, only those in Blocks, or all but " +
                "those. A block it leaves is mined the vanilla way",
        ).on(page, PAGE_GENERAL) { mode.value == MODE_PACKET }
    private val blockList =
        blocks("Blocks", "The blocks Filter goes by", setOf("minecraft:obsidian", "minecraft:ender_chest"))
            .on(page, PAGE_GENERAL) { mode.value == MODE_PACKET && filter.current != FILTER_ANY }

    val rebreak =
        bool("Rebreak", "Break a block placed back into the spot you just mined straight away", true)
            .on(page, PAGE_REBREAK) { mode.value == MODE_PACKET }
    private val rebreakMode =
        enum(
            "Rebreak Mode",
            listOf(REBREAK_INSTANT, REBREAK_FAST),
            0,
            "Instant breaks the new block with one packet the moment it is back, the server still counting the old dig; " +
                "while Silent, the tool waits on the server for it. Should the server refuse, a fresh dig follows a round " +
                "trip and two ticks later. Fast starts a fresh dig on it at once",
        ).on(page, PAGE_REBREAK) { mode.value == MODE_PACKET && rebreak.value }
    val instantDelay =
        int("Instant Delay", "Milliseconds between instant rebreaks", 0, 0, 1000)
            .on(page, PAGE_REBREAK) { mode.value == MODE_PACKET && rebreak.value && rebreakMode.current == REBREAK_INSTANT }

    val render = bool("Render", "Draw the block being mined with its progress", true).on(page, PAGE_RENDER) { mode.value == MODE_PACKET }
    val cracks =
        bool("Cracks", "Crack the blocks being mined as vanilla does; with Double Mine both crack together", true)
            .on(page, PAGE_RENDER) { mode.value == MODE_PACKET }
    val startColor = color("Start Color", default = ModColor(255, 60, 60, 200)).on(page, PAGE_RENDER) { mode.value == MODE_PACKET && render.value }
    val endColor = color("End Color", default = ModColor(60, 255, 90, 200)).on(page, PAGE_RENDER) { mode.value == MODE_PACKET && render.value }

    val damageMode: Boolean get() = mode.value == MODE_DAMAGE
    val packetMode: Boolean get() = mode.value == MODE_PACKET
    val swapAuto: Boolean get() = swap.value == SWAP_AUTO
    val swapHold: Boolean get() = swap.value == SWAP_HOLD
    val swapOff: Boolean get() = swap.value == SWAP_OFF
    val fastRebreak: Boolean get() = rebreakMode.current == REBREAK_FAST

    /** Whether Filter lets Packet mode take [state]. */
    fun allows(state: BlockState): Boolean {
        val mode = filter.current
        if (mode == FILTER_ANY) return true
        val listed = BuiltInRegistries.BLOCK.getKey(state.block).toString() in blockList
        return if (mode == FILTER_ONLY) listed else !listed
    }

    private companion object {
        const val FILTER_ANY = "Any"
        const val FILTER_ONLY = "Only"
        const val FILTER_EXCEPT = "Except"

        const val PAGE_GENERAL = "General"
        const val PAGE_REBREAK = "Rebreak"
        const val PAGE_RENDER = "Render"

        const val MODE_DAMAGE = 0
        const val MODE_PACKET = 1
        const val SWAP_AUTO = 0
        const val SWAP_HOLD = 1
        const val SWAP_OFF = 2

        const val REBREAK_INSTANT = "Instant"
        const val REBREAK_FAST = "Fast"
    }
}
