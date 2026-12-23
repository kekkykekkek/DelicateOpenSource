package dev.delicate.plugin.guard

/** Static hooks the [Instrumenter] inserts into plugin bytecode. */
object GuardHooks {
    const val INTERNAL = "dev/delicate/plugin/guard/GuardHooks"
    const val MAX_ARRAY = 4 * 1024 * 1024

    @JvmStatic
    fun tick() {
        if (++PluginGuard.counter and PluginGuard.CHECK_MASK == 0 || PluginGuard.killed) PluginGuard.checkpoint()
    }

    @JvmStatic
    fun rethrowIfKilled(t: Throwable) {
        if (t is PluginKilled) throw t
        if (PluginGuard.killed) PluginGuard.checkpoint()
    }

    @JvmStatic
    fun arraySize(n: Int): Int {
        if (n > MAX_ARRAY) PluginGuard.kill("allocated an array of $n elements")
        return n
    }

    /** - Running product of MULTIANEWARRAY dimensions */
    @JvmStatic
    fun arrayDim(
        total: Long,
        n: Int,
    ): Long {
        val product = total * n.coerceAtLeast(0)
        if (product > MAX_ARRAY) PluginGuard.kill("allocated an array of $product elements")
        return product
    }
}
