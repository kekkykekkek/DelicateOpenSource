package dev.delicate.event.events

import java.util.UUID

/** StashFinder logged a new stash: where, how it scored and what it holds, as "3 chests, 1 shulker". Client thread. */
class StashFoundEvent(
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String,
    val score: Int,
    val contents: String,
)

/**
 * BaseFinder found a new base: the middle of its clues, its score, and what gave it away ("3 signs, 2 shulker boxes").
 * Client thread.
 */
class BaseFoundEvent(
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String,
    val score: Int,
    val summary: String,
)

/**
 * VisualRange saw [name] enter or leave view, [distance] blocks off toward [bearing]. Posted regardless of its chat
 * settings. Client thread.
 */
class VisualRangeEvent(
    val uuid: UUID,
    val name: String,
    val kind: Kind,
    val distance: Int,
    val bearing: String,
) {
    enum class Kind {
        /** Came into view. */
        ENTER,

        /** Came back into view where they had logged out. */
        RETURN,

        /** Left view by walking off. */
        LEAVE,

        /** Left view by logging out. */
        LOGOUT,
    }
}
