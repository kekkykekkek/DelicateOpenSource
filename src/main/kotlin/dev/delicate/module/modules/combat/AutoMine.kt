package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ActionScheduler
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB

/** Hands SpeedMine the roof of a trap you are in, and ender chests to farm for obsidian. */
class AutoMine :
    Module(
        name = "AutoMine",
        description = "Mines you out of traps, opens enemies up, and farms obsidian from ender chests. Needs SpeedMine in Packet mode",
        category = Category.COMBAT,
    ) {
    private val enemyRange = float("Enemy Range", "How close an enemy counts as a fight", 8f, 2f, 16f)
    private val ignoreNaked = bool("Ignore Naked", "An enemy wearing no armour does not count as a fight", false)
    private val untrap = bool("Untrap", "Mine the block over your head when an enemy has walled and roofed you in", true)
    private val crawlEscape =
        bool(
            "Crawl Escape",
            "When a block over you forces you to crawl, mine it so you can stand, in a fight or out of one",
            true,
        )
    private val down =
        bool(
            "Down",
            "Crawl Escape mines the block under you instead, when that drops you into a hole: a floor below it and " +
                "blast-proof blocks around it, with the block that held you down for a roof",
            true,
        ).visibleWhen { crawlEscape.value }
    private val tryCrawl =
        bool(
            "Try Crawl",
            "In a fight, stay flat under cover: burrowed with a blast-proof block over your head, mine the burrow so you " +
                "drop into a crawl beneath it, and hold Crawl Escape back until the fight is over",
            false,
        )
    private val face =
        bool("Face", "Mine a block your head is stuck in, as after being pushed into one. Off while you phase on purpose", false)
    private val head =
        bool(
            "Head",
            "In a fight, mine the block at the enemy's head height nearest you, or their roof, so crystals and anchors reach them",
            false,
        )
    private val inCrawl =
        bool("In Crawl", "Also mine the block holding a crawling enemy down, so they stand up into reach", false).visibleWhen { head.value }
    private val enemyChests =
        bool("Enemy EChests", "In a fight, mine ender chests in reach: enemies wall and roof themselves in with them", false)
    private val farm = bool("EChest Farm", "Place ender chests beside you and mine them for obsidian", false)
    private val obsidian = int("Obsidian", "Stop farming once you carry this much obsidian", 64, 8, 576).visibleWhen { farm.value }
    private val pauseInCombat =
        bool("Pause In Combat", "Hold off farming while an enemy is within Enemy Range", true).visibleWhen { farm.value }

    /** The ender chest we placed and are mining, or the cell it goes back into. */
    private var chest: BlockPos? = null
    private var lastCell: BlockPos? = null
    private var minedTick = Int.MIN_VALUE / 2
    private var warned: String? = null

    override fun onEnable() {
        chest = null
        lastCell = null
        warned = null
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        ActionScheduler.cancel(this)
        chest = null
    }

    private fun tick(
        player: LocalPlayer,
        level: Level,
    ) {
        val speedMine = ModuleManager.get<SpeedMine>()
        if (speedMine == null || !speedMine.acceptsRequests()) return warn("AutoMine needs SpeedMine on, in Packet mode")

        val enemy =
            TargetManager.query(TargetManager.Filter(range = enemyRange.value, players = true, fakePlayers = true, ignoreNaked = ignoreNaked.value))
        val stayLow = tryCrawl.value && enemy != null
        if (stayLow && dropToCrawl(player, level, speedMine)) return
        if (crawlEscape.value && !stayLow && escapeCrawl(player, level, speedMine)) return
        if (face.value && freeFace(player, level, speedMine)) return
        if (untrap.value && enemy != null && untrapRoof(player, level, speedMine)) return
        if (enemyChests.value && enemy != null && mineEnemyChest(player, level, speedMine)) return
        if (head.value && enemy is Player && openHead(player, level, enemy, speedMine)) return
        if (farm.value && !(pauseInCombat.value && enemy != null)) farm(player, level, speedMine)
    }

    /** Crawling on dry land means the block at head height won't let you stand: that block. */
    private fun escapeCrawl(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ): Boolean {
        if (player.pose != Pose.SWIMMING || player.isInWater || player.isFallFlying) return false
        val above = BlockPos.containing(player.x, player.y + CRAWL_HEAD, player.z)
        if (!solid(level, above)) return false
        if (down.value) safeDrop(player, level)?.let { if (speedMine.request(it)) return true }
        if (!player.isWithinBlockInteractionRange(above, 0.0)) return false
        return speedMine.request(above)
    }

    /**
     * Down: mines the block under a crawler when that drops them into a hole they can stand in. The block that held
     * them down becomes its roof.
     */
    private fun safeDrop(
        player: LocalPlayer,
        level: Level,
    ): BlockPos? {
        val box = player.boundingBox.deflate(FOOT_INSET, 0.0, FOOT_INSET)
        // Over two cells, the floor under the other one still holds you up.
        if (Mth.floor(box.minX) != Mth.floor(box.maxX) || Mth.floor(box.minZ) != Mth.floor(box.maxZ)) return null
        val below = BlockPos.containing(player.x, player.y - FOOT_INSET, player.z)
        if (!solid(level, below) || !BlockBreaker.isBreakable(level.getBlockState(below), level, below)) return null
        if (!player.isWithinBlockInteractionRange(below, 0.0) || !solid(level, below.below())) return null
        if (Direction.Plane.HORIZONTAL.any { !Holes.blastResistant(level.getBlockState(below.relative(it))) }) return null
        return below
    }

    /**
     * Try Crawl: burrowed with a blast-proof block at head height, the burrow goes and you drop into a crawl, where a
     * crystal beside you reaches less of you.
     */
    private fun dropToCrawl(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ): Boolean {
        if (player.pose == Pose.SWIMMING || player.isFallFlying || !player.onGround()) return false
        val feet = BlockPos.containing(player.x, player.y + FOOT_INSET, player.z)
        if (!solid(level, feet) || !BlockBreaker.isBreakable(level.getBlockState(feet), level, feet)) return false
        if (!Holes.blastResistant(level.getBlockState(feet.above()))) return false
        if (!player.isWithinBlockInteractionRange(feet, 0.0)) return false
        return speedMine.request(feet)
    }

    /** The block the eyes are inside, when it is solid: nothing else frees you from it. */
    private fun freeFace(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ): Boolean {
        if (player.pose == Pose.SWIMMING || player.isFallFlying) return false
        val eyes = BlockPos.containing(player.eyePosition)
        if (!solid(level, eyes) || !BlockBreaker.isBreakable(level.getBlockState(eyes), level, eyes)) return false
        val shape = level.getBlockState(eyes).getCollisionShape(level, eyes)
        if (!shape.bounds().move(eyes).intersects(player.boundingBox)) return false
        if (!player.isWithinBlockInteractionRange(eyes, 0.0)) return false
        return speedMine.request(eyes)
    }

    /** The nearest ender chest in reach, but never our own farm's. */
    private fun mineEnemyChest(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ): Boolean {
        val reach = player.blockInteractionRange()
        val target =
            BlockPos
                .betweenClosedStream(AABB(player.eyePosition, player.eyePosition).inflate(reach))
                .filter { level.getBlockState(it).`is`(Blocks.ENDER_CHEST) && it != chest && it != lastCell }
                .filter { player.isWithinBlockInteractionRange(it, 0.0) }
                .map { it.immutable() }
                .toList()
                .minByOrNull { it.distToCenterSqr(player.x, player.eyeY, player.z) } ?: return false
        return speedMine.request(target)
    }

    /**
     * Their head-height ring, nearest side first, then the roof. A burrowed enemy is AutoCity's to handle, and a
     * crawling one In Crawl's.
     */
    private fun openHead(
        player: LocalPlayer,
        level: Level,
        enemy: Player,
        speedMine: SpeedMine,
    ): Boolean {
        if (enemy.pose == Pose.SWIMMING) return inCrawl.value && openCrawlRoof(player, level, enemy, speedMine)
        val feet = enemy.blockPosition()
        if (solid(level, feet)) return false
        val headPos = feet.above()
        val candidates =
            Direction.Plane.HORIZONTAL
                .map { headPos.relative(it) }
                .sortedBy { it.distToCenterSqr(player.x, player.eyeY, player.z) } + headPos.above()
        val target =
            candidates.firstOrNull {
                solid(level, it) && BlockBreaker.isBreakable(level.getBlockState(it), level, it) && player.isWithinBlockInteractionRange(it, 0.0)
            } ?: return false
        return speedMine.request(target)
    }

    /** In Crawl: the block holding a crawling enemy down. Mined, they stand up, head and all, into reach of crystals. */
    private fun openCrawlRoof(
        player: LocalPlayer,
        level: Level,
        enemy: Player,
        speedMine: SpeedMine,
    ): Boolean {
        if (enemy.isInWater || enemy.isFallFlying) return false
        val roof = BlockPos.containing(enemy.x, enemy.y + CRAWL_HEAD, enemy.z)
        if (!solid(level, roof) || !BlockBreaker.isBreakable(level.getBlockState(roof), level, roof)) return false
        if (!player.isWithinBlockInteractionRange(roof, 0.0)) return false
        return speedMine.request(roof)
    }

    /** Walled in at head height with a roof: the roof is the one block that frees you. */
    private fun untrapRoof(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ): Boolean {
        if (ModuleManager.get<SelfTrap>()?.enabled == true) return false
        val head = player.blockPosition().above()
        val roof = head.above()
        if (!solid(level, roof)) return false
        if (Direction.Plane.HORIZONTAL.any { !solid(level, head.relative(it)) }) return false
        if (!player.isWithinBlockInteractionRange(roof, 0.0)) return false
        return speedMine.request(roof)
    }

    private fun farm(
        player: LocalPlayer,
        level: Level,
        speedMine: SpeedMine,
    ) {
        if (carried(player) >= obsidian.value) {
            chest = null
            return
        }
        if (ActionScheduler.hasPending(this)) return

        chest?.let { placed ->
            val state = level.getBlockState(placed)
            if (state.`is`(Blocks.ENDER_CHEST) && player.isWithinBlockInteractionRange(placed, 0.0)) {
                speedMine.request(placed)
                return
            }
            if (BlockPlacer.awaitingServer(placed) || speedMine.isMining(placed)) return
            chest = null
            minedTick = player.tickCount
        }
        // A chest put back on its own drops shoves them out of pickup reach.
        if (player.tickCount - minedTick < PICKUP_WAIT_TICKS && dropsAt(level, lastCell)) return

        val slot = InventoryManager.findHotbarSlot(Items.ENDER_CHEST)
        if (slot == -1) return warn("AutoMine: no ender chests in the hotbar")
        if (silkTouchTool(player)) return warn("AutoMine: your best pickaxe has Silk Touch, so ender chests would drop as chests")

        val cell = spot(level, player) ?: return
        val placement = BlockPlacer.resolve(level, player, cell) ?: return
        warned = null
        chest = cell
        lastCell = cell
        BlockPlacer.submit(
            owner = this,
            target = placement,
            mode = PlaceMode.STRICT,
            priority = CombatPriority.UTILITY,
            silentSlot = slot,
        )
    }

    /** A free cell beside the feet with a floor under it; the last one first, so SpeedMine can rebreak it. */
    private fun spot(
        level: Level,
        player: LocalPlayer,
    ): BlockPos? {
        lastCell?.let { if (usable(level, player, it)) return it }
        val feet = player.blockPosition()
        return Direction.Plane.HORIZONTAL
            .map { feet.relative(it) }
            .filter { usable(level, player, it) }
            .minByOrNull { it.distToCenterSqr(player.x, player.eyeY, player.z) }
    }

    private fun usable(
        level: Level,
        player: LocalPlayer,
        cell: BlockPos,
    ): Boolean = BlockPlacer.canOccupy(level, cell) && solid(level, cell.below()) && player.isWithinBlockInteractionRange(cell, 0.0)

    private fun solid(
        level: Level,
        pos: BlockPos,
    ): Boolean = !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty

    private fun dropsAt(
        level: Level,
        cell: BlockPos?,
    ): Boolean {
        if (cell == null) return false
        return level.getEntitiesOfClass(ItemEntity::class.java, AABB(cell).inflate(DROP_RADIUS)).any { it.item.`is`(Items.OBSIDIAN) }
    }

    private fun carried(player: LocalPlayer): Int {
        val inventory = player.inventory
        var count = if (player.offhandItem.`is`(Items.OBSIDIAN)) player.offhandItem.count else 0
        for (i in 0 until MAIN_SLOTS) {
            val stack = inventory.getItem(i)
            if (stack.`is`(Items.OBSIDIAN)) count += stack.count
        }
        return count
    }

    private fun silkTouchTool(player: LocalPlayer): Boolean {
        val slot = InventoryManager.findBestToolSlot(Blocks.ENDER_CHEST.defaultBlockState())
        val stack: ItemStack = if (slot == -1) player.mainHandItem else player.inventory.getItem(slot)
        return stack.enchantments.keySet().any { it.`is`(Enchantments.SILK_TOUCH) }
    }

    private fun warn(message: String) {
        if (warned == message) return
        warned = message
        CommandManager.chat("§c$message")
    }

    private companion object {
        const val MAIN_SLOTS = 36

        /** A block's height above a crawler's feet: the cell a standing head would need. */
        const val CRAWL_HEAD = 1.0

        /** Keeps a box off cells it only brushes. */
        const val FOOT_INSET = 0.05
        const val PICKUP_WAIT_TICKS = 30
        const val DROP_RADIUS = 0.5
    }
}
