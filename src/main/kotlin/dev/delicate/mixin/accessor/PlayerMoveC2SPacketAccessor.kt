package dev.delicate.mixin.accessor

import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ServerboundMovePlayerPacket::class)
interface PlayerMoveC2SPacketAccessor {
    @Accessor("x")
    fun getX(): Double

    @Accessor("y")
    fun getY(): Double

    @Accessor("z")
    fun getZ(): Double

    @Accessor("yRot")
    fun getYaw(): Float

    @Accessor("xRot")
    fun getPitch(): Float

    @Accessor("onGround")
    fun isOnGround(): Boolean

    @Accessor("horizontalCollision")
    fun isHorizontalCollision(): Boolean
}
