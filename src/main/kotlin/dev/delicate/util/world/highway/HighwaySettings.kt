package dev.delicate.util.world.highway

import dev.delicate.module.Module
import dev.delicate.module.setting.SettingGroup
import dev.delicate.module.setting.on

/** HighwayBuilder's settings, in the order the GUI lists them. */
class HighwaySettings(
    module: Module,
) : SettingGroup(module) {
    val page = pages(PAGE_SHAPE, PAGE_PLACE, PAGE_WALK, PAGE_MINE, PAGE_SUPPLY, PAGE_MISC)

    val width = int("Width", "Corridor width in blocks, centred on the axis", 3, 1, 9).on(page, PAGE_SHAPE)
    val height = int("Height", "Air blocks to clear above the floor", 3, 2, 6).on(page, PAGE_SHAPE)

    val buildFloor = bool("Floor", "Lay a floor where one is missing", true).on(page, PAGE_SHAPE)
    val floorMaterial =
        enum(
            "Floor Material",
            listOf("Obsidian", "Held Block", "Any Solid"),
            0,
            "What the floor must be made of. Any Solid only fills holes",
        ).on(page, PAGE_SHAPE)
    val sealLiquids = bool("Seal Liquids", "Wall off fluids before opening the corridor", true).on(page, PAGE_SHAPE)
    val railings = bool("Railings", "Build a one-high guard rail on each side of the floor", false).on(page, PAGE_SHAPE)
    val mineAboveRailings =
        bool("Clear Above Railings", "Also clear the space above each railing, up to the corridor height", true)
            .on(page, PAGE_SHAPE) { railings.value }

    val placeMode = enum("Place Mode", listOf("Strict", "Packet"), 0, "Strict waits for the turn, Packet does not").on(page, PAGE_PLACE)
    val blocksPerTick = int("Blocks", "Placements per tick in Packet mode", 2, 1, 16).on(page, PAGE_PLACE)
    val placeDelay = int("Place Delay", "Ticks between placements", 4, 0, 20).on(page, PAGE_PLACE)

    val walk = bool("Walk", "Follow the cursor along the axis", true).on(page, PAGE_WALK)
    val followGap = int("Follow Gap", "Columns to stay behind the work", 1, 0, 4).on(page, PAGE_WALK)
    val lookahead = int("Lookahead", "Columns the cursor may run ahead of you", 3, 1, 8).on(page, PAGE_WALK)
    val columnsPerTick = int("Skip Rate", "Finished columns to step over per tick", 1, 1, 16).on(page, PAGE_WALK)

    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 40f, 5f, 180f).on(page, PAGE_MINE)
    val autoTool = bool("Auto Tool", "Switch to the fastest tool for each block", true).on(page, PAGE_MINE)
    val swing = bool("Swing", "Show the hand swing animation", true).on(page, PAGE_MINE)
    val noCooldown = bool("No Cooldown", "Skip vanilla's pause between blocks", false).on(page, PAGE_MINE)
    val saveTools =
        int("Save Tools", "Never use a tool below this much durability, in percent; 0 uses them up", 5, 0, 50).on(page, PAGE_MINE)

    val shulkerRestock =
        bool(
            "Shulker Restock",
            "When building blocks run low, place a carried shulker holding them behind you, take them and mine it back",
            true,
        ).on(page, PAGE_SUPPLY)
    val mineEnderChests =
        bool("Mine Ender Chests", "When obsidian runs low, place ender chests behind you and mine them for obsidian", false)
            .on(page, PAGE_SUPPLY)
    val obsidianLow =
        int("Obsidian Low", "Start mining ender chests below this much obsidian", 32, 8, 256).on(page, PAGE_SUPPLY) { mineEnderChests.value }
    val obsidianTarget =
        int("Obsidian Target", "Keep mining ender chests up to this much obsidian", 192, 16, 1024).on(page, PAGE_SUPPLY) { mineEnderChests.value }
    val keepEnderChests =
        int("Keep Ender Chests", "Ender chests never to mine, so one is left to open", 1, 0, 16).on(page, PAGE_SUPPLY) { mineEnderChests.value }

    val obsidianFirst = bool("Obsidian First", "Prefer obsidian for the floor when carrying it", true).on(page, PAGE_MISC)
    val refillHotbar = bool("Refill Hotbar", "Pull building blocks down from your inventory", true).on(page, PAGE_MISC)
    val minBlocks = int("Min Blocks", "Stop when fewer than this many blocks remain", 64, 0, 512).on(page, PAGE_MISC)

    val pauseOnUse = bool("Pause On Use", "Stop while eating, drinking or blocking", true).on(page, PAGE_MISC)
    val pauseOnLag = bool("Pause On Lag", "Hold everything while the server has stopped answering", true).on(page, PAGE_MISC)
    val shootCrystals =
        bool(
            "Shoot Crystals",
            "Shoot end crystals left on the road ahead with a bow from 12 blocks or more, out of their blast. " +
                "Without a bow the build stops short of them",
            true,
        ).on(page, PAGE_MISC)
    val haltAction =
        enum("On Halt", listOf(HALT_STOP, HALT_DISCONNECT), 0, "What to do when the build cannot go on: stop, or leave the server")
            .on(page, PAGE_MISC)
    val statusEvery = int("Status Interval", "Seconds between progress messages, 0 disables", 60, 0, 600).on(page, PAGE_MISC)
    val debug = bool("Debug", "Report every block it targets and every give-up", false).on(page, PAGE_MISC)

    companion object {
        private const val PAGE_SHAPE = "Shape"
        private const val PAGE_PLACE = "Place"
        private const val PAGE_WALK = "Walk"
        private const val PAGE_MINE = "Mine"
        private const val PAGE_MISC = "Misc"
        private const val PAGE_SUPPLY = "Supply"

        const val HALT_STOP = "Stop"
        const val HALT_DISCONNECT = "Disconnect"
    }
}
