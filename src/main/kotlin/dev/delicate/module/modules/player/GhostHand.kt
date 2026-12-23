package dev.delicate.module.modules.player

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.npc.villager.AbstractVillager
import net.minecraft.world.entity.projectile.ProjectileUtil
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.EndCrystalItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.EnderChestBlock
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/** Your right-click reaches the chest behind the block you look at, as long as it is within reach. */
class GhostHand :
    Module(
        name = "GhostHand",
        description = "Open chests and other containers through walls",
        category = Category.PLAYER,
    ) {
    private val containers =
        bool("Containers", "Chests, barrels, shulker boxes, ender chests, furnaces, hoppers and anything else with an inventory", true)
    private val workstations =
        bool("Workstations", "Crafting tables, anvils, enchanting tables, smithing tables, lecterns, beacons and other blocks that open a screen", true)
    private val extra = blocks("Extra Blocks", "Any other blocks to reach through walls, such as levers, buttons or doors")
    private val entities = bool("Entities", "Villagers, wandering traders and chest or hopper minecarts behind a wall", false)
    private val holdingBlocks =
        bool("While Holding Blocks", "Also reach through while you hold a block or a crystal, when the click would otherwise place it on the wall", false)
    private val render = bool("Render", "Outline what your right-click will open", true)
    private val shapeOverride =
        enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for this box, or the client's own").visibleWhen { render.value }
    private val renderColor = color("Color", default = ModColor(120, 220, 255, 200)).visibleWhen { render.value }

    /** The crosshair's own target while a click is aimed past it, put back when the click is done. */
    private var crosshair: HitResult? = null

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES || !render.value) return@onEvent
            val player = mc.player ?: return@onEvent
            val partialTicks = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            val box = outline(reach(player, partialTicks) ?: return@onEvent, partialTicks) ?: return@onEvent
            val color = renderColor.value
            event.ctx.draw { BoxStyle.draw(this, box, color.rgb, color.a / 255f, BoxStyle.shapeFor(shapeOverride.value)) }
        }
    }

    override fun onDisable() = restore()

    override fun onReset(reason: ResetReason) = restore()

    /** From `Minecraft.startUseItem` HEAD: the click goes to what lies behind the crosshair's block, if anything. */
    fun aim() {
        if (!enabled) return
        val player = mc.player ?: return
        val hit = reach(player, 1f) ?: return
        crosshair = mc.hitResult
        mc.hitResult = hit
    }

    /** From `Minecraft.startUseItem` RETURN: the crosshair shows its own target again. */
    fun restore() {
        val own = crosshair ?: return
        crosshair = null
        mc.hitResult = own
    }

    /** What a right-click reaches past the block under the crosshair, or null to leave the click to vanilla. */
    private fun reach(
        player: LocalPlayer,
        partialTicks: Float,
    ): HitResult? {
        val level = mc.level ?: return null
        if (mc.gui.screen() != null || player.isSpectator) return null

        val wall = mc.hitResult as? BlockHitResult ?: return null
        if (wall.type != HitResult.Type.BLOCK) return null

        // Sneaking with an item in hand places on the block, which here would be the chest behind the wall.
        if (player.isSecondaryUseActive) return null
        if (!holdingBlocks.value && (places(player.mainHandItem) || places(player.offhandItem))) return null

        // The block in front opens something of its own, so the click is meant for it.
        if (kindOf(level, wall.blockPos) != null) return null

        val eye = player.getEyePosition(partialTicks)
        val look = player.getViewVector(partialTicks)
        val block = blockBehind(level, wall.blockPos, eye, eye.add(look.scale(player.blockInteractionRange())))
        val entity = if (entities.value) entityBehind(player, wall, eye, look) else null

        if (block == null || entity == null) return block ?: entity
        return if (entity.location.distanceToSqr(eye) < block.location.distanceToSqr(eye)) entity else block
    }

    /** The first chosen block the look passes into beyond [wall], clicked where the look enters it. */
    private fun blockBehind(
        level: Level,
        wall: BlockPos,
        from: Vec3,
        to: Vec3,
    ): BlockHitResult? {
        val hit =
            BlockGetter.traverseBlocks<BlockHitResult, Level>(from, to, level, { world, cell ->
                if (cell == wall || !wanted(kindOf(world, cell))) return@traverseBlocks null
                val pos = cell.immutable()
                world.getBlockState(pos).getShape(world, pos).clip(from, to, pos)
            }, { BlockHitResult.miss(to, Direction.UP, BlockPos.containing(to)) })
        return hit.takeIf { it.type == HitResult.Type.BLOCK }
    }

    /** The nearest chosen entity on the look beyond [wall], within entity reach. */
    private fun entityBehind(
        player: LocalPlayer,
        wall: BlockHitResult,
        eye: Vec3,
        look: Vec3,
    ): EntityHitResult? {
        val range = player.entityInteractionRange()
        val reach = look.scale(range)
        val area = player.boundingBox.expandTowards(reach).inflate(1.0)
        val hit = ProjectileUtil.getEntityHitResult(player, eye, eye.add(reach), area, ::opens, range * range) ?: return null
        // Anything in front of the wall is the crosshair's to take.
        return hit.takeIf { it.location.distanceToSqr(eye) > wall.location.distanceToSqr(eye) }
    }

    private fun opens(entity: Entity): Boolean = !entity.isSpectator && entity.isPickable && (entity is AbstractVillager || entity is AbstractMinecartContainer)

    private fun places(stack: ItemStack): Boolean = stack.item is BlockItem || stack.item is EndCrystalItem

    private enum class Kind { CONTAINER, WORKSTATION, EXTRA }

    /** What a right-click on [pos] opens, or null for a block that opens nothing. */
    private fun kindOf(
        level: Level,
        pos: BlockPos,
    ): Kind? {
        val state = level.getBlockState(pos)
        return when {
            extra.has(state.block) -> Kind.EXTRA
            state.block is EnderChestBlock || level.getBlockEntity(pos) is BaseContainerBlockEntity -> Kind.CONTAINER
            state.getMenuProvider(level, pos) != null -> Kind.WORKSTATION
            else -> null
        }
    }

    private fun wanted(kind: Kind?): Boolean = when (kind) {
        Kind.CONTAINER -> containers.value
        Kind.WORKSTATION -> workstations.value
        Kind.EXTRA -> true
        null -> false
    }

    /** The box to draw around [hit]: the block's own shape, or the entity where it is this frame. */
    private fun outline(
        hit: HitResult,
        partialTicks: Float,
    ): AABB? {
        val level = mc.level ?: return null
        return when (hit) {
            is BlockHitResult -> {
                val shape = level.getBlockState(hit.blockPos).getShape(level, hit.blockPos)
                if (shape.isEmpty) AABB(hit.blockPos) else shape.bounds().move(hit.blockPos)
            }

            is EntityHitResult -> {
                val entity = hit.entity
                entity.boundingBox.move(
                    Mth.lerp(partialTicks.toDouble(), entity.xOld, entity.x) - entity.x,
                    Mth.lerp(partialTicks.toDouble(), entity.yOld, entity.y) - entity.y,
                    Mth.lerp(partialTicks.toDouble(), entity.zOld, entity.z) - entity.z,
                )
            }

            else -> null
        }
    }
}
