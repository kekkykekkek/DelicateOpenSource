package dev.delicate.module.modules.combat

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.render.RenderPhase
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.tags.ItemTags
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import kotlin.math.exp

/** Eases your own aim toward a player in front of you, for fighting by hand. */
class AimAssist :
    Module(
        name = "AimAssist",
        description = "Eases your camera toward a player in front of you, for aiming by hand",
        category = Category.COMBAT,
    ) {
    private val range = float("Range", "How far a player may be", 5f, 2f, 10f)
    private val fov = float("FOV", "How far off your crosshair a player may be, in degrees either way", 45f, 10f, 180f)
    private val speed = float("Speed", "How quickly the aim catches up; higher is snappier", 5f, 1f, 20f)
    private val vertical = bool("Vertical", "Turn up and down too, not only left and right", true)
    private val weaponOnly = bool("Weapon Only", "Only while holding a sword, axe, mace, trident or spear", true)
    private val clicking = bool("Only Clicking", "Only while you hold the attack button", false)
    private val stopOnTarget = bool("Stop On Target", "Leave the aim alone while the crosshair is already on them", true)
    private val sticky = bool("Sticky", "Stay on one player while they are in range and in the cone", true)
    private val invisible = bool("Invisible", "Aim at invisible players too", false)
    private val throughWalls = bool("Through Walls", "Aim at players you cannot see", false)

    private var target: LivingEntity? = null
    private var lastFrame = 0L

    override fun onEnable() {
        target = null
        lastFrame = 0L

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            val now = System.nanoTime()
            // Seconds since the last frame, capped so a hitch does not swing the view across.
            val dt = if (lastFrame == 0L) 0.0 else ((now - lastFrame) / 1.0E9).coerceAtMost(MAX_FRAME_SECONDS)
            lastFrame = now
            val player = mc.player ?: return@onEvent
            frame(player, dt)
        }
    }

    override fun onDisable() {
        target = null
    }

    private fun frame(
        player: LocalPlayer,
        dt: Double,
    ) {
        if (dt <= 0.0 || mc.gui.screen() != null) return
        if (weaponOnly.value && !isWeapon(player.mainHandItem)) return
        if (clicking.value && !mc.options.keyAttack.isDown) return

        val aimAt = pick(player) ?: return
        if (stopOnTarget.value && mc.crosshairPickEntity === aimAt) return

        val eye = player.eyePosition
        val box = aimAt.boundingBox
        // The nearest height on their body, so a crosshair already level with them is not dragged to the middle.
        val point = Vec3(aimAt.x, eye.y.coerceIn(box.minY + BODY_MARGIN, box.maxY - BODY_MARGIN), aimAt.z)
        val (yaw, pitch) = RotationUtil.rotationsTo(eye, point)

        val share = (1.0 - exp(-speed.value * dt)).toFloat()
        val turnYaw = Mth.wrapDegrees(yaw - player.yRot) * share
        val turnPitch = if (vertical.value) (pitch - player.xRot) * share else 0f

        // As a mouse turn does it, so the body and the hand follow smoothly.
        player.yRot += turnYaw
        player.yRotO += turnYaw
        val newPitch = (player.xRot + turnPitch).coerceIn(-90f, 90f)
        player.xRotO += newPitch - player.xRot
        player.xRot = newPitch
    }

    /** The player to aim at: the one kept from last frame while it still qualifies, else the nearest to the crosshair. */
    private fun pick(player: LocalPlayer): LivingEntity? {
        val filter =
            TargetManager.Filter(
                range = range.value,
                players = true,
                fov = fov.value * 2f,
                sort = TargetManager.Sort.ANGLE,
                ignoreInvisible = !invisible.value,
            )

        val kept = target
        if (sticky.value && kept != null && TargetManager.accepts(kept, filter) && visible(player, kept)) return kept

        val next = TargetManager.query(filter)?.takeIf { visible(player, it) }
        target = next
        return next
    }

    private fun visible(
        player: LocalPlayer,
        entity: LivingEntity,
    ): Boolean = throughWalls.value || player.hasLineOfSight(entity)

    private fun isWeapon(stack: ItemStack): Boolean = stack.`is`(ItemTags.SWORDS) ||
        stack.`is`(ItemTags.AXES) ||
        stack.`is`(ItemTags.SPEARS) ||
        stack.`is`(Items.MACE) ||
        stack.`is`(Items.TRIDENT)

    private companion object {
        const val MAX_FRAME_SECONDS = 0.1

        /** Keeps the aim point a little inside the top and bottom of their box. */
        const val BODY_MARGIN = 0.2
    }
}
