package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.Edges
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth

/** Keeps you from walking off edges, and into things that hurt. */
class SafeWalk :
    Module(
        name = "SafeWalk",
        description = "Stops you walking off edges or into lava, fire and cactus: sneaks or lets go of the keys, or clips on non-Grim servers",
        category = Category.MOVEMENT,
    ) {
    private val mode = enum("Mode", listOf("Sneak", "Clip"), 0, "Sneak presses sneak at the edge (Grim-safe); Clip stops you without sneaking (not Grim)")
    private val lead =
        float("Lead", "How far ahead to look for the edge, in ticks of motion", 1.5f, 1f, 3f)
            .visibleWhen { mode.value == 0 }
    private val drop = float("Drop", "Only stop at drops deeper than this", 0.6f, 0.6f, 3f)
    private val pauseJump = bool("Pause On Jump", "Let you jump off an edge on purpose", true)
    private val avoid = bool("Avoid Hazards", "Let go of the keys before you walk into a listed block (Grim-safe)", false)
    private val hazards =
        blocks(
            "Hazards",
            "Blocks you will not walk into",
            setOf(
                "minecraft:lava",
                "minecraft:fire",
                "minecraft:soul_fire",
                "minecraft:cactus",
                "minecraft:magma_block",
                "minecraft:sweet_berry_bush",
                "minecraft:wither_rose",
                "minecraft:campfire",
                "minecraft:soul_campfire",
                "minecraft:powder_snow",
            ),
        ).visibleWhen { avoid.value }

    private var jumping = false

    /** Clip mode's answer to vanilla's `isStayingOnGroundSurface`, read in `MixinPlayerEntity`. */
    fun clips(): Boolean = enabled && mode.value == 1 && !jumping

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            jumping = pauseJump.value && event.jump
            if (avoid.value && event.hasInput && hazardAhead(player, event)) {
                event.forward = 0f
                event.sideways = 0f
                event.sprint = false
                return@onEvent
            }
            if (mode.value != 0 || event.sneak || !event.hasInput || jumping) return@onEvent
            if (!player.onGround() || player.isPassenger() || player.abilities.flying) return@onEvent
            val (dx, dz) = Edges.nextStep(player, event.forward, event.sideways, lead.value.toDouble())
            if (Edges.wouldFall(player, dx, dz, drop.value.toDouble())) {
                event.sneak = true
                // Sprinting and sneaking do not mix; vanilla drops the sprint too.
                event.sprint = false
            }
        }
    }

    /** A listed block in the cells the walk is about to enter, not counting ones already touched. */
    private fun hazardAhead(
        player: LocalPlayer,
        event: MovementInputEvent,
    ): Boolean {
        if (player.isPassenger() || player.abilities.flying || player.isFallFlying) return false
        val (dirX, dirZ) = MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player)) ?: return false
        val reach = HAZARD_MARGIN + player.deltaMovement.horizontalDistance() * HAZARD_BRAKE_TICKS
        val here = player.boundingBox.inflate(TOUCH_MARGIN)
        val box = player.boundingBox.move(dirX * reach, 0.0, dirZ * reach)
        val level = player.level()
        val cursor = BlockPos.MutableBlockPos()
        for (x in Mth.floor(box.minX)..Mth.floor(box.maxX - EPSILON)) {
            for (z in Mth.floor(box.minZ)..Mth.floor(box.maxZ - EPSILON)) {
                for (y in Mth.floor(box.minY - FLOOR_DEPTH)..Mth.floor(box.maxY - EPSILON)) {
                    cursor.set(x, y, z)
                    if (here.intersects(x.toDouble(), y.toDouble(), z.toDouble(), x + 1.0, y + 1.0, z + 1.0)) continue
                    if (hazards.has(level.getBlockState(cursor).block)) return true
                }
            }
        }
        return false
    }

    private companion object {
        const val HAZARD_MARGIN = 0.3
        const val HAZARD_BRAKE_TICKS = 3.0
        const val TOUCH_MARGIN = 0.05
        const val FLOOR_DEPTH = 0.5
        const val EPSILON = 1.0e-7
    }
}
