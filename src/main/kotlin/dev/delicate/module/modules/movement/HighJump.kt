package dev.delicate.module.modules.movement

import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes

/** Jumps higher. */
class HighJump :
    Module(
        name = "HighJump",
        description = "Jump higher (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val height =
        float("Height", "Jump strength as a multiple of vanilla's", 1.5f, 1.1f, 4f)
    private val pauseSneak = bool("Pause Sneak", "Jump normally while sneaking", true)

    private val modifierId = Identifier.fromNamespaceAndPath("delicate", "high_jump")
    private var applied = Float.NaN

    override fun onEnable() {
        applied = Float.NaN
        onEvent<TickEvent> {
            val player = mc.player ?: return@onEvent
            if (pauseSneak.value && player.isShiftKeyDown) {
                strip()
                return@onEvent
            }
            val attribute = player.getAttribute(Attributes.JUMP_STRENGTH) ?: return@onEvent
            // Only touched when missing (a respawn hands out a fresh player) or changed.
            if (applied == height.value && attribute.hasModifier(modifierId)) return@onEvent
            attribute.removeModifier(modifierId)
            attribute.addTransientModifier(
                AttributeModifier(modifierId, height.value - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_BASE),
            )
            applied = height.value
        }
    }

    override fun onDisable() = strip()

    private fun strip() {
        applied = Float.NaN
        mc.player?.getAttribute(Attributes.JUMP_STRENGTH)?.removeModifier(modifierId)
    }
}
