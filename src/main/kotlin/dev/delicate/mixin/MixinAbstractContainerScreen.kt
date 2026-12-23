package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.movement.InventoryMove
import dev.delicate.module.modules.player.InventorySorter
import dev.delicate.module.modules.player.InventoryTweaks
import dev.delicate.module.modules.render.Tooltips
import dev.delicate.module.setting.Binds
import dev.delicate.util.ContainerSlots
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.inventory.SlotWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.world.inventory.ContainerInput
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(AbstractContainerScreen::class)
abstract class MixinAbstractContainerScreen {
    /** Pick-block on a shulker or ender chest opens Tooltips' peek window instead of a clone click; otherwise InventorySorter may take the button. */
    @Inject(method = ["mouseClicked"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onMouseClicked(
        event: MouseButtonEvent,
        doubleClick: Boolean,
        cir: CallbackInfoReturnable<Boolean>,
    ) {
        val screen = this as Any as Screen
        val slot = ContainerSlots.at(this as Any as AbstractContainerScreen<*>, event.x(), event.y())
        ModuleManager.get<InventoryTweaks>()?.guarded { it.onPressed(screen, event.button(), slot) }
        if (Minecraft.getInstance().options.keyPickItem.matchesMouse(event) && ModuleManager.get<Tooltips>()?.guarded { it.onPickInContainer(screen, slot) } == true) {
            cir.returnValue = true
            return
        }
        if (ModuleManager.get<InventorySorter>()?.guarded { it.onInput(screen, slot, Binds.mouseFromSdl(event.button()), true, event.modifiers()) } == true) cir.returnValue = true
    }

    /** InventorySorter bound to a key: the slot under the cursor picks what is sorted. */
    @Inject(method = ["keyPressed"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onKeyPressed(
        event: KeyEvent,
        cir: CallbackInfoReturnable<Boolean>,
    ) {
        val sorter = ModuleManager.get<InventorySorter>() ?: return
        if (!sorter.enabled) return
        val mc = Minecraft.getInstance()
        val x = mc.mouseHandler.getScaledXPos(mc.window)
        val y = mc.mouseHandler.getScaledYPos(mc.window)
        val slot = ContainerSlots.at(this as Any as AbstractContainerScreen<*>, x, y)
        val screen = this as Any as Screen
        if (sorter.guarded { it.onInput(screen, slot, event.key(), false, event.modifiers()) } == true) cir.returnValue = true
    }

    /**
     * InventoryTweaks Anti Drop blocks throwing a protected stack; InventoryMove Strict holds a click made while moving
     * until a still tick.
     */
    @Inject(
        method = ["slotClicked(Lnet/minecraft/client/gui/components/inventory/SlotWidget;IILnet/minecraft/world/inventory/ContainerInput;)V"],
        at = [At("HEAD")],
        cancellable = true,
    )
    @Suppress("UNUSED")
    private fun onSlotClicked(
        slotWidget: SlotWidget?,
        slotId: Int,
        buttonNum: Int,
        containerInput: ContainerInput,
        ci: CallbackInfo,
    ) {
        val slot = slotWidget?.slot()
        val screen = this as Any as AbstractContainerScreen<*>
        val menu = screen.menu
        val thrown =
            when {
                containerInput == ContainerInput.THROW -> slot?.item
                slot == null && containerInput == ContainerInput.PICKUP -> menu.carried
                else -> null
            }
        if (thrown != null && ModuleManager.get<InventoryTweaks>()?.guarded { it.blocksDrop(thrown) } == true) {
            ci.cancel()
            return
        }
        if (screen is CreativeModeInventoryScreen) return
        val player = Minecraft.getInstance().player ?: return
        val move = ModuleManager.get<InventoryMove>() ?: return
        if (move.guarded { it.holdsClick(player, menu.containerId, slot?.index ?: slotId, buttonNum, containerInput) } == true) ci.cancel()
    }
}
