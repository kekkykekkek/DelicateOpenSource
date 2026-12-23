package dev.delicate.event.events

/** Posted after the client has polled movement input and before anything consumes it. */
class MovementInputEvent(
    var forward: Float,
    var sideways: Float,
    var jump: Boolean,
    var sneak: Boolean,
    var sprint: Boolean,
    /** Last tick's jump input (vanilla `wasJumping`); press-edge actions need this false. */
    val wasJumping: Boolean = false,
) {
    val hasInput: Boolean get() = forward != 0f || sideways != 0f
}
