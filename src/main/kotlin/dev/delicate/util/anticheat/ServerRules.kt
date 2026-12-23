package dev.delicate.util.anticheat

import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.AntiCheat
import dev.delicate.util.ServerQueue
import net.minecraft.client.Minecraft
import java.util.Locale

/**
 * The rules a known server needs, applied whether or not the AntiCheat module is on. 2b2t gets its packet limiter and
 * Paper placements; on 6b6t, which refuses hits through walls, AutoCrystal only uses what can be seen. AntiCheat's
 * Detect settings turn these off, and Always 2b2t keeps them on through a proxy.
 */
object ServerRules : Resettable {
    /** Each said once a connection, so the player knows why the client behaves as it does. */
    private var toldTwoBeeTwoTee = false
    private var toldSixBeeSixTee = false

    fun init() {
        // Before every module's tick, so none acts on the last server's rules.
        EventBus.on<PreTickEvent>(EventBus.Priority.HIGHEST) { tick() }
    }

    /** Client thread. */
    fun tick() {
        val antiCheat = ModuleManager.get<AntiCheat>()
        val twoB = (antiCheat?.detectTwoBeeTwoTee?.value ?: true) && ServerQueue.onTwoBeeTwoTee()
        val address = Minecraft.getInstance().currentServer?.ip
        val sixB = (antiCheat?.detectSixBeeSixTee?.value ?: true) && address != null && isSixBeeSixTee(address)
        AntiCheatConfig.twoBeeTwoTee = twoB
        AntiCheatConfig.sixBeeSixTee = sixB

        if (twoB && !toldTwoBeeTwoTee) {
            toldTwoBeeTwoTee = true
            // Already chosen by hand: nothing changes, so nothing to say.
            if (!AntiCheatConfig.limiterChoice || !AntiCheatConfig.paperChoice) {
                CommandManager.chat(
                    "§5[AntiCheat] §fPlaying by 2b2t's rules: its packet limiter and Paper placements. AntiCheat's Detect 2b2t " +
                        "setting turns this off",
                )
            }
        }
        if (sixB && !toldSixBeeSixTee) {
            toldSixBeeSixTee = true
            if (!AntiCheatConfig.ncp) {
                CommandManager.chat(
                    "§5[AntiCheat] §fPlaying by 6b6t's rules: AutoCrystal hits and places nothing through a wall. AntiCheat's " +
                        "Detect 6b6t setting turns this off",
                )
            }
        }
    }

    /** 6b6t.org itself or one of its own names, such as play.6b6t.org; not a name that merely ends the same. */
    fun isSixBeeSixTee(address: String): Boolean {
        val host = address.substringBefore(':').lowercase(Locale.ROOT).trimEnd('.')
        return host == SIX_B || host.endsWith(".$SIX_B")
    }

    override fun onReset(reason: ResetReason) {
        if (reason != ResetReason.DISCONNECT) return
        AntiCheatConfig.twoBeeTwoTee = false
        AntiCheatConfig.sixBeeSixTee = false
        toldTwoBeeTwoTee = false
        toldSixBeeSixTee = false
    }

    private const val SIX_B = "6b6t.org"
}
