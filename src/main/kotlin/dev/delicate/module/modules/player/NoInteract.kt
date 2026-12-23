package dev.delicate.module.modules.player

import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.RespawnAnchorBlock

/** Stops your own clicks opening listed blocks or hitting and using listed entities. */
class NoInteract :
    Module(
        name = "NoInteract",
        description = "Stops your clicks opening listed blocks, setting off beds and anchors, or hitting friends and listed mobs",
        category = Category.PLAYER,
    ) {
    private val blocks =
        text(
            "Blocks",
            "Block ids your right-click should leave alone, separated by commas",
            "ender_chest,anvil,chipped_anvil,damaged_anvil,crafting_table,enchanting_table,grindstone,loom,stonecutter,cartography_table,smithing_table,lectern",
            512,
        )
    private val onlyHoldingBlocks =
        bool("Only Holding Blocks", "Only stop the click while you hold a block or a crystal, when you meant to place", true)
    private val explosive = bool("Explosive", "Stop right-clicking beds and charged anchors where they explode", true)
    private val friends = bool("Friends", "Your own left-click never hits a friend", true)
    private val named = bool("Named Mobs", "Your own left-click never hits a mob with a name tag", false)
    private val noHit = entities("No Hit", "Entity types your own left-click never hits")
    private val noUse = entities("No Use", "Entity types your own right-click never uses, such as villagers while you build")

    private var parsedFrom = ""
    private var listed: Set<String> = emptySet()

    /** Whether the player's own click on [pos] should be dropped. */
    fun blocks(
        level: Level,
        pos: BlockPos,
    ): Boolean {
        if (!enabled) return false
        val player = mc.player ?: return false
        val state = level.getBlockState(pos)

        if (explosive.value) {
            val block = state.block
            if (block is BedBlock && level.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, pos).destroyOnUse()) return true
            if (block is RespawnAnchorBlock &&
                state.getValue(RespawnAnchorBlock.CHARGE) > 0 &&
                !level.environmentAttributes().getValue(EnvironmentAttributes.RESPAWN_ANCHOR_WORKS, pos) &&
                !player.mainHandItem.`is`(Items.GLOWSTONE)
            ) {
                return true
            }
        }

        if (onlyHoldingBlocks.value) {
            val held = player.mainHandItem
            if (!held.`is`(Items.END_CRYSTAL) && held.item !is net.minecraft.world.item.BlockItem) return false
        }
        refreshList()
        return BuiltInRegistries.BLOCK.getKey(state.block).toString() in listed
    }

    /** Whether the player's own left-click on [entity] should be dropped. */
    fun protectsFromHit(entity: Entity): Boolean {
        if (!enabled) return false
        if (friends.value && entity is Player && FriendManager.isFriend(entity.uuid)) return true
        if (named.value && entity !is Player && entity.hasCustomName()) return true
        return noHit.has(entity.type)
    }

    /** Whether the player's own right-click on [entity] should be dropped. */
    fun protectsFromUse(entity: Entity): Boolean = enabled && noUse.has(entity.type)

    private fun refreshList() {
        val raw = blocks.value
        if (raw == parsedFrom) return
        parsedFrom = raw
        listed =
            raw
                .split(',', ' ', ';')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .map { if (':' in it) it else "minecraft:$it" }
                .toSet()
    }
}
