package dev.delicate.mixin.accessor

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.font.FontManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(Minecraft::class)
interface MinecraftClientAccessor {
    @Accessor("rightClickDelay")
    fun getItemUseCooldown(): Int

    @Accessor("rightClickDelay")
    fun setItemUseCooldown(cooldown: Int)

    /** Ticks left of the lockout vanilla applies after a swing that hits nothing. */
    @Accessor("missTime")
    fun delicateMissTime(): Int

    @Accessor("missTime")
    fun delicateSetMissTime(ticks: Int)

    /** The same call the left mouse button makes: swing, and attack whatever is under the crosshair. */
    @Invoker("startAttack")
    fun delicateStartAttack(): Boolean

    /** The same call the right mouse button makes. */
    @Invoker("startUseItem")
    fun delicateStartUseItem()

    /** Owns every loaded font; [dev.delicate.gui.font.SharpFonts] rebuilds Delicate's own through it. */
    @Accessor("fontManager")
    fun delicateFontManager(): FontManager
}
