package dev.delicate.mixin.accessor

import com.mojang.authlib.minecraft.UserApiService
import net.minecraft.client.Minecraft
import net.minecraft.client.User
import net.minecraft.client.multiplayer.ProfileKeyPairManager
import net.minecraft.client.multiplayer.chat.report.ReportingContext
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Mutable
import org.spongepowered.asm.mixin.gen.Accessor

/** The session pieces [dev.delicate.account.AccountManager] swaps when switching account. */
@Mixin(Minecraft::class)
interface MinecraftSessionAccessor {
    @Mutable
    @Accessor("user")
    fun delicateSetUser(user: User)

    @Mutable
    @Accessor("userApiService")
    fun delicateSetUserApiService(service: UserApiService)

    @Mutable
    @Accessor("profileKeyPairManager")
    fun delicateSetProfileKeyPairManager(manager: ProfileKeyPairManager)

    @Accessor("reportingContext")
    fun delicateSetReportingContext(context: ReportingContext)
}
