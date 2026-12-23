package dev.delicate.module.modules.movement

import dev.delicate.event.events.MovementInputEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.player.MoveInput
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.Registries
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.Vec3

/** Swims faster. */
class FastSwim :
    Module(
        name = "FastSwim",
        description = "Move faster in water and lava (not Grim)",
        category = Category.MOVEMENT,
    ) {
    private val speed = float("Speed", "Horizontal speed in blocks per tick. A sprint swim is about 0.2", 0.35f, 0.1f, 1.5f)
    private val acceleration =
        float("Acceleration", "Share of the gap to Speed closed each tick; 1 is instant, lower ramps up like a real stroke", 1f, 0.05f, 1f)
    private val vertical = bool("Vertical", "Also speed up rising with jump and sinking with sneak", true)
    private val upSpeed = float("Up Speed", "Blocks per tick rising with jump", 0.25f, 0.05f, 1f).visibleWhen { vertical.value }
    private val downSpeed = float("Down Speed", "Blocks per tick sinking with sneak", 0.25f, 0.05f, 1f).visibleWhen { vertical.value }
    private val glide = bool("Glide", "Hold your depth when neither jump nor sneak is pressed", false)
    private val lava = bool("Lava", "Also in lava", false)
    private val lavaSpeed = float("Lava Speed", "Horizontal speed in lava", 0.25f, 0.05f, 1.5f).visibleWhen { lava.value }
    private val depthStrider = bool("Depth Strider", "Only while your boots have Depth Strider, so the speed looks earned", false)

    override fun onEnable() {
        onEvent<MovementInputEvent> { event ->
            val player = mc.player ?: return@onEvent
            val inLava = lava.value && player.isInLava && !player.isInWater
            if (!(player.isInWater || inLava) || player.isPassenger() || player.isFallFlying) return@onEvent
            if (depthStrider.value && !inLava && !hasDepthStrider(player)) return@onEvent

            val target = if (inLava) lavaSpeed.value.toDouble() else speed.value.toDouble()
            MoveInput.direction(event.forward, event.sideways, RotationManager.cameraYaw(player))?.let { (dirX, dirZ) ->
                val now = player.deltaMovement
                val step = acceleration.value.toDouble()
                val x = now.x + (dirX * target - now.x) * step
                val z = now.z + (dirZ * target - now.z) * step
                player.deltaMovement = Vec3(x, now.y, z)
            }

            val velocity = player.deltaMovement
            val y =
                when {
                    vertical.value && event.jump && !event.sneak -> upSpeed.value.toDouble()
                    vertical.value && event.sneak && !event.jump -> -downSpeed.value.toDouble()
                    glide.value && !event.jump && !event.sneak -> 0.0
                    else -> return@onEvent
                }
            player.deltaMovement = Vec3(velocity.x, y, velocity.z)
        }
    }

    private fun hasDepthStrider(player: LocalPlayer): Boolean = player
        .registryAccess()
        .lookupOrThrow(Registries.ENCHANTMENT)
        .get(Enchantments.DEPTH_STRIDER)
        .map { EnchantmentHelper.getItemEnchantmentLevel(it, player.getItemBySlot(EquipmentSlot.FEET)) > 0 }
        .orElse(false)
}
