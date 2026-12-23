package dev.delicate.util.entity

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.world.entity.player.Player
import java.util.UUID

/** How many totems each player has popped, and how long ago the last one was. */
object PopTracker : Resettable {
    private val counts = HashMap<UUID, Int>()
    private val last = HashMap<UUID, Long>()

    fun record(player: Player) {
        val id = player.uuid
        counts[id] = (counts[id] ?: 0) + 1
        last[id] = System.currentTimeMillis()
    }

    fun count(id: UUID): Int = counts[id] ?: 0

    /** Everyone who has popped since the world was joined, with their count. */
    fun entries(): Map<UUID, Int> = counts

    /** Milliseconds since this player's last pop, or null if they have not popped. */
    fun sinceLast(id: UUID): Long? = last[id]?.let { System.currentTimeMillis() - it }

    override fun onReset(reason: ResetReason) {
        // A respawn is still the same fight; leaving the world is not.
        if (reason == ResetReason.RESPAWN) return
        counts.clear()
        last.clear()
    }
}
