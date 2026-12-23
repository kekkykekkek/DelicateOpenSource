package dev.delicate.module.modules.combat

import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.visibleWhen
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items

/** Widens the hitboxes your crosshair picks; the server still checks the real ones. */
class Hitboxes :
    Module(
        name = "Hitboxes",
        description = "Bigger entity hitboxes for your crosshair (not Grim: it flags and cancels any hit outside the real box)",
        category = Category.COMBAT,
    ) {
    private val expand = float("Expand", "Blocks added on every side of the box", 0.1f, 0f, 1f)
    private val players = bool("Players", "Widen players", true)
    private val ignoreFriends = bool("Ignore Friends", "Leave friends' boxes alone", true).visibleWhen { players.value }
    private val hostiles = bool("Hostiles", "Widen hostile mobs", false)
    private val others = bool("Other Mobs", "Widen animals and other living entities", false)
    private val crystals = bool("Crystals", "Widen end crystals", false)
    private val onlyWeapon = bool("Only Weapon", "Only while holding a sword, axe, mace or trident", false)

    private fun radius(entity: Entity): Float {
        val player = mc.player ?: return 0f
        if (entity === player) return 0f
        if (onlyWeapon.value && !holdingWeapon(player)) return 0f
        val wanted =
            when (entity) {
                is Player -> players.value && !(ignoreFriends.value && FriendManager.isFriend(entity.uuid))
                is EndCrystal -> crystals.value
                is Enemy -> hostiles.value
                is LivingEntity -> others.value
                else -> false
            }
        return if (wanted) expand.value else 0f
    }

    private fun holdingWeapon(player: Player): Boolean {
        val held = player.mainHandItem
        return held.`is`(ItemTags.SWORDS) || held.`is`(ItemTags.AXES) || held.`is`(Items.MACE) || held.`is`(Items.TRIDENT)
    }

    companion object {
        /** Extra pick radius for [entity], from `Entity.getPickRadius`; 0 leaves vanilla's. */
        @JvmStatic
        fun pickRadius(entity: Entity): Float {
            val module = ModuleManager.get<Hitboxes>() ?: return 0f
            return if (module.enabled) module.radius(entity) else 0f
        }
    }
}
