package dev.delicate.plugin.guard

import dev.delicate.plugin.verify.PluginClassLoader

/** The only way into plugin code: one thread, one deadline. */
object PluginGuard {
    private class Frame(
        val plugin: GuardedPlugin,
        val deadline: Long,
        val budgetMs: Long,
        val thread: Thread,
    ) {
        var kill: PluginKilled? = null
    }

    private var frame: Frame? = null

    @JvmField
    internal var counter = 0

    @JvmField
    internal var killed = false

    const val CHECK_MASK = 1023

    fun <T> call(
        plugin: GuardedPlugin,
        budget: Budget,
        block: () -> T,
    ): T? = call(plugin, budget.nanos, budget.fatal, block)

    fun <T> call(
        plugin: GuardedPlugin,
        budgetNanos: Long,
        fatal: Boolean = false,
        block: () -> T,
    ): T? {
        val outer = frame
        if (outer != null) {
            // - Same plugin re-entering keeps the outer deadline
            check(outer.plugin === plugin && outer.thread === Thread.currentThread()) { "nested call into another plugin" }
            return block()
        }
        if (plugin.disabled) return null

        val current = Frame(plugin, System.nanoTime() + budgetNanos, budgetNanos / 1_000_000, Thread.currentThread())
        frame = current
        counter = 0
        killed = false
        try {
            return block()
        } catch (t: Throwable) {
            when {
                t is OutOfMemoryError -> plugin.disable("ran out of memory")
                t is PluginKilled -> plugin.strike(t.message ?: "killed", fatal)
                t is StackOverflowError -> plugin.strike("overflowed the stack", fatal)
                else -> plugin.strike("threw ${describe(t)}", fatal)
            }
            return null
        } finally {
            frame = null
            killed = false
        }
    }

    /** - A plugin's own exception may override toString: name only */
    private fun describe(t: Throwable): String = if (t.javaClass.classLoader is PluginClassLoader) t.javaClass.name else t.toString()

    /** Throws [PluginKilled] once the deadline passes. */
    @JvmStatic
    internal fun checkpoint() {
        val current = frame ?: throw PluginKilled("plugin code ran outside a guard")
        current.kill?.let { throw it }
        if (current.thread !== Thread.currentThread()) throw PluginKilled("plugin code ran on another thread")
        if (System.nanoTime() > current.deadline) throw kill(current, "ran over its ${current.budgetMs} ms budget")
    }

    @JvmStatic
    internal fun kill(reason: String): Nothing {
        val current = frame ?: throw PluginKilled(reason)
        throw current.kill ?: kill(current, reason)
    }

    private fun kill(
        current: Frame,
        reason: String,
    ): PluginKilled {
        val k = PluginKilled(reason)
        current.kill = k
        killed = true
        return k
    }
}
