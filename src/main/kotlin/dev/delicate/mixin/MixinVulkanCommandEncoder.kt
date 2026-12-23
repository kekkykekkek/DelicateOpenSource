package dev.delicate.mixin

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyArg

/** Aligns texture staging uploads; vanilla's unaligned offsets lose the device on radv. */
@Mixin(VulkanCommandEncoder::class)
abstract class MixinVulkanCommandEncoder {
    @ModifyArg(
        method = ["writeToTexture"],
        at = [
            At(
                value = "INVOKE",
                target =
                "Lcom/mojang/renderpearl/backend/vulkan/VulkanTransientMemory;uploadStaging(Ljava/nio/ByteBuffer;JI)" +
                    "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;",
            ),
        ],
        index = 1,
    )
    @Suppress("UNUSED")
    // 16: largest texel block size, multiple of 4
    private fun alignStaging(alignment: Long): Long = maxOf(alignment, 16L)
}
