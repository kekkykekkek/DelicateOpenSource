package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.material.FluidIds
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.shapes.VoxelShape

/** Keeps you on top of water. */
class Jesus :
    Module(
        name = "Jesus",
        description = "Walk on water: swim at the surface (Grim-safe) or stand on it (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val mode = enum("Mode", listOf("Swim", "Solid"), 0, "Swim holds jump in water (Grim-safe); Solid stands on still fluid (not Grim)")
    private val lava = bool("Lava", "Also in lava", false)
    private val strict =
        bool("Strict", "Dip a little under the surface every other tick, as a swimmer would (NoCheatPlus)", false).visibleWhen { mode.value == 1 }
    private val powderSnow = bool("Powder Snow", "Walk on powder snow without leather boots (not Grim)", false)

    private var dipped = false

    override fun onEnable() {
        dipped = false
        onEvent<MovementInputEvent> { event ->
            dipped = !dipped
            if (mode.value != 0 || event.sneak) return@onEvent
            val player = mc.player ?: return@onEvent
            if ((player.isInWater || (lava.value && player.isInLava)) && !player.isPassenger()) event.jump = true
        }
    }

    /** Solid mode's answer to `LivingEntity.canStandOnFluid` for the local player. */
    fun standsOn(fluid: FluidState): Boolean {
        if (!enabled || mode.value != 1) return false
        val player = mc.player ?: return false
        if (player.isShiftKeyDown || player.isFallFlying) return false
        return fluid.`is`(FluidIds.WATER) || (lava.value && fluid.`is`(FluidIds.LAVA))
    }

    /** The floor a fluid becomes: just under the surface, so standing on water still counts as in it (no fall damage, no fire). */
    val floorShape: VoxelShape get() = if (strict.value && dipped) DIPPED else FLOOR

    /** Powder Snow's answer to `PowderSnowBlock.canEntityWalkOnPowderSnow` for the local player. */
    fun walksOnPowderSnow(): Boolean = enabled && powderSnow.value && mc.player?.isShiftKeyDown != true

    private companion object {
        val FLOOR: VoxelShape = Block.column(16.0, 0.0, 14.0)
        val DIPPED: VoxelShape = Block.column(16.0, 0.0, 12.0)
    }
}
