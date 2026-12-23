package dev.delicate.module.modules.player

import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult

/** Lets you mine the block behind an entity instead of hitting the entity. */
class NoEntityTrace :
    Module(
        name = "NoEntityTrace",
        description = "Mine through entity hitboxes while holding a tool",
        category = Category.PLAYER,
    ) {
    private val tools = enum("Holding", listOf("Pickaxe", "Any Tool", "Anything"), 0, "What you must hold for the crosshair to look past entities")
    private val players = bool("Players", "Look past players", true)
    private val onlyFriends = bool("Only Friends", "Only look past friends, so you can still hit anyone else", false).visibleWhen { players.value }
    private val crystals = bool("Crystals", "Look past end crystals", false)
    private val mobs = bool("Mobs", "Look past other living entities", true)
    private val others = bool("Others", "Look past everything else: boats, minecarts, item frames, armor stands", true)

    private fun ignores(
        player: LocalPlayer,
        entity: Entity,
    ): Boolean {
        if (!holdingTool(player.mainHandItem)) return false
        return when (entity) {
            is Player -> players.value && (!onlyFriends.value || FriendManager.isFriend(entity.uuid))
            is EndCrystal -> crystals.value
            is LivingEntity -> mobs.value
            else -> others.value
        }
    }

    private fun holdingTool(stack: ItemStack): Boolean = when (tools.value) {
        0 -> stack.`is`(ItemTags.PICKAXES)

        1 ->
            stack.`is`(ItemTags.PICKAXES) || stack.`is`(ItemTags.AXES) || stack.`is`(ItemTags.SHOVELS) ||
                stack.`is`(ItemTags.HOES) || stack.`is`(Items.SHEARS)

        else -> true
    }

    companion object {
        /** A block hit in place of [result], or null to keep it. From `LocalPlayer.raycastHitResult` RETURN. */
        @JvmStatic
        fun replace(
            player: LocalPlayer,
            result: HitResult?,
            camera: Entity,
            partialTicks: Float,
        ): HitResult? {
            val hit = result as? EntityHitResult ?: return null
            val module = ModuleManager.get<NoEntityTrace>() ?: return null
            if (!module.enabled || !module.ignores(player, hit.entity)) return null

            val range = player.blockInteractionRange()
            val from = camera.getEyePosition(partialTicks)
            val block = camera.pick(range, partialTicks, false)
            if (block.location.closerThan(from, range)) return block

            // Past reach: the same miss vanilla's filter would have produced.
            val at = block.location
            val direction = Direction.getApproximateNearest(at.x - from.x, at.y - from.y, at.z - from.z)
            return BlockHitResult.miss(at, direction, BlockPos.containing(at))
        }
    }
}
