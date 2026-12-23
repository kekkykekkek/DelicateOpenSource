package dev.delicate.plugin.impl

/** Lifetime and call cap for handles valid during one callback. */
abstract class ScopedHandle {
    private var open = true
    private var primitives = 0

    /** False once the cap is hit: drop the call. */
    protected fun use(): Boolean {
        check(open) { "draw handle used after its callback returned" }
        return ++primitives <= MAX_PRIMITIVES
    }

    protected fun ensureOpen() = check(open) { "draw handle used after its callback returned" }

    fun close() {
        open = false
    }

    companion object {
        const val MAX_PRIMITIVES = 4096
        const val MAX_TEXT = 256
    }
}
