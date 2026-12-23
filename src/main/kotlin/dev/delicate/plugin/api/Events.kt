package dev.delicate.plugin.api

/** Plugin-wide listeners, active while the plugin is loaded. */
interface PluginEvents {
    fun onTick(listener: () -> Unit)

    fun onJoin(listener: () -> Unit)

    fun onLeave(listener: () -> Unit)

    @RequiresPermission("packets.read")
    fun onPacketIn(listener: (IncomingPacket) -> Unit)

    @RequiresPermission("packets.read")
    fun onPacketOut(listener: (MovePacket) -> Unit)

    /** Incoming chat and system messages; never what you type. */
    @RequiresPermission("chat.read")
    fun onChat(listener: (String) -> Unit)

    @RequiresPermission("player.control")
    fun onMovementInput(listener: (MovementInput) -> Unit)

    /** You attacked something, by hand or by a module. */
    @RequiresPermission("world.read")
    fun onAttack(listener: (EntityView) -> Unit)
}

@RequiresPermission("chat.send")
interface PluginChat {
    /** Sends chat, or a server command when it starts with "/"; once a second, and logged. */
    fun send(message: String)
}

/** HTTPS to the hosts in the manifest's `net` list only. */
@RequiresPermission("net")
interface PluginNet {
    fun get(
        url: String,
        callback: (HttpResult) -> Unit,
    )

    fun post(
        url: String,
        body: String,
        contentType: String,
        callback: (HttpResult) -> Unit,
    )
}

@RequiresPermission("net")
class HttpResult internal constructor(
    /** 0 when the request failed before a response. */
    val status: Int,
    val body: String,
    /** Why it failed, or null. */
    val error: String?,
)
