package dev.delicate.mixin

import dev.delicate.plugin.PluginManager
import net.minecraft.CrashReport
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Every crash report names Delicate's version, its plugins, and any plugin whose code is in the trace. */
@Mixin(CrashReport::class)
abstract class MixinCrashReport {
    @Inject(method = ["getDetails(Ljava/lang/StringBuilder;)V"], at = [At("TAIL")])
    private fun delicateDetails(
        builder: StringBuilder,
        ci: CallbackInfo,
    ) {
        runCatching { builder.append(PluginManager.crashDetails((this as Any as CrashReport).exception)) }
    }
}
