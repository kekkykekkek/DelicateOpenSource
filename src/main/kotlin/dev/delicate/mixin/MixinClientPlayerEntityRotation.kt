package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.PostMovementEvent
import dev.delicate.event.events.PreMovementEvent
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Puts the server rotation on the player during `aiStep` (physics, for the move fix) and
 * `sendPosition` (so vanilla builds the packet from it).
 */
@Mixin(LocalPlayer::class)
abstract class MixinClientPlayerEntityRotation {
    @Inject(
        method = ["aiStep"],
        at = [At("HEAD")],
    )
    private fun hookPhysicsHead(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        RotationManager.beginPhysics(this as LocalPlayer)
    }

    @Inject(
        method = ["aiStep"],
        at = [At("TAIL")],
    )
    private fun hookPhysicsTail(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        RotationManager.endPhysics(this as LocalPlayer)
    }

    @Inject(
        method = ["sendPosition"],
        at = [At("HEAD")],
    )
    private fun hookMovementHead(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val player = this as LocalPlayer

        // Normally a no-op; aiStep already resolved.
        RotationManager.resolveForTick(player)
        RotationManager.applyServerRotation(player)

        // After applying rotation, so items used here match the packet (Grim `BadPacketsJ`).
        EventBus.post(PreMovementEvent())
        // Last before the packet, so the server ends the tick on the slot meant for it.
        InventoryManager.preMovement()
    }

    @Inject(
        method = ["sendPosition"],
        at = [At("TAIL")],
    )
    private fun hookMovementTail(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val player = this as LocalPlayer

        RotationManager.restoreClientRotation(player)
        EventBus.post(PostMovementEvent())
    }
}
