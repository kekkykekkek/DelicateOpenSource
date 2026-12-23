package dev.delicate.module.modules.misc

import dev.delicate.command.CommandManager
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.ChatGuard
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import kotlin.math.sqrt

/** Tells chat what you have been up to: distance walked, blocks mined and placed, food eaten. */
class Announcer :
    Module(
        name = "Announcer",
        description = "Announces distance walked, blocks mined and placed, and food eaten",
        category = Category.MISC,
    ) {
    private val clientSide = bool("Client Side", "Only show the announcements to yourself", false)
    private val onTwoBeeTwoTee =
        bool("On 2b2t", "Send on 2b2t too, whose rules can mute or ban an account for automated chat", false)
            .visibleWhen { !clientSide.value }
    private val delay = int("Delay", "Seconds between announcements", 30, 5, 300)
    private val walking = bool("Walking", "Announce distance walked", true)
    private val mining = bool("Mining", "Announce blocks mined", true)
    private val placing = bool("Placing", "Announce blocks placed", true)
    private val eating = bool("Eating", "Announce food eaten", true)

    private var walked = 0.0
    private var mined = 0
    private var placed = 0
    private var eaten = 0
    private var ticks = 0

    private var lastX = Double.NaN
    private var lastZ = Double.NaN
    private var usingFood: ItemStack? = null

    override fun onEnable() {
        walked = 0.0
        mined = 0
        placed = 0
        eaten = 0
        ticks = 0
        lastX = Double.NaN
        ChatGuard.warnIfHeld(this, clientSide.value || onTwoBeeTwoTee.value)

        onEvent<PacketSendEvent> { event ->
            val player = mc.player ?: return@onEvent
            when (val packet = event.packet) {
                is ServerboundPlayerActionPacket ->
                    if (packet.action == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK) mined++

                is ServerboundUseItemOnPacket ->
                    if (player.getItemInHand(packet.hand).item is BlockItem) placed++
            }
        }

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent

            if (!player.isPassenger() && !player.isFallFlying && !player.abilities.flying && !lastX.isNaN()) {
                val dx = player.x - lastX
                val dz = player.z - lastZ
                walked += sqrt(dx * dx + dz * dz).coerceAtMost(MAX_STEP)
            }
            lastX = player.x
            lastZ = player.z

            // Food counts when a bite finishes: the item stops being used on its last tick.
            val food = usingFood
            if (player.isUsingItem && player.useItem.has(DataComponents.FOOD)) {
                usingFood = player.useItem
                if (player.useItemRemainingTicks <= 1) {
                    eaten++
                    usingFood = null
                }
            } else if (food != null) {
                usingFood = null
            }

            if (++ticks < delay.value * 20) return@onEvent
            ticks = 0
            announce()
        }
    }

    private fun announce() {
        // Held back, the counts keep adding up for when it may speak.
        if (!clientSide.value && !ChatGuard.allows(this, onTwoBeeTwoTee.value)) return
        val options =
            listOfNotNull(
                if (walking.value && walked >= 10) walked.toInt() to "I just walked ${walked.toInt()} blocks" else null,
                if (mining.value && mined > 0) mined to "I just mined $mined ${plural(mined, "block")}" else null,
                if (placing.value && placed > 0) placed to "I just placed $placed ${plural(placed, "block")}" else null,
                if (eating.value && eaten > 0) eaten * 50 to "I just ate $eaten ${plural(eaten, "item")} of food" else null,
            )
        val (_, line) = options.maxByOrNull { it.first } ?: return
        when {
            line.contains("walked") -> walked = 0.0
            line.contains("mined") -> mined = 0
            line.contains("placed") -> placed = 0
            else -> eaten = 0
        }
        if (clientSide.value) {
            CommandManager.chat("§7$line")
        } else {
            mc.connection?.sendChat(line)
        }
    }

    private fun plural(
        n: Int,
        word: String,
    ) = if (n == 1) word else "${word}s"

    private companion object {
        /** More than this in one tick is a teleport, not walking. */
        const val MAX_STEP = 2.0
    }
}
