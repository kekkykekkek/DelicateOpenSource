package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.ChestStealer
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

class ChestAura :
    Module(
        name = "ChestAura",
        description = "Opens every chest, barrel and shulker box in reach once, for ChestStealer to empty",
        category = Category.WORLD,
    ) {
    private val range = float("Range", "Blocks from your eyes to the container's centre", 4.5f, 1f, 6f)
    private val barrels = bool("Barrels", "Also open barrels", true)
    private val shulkers = bool("Shulkers", "Also open placed shulker boxes", true)
    private val delay = int("Delay", "Ticks to wait after a container closes before opening the next", 4, 0, 40)
    private val rotateSpeed = float("Rotate Speed", "Degrees per tick while aiming", 120f, 20f, 180f)

    private val opened = HashSet<BlockPos>()
    private var cooldown = 0

    override val info: String
        get() = opened.size.toString()

    override fun onEnable() {
        ModuleManager.get<ChestStealer>()?.let { if (!it.enabled) it.enable() }
        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            if (player.containerMenu !== player.inventoryMenu || event.mc.gui.screen() != null) {
                cooldown = delay.value
                RotationManager.withdraw(this)
                return@onEvent
            }
            if (cooldown > 0) {
                cooldown--
                return@onEvent
            }
            val target = nearest(level, player)
            if (target == null) {
                RotationManager.withdraw(this)
                return@onEvent
            }
            val face = BlockBreaker.bestFace(level, player, target)
            val hit = Vec3.atCenterOf(target).add(face.unitVec3.scale(HALF))
            val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, hit)
            RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotateSpeed.value)
            if (!RotationManager.isSettled(this) || player.isShiftKeyDown) return@onEvent
            event.mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hit, face, target, false))
            markOpened(level, target)
            cooldown = delay.value
        }
    }

    override fun onDisable() {
        RotationManager.withdraw(this)
        opened.clear()
        cooldown = 0
    }

    override fun onReset(reason: ResetReason) {
        opened.clear()
        cooldown = 0
    }

    private fun nearest(
        level: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val eye = player.eyePosition
        val reach = range.value.toDouble()
        val r = ceil(reach).toInt()
        val origin = BlockPos.containing(eye)
        var best: BlockPos? = null
        var bestDist = reach * reach
        for (pos in BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
            if (pos in opened || !wanted(level, pos)) continue
            val dist = Vec3.atCenterOf(pos).distanceToSqr(eye)
            if (dist <= bestDist) {
                bestDist = dist
                best = pos.immutable()
            }
        }
        return best
    }

    private fun wanted(
        level: Level,
        pos: BlockPos,
    ): Boolean = when (level.getBlockEntity(pos)) {
        is ChestBlockEntity -> true
        is BarrelBlockEntity -> barrels.value
        is ShulkerBoxBlockEntity -> shulkers.value
        else -> false
    }

    private fun markOpened(
        level: Level,
        pos: BlockPos,
    ) {
        opened += pos
        val state = level.getBlockState(pos)
        if (state.block is ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            opened += pos.relative(ChestBlock.getConnectedDirection(state))
        }
    }

    private companion object {
        const val HALF = 0.5
        const val ROTATION_PRIORITY = 5
    }
}
