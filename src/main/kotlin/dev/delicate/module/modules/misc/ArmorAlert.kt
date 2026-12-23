package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.TickEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** Warns when a piece of armour is about to break: yours, and your friends'. */
class ArmorAlert :
    Module(
        name = "ArmorAlert",
        description = "Warns when your armour, or a friend's, is close to breaking",
        category = Category.MISC,
    ) {
    private val threshold = int("Threshold", "Warn below this much durability left, in percent", 20, 1, 90)
    private val self = bool("Self", "Watch your own armour", true)
    private val friends = bool("Friends", "Watch your friends' armour", true)
    private val sound = bool("Sound", "Play a sound with your own warning", true)

    /** (player, slot) pairs already warned about while below the threshold. */
    private val warned = HashSet<Pair<UUID, EquipmentSlot>>()

    override fun onEnable() {
        warned.clear()
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            if (player.tickCount % 10 != 0) return@onEvent

            if (self.value) check(player, own = true)
            if (friends.value) {
                for (other in level.players()) {
                    if (other !== player && FriendManager.isFriend(other.uuid)) check(other, own = false)
                }
            }
        }
    }

    override fun onReset(reason: ResetReason) = warned.clear()

    private fun check(
        player: Player,
        own: Boolean,
    ) {
        for (slot in SLOTS) {
            val stack = player.getItemBySlot(slot)
            val key = player.uuid to slot
            if (stack.isEmpty || !stack.isDamageableItem || stack.maxDamage <= 0) {
                warned.remove(key)
                continue
            }
            val percent = (stack.maxDamage - stack.damageValue) * 100 / stack.maxDamage
            if (percent >= threshold.value) {
                warned.remove(key)
                continue
            }
            if (!warned.add(key)) continue

            val piece = stack.hoverName.string
            if (own) {
                CommandManager.chat("§cYour §f$piece §cis at §f$percent%")
                if (sound.value) player.playSound(SoundEvents.ITEM_BREAK.value(), 1f, 1f)
            } else {
                CommandManager.chat("§b${player.gameProfile.name}§7's §f$piece §7is at §c$percent%")
            }
        }
    }

    private companion object {
        val SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    }
}
