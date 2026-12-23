package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.AnimalLoveEvent
import dev.delicate.event.events.EntitiesRemovedEvent
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.Velocity
import dev.delicate.module.modules.player.NoRotate
import dev.delicate.module.modules.render.PopChams
import dev.delicate.util.anticheat.PingOrder
import dev.delicate.util.anticheat.ServerVersion
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.player.HotbarResync
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.protocol.game.ClientboundAddEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket
import net.minecraft.world.entity.EntityEvent
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Relative
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Unique
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ClientPacketListener::class)
abstract class MixinClientPlayNetworkHandler {
    @Unique
    @JvmField
    var delicate_preExplosionVelocity: Vec3? = null

    @Unique
    @JvmField
    var delicate_explosionH: Double = 0.0

    @Unique
    @JvmField
    var delicate_explosionV: Double = 0.0

    @Unique
    @JvmField
    var delicate_savedYaw: Float = 0f

    @Unique
    @JvmField
    var delicate_savedPitch: Float = 0f

    @Unique
    @JvmField
    var delicate_restoreLook: Boolean = false

    /**
     * The server swings on its own for some clicks the client reads as CONSUME, such as shearing, and restarts its
     * attack strength with it. The client's timer restarts here to match. Servers older than 26.3 don't restart it
     * ([ServerVersion]).
     */
    @Inject(method = ["handleSwingAnimation"], at = [At("HEAD")])
    private fun onServerSwing(
        packet: ClientboundSwingAnimationPacket,
        ci: CallbackInfo,
    ) {
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread()) return
        val player = mc.player ?: return
        if (packet.entityId() == player.id && ServerVersion.restartsOnClicks()) player.resetOnlyAttackStrengthTicker()
    }

    /**
     * NoRotate keeps the player's view through a server teleport. So does a setback that echoes a silent rotation we
     * sent, which would otherwise turn the camera to the aim.
     */
    @Inject(method = ["handleMovePlayer"], at = [At("HEAD")])
    private fun onPositionLookHead(
        packet: ClientboundPlayerPositionPacket,
        ci: CallbackInfo,
    ) {
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread()) return

        delicate_restoreLook = false

        val noRotate = ModuleManager.get<NoRotate>()?.enabled == true
        val relatives = packet.relatives()
        val echo =
            Relative.Y_ROT !in relatives && Relative.X_ROT !in relatives &&
                RotationManager.echoesSilent(packet.change().yRot(), packet.change().xRot())
        if (!noRotate && !echo) return

        val player = mc.player ?: return
        delicate_savedYaw = player.yRot
        delicate_savedPitch = player.xRot
        delicate_restoreLook = true
    }

    @Inject(method = ["handleMovePlayer"], at = [At("RETURN")])
    private fun onPositionLookReturn(
        packet: ClientboundPlayerPositionPacket,
        ci: CallbackInfo,
    ) {
        if (!delicate_restoreLook) return
        delicate_restoreLook = false

        val player = Minecraft.getInstance().player ?: return
        player.yRot = delicate_savedYaw
        player.xRot = delicate_savedPitch
        player.yRotO = delicate_savedYaw
        player.xRotO = delicate_savedPitch
    }

    /** Lets [Velocity] apply, drop or replace knockback addressed to the player. */
    @Inject(
        method = ["handleSetEntityMotion"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun onVelocity(
        packet: ClientboundSetEntityMotionPacket,
        ci: CallbackInfo,
    ) {
        val mod = ModuleManager.get<Velocity>() ?: return
        if (!mod.enabled) return
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread()) return
        val player = mc.player ?: return
        if (packet.id() != player.id) return

        when (val response = mod.guarded { it.onKnockback(packet.movement()) } ?: return) {
            Velocity.Response.Vanilla -> Unit

            Velocity.Response.Drop -> ci.cancel()

            is Velocity.Response.Replace -> {
                ci.cancel()
                player.lerpMotion(response.motion)
            }
        }
    }

    @Inject(method = ["handleEntityEvent"], at = [At("TAIL")])
    private fun onEntityStatus(
        packet: ClientboundEntityEventPacket,
        ci: CallbackInfo,
    ) {
        val eventId = packet.eventId
        if (eventId != EntityEvent.DEATH && eventId != EntityEvent.PROTECTED_FROM_DEATH && eventId != EntityEvent.IN_LOVE_HEARTS) return
        val mc = Minecraft.getInstance()
        val world = mc.level ?: return
        val entity = packet.getEntity(world) ?: return

        if (eventId == EntityEvent.IN_LOVE_HEARTS) {
            if (entity is Animal) EventBus.post(AnimalLoveEvent(entity))
            return
        }

        if (eventId == EntityEvent.DEATH) {
            if (entity is LivingEntity) EventBus.post(EntityDeathEvent(entity))
            return
        }

        if (entity !is Player) return

        // Counted for everyone, not just while PopChams is on: the nametags read it too.
        PopTracker.record(entity)
        EventBus.post(TotemPopEvent(entity, PopTracker.count(entity.uuid)))

        val popChams = ModuleManager.get<PopChams>() ?: return
        if (popChams.enabled && popChams.totems.value) popChams.guarded { it.addPop(entity) }
    }

    // 26.4 sends an explosion's push as a motion added to the player, apart from the blast itself.
    @Inject(method = ["handleAddEntityMotion"], at = [At("HEAD")])
    private fun onExplosionHead(
        packet: ClientboundAddEntityMotionPacket,
        ci: CallbackInfo,
    ) {
        val mod = ModuleManager.get<Velocity>() ?: return
        if (!mod.enabled) return
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread()) return
        val player = mc.player ?: return

        if (packet.id() != player.id) return
        val knockback = packet.impulse()
        if (mod.guarded { it.onExplosionKnockback(knockback) } != true) return

        val (h, v) = mod.guarded { it.explosionScale() } ?: return
        delicate_preExplosionVelocity = player.deltaMovement
        delicate_explosionH = h
        delicate_explosionV = v
    }

    @Inject(method = ["handleAddEntityMotion"], at = [At("TAIL")])
    private fun onExplosionTail(
        packet: ClientboundAddEntityMotionPacket,
        ci: CallbackInfo,
    ) {
        val pre = delicate_preExplosionVelocity ?: return
        delicate_preExplosionVelocity = null
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return
        val knockback = player.deltaMovement.subtract(pre)
        player.deltaMovement = pre.add(knockback.multiply(delicate_explosionH, delicate_explosionV, delicate_explosionH))
    }

    @Inject(method = ["handleAddEntity"], at = [At("TAIL")])
    private fun onAddEntity(
        packet: ClientboundAddEntityPacket,
        ci: CallbackInfo,
    ) {
        val entity = Minecraft.getInstance().level?.getEntity(packet.id) ?: return
        EventBus.post(EntitySpawnEvent(entity))
    }

    @Inject(method = ["handleRemoveEntities"], at = [At("TAIL")])
    private fun onRemoveEntities(
        packet: ClientboundRemoveEntitiesPacket,
        ci: CallbackInfo,
    ) {
        EventBus.post(EntitiesRemovedEvent(packet.entityIds))
    }

    /** The block update being handled, so its listeners can read the ping mark it arrived with ([PingOrder]). */
    @Inject(method = ["handleBlockUpdate"], at = [At("HEAD")])
    private fun onBlockUpdateHead(
        packet: ClientboundBlockUpdatePacket,
        ci: CallbackInfo,
    ) {
        if (Minecraft.getInstance().isSameThread) PingOrder.handling(packet)
    }

    @Inject(method = ["handleBlockUpdate"], at = [At("RETURN")])
    private fun onBlockUpdateReturn(
        packet: ClientboundBlockUpdatePacket,
        ci: CallbackInfo,
    ) {
        if (Minecraft.getInstance().isSameThread) PingOrder.handling(null)
    }

    @Inject(method = ["handleChunkBlocksUpdate"], at = [At("HEAD")])
    private fun onSectionUpdateHead(
        packet: ClientboundSectionBlocksUpdatePacket,
        ci: CallbackInfo,
    ) {
        if (Minecraft.getInstance().isSameThread) PingOrder.handling(packet)
    }

    @Inject(method = ["handleChunkBlocksUpdate"], at = [At("RETURN")])
    private fun onSectionUpdateReturn(
        packet: ClientboundSectionBlocksUpdatePacket,
        ci: CallbackInfo,
    ) {
        if (Minecraft.getInstance().isSameThread) PingOrder.handling(null)
    }

    /** Grim's answer to a refused click resends a hotbar slot, which can hold the wrong item: [HotbarResync] checks it. */
    @Inject(method = ["handleContainerSetSlot"], at = [At("RETURN")])
    private fun onSetSlot(
        packet: ClientboundContainerSetSlotPacket,
        ci: CallbackInfo,
    ) {
        if (!Minecraft.getInstance().isSameThread) return
        HotbarResync.onSetSlot(packet.containerId, packet.slot, packet.item)
        if (packet.containerId == InventoryMenu.CONTAINER_ID && packet.slot == InventoryMenu.SHIELD_SLOT) OffhandManager.onServerOffhand()
    }

    /** The whole inventory from the server answers an offhand swap [OffhandManager] waits on. */
    @Inject(method = ["handleContainerContent"], at = [At("RETURN")])
    private fun onContainerContent(
        packet: ClientboundContainerSetContentPacket,
        ci: CallbackInfo,
    ) {
        if (!Minecraft.getInstance().isSameThread) return
        if (packet.containerId() == InventoryMenu.CONTAINER_ID) OffhandManager.onServerOffhand()
    }

    /** The offhand sent straight to the inventory (a container is open) answers it too. */
    @Inject(method = ["handleSetPlayerInventory"], at = [At("RETURN")])
    private fun onSetPlayerInventory(
        packet: ClientboundSetPlayerInventoryPacket,
        ci: CallbackInfo,
    ) {
        if (!Minecraft.getInstance().isSameThread) return
        if (packet.slot() == Inventory.SLOT_OFFHAND) OffhandManager.onServerOffhand()
    }
}
