package dev.delicate.plugin.impl

import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.PluginPermission
import dev.delicate.plugin.api.EntityView
import dev.delicate.plugin.api.IncomingPacket
import dev.delicate.plugin.api.MovePacket
import dev.delicate.plugin.api.MovementInput
import dev.delicate.plugin.api.PluginEvents

class EventsImpl(
    val ctx: PluginContextImpl,
) : PluginEvents {
    internal val tick = ArrayList<() -> Unit>()
    internal val join = ArrayList<() -> Unit>()
    internal val leave = ArrayList<() -> Unit>()
    internal val packetIn = ArrayList<(IncomingPacket) -> Unit>()
    internal val packetOut = ArrayList<(MovePacket) -> Unit>()
    internal val chat = ArrayList<(String) -> Unit>()
    internal val input = ArrayList<(MovementInput) -> Unit>()
    internal val attack = ArrayList<(EntityView) -> Unit>()

    init {
        PluginRuntime.addEvents(this)
        ctx.handle.onClose { PluginRuntime.removeEvents(this) }
    }

    // - The runtime iterates copies, so adding mid-event is safe
    private fun <T> add(
        list: ArrayList<T>,
        listener: T,
        permission: PluginPermission? = null,
    ) {
        permission?.let { ctx.need(it) }
        check(list.size < MAX_LISTENERS) { "at most $MAX_LISTENERS listeners of a kind" }
        list += listener
    }

    override fun onTick(listener: () -> Unit) = add(tick, listener)

    override fun onJoin(listener: () -> Unit) = add(join, listener)

    override fun onLeave(listener: () -> Unit) = add(leave, listener)

    override fun onPacketIn(listener: (IncomingPacket) -> Unit) = add(packetIn, listener, PluginPermission.PACKETS_READ)

    override fun onPacketOut(listener: (MovePacket) -> Unit) = add(packetOut, listener, PluginPermission.PACKETS_READ)

    override fun onChat(listener: (String) -> Unit) = add(chat, listener, PluginPermission.CHAT_READ)

    override fun onMovementInput(listener: (MovementInput) -> Unit) = add(input, listener, PluginPermission.PLAYER_CONTROL)

    override fun onAttack(listener: (EntityView) -> Unit) = add(attack, listener, PluginPermission.WORLD_READ)

    private companion object {
        const val MAX_LISTENERS = 16
    }
}
