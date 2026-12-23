package dev.delicate.mixin.accessor

import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.network.DisconnectionDetails
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(DisconnectedScreen::class)
interface DisconnectedScreenAccessor {
    /** Why the connection ended, as the server or the client gave it. */
    @Accessor("details")
    fun delicateDetails(): DisconnectionDetails
}
