package dev.delicate.event

import dev.delicate.DelicateMod
import dev.delicate.event.events.ConnectionDisconnectEvent
import dev.delicate.module.ModuleManager
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import java.util.concurrent.atomic.AtomicBoolean

enum class ResetReason {
    WORLD_CHANGE,

    RESPAWN,

    DISCONNECT,
}

interface Resettable {
    fun onReset(reason: ResetReason)
}

object ClientLifecycle {
    private val resettables = ArrayList<Resettable>()

    private var lastWorld: ClientLevel? = null
    private var lastPlayer: LocalPlayer? = null

    private val disconnectPending = AtomicBoolean()

    @Volatile
    private var stopping = false

    fun register(vararg targets: Resettable) {
        resettables.addAll(targets)
    }

    fun tick(mc: Minecraft) {
        flushDisconnect()

        val world = mc.level
        val player = mc.player

        if (world !== lastWorld) {
            lastWorld = world
            lastPlayer = player
            reset(ResetReason.WORLD_CHANGE)
            return
        }

        if (player !== lastPlayer) {
            lastPlayer = player
            reset(ResetReason.RESPAWN)
        }
    }

    /** Fabric fires this from Netty's channelInactive too, so the reset waits for the client thread. */
    fun onDisconnect(mc: Minecraft) {
        if (stopping) return
        disconnectPending.set(true)
        if (mc.isSameThread) flushDisconnect() else mc.execute { flushDisconnect() }
    }

    /** Client thread only; the tick and the next join catch a reset that `Minecraft.disconnect` dropped from the task queue. */
    fun flushDisconnect() {
        if (!disconnectPending.getAndSet(false)) return
        reset(ResetReason.DISCONNECT)
        EventBus.post(ConnectionDisconnectEvent())
    }

    /** Quitting from a world resets now: its connection closes after the client stops running tasks. */
    fun onStopping(mc: Minecraft) {
        if (mc.connection != null) disconnectPending.set(true)
        stopping = true
        flushDisconnect()
    }

    private fun reset(reason: ResetReason) {
        for (target in resettables) {
            runCatching { target.onReset(reason) }
                .onFailure { DelicateMod.logger.error("[Lifecycle] ${target.javaClass.simpleName} failed to reset", it) }
        }

        for (module in ModuleManager.modules) {
            runCatching { module.onReset(reason) }
                .onFailure { DelicateMod.logger.error("[Lifecycle] ${module.name} failed to reset", it) }
        }
    }
}
