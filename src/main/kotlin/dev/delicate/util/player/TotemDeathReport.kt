package dev.delicate.util.player

import dev.delicate.command.CommandManager
import dev.delicate.util.combat.NetworkModel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.item.Items

/** Says why a death with a totem in hand happened, as best the timings tell; AutoTotem and Offhand share it. */
object TotemDeathReport {
    /** A death this soon after a pop is worth explaining even with no totem left in hand. */
    private const val REPORT_WINDOW_MS = 1000L

    fun report(player: LocalPlayer) {
        val holding = player.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || player.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)
        val lastPop = OffhandManager.lastPopMs
        val sincePop = if (lastPop > 0L) System.currentTimeMillis() - lastPop else -1L
        val ping = NetworkModel.rttMs().toLong()
        if (!holding && (sincePop < 0L || sincePop > REPORT_WINDOW_MS)) return
        val timing = if (sincePop >= 0L) "${sincePop}ms after your last pop" else "with no pop before it"
        val cause =
            when {
                sincePop in 0..ping -> "the hit beat the swap to the server: your ping is longer than the gap between pops"
                holding -> "the server had no totem in your hand yet, though the client showed one"
                else -> "the next totem had not gone in yet"
            }
        val waited =
            if (OffhandManager.popRefillWaited && sincePop >= 0L) {
                ". The refill waited a tick for you to stop moving, as no totem was in your hotbar: keep Spare on and a hotbar slot free"
            } else {
                ""
            }
        CommandManager.chat("§cDied $timing, ping ${ping}ms: $cause$waited")
    }
}
