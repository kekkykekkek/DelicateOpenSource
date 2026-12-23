package dev.delicate.util.combat.crystal

import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.SettingGroup
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.InventoryManager

/** AutoCrystal's settings, in the order the GUI lists them, each on its page. */
class CrystalSettings(
    module: Module,
) : SettingGroup(module) {
    val page = enum("Page", PAGES, 0, "Which group of settings to show")

    val place = bool("Place", "Place crystals", true).on(PAGE_PLACE)
    val placeDelay = int("Place Delay", "Ms between placements", 20, 0, 500).alias("PlaceDelay").on(PAGE_PLACE)
    val placeRange =
        float(
            "Place Range",
            "How far out bases are searched for, from your eyes to the middle of the base. Grim allows 4.5 to the nearest " +
                "point of the base, so 4.5 is always within it",
            4.5f,
            1f,
            6f,
        ).alias("PlaceRange").on(PAGE_PLACE)
    val placeWallRange =
        float(
            "Place Wall Range",
            "How far a base you cannot see may be. Grim doesn't check walls, so this can match Place Range on Grim. 0 on 6b6t " +
                "and under NoCheatPlus, which refuse it",
            3.5f,
            0f,
            6f,
        )
            .alias("PlaceWallRange")
            .on(PAGE_PLACE)
    val minPlaceDamage = float("Min Place Damage", "Least damage a placement must deal", 4f, 0f, 20f).alias("MinPlaceDamage").on(PAGE_PLACE)
    val maxSelfPlace = float("Max Self Place", "Most damage a placement may do to you", 8f, 0f, 20f).alias("MaxSelfPlace").on(PAGE_PLACE)
    val damageRatio =
        float("Damage Ratio", "Target damage must be at least this many times your own; kills excepted. 0 turns it off", 0f, 0f, 5f).alias("DamageRatio").on(PAGE_PLACE)
    val sequential =
        enum(
            "Sequential",
            listOf("None", "Normal", "Strict"),
            1,
            "Place again in the same breath as an instant break. Strict allows one such placement a tick",
        ).on(PAGE_PLACE)
    val legacyPlace = bool("1.12", "Need two air blocks above a base, as 1.12 servers do", false).on(PAGE_PLACE)
    val strictDirection =
        bool("Strict Direction", "Only click a face of the base your eyes are on the outside of, as Grim checks", true).alias("StrictDirection").on(PAGE_PLACE)
    val mineIgnore =
        bool("Mine Ignore", "Score blasts as if a block nearly mined out were already gone", true).alias("MineIgnore").on(PAGE_PLACE)
    val mineAlways =
        bool(
            "Mine Always",
            "While a block by a target is nearly mined out, take a hit of any size, not only one of 5 or more: it lands " +
                "the moment their cover goes",
            false,
        ).on(PAGE_PLACE) { mineIgnore.value }
    val limit = bool("Limit", "Check again right before the click that nothing, a crystal included, stands in the spot", false).on(PAGE_PLACE)
    val lowerHitBox = bool("Lower Hitbox", "Only the lower block of a crystal's space has to be clear of entities", false).alias("LowerHitBox").on(PAGE_PLACE)
    val hitboxFix =
        bool("Hitbox Fix", "Count other players a hair wider unless they stand against a wall, as the server rounds their position", false).alias("HBFix")
            .on(PAGE_PLACE)
    val smartTrace = bool("Smart Trace", "Reach past the wall range whenever the click itself is clear", true).alias("SmartTrace").on(PAGE_PLACE)
    val basePlace = bool("Base Place", "When no base is in reach, put obsidian where a crystal would go", false).alias("BasePlace").on(PAGE_PLACE)
    val air = bool("Air", "Also put the base in mid-air with nothing to place it against", false).on(PAGE_PLACE) { basePlace.value }
    val digFloor =
        bool(
            "Dig Floor",
            "On plain ground, break the floor block beside the target and put the base in it, level with their feet: about three " +
                "times what a base by their legs does. Only a block the best tool at hand breaks within half a second",
            true,
        ).on(PAGE_PLACE) { basePlace.value }
    val cev =
        bool(
            "Cev Break",
            "Against a target in a hole AutoCity can't open, with their head open: walled in bedrock, sitting in lava, or " +
                "with nothing under their surround for a crystal. Obsidian on their head, a crystal on it, and SpeedMine " +
                "(Packet) mines the obsidian out from under it, so the crystal goes off with nothing in between. Again and again",
            false,
        ).alias("CevBreak").on(PAGE_PLACE)

    val breakCrystals = bool("Break", "Break crystals", true).on(PAGE_BREAK)
    val hitDelay = int("Hit Delay", "Ms between breaks", 0, 0, 500).alias("HitDelay").on(PAGE_BREAK)
    val hitFactor =
        int(
            "Hit Factor",
            "Also hit the IDs past the one found, one for each crystal still on its way. These are guesses, and hitting a " +
                "dropped item gets you kicked: 1 hits only the one, and is the safe choice",
            1,
            1,
            6,
        ).alias("HitFactor")
            .on(PAGE_BREAK)
    val breakReach =
        enum(
            "Break Reach",
            listOf("Grim", "Fixed"),
            BREAK_REACH_GRIM,
            "Grim hits every crystal whose hitbox comes within your attack reach, 3 blocks from your eyes in survival, as the " +
                "server and Grim measure a hit, and none past it; Reach doesn't widen it. Fixed searches out to Break Range " +
                "instead",
        ).on(PAGE_BREAK)
    val breakRange =
        float(
            "Break Range",
            "How far out crystals are searched for, from your eyes to the crystal. Grim allows a hit 3 blocks along your look " +
                "to the crystal's hitbox, which comes about a block nearer than the crystal; with Raytrace Attacks and Break " +
                "Rotate on, hits keep to that",
            4.5f,
            1f,
            6f,
        ).alias("BreakRange").on(PAGE_BREAK) { !grimReach }
    val breakWallRange =
        float(
            "Break Wall Range",
            "How far a crystal you cannot see may be, from your eyes to the crystal. Grim doesn't check walls, only that " +
                "3-block reach, so this can match Break Range on Grim; with Break Reach on Grim, 6 leaves it all to that " +
                "reach. 0 on 6b6t and under NoCheatPlus, which refuse it",
            3.5f,
            0f,
            6f,
        )
            .alias("BreakWallRange")
            .on(PAGE_BREAK)
    val minBreakDamage = float("Min Break Damage", "Least damage popping a standing crystal must deal", 2f, 0f, 20f).alias("MinBreakDamage").on(PAGE_BREAK)
    val maxSelfHit = float("Max Self Hit", "Most damage popping a crystal may do to you", 8f, 0f, 20f).alias("MaxSelfHit").on(PAGE_BREAK)
    val antiSuicide = bool("Anti Suicide", "Never place or break what would kill you", true).alias("AntiSuicide").on(PAGE_BREAK)
    val balance =
        bool("Balance", "Only pop a crystal that does more to them than to you; kills excepted", true).on(PAGE_BREAK)
    val resync = bool("Resync", "Pause breaking for half a second after hitting one crystal five times without it going", true).on(PAGE_BREAK)
    val inhibit = bool("Inhibit", "Stop drawing a crystal you have hit once a ping has passed, while the server takes it away", true).on(PAGE_BREAK)
    val instant =
        enum(
            "Instant",
            listOf("None", "Normal", "Strict"),
            1,
            "Break a crystal the moment the server shows it, not at the next tick. Strict skips the spot just broken",
        ).on(PAGE_BREAK)
    val await = bool("Await", "While Instant waits on a crystal, hold the tick break back for a ping", false).on(PAGE_BREAK)
    val ticksExisted = int("Ticks Existed", "Leave a crystal alone until it has existed this many ticks", 0, 0, 20).alias("TicksExisted").on(PAGE_BREAK)
    val weakness =
        enum("Weakness", listOf("None", "Normal", "Silent"), 2, "Under Weakness, hold a weapon for the hit so it still counts")
            .on(PAGE_BREAK)
    val rotate = bool("Rotate", "Turn to what is acted on", true).on(PAGE_BREAK)
    val placeRotate = bool("Place Rotate", "Rotate for placements", true).alias("PlaceRotate").on(PAGE_BREAK) { rotate.value }
    val breakRotate = bool("Break Rotate", "Rotate for breaks", true).alias("BreakRotate").on(PAGE_BREAK) { rotate.value }

    val facePlace =
        bool("Face Place", "Take a hit of any size on a target who is low, in thin armour, or stepping into a nether portal", true)
            .alias("FacePlace")
            .on(PAGE_TARGET)
    val facePlaceHealth = float("Face Place Health", "Face place at or under this health", 8f, 0f, 36f).alias("FacePlaceHealth").on(PAGE_TARGET) { facePlace.value }
    val facePlaceArmor = int("Face Place Armor", "Face place when a piece of armour is at or under this much durability, in percent. 0 turns it off", 20, 0, 100).alias("FacePlaceArmor")
        .on(PAGE_TARGET) { facePlace.value }
    val shieldBreaker =
        bool("Shield Breaker", "Face place a target holding up a shield: take any hit that gets round it", false)
            .on(PAGE_TARGET) { facePlace.value }
    val damageSync =
        bool("Damage Sync", "A hit under Min Place Damage and 5 waits half a second after the last one, longer when the server lags", true).alias("DamageSync")
            .on(PAGE_TARGET)
    val extrapolation = bool("Extrapolation", "Score blasts against where the target is expected to be", true).on(PAGE_TARGET)
    val extraTicks = int("Extra Ticks", "How many ticks ahead", 2, 1, 10).alias("ExtraTicks").on(PAGE_TARGET) { extrapolation.value }
    val drawPath = bool("Draw Path", "Trace the target's predicted path", false).alias("DrawPath").on(PAGE_TARGET) { extrapolation.value }
    val targetRange = float("Target Range", "How far out targets are taken", 12f, 4f, 20f).alias("TargetRange").on(PAGE_TARGET)
    val crystalRange = float("Crystal Range", "A target must be within this of the crystal; a kill ignores it", 12f, 2f, 20f).alias("CrystalRange").on(PAGE_TARGET)
    val antiFriendKill = bool("Anti Friend Kill", "Never place or break what would kill a friend", true).alias("AntiFriendKill").on(PAGE_TARGET)
    val forceSuicide = bool("Force Suicide", "Target yourself and drop every self-damage limit. Switches itself off on death", false).alias("ForceSuicide").on(PAGE_TARGET)
    val noArmor =
        bool("No Armor", "While Force Suicide is on, throw off your armour a piece a tick, all but what Curse of Binding holds", false)
            .on(PAGE_TARGET) { forceSuicide.value }
    val ignoreNakeds =
        bool("Ignore Nakeds", "Ignore players wearing no armour, unless they hold crystals and so are still in the fight", false)
            .alias("IgnoreNakeds")
            .on(PAGE_TARGET)
    val bosses = bool("Bosses", "Also fight the Ender Dragon, the Wither and the Warden", false).on(PAGE_TARGET)
    val antiQuiver =
        bool(
            "Anti Quiver",
            "When an arrow drops onto a target, the way Quiver shoots one at its own player, take any hit at Damage " +
                "Sync's pace: the blast throws the arrow off before its effect lands",
            false,
        ).alias("AntiQuiver")
            .on(PAGE_TARGET)
    val assumeBestArmor =
        bool("Assume Best Armor", "Score blasts as if every target wore maxed netherite, whatever they wear", false).alias("AssumeBestArmor").on(PAGE_TARGET)
    val assumeInvincibility = bool("Assume Invincibility", "Leave a player alone for a while after they join, as they cannot be hurt yet", true).alias("AssumeInvincibility").on(PAGE_TARGET)
    val self =
        bool("Self", "For as long as the timeout after you join, skip nobody and ignore your own damage, as you cannot be hurt yet", false)
            .on(PAGE_TARGET) { assumeInvincibility.value }
    val timeout = float("Invincibility Timeout", "Seconds a new player is assumed invincible", 3f, 0f, 10f).alias("InvincTimeout").on(PAGE_TARGET) { assumeInvincibility.value }

    val pauseMining = bool("Mining", "Pause while you are mining", true).on(PAGE_PAUSE)
    val pauseEating = bool("Eating", "Pause while you are using an item", true).on(PAGE_PAUSE)
    val pauseMending = bool("Mending", "Pause while AutoXP throws experience bottles to mend your gear", false).on(PAGE_PAUSE)
    val pauseHealth = float("Health", "Pause at or under this health. 0 turns it off", 6f, 0f, 20f).on(PAGE_PAUSE)

    val autoSwap =
        enum("Auto Swap", listOf("None", "Normal", "Silent"), 2, "Normal moves your hotbar to the crystals, Silent swaps for the click and back").alias("AutoSwap")
            .on(PAGE_SWAP)
    val silent =
        enum(
            "Silent",
            listOf("Normal", "Alternative"),
            0,
            "Normal changes the held slot for the click. Alternative clicks the crystals in from anywhere in your inventory, and back",
        ).on(PAGE_SWAP) { autoSwap.value == SWAP_SILENT }
    val clickPolicy =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you move. Pause lets go of movement for a tick; Wait clicks once you stop; " +
                "Off clicks anyway. Until a click can go out, crystals in the hotbar are swapped as Normal",
        ).on(PAGE_SWAP) { autoSwap.value == SWAP_SILENT && silent.value == SILENT_ALTERNATIVE }
    val swapBack = bool("Swap Back", "Go back to the slot you held when there is nothing left to do", true).alias("SwapBack").on(PAGE_SWAP) { autoSwap.value == SWAP_NORMAL }
    val strictTiming = bool("Strict Timing", "One action a tick after a swap", false).alias("StrictTiming").on(PAGE_SWAP)
    val swapDelay = int("Swap Delay", "Ticks between Normal swaps", 0, 0, 10).alias("SwapDelay").on(PAGE_SWAP) { autoSwap.value == SWAP_NORMAL }
    val swapPenalty = int("Swap Penalty", "Ticks to wait after the held slot changes before acting", 0, 0, 10).alias("SwapPenalty").on(PAGE_SWAP)

    val draw = bool("Draw", "Highlight where crystals go", true).on(PAGE_RENDER)
    val fillColor = color("Fill", default = ModColor(119, 68, 255, 60)).on(PAGE_RENDER) { draw.value }
    val outlineColor = color("Outline", default = ModColor(119, 68, 255, 255)).on(PAGE_RENDER) { draw.value }
    val lineWidth = float("Line Width", "Outline width", 1.5f, 0.5f, 5f).alias("LineWidth").on(PAGE_RENDER) { draw.value }
    val fade = bool("Fade", "Fade a highlight out after it is placed", true).on(PAGE_RENDER) { draw.value }
    val fadeTime = float("Fade Time", "Seconds a highlight lasts", 0.6f, 0.1f, 3f).alias("FadeTime").on(PAGE_RENDER) { draw.value && fade.value }
    val showDamage = bool("Show Damage", "Write the damage each highlight deals its target inside it", true).alias("ShowDamage").on(PAGE_RENDER) { draw.value }
    val textScale = float("Text Scale", "Size of the damage text", 1.5f, 0.5f, 3f).alias("TextScale").on(PAGE_RENDER) { draw.value && showDamage.value }
    val textColor = color("Text Color", default = ModColor(255, 255, 255, 255)).alias("TextColor").on(PAGE_RENDER) { draw.value && showDamage.value }

    /** Break Reach on Grim: a crystal is in reach when the server and Grim would take the hit, whatever Break Range says. */
    val grimReach: Boolean get() = breakReach.value == BREAK_REACH_GRIM

    private fun <S : Setting<*>> S.on(
        section: String,
        extra: () -> Boolean = { true },
    ): S = visibleWhen { page.current == section && extra() }

    companion object {
        private const val PAGE_PLACE = "Place"
        private const val PAGE_BREAK = "Break"
        private const val PAGE_TARGET = "Target"
        private const val PAGE_PAUSE = "Pause"
        private const val PAGE_SWAP = "Swap"
        private const val PAGE_RENDER = "Render"
        private val PAGES = listOf(PAGE_PLACE, PAGE_BREAK, PAGE_TARGET, PAGE_PAUSE, PAGE_SWAP, PAGE_RENDER)

        private const val BREAK_REACH_GRIM = 0

        const val SWAP_NORMAL = 1
        const val SWAP_SILENT = 2
        const val SILENT_ALTERNATIVE = 1
    }
}
