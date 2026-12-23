package dev.delicate.util.anticheat

/** One self-check that tripped on our own packets, and how often. */
class CheckFlag(
    val check: String,
    val experimental: Boolean,
) {
    var count = 0
    var detail = ""
    var lastAt = 0L

    fun hit(detail: String) {
        count++
        this.detail = detail
        lastAt = System.currentTimeMillis()
    }
}
