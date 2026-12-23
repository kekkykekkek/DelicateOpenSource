package dev.delicate.mixin.accessor

import net.minecraft.client.gui.components.BossHealthOverlay
import net.minecraft.client.gui.components.LerpingBossEvent
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import java.util.UUID

@Mixin(BossHealthOverlay::class)
interface BossHealthOverlayAccessor {
    /** The bars on screen, in the order the server added them. */
    @Accessor("events")
    fun delicateEvents(): Map<UUID, LerpingBossEvent>
}
