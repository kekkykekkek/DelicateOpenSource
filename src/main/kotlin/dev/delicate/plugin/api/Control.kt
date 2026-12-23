package dev.delicate.plugin.api

/** Acting as the player. Claims drop when the plugin unloads. */
@RequiresPermission("player.control")
interface PluginPlayer {
    /** Turn toward a rotation this tick; call every tick to hold it. [priority] 0-9, built-in modules win. */
    fun rotate(
        yaw: Float,
        pitch: Float,
        priority: Int,
    )

    /** Hold hotbar [slot] 0-8 until [releaseSlot]. */
    fun selectSlot(slot: Int)

    fun releaseSlot()

    /** Attack the entity with [entityId] if it is within reach; false when it was not sent. */
    fun attack(entityId: Int): Boolean

    /** Use the item in the main hand, or the offhand. */
    fun useItem(offhand: Boolean): Boolean
}

/** This tick's movement keys, valid only inside the callback that received it. */
@RequiresPermission("player.control")
class MovementInput internal constructor(
    private val event: dev.delicate.event.events.MovementInputEvent,
) : dev.delicate.plugin.impl.ScopedHandle() {
    var forward: Float
        get() = read { event.forward }
        set(v) = write { event.forward = v.coerceIn(-1f, 1f) }
    var sideways: Float
        get() = read { event.sideways }
        set(v) = write { event.sideways = v.coerceIn(-1f, 1f) }
    var jump: Boolean
        get() = read { event.jump }
        set(v) = write { event.jump = v }
    var sneak: Boolean
        get() = read { event.sneak }
        set(v) = write { event.sneak = v }
    var sprint: Boolean
        get() = read { event.sprint }
        set(v) = write { event.sprint = v }

    private inline fun <T> read(get: () -> T): T {
        ensureOpen()
        return get()
    }

    private inline fun write(set: () -> Unit) {
        ensureOpen()
        set()
    }
}
