package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockBreaker
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

/** Removes item-use, sneak and block slowdowns. */
class NoSlow :
    Module(
        name = "NoSlow",
        description = "Prevents slowdown from items, sneaking and slowing blocks",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf("Grim", "Grim Mine", "Vanilla"),
            0,
            "Grim lifts the slowdown every other tick, which Grim's NoSlow check never flags and " +
                "keeps the item working; Grim Mine sends a mining abort each tick to override Grim's item-use check, " +
                "lifting every tick — more consistent but fragile to Grim updates that change how mining state " +
                "affects item-use checks; both stand down while the AntiCheat module's NoCheatPlus is on. " +
                "Vanilla lifts it every tick",
        )

    val items = bool("Items", "Lift the slowdown of eating, drinking, blocking and drawing", true)

    val sneak = bool("Sneak", "Lift the sneaking slowdown. Grim simulates this exactly, so it flags there", false)

    val crawl =
        bool("Crawl", "Lift the crawling slowdown only, keeping the sneaking one. Grim simulates this exactly, so it flags there", false)

    private val webs = bool("Webs", "Walk through cobwebs at full speed. Grim simulates every block slowdown below, so they flag there", false)
    private val grimWebs =
        bool(
            "Grim Webs",
            "Each tick you move through webs, report them as broken first, so Grim simulates the move without them; the " +
                "server refuses the break and puts them back. Two packets a web",
            false,
        ).visibleWhen { webs.value }
    private val berryBush = bool("Berry Bush", "Walk through sweet berry bushes at full speed", false)
    private val powderSnow = bool("Powder Snow", "Move through powder snow at full speed", false)
    private val soulSand = bool("Soul Sand", "Walk on soul sand at full speed", false)
    private val honey = bool("Honey", "Walk on honey blocks at full speed", false)
    val slime = bool("Slime", "Walk on slime blocks at full speed", false)
    private val ice = bool("Ice", "Walk on ice with ordinary grip instead of sliding. Grim simulates the slide, so this flags there", false)
    private val noBounce =
        bool("No Bounce", "Land on slime and beds without bouncing. Grim simulates the bounce, so this flags there", false)

    override fun onEnable() {
        // Tick start, before the movement packet that Grim checks against its own copy of the world.
        onEvent<PreTickEvent> { event ->
            if (!webs.value || !grimWebs.value) return@onEvent
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            // The server treats a click on another block as the end of a dig in progress: never interrupt one.
            if (event.mc.gameMode?.isDestroying == true || CombatCoordinator.ownDigActive()) return@onEvent
            if (moving(player)) reportWebs(player, level)
        }

        // Grim Mine: an abort-dig each tick the player uses an item, so Grim's mining state overrides its item-use slowdown check.
        onEvent<PreTickEvent> { event ->
            if (mode.current != GRIM_MINE || !items.value) return@onEvent
            if (AntiCheatConfig.ncp) return@onEvent
            val player = event.mc.player ?: return@onEvent
            if (!player.isUsingItem) return@onEvent
            if (event.mc.gameMode?.isDestroying == true || CombatCoordinator.ownDigActive()) return@onEvent
            if (!PacketLedger.canSend(PacketLedger.Category.ACTION)) return@onEvent
            val pos = BlockPos.containing(player.x, player.y - 1.0, player.z)
            player.connection.send(
                ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN),
            )
        }
    }

    private fun moving(player: LocalPlayer): Boolean {
        val keys = player.input.keyPresses
        return keys.forward() || keys.backward() || keys.left() || keys.right() || keys.jump() || keys.shift()
    }

    private fun reportWebs(
        player: LocalPlayer,
        level: Level,
    ) {
        // Where the move ends up too, so a web walked into this tick is already gone in Grim's world.
        val box = player.boundingBox.expandTowards(player.deltaMovement)
        for (pos in BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            if (!level.getBlockState(pos).`is`(Blocks.COBWEB)) continue
            if (!PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return
            val web = pos.immutable()
            // An abort on DOWN first, so no dig of ours is left running against another face (Grim `PositionBreakB`).
            player.connection.send(ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, web, Direction.DOWN))
            player.connection.send(ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, web, BlockBreaker.bestFace(level, player, web)))
        }
    }

    /** Queried by the `itemUseSpeedMultiplier` hook each physics tick. */
    fun liftsItemSlow(player: LocalPlayer): Boolean {
        if (!items.value) return false

        if (mode.current == "Vanilla") return true
        // Grim Mine: the mining abort handles the bypass, so lift every tick.
        if (mode.current == GRIM_MINE) return !AntiCheatConfig.ncp
        // Grim: never two un-slowed ticks in a row.
        return !AntiCheatConfig.ncp && (player.tickCount and 1) == 0
    }

    /** Whether the stuck-in-block slowdown of [state] is lifted. */
    fun liftsStuck(state: BlockState): Boolean {
        if (!enabled) return false
        return when {
            state.`is`(Blocks.COBWEB) -> webs.value
            state.`is`(Blocks.SWEET_BERRY_BUSH) -> berryBush.value
            state.`is`(Blocks.POWDER_SNOW) -> powderSnow.value
            else -> false
        }
    }

    /** Ice: the grip a block gives the local player, or its own when not lifted. */
    fun frictionFor(block: Block): Float {
        if (!enabled || !ice.value) return block.friction
        return if (block == Blocks.ICE || block == Blocks.PACKED_ICE || block == Blocks.BLUE_ICE || block == Blocks.FROSTED_ICE) GROUND_FRICTION else block.friction
    }

    /** Whether the local player's landing bounce is taken away. */
    fun liftsBounce(): Boolean = enabled && noBounce.value

    /** Whether the slow walk of crouching or crawling is lifted for [player] this tick. */
    fun liftsMovingSlowly(player: LocalPlayer): Boolean {
        if (!enabled) return false
        if (sneak.value) return true
        return crawl.value && player.isVisuallyCrawling && !player.isCrouching
    }

    /** Whether a block speed factor from [state] is lifted. */
    fun liftsSpeedFactor(state: BlockState): Boolean {
        if (!enabled) return false
        return when {
            state.`is`(Blocks.SOUL_SAND) -> soulSand.value
            state.`is`(Blocks.HONEY_BLOCK) -> honey.value
            else -> false
        }
    }

    private companion object {
        /** What ordinary ground gives. */
        const val GROUND_FRICTION = 0.6f

        /** Mode name: mining-action bypass. */
        const val GRIM_MINE = "Grim Mine"
    }
}
