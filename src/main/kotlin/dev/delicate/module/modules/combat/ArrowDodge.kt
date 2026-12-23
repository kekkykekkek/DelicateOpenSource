package dev.delicate.module.modules.combat

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.movement.ElytraFly
import dev.delicate.util.entity.ProjectileThreat
import dev.delicate.util.player.MoveKeys
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

/** Steps out of the path of a projectile about to hit you, by movement keys alone so Grim sees an honest step. */
class ArrowDodge :
    Module(
        name = "ArrowDodge",
        description = "Sidesteps arrows and other projectiles about to hit you, using only your movement keys",
        category = Category.COMBAT,
    ) {
    private val allProjectiles =
        bool("All Projectiles", "Also dodge tridents, snowballs, eggs, pearls and thrown potions, not just arrows", false)
    private val ignoreOwn = bool("Ignore Own", "Leave projectiles you shot yourself alone", true)
    private val ignoreFriends = bool("Ignore Friends", "Leave projectiles your friends shot alone", true)
    private val lookAhead = int("Look Ahead", "Ticks of flight checked for a hit", 12, 3, 40)
    private val groundOnly = bool("Ground Only", "Only dodge with your feet on the ground", false)

    /** The way to step, as forward and sideways keys, and for how many more ticks. */
    private var forward = 0f
    private var sideways = 0f
    private var dodgeTicks = 0

    override fun onEnable() {
        dodgeTicks = 0
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            plan(player, level)
        }
        onEvent<MovementInputEvent> { event ->
            if (dodgeTicks <= 0) return@onEvent
            dodgeTicks--
            event.forward = forward
            event.sideways = sideways
        }
    }

    override fun onDisable() {
        dodgeTicks = 0
    }

    private fun plan(
        player: LocalPlayer,
        level: Level,
    ) {
        if (groundOnly.value && !player.onGround()) return
        if (player.isPassenger || player.isFallFlying) return
        // Between a chestplate flight's deploys the glide is closed but ElytraFly still flies it.
        if (ModuleManager.get<ElytraFly>()?.chestFlying(player) == true) return
        for (projectile in level.getEntitiesOfClass(Projectile::class.java, player.boundingBox.inflate(SCAN_RANGE))) {
            if (!ProjectileThreat.watched(player, projectile, allProjectiles.value, ignoreOwn.value, ignoreFriends.value)) continue
            val motion = projectile.deltaMovement
            if (motion.lengthSqr() < ProjectileThreat.MIN_SPEED_SQ) continue
            val path = ProjectileThreat.path(level, projectile, lookAhead.value)
            if (ProjectileThreat.hitTick(path, player.boundingBox, own = projectile.owner === player) == null) continue
            steer(player, level, projectile.position(), motion)
            return
        }
    }

    /** Off the side of the shot's line the player already leans to, if there is room to stand there. */
    private fun steer(
        player: LocalPlayer,
        level: Level,
        from: Vec3,
        motion: Vec3,
    ) {
        val across = Vec3(-motion.z, 0.0, motion.x).normalize()
        val offset = player.position().subtract(from)
        val lean = if (offset.dot(across) >= 0.0) 1.0 else -1.0
        val dir =
            listOf(across.scale(lean), across.scale(-lean)).firstOrNull { safe(player, level, it) } ?: return
        // Input is steered in the camera's frame; the move fix carries it to the server rotation.
        val (f, s) = MoveKeys.toward(RotationManager.cameraYaw(player), dir)
        forward = f
        sideways = s
        dodgeTicks = DODGE_TICKS
    }

    /** No wall in the way and a floor to land on a step that way. */
    private fun safe(
        player: LocalPlayer,
        level: Level,
        dir: Vec3,
    ): Boolean {
        val moved = player.boundingBox.move(dir.scale(STEP))
        if (!level.noCollision(player, moved)) return false
        val floor = BlockPos.containing(moved.center.x, moved.minY - FLOOR_PROBE, moved.center.z)
        return !level.getBlockState(floor).getCollisionShape(level, floor).isEmpty
    }

    private companion object {
        const val SCAN_RANGE = 48.0
        const val DODGE_TICKS = 3
        const val STEP = 0.6
        const val FLOOR_PROBE = 0.5
    }
}
