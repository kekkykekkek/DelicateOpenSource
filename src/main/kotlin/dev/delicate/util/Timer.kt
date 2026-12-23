package dev.delicate.util

class Timer {
    private var last = System.nanoTime()

    fun passed(ms: Long): Boolean = (System.nanoTime() - last) >= ms * 1_000_000L

    fun reset() {
        last = System.nanoTime()
    }
}
