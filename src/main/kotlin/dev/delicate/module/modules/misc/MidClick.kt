package dev.delicate.module.modules.misc

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.config.ConfigManager
import dev.delicate.event.events.PreTickEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.phys.HitResult

/** Middle click does what fits what you are pointing at. */
class MidClick :
    Module(
        name = "MidClick",
        description = "Middle click: friend a player or mark an enemy, pearl, rocket or experience into the air",
        category = Category.MISC,
    ) {
    private val onPlayer =
        enum(
            "On Player",
            listOf(PLAYER_FRIEND, PLAYER_ENEMY, PLAYER_NOTHING),
            0,
            "What a middle click on a player does: add or remove them as a friend, or as an enemy",
        )
    private val onAir = enum("On Air", listOf("Pearl", "Experience", "Nothing"), 0, "What a middle click into the air does")
    private val rocketGliding = bool("Rocket Gliding", "While gliding, a click into the air fires a rocket instead", true)
    private val xpRate =
        int("XP Per Tick", "Bottles thrown per tick while the button is held", 1, 1, 3).visibleWhen { onAir.value == 1 }
    private val notify = bool("Notify", "Show friend and enemy changes above the hotbar", true)

    private var wasDown = false

    override fun onEnable() {
        onEvent<PreTickEvent> { event ->
            val mc = event.mc
            val player = mc.player ?: return@onEvent
            if (mc.gui.screen() != null) {
                wasDown = false
                return@onEvent
            }

            val isDown = Keys.isMouseDown(InputConstants.MOUSE_BUTTON_MIDDLE)
            val pressed = isDown && !wasDown
            wasDown = isDown
            if (!isDown) return@onEvent

            val target = mc.crosshairPickEntity
            if (target is Player && target !== player) {
                if (pressed) {
                    when (onPlayer.current) {
                        PLAYER_FRIEND -> toggleFriend(player, target)
                        PLAYER_ENEMY -> toggleEnemy(player, target)
                    }
                }
                return@onEvent
            }
            if (mc.hitResult?.type != HitResult.Type.MISS) return@onEvent

            when {
                player.isFallFlying && rocketGliding.value -> if (pressed) use(player, Items.FIREWORK_ROCKET)
                onAir.value == 0 -> if (pressed) use(player, Items.ENDER_PEARL)
                onAir.value == 1 -> repeat(xpRate.value) { use(player, Items.EXPERIENCE_BOTTLE) }
            }
        }
    }

    override fun onDisable() {
        wasDown = false
    }

    private fun toggleFriend(
        player: LocalPlayer,
        target: Player,
    ) {
        val name = target.scoreboardName
        val message =
            if (FriendManager.isFriend(target.uuid)) {
                FriendManager.remove(target.uuid)
                "§7Removed §f$name §7from friends"
            } else {
                FriendManager.add(target.uuid, name)
                "§7Added §b$name §7as a friend"
            }
        ConfigManager.save(ConfigManager.activeName())
        if (notify.value) player.sendOverlayMessage(Component.literal(message))
    }

    private fun toggleEnemy(
        player: LocalPlayer,
        target: Player,
    ) {
        val name = target.scoreboardName
        val message =
            if (EnemyManager.isEnemy(target.uuid)) {
                EnemyManager.remove(target.uuid)
                "§7Removed §f$name §7from enemies"
            } else {
                EnemyManager.add(target.uuid, name)
                "§7Marked §c$name §7as an enemy"
            }
        if (notify.value) player.sendOverlayMessage(Component.literal(message))
    }

    private fun use(
        player: LocalPlayer,
        item: Item,
    ) {
        val slot = InventoryManager.findHotbarSlot(item)
        if (slot == -1) return
        if (player.cooldowns.isOnCooldown(player.inventory.getItem(slot))) return
        InventoryManager.swapUnlessHeld(slot) {
            mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
        }
    }

    private companion object {
        const val PLAYER_FRIEND = "Friend"
        const val PLAYER_ENEMY = "Enemy"
        const val PLAYER_NOTHING = "Nothing"
    }
}
