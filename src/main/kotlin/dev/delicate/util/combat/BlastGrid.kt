package dev.delicate.util.combat

import dev.delicate.event.EventBus
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ChunkLoadEvent
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.PowderSnowBlock
import net.minecraft.world.level.block.ScaffoldingBlock
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.floor

/**
 * The blocks around the player as a voxel grid, so explosion exposure rays walk an array instead of the world.
 * Irregular shapes defer to vanilla's clip.
 */
object BlastGrid {
    const val CLEAR = 0
    const val BLOCKED = 1
    const val UNKNOWN = 2

    private const val EMPTY: Byte = 0
    private const val WEAK: Byte = 1
    private const val RESISTANT: Byte = 2
    private const val IRREGULAR: Byte = 3

    private const val HALF_XZ = 16
    private const val HALF_Y = 10
    private const val SIZE_X = HALF_XZ * 2 + 1
    private const val SIZE_Y = HALF_Y * 2 + 1
    private const val SIZE_Z = HALF_XZ * 2 + 1
    private const val RECENTER = 4
    private const val MAX_STEPS = 96

    private val cells = ByteArray(SIZE_X * SIZE_Y * SIZE_Z)
    private var originX = 0
    private var originY = 0
    private var originZ = 0
    private var level: Level? = null
    private var dirty = true
    private val cursor = BlockPos.MutableBlockPos()

    fun init() {
        EventBus.on<BlockUpdateEvent> { event -> update(event.pos, event.state) }
        EventBus.on<ChunkLoadEvent> { dirty = true }
    }

    /** Rebuilds when the player has walked off-centre, the world changed, or chunks arrived. */
    fun refresh(force: Boolean) {
        val mc = Minecraft.getInstance()
        val world = mc.level ?: return
        val player = mc.player ?: return
        val px = floor(player.x).toInt()
        val py = floor(player.y).toInt()
        val pz = floor(player.z).toInt()
        val moved = abs(px - (originX + HALF_XZ)) > RECENTER || abs(py - (originY + HALF_Y)) > RECENTER || abs(pz - (originZ + HALF_XZ)) > RECENTER
        if (!force && !dirty && world === level && !moved) return
        level = world
        dirty = false
        originX = px - HALF_XZ
        originY = py - HALF_Y
        originZ = pz - HALF_XZ
        var i = 0
        for (y in 0 until SIZE_Y) {
            for (z in 0 until SIZE_Z) {
                for (x in 0 until SIZE_X) {
                    cursor.set(originX + x, originY + y, originZ + z)
                    cells[i++] = classify(world, cursor, world.getBlockState(cursor))
                }
            }
        }
    }

    private fun update(
        pos: BlockPos,
        state: BlockState,
    ) {
        val world = level ?: return
        val x = pos.x - originX
        val y = pos.y - originY
        val z = pos.z - originZ
        if (x !in 0 until SIZE_X || y !in 0 until SIZE_Y || z !in 0 until SIZE_Z) return
        cells[index(x, y, z)] = classify(world, pos, state)
    }

    private fun classify(
        world: Level,
        pos: BlockPos,
        state: BlockState,
    ): Byte {
        if (state.isAir) return EMPTY
        val block = state.block
        if (block is ScaffoldingBlock || block is PowderSnowBlock) return IRREGULAR
        val shape = state.getCollisionShape(world, pos)
        if (shape.isEmpty) return EMPTY
        if (!Block.isShapeFullBlock(shape)) return IRREGULAR
        return if (block.explosionResistance >= RESISTANT_AT) RESISTANT else WEAK
    }

    private fun index(
        x: Int,
        y: Int,
        z: Int,
    ): Int = (y * SIZE_Z + z) * SIZE_X + x

    /**
     * Whether the segment from (fx, fy, fz) to (tx, ty, tz) passes through a full block, as `BlockGetter.clip` decides
     * it; [UNKNOWN] when only vanilla can say.
     */
    fun trace(
        fx: Double,
        fy: Double,
        fz: Double,
        tx: Double,
        ty: Double,
        tz: Double,
        weakPassable: Boolean,
        removed: Long,
        ignored: LongOpenHashSet,
    ): Int {
        if (level == null || dirty) return UNKNOWN
        var x = floor(fx).toInt()
        var y = floor(fy).toInt()
        var z = floor(fz).toInt()
        val endX = floor(tx).toInt()
        val endY = floor(ty).toInt()
        val endZ = floor(tz).toInt()
        val dx = tx - fx
        val dy = ty - fy
        val dz = tz - fz
        val stepX = sign(dx)
        val stepY = sign(dy)
        val stepZ = sign(dz)
        val deltaX = if (stepX != 0) abs(1.0 / dx) else Double.MAX_VALUE
        val deltaY = if (stepY != 0) abs(1.0 / dy) else Double.MAX_VALUE
        val deltaZ = if (stepZ != 0) abs(1.0 / dz) else Double.MAX_VALUE
        var maxX = firstCrossing(stepX, x, fx, deltaX)
        var maxY = firstCrossing(stepY, y, fy, deltaY)
        var maxZ = firstCrossing(stepZ, z, fz, deltaZ)

        repeat(MAX_STEPS) {
            val gx = x - originX
            val gy = y - originY
            val gz = z - originZ
            if (gx !in 0 until SIZE_X || gy !in 0 until SIZE_Y || gz !in 0 until SIZE_Z) return UNKNOWN
            val cell = cells[index(gx, gy, gz)]
            if (cell != EMPTY && !(cell == WEAK && weakPassable)) {
                val key = BlockPos.asLong(x, y, z)
                if (key != removed && !ignored.contains(key)) return if (cell == IRREGULAR) UNKNOWN else BLOCKED
            }
            if (x == endX && y == endY && z == endZ) return CLEAR
            // The segment ends exactly on a face: vanilla's clip does not count the block behind it.
            if (maxX >= 1.0 && maxY >= 1.0 && maxZ >= 1.0) return CLEAR
            if (maxX < maxY) {
                if (maxX < maxZ) {
                    x += stepX
                    maxX += deltaX
                } else {
                    z += stepZ
                    maxZ += deltaZ
                }
            } else if (maxY < maxZ) {
                y += stepY
                maxY += deltaY
            } else {
                z += stepZ
                maxZ += deltaZ
            }
        }
        return UNKNOWN
    }

    private fun sign(d: Double): Int = when {
        d > 0 -> 1
        d < 0 -> -1
        else -> 0
    }

    /** The segment fraction at which the ray first leaves its starting cell along one axis. */
    private fun firstCrossing(
        step: Int,
        cell: Int,
        from: Double,
        delta: Double,
    ): Double = when {
        step > 0 -> (cell + 1 - from) * delta
        step < 0 -> (from - cell) * delta
        else -> Double.MAX_VALUE
    }

    fun invalidate() {
        dirty = true
    }

    /** Matches DamageManager's terrain rule: blocks this tough stop a blast even with Ignore Terrain. */
    private const val RESISTANT_AT = 600f
}
