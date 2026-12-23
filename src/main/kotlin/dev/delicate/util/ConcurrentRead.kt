package dev.delicate.util

/**
 * Reads game state that another thread may change mid-read. Retries on [ConcurrentModificationException] up to
 * `attempts` times, then gives up with null.
 */
object ConcurrentRead {
    inline fun <T> retrying(
        attempts: Int,
        read: () -> T,
    ): T? {
        repeat(attempts) {
            try {
                return read()
            } catch (ignored: ConcurrentModificationException) {
                Thread.onSpinWait()
            }
        }
        return null
    }
}
