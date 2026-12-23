package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.world.NoGlitchBlocks
import dev.delicate.util.player.Interactions
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.context.BlockPlaceContext
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * NoGlitchBlocks: placements are not predicted. The click still counts, so the hand swings and the packet goes; the
 * block appears with the server's update.
 */
@Mixin(BlockItem::class)
abstract class MixinBlockItem {
    @Inject(method = ["place"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onPlace(
        context: BlockPlaceContext,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        // The integrated server places for a ServerPlayer: only the client's own copy is held back.
        if (context.player !is LocalPlayer) return
        if (ModuleManager.get<NoGlitchBlocks>()?.guarded { it.holdsPlace() } == true) {
            Interactions.clickPlacedBlock = true
            cir.returnValue = InteractionResult.SUCCESS
        }
    }

    /** The click placed a block on the client (the NoCheatPlus punch goes out after it: MixinClientPlayerInteractionManager). */
    @Inject(method = ["place"], at = [At("RETURN")])
    @Suppress("UNUSED")
    private fun afterPlace(
        context: BlockPlaceContext,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        if (context.player is LocalPlayer && cir.returnValue.consumesAction()) Interactions.clickPlacedBlock = true
    }
}
