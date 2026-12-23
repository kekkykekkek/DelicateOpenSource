package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.mixin.accessor.InputAccessor
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MovementFix
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Input
import net.minecraft.world.phys.Vec2
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Unique
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Injected directly after `Input.tick()` inside `tickMovement`. */
@Mixin(LocalPlayer::class)
abstract class MixinClientPlayerEntityInput {
    /** Vanilla's `wasJumping`, captured before `ClientInput.tick()` overwrites it. */
    @Unique
    @JvmField
    var delicate_wasJumping: Boolean = false

    @Inject(
        method = ["aiStep"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/player/ClientInput;tick()V",
                shift = At.Shift.BEFORE,
                ordinal = 0,
            ),
        ],
    )
    private fun beforeMovementInput(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        delicate_wasJumping = (this as LocalPlayer).input.keyPresses.jump()
    }

    @Inject(
        method = ["aiStep"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/player/ClientInput;tick()V",
                shift = At.Shift.AFTER,
                ordinal = 0,
            ),
        ],
    )
    private fun onMovementInput(ci: CallbackInfo) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val player = this as LocalPlayer

        val input = player.input
        val accessor = input as InputAccessor

        val vector = accessor.getMovementVector()
        val current = input.keyPresses

        // Modules steer in the camera frame; the move fix below converts the result.
        val event =
            EventBus.post(
                MovementInputEvent(
                    vector.y,
                    vector.x,
                    current.jump(),
                    current.shift(),
                    current.sprint(),
                    delicate_wasJumping,
                ),
            )

        // A pending inventory click needs a still tick (Grim `MultiActionsC`).
        if (InventoryManager.wantsQuiet(player)) {
            event.forward = 0f
            event.sideways = 0f
            event.sneak = false
            event.sprint = false
        }

        var strafe = event.sideways
        var forward = event.forward

        var up = current.forward()
        var down = current.backward()
        var left = current.left()
        var right = current.right()

        // Grim simulates the reported keys, so they must match the edited vector.
        if (forward != vector.y || strafe != vector.x) {
            up = forward > IMPULSE_EPSILON
            down = forward < -IMPULSE_EPSILON
            left = strafe > IMPULSE_EPSILON
            right = strafe < -IMPULSE_EPSILON
        }

        if (RotationManager.moveFix == RotationManager.MoveFix.SILENT && RotationManager.correctingPhysics) {
            val keys = MovementFix.remap(strafe, forward, RotationManager.cameraYaw(player), player.yRot)
            if (keys != null) {
                up = keys.up
                down = keys.down
                left = keys.left
                right = keys.right

                // Same vector KeyboardInput builds from these keys.
                val remapped = Vec2(keys.strafe.toFloat(), keys.forward.toFloat()).normalized()
                strafe = remapped.x
                forward = remapped.y
            }
        }

        if (forward != vector.y || strafe != vector.x) {
            accessor.setMovementVector(Vec2(strafe, forward))
        }

        if (up != current.forward() ||
            down != current.backward() ||
            left != current.left() ||
            right != current.right() ||
            event.jump != current.jump() ||
            event.sneak != current.shift() ||
            event.sprint != current.sprint()
        ) {
            input.keyPresses = Input(up, down, left, right, event.jump, event.sneak, event.sprint)
        }
    }
}

/** Same threshold as `ClientInput.hasForwardImpulse`. */
private const val IMPULSE_EPSILON = 1.0e-5f
