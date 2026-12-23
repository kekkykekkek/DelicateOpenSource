package dev.delicate.module

import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.module.setting.Setting
import net.minecraft.client.gui.components.toasts.SystemToast
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory

/** Keeps one broken module from taking the game down: its errors are logged without flooding, and it is switched off when they repeat. */
object Faults {
    private val logger = LoggerFactory.getLogger("Delicate/Faults")
    private val log = FaultLog()
    private val TOAST = SystemToast.SystemToastId(8_000L)

    /** An error from code [owner] runs: a module, a setting, or a name for anything else. */
    fun report(
        owner: Any,
        error: Throwable,
    ) {
        if (error is VirtualMachineError) throw error
        val top = error.stackTrace.firstOrNull()
        val outcome = log.record(owner, "${error.javaClass.name}@${top?.className}:${top?.lineNumber}", System.currentTimeMillis())
        val who = describe(owner)
        when (outcome.verdict) {
            FaultLog.Verdict.TRACE -> logger.error("$who failed", error)
            FaultLog.Verdict.SUMMARY -> logger.error("$who failed again: $error" + if (outcome.suppressed > 0) " (and ${outcome.suppressed} more times)" else "")
            FaultLog.Verdict.QUIET -> {}
        }
        if (outcome.switchOff && owner is Module) onClientThread { switchOff(owner, error) }
    }

    /** [module]'s onEnable threw, so it was left off. */
    fun failedToStart(
        module: Module,
        error: Throwable,
    ) {
        if (error is VirtualMachineError) throw error
        logger.error("${module.name} failed to switch on", error)
        onClientThread { tell(module.name, "could not be switched on (${brief(error)})") }
    }

    private fun switchOff(
        module: Module,
        error: Throwable,
    ) {
        if (!module.enabled) return
        module.disable()
        tell(module.name, "kept failing and was switched off (${brief(error)})")
    }

    private fun tell(
        name: String,
        what: String,
    ) {
        val mc = DelicateMod.mc
        if (mc.player != null) {
            CommandManager.chat("§c$name§7 $what. The log has the full error.")
        } else {
            SystemToast.add(mc.gui.toastManager(), TOAST, Component.literal("$name $what"), Component.literal("The log has the full error."))
        }
    }

    private fun onClientThread(action: () -> Unit) {
        val mc = DelicateMod.mc
        if (mc.isSameThread) action() else mc.execute(action)
    }

    private fun brief(error: Throwable) = error.javaClass.simpleName + (error.message?.let { ": ${it.take(80)}" } ?: "")

    private fun describe(owner: Any) = when (owner) {
        is Module -> owner.name
        is Setting<*> -> "Setting ${owner.name}"
        else -> owner.toString()
    }
}

/**
 * Runs [block] and returns its result, or null after reporting an error to [Faults]. For game hooks, so a module bug
 * costs that module and not the game.
 */
inline fun <M : Module, R> M.guarded(block: (M) -> R): R? = try {
    block(this)
} catch (t: Throwable) {
    Faults.report(this, t)
    null
}

/** Runs [block], or reports its error against [owner] and gives back [fallback]. */
inline fun <R> guard(
    owner: Any,
    fallback: R,
    block: () -> R,
): R = try {
    block()
} catch (t: Throwable) {
    Faults.report(owner, t)
    fallback
}

/** Per-owner error bookkeeping: what to log and when an owner has failed often enough to be switched off. */
class FaultLog(
    private val windowMs: Long = 5_000L,
    private val limit: Int = 5,
    private val summaryMs: Long = 10_000L,
) {
    /** TRACE: a new kind of error, logged in full. SUMMARY: a repeat, one line. QUIET: counted only. */
    enum class Verdict { TRACE, SUMMARY, QUIET }

    class Outcome(
        val verdict: Verdict,
        /** Errors left out of the log since the last line written. */
        val suppressed: Int,
        /** [limit] errors landed inside one window. */
        val switchOff: Boolean,
    )

    private class Entry(
        var windowStart: Long,
        var lastWritten: Long,
    ) {
        var inWindow = 0
        var suppressed = 0
        val seen = HashSet<String>()
    }

    private val entries = HashMap<Any, Entry>()

    @Synchronized
    fun record(
        owner: Any,
        signature: String,
        now: Long,
    ): Outcome {
        val entry = entries.getOrPut(owner) { Entry(now, now) }
        if (now - entry.windowStart > windowMs) {
            entry.windowStart = now
            entry.inWindow = 0
        }
        entry.inWindow++
        val switchOff = entry.inWindow >= limit
        if (switchOff) entry.inWindow = 0

        val verdict =
            when {
                entry.seen.size < MAX_KINDS && entry.seen.add(signature) -> Verdict.TRACE
                now - entry.lastWritten >= summaryMs -> Verdict.SUMMARY
                else -> Verdict.QUIET
            }
        val suppressed = entry.suppressed
        if (verdict == Verdict.QUIET) {
            entry.suppressed++
        } else {
            entry.suppressed = 0
            entry.lastWritten = now
        }
        return Outcome(verdict, suppressed, switchOff)
    }

    private companion object {
        /** Distinct errors logged in full per owner; past this every repeat is summarised. */
        const val MAX_KINDS = 8
    }
}
