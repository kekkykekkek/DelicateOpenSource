package dev.delicate.render.gpu

import com.mojang.blaze3d.buffers.GpuBufferSlice
import com.mojang.blaze3d.buffers.Std140Builder
import com.mojang.blaze3d.buffers.Std140SizeCalculator
import net.minecraft.client.renderer.DynamicUniformStorage
import java.nio.ByteBuffer

/** A std140 uniform block that can be written several times a frame. */
class UniformBlock(
    private val label: String,
    layout: (Std140SizeCalculator) -> Unit,
) {
    private val size = Std140SizeCalculator().also(layout).get()

    private var storage: DynamicUniformStorage<Payload>? = null

    init {
        GpuFrame.track(this)
    }

    /** Writes one instance of the block; [fill] must put fields in the order `layout` sized them. */
    fun write(fill: (Std140Builder) -> Unit): GpuBufferSlice {
        val current =
            storage
                ?: DynamicUniformStorage<Payload>(label, size, INITIAL_CAPACITY).also { storage = it }
        return current.writeUniform(Payload(fill))
    }

    fun endFrame() {
        storage?.endFrame()
    }

    /** Identity equality on purpose: vanilla's dedupe of equal consecutive writes never applies. */
    private class Payload(
        private val fill: (Std140Builder) -> Unit,
    ) : DynamicUniformStorage.DynamicUniform {
        override fun write(byteBuffer: ByteBuffer) {
            fill(Std140Builder.intoBuffer(byteBuffer))
        }
    }

    private companion object {
        const val INITIAL_CAPACITY = 8
    }
}

/** Per-frame bookkeeping shared by Delicate's GPU effects. */
object GpuFrame {
    private val blocks = ArrayList<UniformBlock>()

    /** Counts frames, for work that should happen at most once per frame. */
    var index = 0L
        private set

    fun track(block: UniformBlock) {
        blocks += block
    }

    /** Start of `GameRenderer.render`: recycles every uniform block's ring buffer. */
    fun begin() {
        index++
        for (block in blocks) block.endFrame()
    }

    /** Seconds on a slow wrap, so shader animation keeps float precision in long sessions. */
    fun seconds(): Float = ((System.nanoTime() / 1_000_000L) % WRAP_MS).toFloat() / 1000f

    private const val WRAP_MS = 3_600_000L
}
