package dev.delicate.plugin.guard

enum class Budget(
    val nanos: Long,
    /** Running over disables the plugin at once. */
    val fatal: Boolean = false,
) {
    TICK(4_000_000),
    HUD(2_000_000),
    WORLD(2_000_000),
    EVENT(1_000_000),
    LOAD(250_000_000, fatal = true),
}
