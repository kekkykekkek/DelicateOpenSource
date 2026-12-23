package dev.delicate.util.world.basefinder

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection

/**
 * Reads a chunk section through its palette: each distinct block is judged once, then the 4096 blocks are walked as
 * palette ids in storage order (index y << 8 | z << 4 | x). A global palette (over 256 different blocks) is judged
 * lazily.
 */
class SectionReader {
    private var judged = IntArray(256)
    private val lazyJudged = Int2IntOpenHashMap().also { it.defaultReturnValue(UNJUDGED) }
    private var judge: (BlockState) -> Int = { 0 }
    private var palette: net.minecraft.world.level.chunk.Palette<BlockState>? = null
    private var global = false

    /** The verdict [judge] gave the section's single block, or -1 when it holds more than one kind. */
    fun begin(
        section: LevelChunkSection,
        judge: (BlockState) -> Int,
    ): Int {
        val data = section.states.data
        val palette = data.palette()
        this.palette = palette
        this.judge = judge
        val size = palette.size
        if (size == 1) return judge(palette.valueFor(0))
        global = size > judged.size
        if (global) {
            lazyJudged.clear()
        } else {
            for (id in 0 until size) judged[id] = judge(palette.valueFor(id))
        }
        return -1
    }

    /** Calls [visit] with the index and verdict of every block of the section [begin] opened, in storage order. */
    inline fun forEach(
        section: LevelChunkSection,
        crossinline visit: (index: Int, verdict: Int) -> Unit,
    ) {
        var index = 0
        section.states.data.storage().getAll { id ->
            visit(index++, verdictFor(id))
        }
    }

    fun verdictFor(id: Int): Int {
        if (!global) return judged[id]
        val known = lazyJudged.get(id)
        if (known != UNJUDGED) return known
        val verdict = judge(palette!!.valueFor(id))
        lazyJudged.put(id, verdict)
        return verdict
    }

    /** Lets go of the palette and the judge, so a reader holds nothing between scans. */
    fun end() {
        palette = null
        judge = { 0 }
    }

    private companion object {
        const val UNJUDGED = Int.MIN_VALUE
    }
}
