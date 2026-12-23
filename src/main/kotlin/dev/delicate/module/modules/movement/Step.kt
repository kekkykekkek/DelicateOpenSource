package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.phys.Vec3

/** Gets you up a block without a jump, or with one you did not have to press. */
class Step :
    Module(
        name = "Step",
        description = "Step up blocks: raises step height, or jumps ledges for you (Grim-safe)",
        category = Category.MOVEMENT,
    ) {
    val mode = enum("Mode", listOf("Attribute", "Jump"), 0, "Attribute walks up blocks (not Grim); Jump hops ledges for you (Grim-safe)")
    val height = int("Height", "Max blocks to step up, and down with Reverse", default = 1, min = 1, max = 3).visibleWhen { mode.value == 0 || reverse.value }
    private val entityStep = bool("Entity Step", "Also raise the step height of what you ride", false).visibleWhen { mode.value == 0 }
    private val pauseSneak = bool("Pause Sneak", "Do nothing while sneaking", true)
    private val reverse = bool("Reverse", "Snap down ledges up to Height blocks instead of falling (not Grim)", false)
    private val minHealth = float("Min Health", "Do nothing at or under this health, so a low player stays in their hole. 0 turns it off", 0f, 0f, 20f)

    private val MODIFIER_ID = Identifier.fromNamespaceAndPath("delicate", "step")

    /** Height the current modifier was built for; a change re-applies it. */
    private var appliedHeight = -1
    private var ridden: LivingEntity? = null

    /** On the ground when the previous tick's input was read. */
    private var wasGrounded = false

    override fun onEnable() {
        appliedHeight = -1
        wasGrounded = false
        onEvent<TickEvent> {
            if (mode.value == 0 && !paused()) applyModifier() else removeModifier()
        }
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            val grounded = wasGrounded
            wasGrounded = player.onGround()
            if (paused() || (pauseSneak.value && event.sneak)) return@onEvent
            if (reverse.value && grounded && !player.onGround() && !event.jump) stepDown(player)
            if (mode.value != 1 || !event.hasInput || event.jump) return@onEvent
            if (player.onGround() && player.horizontalCollision && !player.isInWater && !player.onClimbable()) event.jump = true
        }
    }

    override fun onDisable() = removeModifier()

    private fun paused(): Boolean {
        val player = mc.player ?: return true
        if (pauseSneak.value && player.isShiftKeyDown) return true
        return minHealth.value > 0f && player.health + player.absorptionAmount <= minHealth.value
    }

    /** Just walked off a ledge: drop straight onto ground that is at most Height below. */
    private fun stepDown(player: LocalPlayer) {
        if (player.isInWater || player.isInLava || player.onClimbable() || player.isFallFlying || player.abilities.flying || player.isPassenger()) return
        if (player.deltaMovement.y > 0.0) return
        val drop = height.value + 0.01
        if (player.level().noCollision(player, player.boundingBox.move(0.0, -drop, 0.0).expandTowards(0.0, drop, 0.0))) return
        player.deltaMovement = Vec3(player.deltaMovement.x, -drop, player.deltaMovement.z)
    }

    /** Re-adding the modifier every tick made the attribute recompute and re-sync every tick. */
    private fun applyModifier() {
        val player = mc.player ?: return
        val mount = if (entityStep.value) player.vehicle as? LivingEntity else null
        if (ridden !== mount) {
            ridden?.let { strip(it) }
            ridden = mount
            appliedHeight = -1
        }

        val wanted = height.value
        val attr = player.getAttribute(Attributes.STEP_HEIGHT) ?: return
        if (appliedHeight == wanted && attr.hasModifier(MODIFIER_ID)) return

        apply(player, wanted)
        mount?.let { apply(it, wanted) }
        appliedHeight = wanted
    }

    private fun apply(
        entity: LivingEntity,
        wanted: Int,
    ) {
        val attr = entity.getAttribute(Attributes.STEP_HEIGHT) ?: return
        attr.removeModifier(MODIFIER_ID)
        val delta = wanted.toDouble() - attr.baseValue
        attr.addTransientModifier(AttributeModifier(MODIFIER_ID, delta, AttributeModifier.Operation.ADD_VALUE))
    }

    private fun strip(entity: LivingEntity) {
        entity.getAttribute(Attributes.STEP_HEIGHT)?.removeModifier(MODIFIER_ID)
    }

    private fun removeModifier() {
        appliedHeight = -1
        ridden?.let { strip(it) }
        ridden = null
        val player = mc.player ?: return
        strip(player)
    }
}
