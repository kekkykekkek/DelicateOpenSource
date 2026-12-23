package dev.delicate.event

import dev.delicate.config.ConfigManager
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.event.events.ChunkUnloadEvent
import dev.delicate.event.events.ClientStoppingEvent
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.ConnectionJoinEvent
import dev.delicate.event.events.PostMovementEvent
import dev.delicate.event.events.PreMovementEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.ModuleManager
import dev.delicate.render.ColorSync
import dev.delicate.util.ActionScheduler
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.player.HotbarResync
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.rotation.RotationManager
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.minecraft.resources.Identifier

object ClientEvents {
    fun init() {
        // 26.x: the HUD is an ordered list of elements rather than a single callback.
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("delicate", "hud")) { context, tickCounter ->
            ColorSync.beginFrame()
            EventBus.post(RenderHudEvent(context, tickCounter))
        }

        ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            EventBus.post(ChunkLoadEvent(chunk))
        }

        ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk ->
            EventBus.post(ChunkUnloadEvent(chunk))
        }

        ClientPlayConnectionEvents.JOIN.register { _, _, _ ->
            ClientLifecycle.flushDisconnect()
            EventBus.post(ConnectionJoinEvent())
        }

        ClientPlayConnectionEvents.DISCONNECT.register { _, client ->
            ClientLifecycle.onDisconnect(client)
        }

        ClientLifecycleEvents.CLIENT_STOPPING.register { client ->
            EventBus.post(ClientStoppingEvent())
            ConfigManager.saveOnExit()
            ClientLifecycle.onStopping(client)
        }

        // Action window: before the movement packet, where vanilla sends its own actions.
        ClientTickEvents.START_CLIENT_TICK.register { client ->
            if (client.player == null || client.level == null) return@register

            // Slot changes before any action this tick.
            InventoryManager.preTick()
            HotbarResync.tick()
            OffhandManager.resolve()
            NetworkModel.tick()
            CrystalTracker.update()

            RotationManager.withServerRotation {
                ActionScheduler.actionWindow {
                    // Drain before the event: queued work was aimed last tick; new work waits for this tick's packet.
                    ActionScheduler.flush()
                    EventBus.post(PreTickEvent(client))
                }
            }
        }

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            ClientLifecycle.tick(client)

            EventBus.post(ClientTickEvent(client))

            val player = client.player
            if (player != null && client.level != null) {
                EntityTracker.tick()

                // Passengers skip sendPosition, so post the movement events here.
                if (player.isPassenger()) {
                    InventoryManager.preMovement()
                    EventBus.post(PreMovementEvent())
                    EventBus.post(PostMovementEvent())
                }

                // A survival click that waited for this still tick goes before the modules' own clicks.
                OffhandManager.afterQuietTick()
                EventBus.post(TickEvent(client))
            }

            ModuleManager.tickHeld(client)
            ConfigManager.tickAutosave()
        }
    }
}
