package dev.delicate.mixin.accessor

import net.minecraft.client.player.ClientInput
import net.minecraft.world.phys.Vec2
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ClientInput::class)
interface InputAccessor {
    @Accessor("moveVector")
    fun getMovementVector(): Vec2

    @Accessor("moveVector")
    fun setMovementVector(vector: Vec2)
}
