package dev.delicate.util

import dev.delicate.DelicateMod
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable

object ActionScheduler : Resettable {
    /** Flushes a retained action may return false before it is dropped. */
    private const val RETAIN_FLUSHES = 40

    private class Entry(
        val owner: Any,
        val action: () -> Unit,
    )

    private class Retained(
        val owner: Any,
        var flushesLeft: Int,
        val action: () -> Boolean,
    )

    private var pending = ArrayList<Entry>(8)
    private var draining = ArrayList<Entry>(8)

    private val retained = LinkedHashMap<Any, Retained>()

    /** True from the flush through `PreTickEvent`: actions sent now precede this tick's movement packet. */
    var inActionWindow = false
        private set

    /** Opens the action window around [block]; only the tick loop calls this. */
    inline fun <T> actionWindow(block: () -> T): T {
        setWindow(true)
        try {
            return block()
        } finally {
            setWindow(false)
        }
    }

    @PublishedApi
    internal fun setWindow(open: Boolean) {
        inActionWindow = open
    }

    fun submit(
        owner: Any,
        action: () -> Unit,
    ) {
        pending.add(Entry(owner, action))
    }

    fun submitRetained(
        owner: Any,
        action: () -> Boolean,
    ) {
        retained[owner] = Retained(owner, RETAIN_FLUSHES, action)
    }

    fun cancel(owner: Any) {
        pending.removeAll { it.owner === owner }
        retained.remove(owner)
    }

    fun hasPending(owner: Any): Boolean = retained.containsKey(owner) || pending.any { it.owner === owner }

    fun flush() {
        drainOneShot()
        drainRetained()
    }

    private fun drainOneShot() {
        if (pending.isEmpty()) return

        // Swap lists so an action can queue more work while we iterate.
        val swap = draining
        draining = pending
        pending = swap
        pending.clear()

        for (entry in draining) {
            runCatching { entry.action() }
                .onFailure { failed(entry.owner, it) }
        }
        draining.clear()
    }

    private fun drainRetained() {
        if (retained.isEmpty()) return

        // Snapshot: actions may submit or cancel entries.
        val owners = ArrayList(retained.keys)

        for (owner in owners) {
            val entry = retained[owner] ?: continue

            // A throwing action is dropped rather than retried.
            val done =
                runCatching { entry.action() }
                    .getOrElse {
                        failed(owner, it)
                        true
                    }

            // The action replaced its own entry; leave the new one alone.
            if (retained[owner] !== entry) continue

            if (done || --entry.flushesLeft <= 0) retained.remove(owner)
        }
    }

    private fun failed(
        owner: Any,
        error: Throwable,
    ) {
        DelicateMod.logger.error("[ActionScheduler] ${owner.javaClass.simpleName} action failed", error)
    }

    override fun onReset(reason: ResetReason) {
        pending.clear()
        draining.clear()
        retained.clear()
    }
}
