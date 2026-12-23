package dev.delicate.plugin.impl

import dev.delicate.friend.FriendManager
import dev.delicate.plugin.api.EntityView
import dev.delicate.plugin.api.PlayerView
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player

/** Copies game objects into plain API snapshots. */
object Views {
    fun player(p: LocalPlayer): PlayerView = PlayerView(
        p.id,
        Names.clean(p.name.string),
        p.x,
        p.y,
        p.z,
        p.yRot,
        p.xRot,
        p.health,
        p.maxHealth,
        p.foodData.foodLevel,
        p.onGround(),
        p.isShiftKeyDown,
        p.isSprinting,
        p.inventory.selectedSlot,
    )

    fun entity(
        e: Entity,
        from: LocalPlayer,
    ): EntityView {
        val living = e as? LivingEntity
        val box = e.boundingBox
        return EntityView(
            e.id,
            BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString(),
            Names.clean(e.name.string).take(64),
            e is Player,
            e is Player && FriendManager.isFriend(e.uuid),
            e.x,
            e.y,
            e.z,
            box.minX,
            box.minY,
            box.minZ,
            box.maxX,
            box.maxY,
            box.maxZ,
            living?.health ?: Float.NaN,
            living?.maxHealth ?: Float.NaN,
            living?.armorValue ?: 0,
            e.distanceTo(from).toDouble(),
        )
    }
}
