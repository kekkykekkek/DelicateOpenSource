package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Clips into the wall you stand against with an ender pearl thrown at your feet. */
class PearlPhase :
    Module(
        name = "PearlPhase",
        description = "Throws a pearl at your feet to clip part way into the wall you are pressed against",
        category = Category.COMBAT,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_ONCE, MODE_AUTO),
            0,
            "Once: phase now and switch off. Auto: phase whenever you walk into a wall while standing outside one",
        )
    private val toward =
        enum(
            "Toward",
            listOf(TOWARD_MOVE, TOWARD_LOOK),
            0,
            "Which edge of your block to throw at: the way you are walking (where you look when standing still), or always where you look",
        )
    private val pitch = float("Pitch", "How steeply the pearl goes down; steeper lands nearer your feet", 85f, 70f, 90f)
    private val offhand = bool("Offhand", "Use a pearl in the off hand first", true)
    private val cooldown =
        int("Cooldown", "Milliseconds after a throw before Auto throws again", 1000, 250, 3000).visibleWhen { mode.value == 1 }
    private val combatOnly =
        bool("Only In Combat", "Auto only phases while you are in a fight", true).visibleWhen { mode.value == 1 }
    private val notify = bool("Notify", "Say in chat why Once gave up", true).visibleWhen { mode.value == 0 }

    /** The camera's yaw at the end of last tick: during the action window the player carries the server's. */
    private var cameraYaw = Float.NaN
    private var aimYaw = 0f
    private var aimPitch = 0f
    private var aiming = false
    private var aimTicks = 0
    private var lastThrow = 0L

    override fun onEnable() {
        aiming = false
        aimTicks = 0
        cameraYaw = mc.player?.yRot ?: Float.NaN

        onEvent<ClientTickEvent> { event ->
            event.mc.player?.let { cameraYaw = it.yRot }
        }

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            val gameMode = event.mc.gameMode ?: return@onEvent
            tick(player, level, gameMode)
        }
    }

    override fun onDisable() = stop()

    override fun onReset(reason: ResetReason) = stop()

    private fun stop() {
        RotationManager.withdraw(this)
        aiming = false
        aimTicks = 0
    }

    private fun tick(
        player: LocalPlayer,
        level: Level,
        gameMode: MultiPlayerGameMode,
    ) {
        val once = mode.value == 0
        if (!once && combatOnly.value && !CombatManager.inCombat()) {
            stop()
            return
        }

        if (phased(player, level)) {
            stop()
            if (once) giveUp("Already inside a block")
            return
        }
        if (!player.onGround() || !player.horizontalCollision) {
            stop()
            if (once) giveUp("Walk into a wall first")
            return
        }
        if (player.cooldowns.isOnCooldown(Items.ENDER_PEARL.defaultInstance)) {
            stop()
            if (once) giveUp("Pearls are on cooldown")
            return
        }
        if (!once && System.currentTimeMillis() - lastThrow < cooldown.value) return

        val inOffhand = offhand.value && player.offhandItem.`is`(Items.ENDER_PEARL)
        val slot = if (inOffhand) -1 else InventoryManager.findHotbarSlot(Items.ENDER_PEARL)
        if (!inOffhand && slot < 0) {
            stop()
            if (once) giveUp("No ender pearl in your hotbar")
            return
        }

        if (!aiming) {
            val yaw = throwYaw(player) ?: return
            aimYaw = yaw
            aimPitch = pitch.value
            aiming = true
            aimTicks = 0
        }

        RotationManager.submit(this, aimYaw, aimPitch, ROTATION_PRIORITY, RotationManager.INSTANT_SPEED)
        if (++aimTicks > AIM_TIMEOUT) {
            stop()
            if (once) giveUp("Could not turn to throw")
            return
        }

        // The use packet carries the look the server holds, so throw once that look is ours.
        val held = RotationManager.heldLook() ?: return
        if (abs(wrap(held.x - aimYaw)) > LOOK_TOLERANCE || abs(held.y - aimPitch) > LOOK_TOLERANCE) return

        val thrown =
            if (inOffhand) {
                gameMode.useItem(player, InteractionHand.OFF_HAND)
                true
            } else {
                InventoryManager.swap(slot) { gameMode.useItem(player, InteractionHand.MAIN_HAND) }
            }
        if (!thrown) return

        lastThrow = System.currentTimeMillis()
        stop()
        if (once) disable()
    }

    /** True when your box already overlaps a block. */
    private fun phased(
        player: LocalPlayer,
        level: Level,
    ): Boolean = !level.noCollision(player, player.boundingBox.deflate(OVERLAP_SLACK))

    /**
     * The yaw from the middle of your block to the point on its edge that the way you are going leaves through:
     * a wall, or the corner between two when going diagonally.
     */
    private fun throwYaw(player: LocalPlayer): Float? {
        val camera = if (cameraYaw.isNaN()) player.yRot else cameraYaw
        var dirX: Double
        var dirZ: Double

        val keys = player.input.keyPresses
        var forward = 0.0
        if (keys.forward()) forward += 1.0
        if (keys.backward()) forward -= 1.0
        var sideways = 0.0
        if (keys.left()) sideways += 1.0
        if (keys.right()) sideways -= 1.0

        val yawRad = Math.toRadians(camera.toDouble())
        if (toward.value == 0 && (forward != 0.0 || sideways != 0.0)) {
            val length = sqrt(forward * forward + sideways * sideways)
            forward /= length
            sideways /= length
            dirX = sideways * cos(yawRad) - forward * sin(yawRad)
            dirZ = forward * cos(yawRad) + sideways * sin(yawRad)
        } else {
            dirX = -sin(yawRad)
            dirZ = cos(yawRad)
        }

        val cell = BlockPos.containing(player.x, player.y + CELL_LIFT, player.z)
        val centerX = cell.x + 0.5
        val centerZ = cell.z + 0.5
        val edgeX = (player.x + dirX * REACH_OUT).coerceIn(cell.x.toDouble(), cell.x + 1.0)
        val edgeZ = (player.z + dirZ * REACH_OUT).coerceIn(cell.z.toDouble(), cell.z + 1.0)
        if (abs(edgeX - centerX) < 1.0E-3 && abs(edgeZ - centerZ) < 1.0E-3) return null
        return RotationUtil.yawTo(centerX, centerZ, edgeX, edgeZ)
    }

    private fun giveUp(reason: String) {
        if (notify.value) CommandManager.chat("§5[PearlPhase] §c$reason")
        disable()
    }

    private fun wrap(degrees: Float): Float {
        var value = degrees % 360f
        if (value >= 180f) value -= 360f
        if (value < -180f) value += 360f
        return value
    }

    private companion object {
        const val MODE_ONCE = "Once"
        const val MODE_AUTO = "Auto"
        const val TOWARD_MOVE = "Movement"
        const val TOWARD_LOOK = "Look"

        /** Above sneaking and walking, below everything that keeps you alive. */
        const val ROTATION_PRIORITY = CombatPriority.SURROUND + 5

        const val AIM_TIMEOUT = 10
        const val LOOK_TOLERANCE = 0.5f

        /** Far enough out that the clamp always lands on the block's edge. */
        const val REACH_OUT = 2.0

        /** Standing on a slab or a carpet still counts as the block you are in. */
        const val CELL_LIFT = 0.2

        const val OVERLAP_SLACK = 1.0E-3
    }
}
