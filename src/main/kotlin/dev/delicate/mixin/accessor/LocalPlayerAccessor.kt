package dev.delicate.mixin.accessor

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Input
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(LocalPlayer::class)
interface LocalPlayerAccessor {
    /** Sprint state last sent to the server. Update it after sending sprint by hand (Grim `BadPacketsF`). */
    @Accessor("wasSprinting")
    fun getWasSprinting(): Boolean

    @Accessor("wasSprinting")
    fun setWasSprinting(sprinting: Boolean)

    /** Input last sent to the server. Update it after sending an input packet by hand, so vanilla sends the real one again. */
    @Accessor("lastSentInput")
    fun setLastSentInput(input: Input)

    /** Rotation last sent to the server. Update it after a rotation goes out by hand, or vanilla sends it again. */
    @Accessor("yRotLast")
    fun setYRotLast(yRot: Float)

    @Accessor("xRotLast")
    fun setXRotLast(xRot: Float)

    /** Ticks since vanilla last sent a position; at 20 or more, its next movement packet sends one. */
    @Accessor("positionReminder")
    fun setPositionReminder(ticks: Int)
}
