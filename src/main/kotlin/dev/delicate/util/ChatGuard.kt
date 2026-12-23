package dev.delicate.util

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.module.Module

/**
 * Chat a module sends by itself. 2b2t's rules can get an account muted for automated chat, so there it is held back
 * unless the module's On 2b2t setting allows it, and the player is told once per module and connection.
 */
object ChatGuard : Resettable {
    private val warned = HashSet<String>()

    /** Whether [module] may send its chat now; [allowed] is its On 2b2t setting. Client thread only. */
    fun allows(
        module: Module,
        allowed: Boolean,
    ): Boolean {
        if (allowed || !ServerQueue.onTwoBeeTwoTee()) return true
        warn(module)
        return false
    }

    /** For a module starting up: says now, not at its first message, that its chat is held back on this server. */
    fun warnIfHeld(
        module: Module,
        allowed: Boolean,
    ) {
        if (!allowed && ServerQueue.onTwoBeeTwoTee()) warn(module)
    }

    private fun warn(module: Module) {
        if (!warned.add(module.name)) return
        CommandManager.chat(
            "§5[${module.name}] §cHolding its chat back on 2b2t, whose rules can mute or ban automated chat. " +
                "Turn on its On 2b2t setting to send anyway",
        )
    }

    override fun onReset(reason: ResetReason) {
        if (reason == ResetReason.DISCONNECT) warned.clear()
    }
}
