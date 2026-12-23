package dev.delicate.util.world.portal

import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.SettingGroup
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.util.player.InventoryManager

/** AutoPortal's settings, in the order the GUI lists them, each on its page. */
class PortalSettings(
    module: Module,
) : SettingGroup(module) {
    val page = pages(PAGE_FRAME, PAGE_PLACE, PAGE_BUILD, PAGE_MISC, PAGE_RENDER)

    val width = int("Width", "Inside width in blocks. 2 is the smallest the game lights", 2, 2, 21).on(page, PAGE_FRAME)
    val height = int("Height", "Inside height in blocks. 3 is the smallest the game lights", 3, 3, 21).on(page, PAGE_FRAME)
    val corners =
        bool(
            "Corners",
            "Fill the four corners with obsidian. Off saves four, and builds against throwaway blocks instead unless Air Place is on",
            true,
        ).on(page, PAGE_FRAME)
    val flush = bool("Flush", "Sink the bottom of the frame into the ground so you walk straight in", false).on(page, PAGE_FRAME)

    val distance = int("Distance", "Blocks between you and the frame", 2, 1, 4).on(page, PAGE_FRAME)
    val axis = enum("Axis", listOf(AXIS_AUTO, AXIS_X, AXIS_Z), 0, "Which way the frame runs. Auto turns it to face you").on(page, PAGE_FRAME)
    val findSpot =
        bool(
            "Find Spot",
            "Try the spots around the one in front of you and take the one needing the least digging and climbing, away from liquids",
            true,
        ).on(page, PAGE_FRAME)

    val placeMode =
        enum(
            "Place Mode",
            listOf(MODE_STRICT, MODE_PACKET),
            0,
            "Strict turns to each block and waits until the server has the turn. Packet sends the turn with the click, faster where nothing checks",
        ).on(page, PAGE_PLACE)
    val blocksPerTick =
        int("Blocks", "Blocks per tick in Packet mode", 2, 1, 8).on(page, PAGE_PLACE) { placeMode.current == MODE_PACKET }
    val placeDelay = int("Place Delay", "Ticks between placements", 1, 0, 10).on(page, PAGE_PLACE)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while turning to a block", 120f, 20f, 180f).on(page, PAGE_PLACE)
    val raytrace = bool("Raytrace", "Only click blocks in plain sight, for servers that check line of sight", false).on(page, PAGE_PLACE)
    val airPlace =
        bool(
            "Air Place",
            "Place frame blocks straight into mid-air when there's nothing beside them to build on, instead of scaffolding and " +
                "climbing. Goes back to building against blocks if the server refuses",
            false,
        ).on(page, PAGE_PLACE)
    val airMode =
        enum(
            "Air Mode",
            listOf(AIR_SWAP, AIR_DIRECT),
            0,
            "Swap hands the block to your offhand for the click and takes it back, as 2b2t clients do; stock Grim still cancels it. " +
                "Direct clicks with the block in your hand, for servers that don't check. Obsidian in your offhand is clicked from there either way",
        ).on(page, PAGE_PLACE) { airPlace.value }

    val clear = bool("Clear", "Dig out anything in the way of the frame or the doorway", true).on(page, PAGE_BUILD)
    val autoTool = bool("Auto Tool", "Switch to the fastest tool for each block it digs", true).on(page, PAGE_BUILD) { clear.value }
    val scaffold =
        bool("Scaffold", "Put down throwaway blocks to build against where a frame block has nothing it can go on", true).on(page, PAGE_BUILD)
    val climb =
        bool(
            "Climb",
            "Stack throwaway blocks under you to reach the top when the AntiCheat profile won't click faces above your eyes",
            true,
        ).on(page, PAGE_BUILD)
    val maxClimb = int("Max Climb", "Most blocks it stacks under you", 4, 1, 8).on(page, PAGE_BUILD) { climb.value }
    val cleanUp = bool("Clean Up", "Dig the throwaway blocks back out when it's done", true).on(page, PAGE_BUILD)
    val refill = bool("Refill Hotbar", "Bring obsidian, throwaway blocks and the igniter down from your inventory", true).on(page, PAGE_MISC)
    val moving =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Grim cancels inventory clicks while you move. Pause lets go of movement for a tick, Wait clicks once you stop, Off clicks anyway",
        ).on(page, PAGE_MISC) { refill.value }

    val light = bool("Light", "Light the portal once the frame is finished", true).on(page, PAGE_MISC)
    val igniter =
        enum(
            "Igniter",
            listOf(IGNITE_ANY, IGNITE_FLINT, IGNITE_CHARGE),
            0,
            "What lights it. Any takes flint and steel before a fire charge",
        ).on(page, PAGE_MISC) { light.value }
    val walkIn = bool("Walk In", "Walk into the portal once it opens", false).on(page, PAGE_MISC) { light.value }
    val autoDisable =
        bool("Auto Disable", "Turn off when it's done. Off keeps watch and rebuilds or relights the portal if it breaks", true).on(page, PAGE_MISC)
    val pauseOnUse = bool("Pause On Use", "Wait while you eat, drink or block", true).on(page, PAGE_MISC)

    val render = bool("Render", "Show the planned frame and what is left to do", true).on(page, PAGE_RENDER)
    val shapeOverride =
        enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own").on(page, PAGE_RENDER) { render.value }
    val frameColor =
        color("Frame Color", "Where obsidian still has to go", ModColor(119, 68, 255, 200)).on(page, PAGE_RENDER) { render.value }
    val digColor =
        color("Dig Color", "Blocks it still has to dig out", ModColor(255, 80, 90, 200)).on(page, PAGE_RENDER) { render.value }

    companion object {
        private const val PAGE_FRAME = "Frame"
        private const val PAGE_PLACE = "Place"
        private const val PAGE_BUILD = "Build"
        private const val PAGE_MISC = "Misc"
        private const val PAGE_RENDER = "Render"

        private const val AXIS_AUTO = "Auto"
        const val AXIS_X = "X"
        const val AXIS_Z = "Z"

        private const val MODE_STRICT = "Strict"
        const val MODE_PACKET = "Packet"

        private const val AIR_SWAP = "Swap"
        const val AIR_DIRECT = "Direct"

        private const val IGNITE_ANY = "Any"
        const val IGNITE_FLINT = "Flint and Steel"
        const val IGNITE_CHARGE = "Fire Charge"
    }
}
