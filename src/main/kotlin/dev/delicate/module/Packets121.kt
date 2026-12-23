package dev.delicate.module

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.world.InteractionHand

/**
 * 1.21.11 has no ServerboundAttackPacket: an attack is a ServerboundInteractPacket with the ATTACK action, and its
 * only public factory needs a live entity. These build and read that packet by entity id.
 */
object Packets121 {
    /** ServerboundInteractPacket.ActionType.ATTACK, written as a VarInt ordinal (INTERACT=0, ATTACK=1, INTERACT_AT=2). */
    private const val ATTACK_ORDINAL = 1

    /** An attack on [entityId] that may not exist on our side yet (crystal id prediction). */
    fun attack(entityId: Int, sneaking: Boolean): ServerboundInteractPacket {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            buf.writeVarInt(entityId)
            buf.writeVarInt(ATTACK_ORDINAL)
            buf.writeBoolean(sneaking)
            return ServerboundInteractPacket.STREAM_CODEC.decode(buf)
        } finally {
            buf.release()
        }
    }
}

/**
 * 26.x interact(player, entity, hit, hand) sends one packet with the hit location. 1.21.11 splits it the way vanilla
 * right-click does (Minecraft.startUseItem): interactAt first, then a plain interact if that did not consume the action.
 */
fun net.minecraft.client.multiplayer.MultiPlayerGameMode.interact(
    player: net.minecraft.world.entity.player.Player,
    entity: net.minecraft.world.entity.Entity,
    hit: net.minecraft.world.phys.EntityHitResult,
    hand: InteractionHand,
): net.minecraft.world.InteractionResult {
    val result = interactAt(player, entity, hit, hand)
    return if (result.consumesAction()) result else interact(player, entity, hand)
}
