package dev.delicate.util.anticheat

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Whether a block update came straight after a transaction ping. Grim sends one ahead of each block change and applies
 * the change when the ping is answered, so such an update is in Grim's world by the time the client sees it. The mark
 * is taken on the network thread and stays with its packet.
 */
object PingOrder {
    private val marks = Collections.synchronizedMap(IdentityHashMap<Any, Boolean>())

    @Volatile private var pingJustIn = false

    /** Main thread: the block update being handled, or null. */
    private var handling: Any? = null

    /** Network thread, each packet in arrival order: [ping] when it is a transaction ping, [update] for a block update. */
    fun arrived(
        packet: Any,
        ping: Boolean,
        update: Boolean,
    ) {
        if (update) {
            // Only updates still waiting to be handled are kept; a backlog this deep means they are being dropped.
            if (marks.size >= MAX_MARKS) marks.clear()
            marks[packet] = pingJustIn
        }
        pingJustIn = ping
    }

    /** Main thread: [packet] is being handled from now, or none once it is done (null). */
    fun handling(packet: Any?) {
        handling?.let { marks.remove(it) }
        handling = packet
    }

    /** Main thread, while a block update is handled: whether it came straight after a ping. */
    fun afterPing(): Boolean = handling?.let { marks[it] } == true

    fun reset() {
        marks.clear()
        pingJustIn = false
        handling = null
    }

    private const val MAX_MARKS = 256
}
