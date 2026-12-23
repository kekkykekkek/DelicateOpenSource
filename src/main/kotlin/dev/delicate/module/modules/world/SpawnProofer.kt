package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.NaturalSpawner
import net.minecraft.world.phys.Vec3

/** Covers the floor mobs could spawn on around you with slabs, buttons, plates or carpet. */
class SpawnProofer :
    Module(
        name = "SpawnProofer",
        description = "Puts slabs, buttons, pressure plates or carpet on the dark floor around you so nothing spawns there",
        category = Category.WORLD,
    ) {
    private val slabs = bool("Slabs", "Use slabs, always as bottom slabs", true)
    private val buttons = bool("Buttons", "Use buttons", true)
    private val plates = bool("Plates", "Use pressure plates", false)
    private val carpets = bool("Carpets", "Use carpet", true)
    private val radius = int("Radius", "Blocks around you to cover", 4, 1, 6)
    private val night = bool("Night Spots", "Also cover open-sky floor that is only dangerous at night", true)
    private val delay = int("Delay", "Milliseconds between placements", 100, 0, 1000)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f)

    private val timer = Timer()

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            if (ActionScheduler.hasPending(this) || !timer.passed(delay.value.toLong())) return@onEvent

            val slot = coverSlot()
            val spot = if (slot >= 0) nearestSpot(level, player) else null
            if (spot == null) {
                RotationManager.withdraw(this)
                return@onEvent
            }

            // Always on top of the floor, so a slab goes in as a bottom slab and the floor stops counting.
            val target = PlacementTarget(spot, spot.below(), Direction.UP, Vec3(spot.x + 0.5, spot.y.toDouble(), spot.z + 0.5))
            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = rotationSpeed.value,
                silentSlot = slot,
                onPlaced = { timer.reset() },
            )
        }
    }

    override fun onReset(reason: ResetReason) = timer.reset()

    private fun coverSlot(): Int = InventoryManager.findHotbarSlot { stack: ItemStack -> covers(stack) }

    private fun covers(stack: ItemStack): Boolean {
        val block = (stack.item as? BlockItem)?.block ?: return false
        val state = block.defaultBlockState()
        return (slabs.value && state.`is`(BlockTags.SLABS)) ||
            (buttons.value && state.`is`(BlockTags.BUTTONS)) ||
            (plates.value && state.`is`(BlockTags.PRESSURE_PLATES)) ||
            (carpets.value && state.`is`(BlockTags.WOOL_CARPETS))
    }

    /** The nearest cell a zombie could spawn in, as LightOverlay judges it, that can be covered from here. */
    private fun nearestSpot(
        level: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val limit = level.dimensionType().monsterSpawnBlockLightLimit()
        val lightMatters = limit < FULL_LIGHT
        val origin = player.blockPosition()
        val r = radius.value
        var best: BlockPos? = null
        var bestDistance = Double.MAX_VALUE

        for (pos in BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
            val distance = player.eyePosition.distanceToSqr(Vec3.atCenterOf(pos))
            if (distance >= bestDistance) continue

            val state = level.getBlockState(pos)
            if (!NaturalSpawner.isValidEmptySpawnBlock(level, pos, state, state.fluidState, EntityTypes.ZOMBIE)) continue
            val above = pos.above()
            val head = level.getBlockState(above)
            if (!NaturalSpawner.isValidEmptySpawnBlock(level, above, head, head.fluidState, EntityTypes.ZOMBIE)) continue
            val floor = pos.below()
            if (!level.getBlockState(floor).isValidSpawn(level, floor, EntityTypes.ZOMBIE)) continue
            if (lightMatters && level.getBrightness(LightLayer.BLOCK, pos) > limit) continue
            if (!night.value && level.getBrightness(LightLayer.SKY, pos) > 0) continue

            if (!player.isWithinBlockInteractionRange(floor, 0.0) || player.eyeY < pos.y) continue
            if (!BlockPlacer.canOccupy(level, pos)) continue

            best = pos.immutable()
            bestDistance = distance
        }
        return best
    }

    private companion object {
        const val FULL_LIGHT = 15
        const val ROTATION_PRIORITY = 4
    }
}
