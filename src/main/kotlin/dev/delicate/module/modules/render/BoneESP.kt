package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.ColorSource
import dev.delicate.render.DrawScope
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.combat.CombatManager
import net.minecraft.client.model.HumanoidModel
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.entity.player.AvatarRenderer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.util.Mth
import net.minecraft.world.entity.Pose
import org.joml.Matrix4f
import org.joml.Vector4f

/** Player skeletons, drawn through walls. */
class BoneESP :
    Module(
        name = "BoneESP",
        description = "Renders player skeletons through walls",
        category = Category.RENDER,
    ) {
    private val range = int("Range", "Max distance to draw", 96, 8, 256)
    private val width = float("Width", "Bone line width", 1.5f, 0.5f, 5f)
    private val colorMode = enum("Color Mode", listOf("Static", "Health"), 0, "Health runs green to red as the player's health drops")
    val boneColor = color("Color", default = ModColor(r = 255, g = 255, b = 255, a = 255))
    private val friendColor = color("Friend Color", default = ModColor(85, 220, 255, 255), sync = ColorSource.FRIEND)
    private val enemyColor = color("Enemy Color", default = ModColor(255, 110, 20, 255), sync = ColorSource.ENEMY)
    private val targetColor = color("Target Color", default = ModColor(255, 60, 60, 255), sync = ColorSource.TARGET)

    /** One state, refilled per player. */
    private var scratchState: AvatarRenderState? = null
    private val scratchColor = ModColor()

    /** The skeleton being drawn sits here; its bones are worked out about it in floats. */
    private var originX = 0.0
    private var originY = 0.0
    private var originZ = 0.0

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            val world = mc.level ?: return@onEvent
            val self = mc.player ?: return@onEvent
            val tickDelta = mc.deltaTracker.getGameTimeDeltaPartialTick(true)
            val maxSq = range.value.toDouble() * range.value

            event.ctx.draw {
                for (entity in world.players()) {
                    if (entity === self || !entity.isAlive) continue
                    val distSq = entity.distanceToSqr(self)
                    if (distSq > maxSq) continue

                    @Suppress("UNCHECKED_CAST")
                    val renderer = mc.entityRenderDispatcher.getRenderer(entity) as? AvatarRenderer<AbstractClientPlayer> ?: continue
                    val state = scratchState ?: renderer.createRenderState().also { scratchState = it }
                    renderer.extractRenderState(entity, state, tickDelta)
                    if (state.hasPose(Pose.SLEEPING)) continue

                    val model = renderer.model
                    model.setupAnim(state)

                    val strength = BoxStyle.fade(distSq, maxSq)
                    if (strength <= 0.01f) continue
                    val color = colorFor(entity, strength)

                    val pos = entity.getPosition(tickDelta).add(renderer.getRenderOffset(state))
                    originX = pos.x
                    originY = pos.y
                    originZ = pos.z
                    drawSkeleton(model, modelMatrix(state), color)
                }
            }
        }
    }

    private fun colorFor(
        player: AbstractClientPlayer,
        strength: Float,
    ): ModColor {
        val setting =
            when {
                CombatManager.isTarget(player) -> targetColor
                FriendManager.isFriend(player.uuid) -> friendColor
                EnemyManager.isEnemy(player.uuid) -> enemyColor
                else -> boneColor
            }
        // Read where they stand, so a synced rainbow or gradient runs across a crowd.
        val base = setting.at(player.x + player.z)
        scratchColor.r = base.r
        scratchColor.g = base.g
        scratchColor.b = base.b
        if (colorMode.value == 1 && setting === boneColor) {
            val health = ((player.health + player.absorptionAmount) / player.maxHealth).coerceIn(0f, 1f)
            scratchColor.r = (255 * (1f - health) * 2f).toInt().coerceIn(0, 255)
            scratchColor.g = (255 * health * 2f).toInt().coerceIn(0, 255)
            scratchColor.b = 40
        }
        scratchColor.a = (base.a * strength).toInt().coerceIn(0, 255)
        return scratchColor
    }

    /** Transform of the model root about the player's feet, as `LivingEntityRenderer.submit` builds it. */
    private fun modelMatrix(state: AvatarRenderState): Matrix4f {
        val m = Matrix4f().scale(state.scale)
        m.rotateY(Math.toRadians(180.0 - state.bodyRot).toFloat())
        if (state.isFallFlying) {
            if (!state.isAutoSpinAttack) m.rotateX(Math.toRadians((state.fallFlyingScale() * (-90f - state.xRot)).toDouble()).toFloat())
            if (state.shouldApplyFlyingYRot) m.rotateY(state.flyingYRot)
        } else if (state.swimAmount > 0f) {
            val targetX = if (state.isInWater) -90f - state.xRot else -90f
            m.rotateX(Math.toRadians(Mth.lerp(state.swimAmount, 0f, targetX).toDouble()).toFloat())
            if (state.isVisuallySwimming) m.translate(0f, -1f, 0.3f)
        }
        return m.scale(-1f, -1f, 1f).scale(PLAYER_SCALE).translate(0f, -1.501f, 0f)
    }

    private fun DrawScope.drawSkeleton(
        model: HumanoidModel<*>,
        base: Matrix4f,
        color: ModColor,
    ) {
        val neck = point(base, model.body, 0f, 0f, 0f, rotate = false)
        val pelvis = point(base, model.body, 0f, 12f, 0f)
        val headBase = point(base, model.head, 0f, 0f, 0f, rotate = false)
        val headTop = point(base, model.head, 0f, -8f, 0f)

        val rShoulder = point(base, model.rightArm, 0f, 0f, 0f, rotate = false)
        val rHand = point(base, model.rightArm, 0f, 10f, 0f)
        val lShoulder = point(base, model.leftArm, 0f, 0f, 0f, rotate = false)
        val lHand = point(base, model.leftArm, 0f, 10f, 0f)

        val rHip = point(base, model.rightLeg, 0f, 0f, 0f, rotate = false)
        val rFoot = point(base, model.rightLeg, 0f, 12f, 0f)
        val lHip = point(base, model.leftLeg, 0f, 0f, 0f, rotate = false)
        val lFoot = point(base, model.leftLeg, 0f, 12f, 0f)

        bone(headBase, headTop, color)
        bone(neck, pelvis, color)
        bone(rShoulder, lShoulder, color)
        bone(rShoulder, rHand, color)
        bone(lShoulder, lHand, color)
        bone(rHip, lHip, color)
        bone(rHip, rFoot, color)
        bone(lHip, lFoot, color)
    }

    /** A point in [part]'s space, in pixels, carried to the world the way `ModelPart.translateAndRotate` does. */
    private fun point(
        base: Matrix4f,
        part: ModelPart,
        dx: Float,
        dy: Float,
        dz: Float,
        rotate: Boolean = true,
    ): Vector4f {
        val m = Matrix4f(base).translate(part.x / 16f, part.y / 16f, part.z / 16f)
        if (rotate) m.rotateZYX(part.zRot, part.yRot, part.xRot)
        return m.transform(Vector4f(dx / 16f, dy / 16f, dz / 16f, 1f))
    }

    private fun DrawScope.bone(
        a: Vector4f,
        b: Vector4f,
        color: ModColor,
    ) {
        line(originX + a.x, originY + a.y, originZ + a.z, originX + b.x, originY + b.y, originZ + b.z, color, width.value)
    }

    private companion object {
        /** `AvatarRenderer.scale`. */
        const val PLAYER_SCALE = 0.9375f
    }
}
