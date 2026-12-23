package dev.delicate.util.player

import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.anticheat.ServerVersion
import dev.delicate.util.combat.Spears
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3

/** Attacks and look tests shared by combat and building modules. */
object Interactions {
    /** The low point of a target checked for sight, over its feet. */
    private const val SIGHT_FEET = 0.1

    /** How far off a box's face the eye may be and still count as touching it. */
    private const val EYE_ON_FACE = 1.0e-7

    /**
     * In sight of the eye, for a hit. Where wall hits are refused (6b6t, NoCheatPlus) that is any of the target's eyes,
     * middle or feet; elsewhere vanilla's eye-to-eye line.
     */
    fun inSight(
        player: Player,
        target: Entity,
    ): Boolean {
        if (player.hasLineOfSight(target)) return true
        if (!AntiCheatConfig.noWallActions) return false
        val eye = player.eyePosition
        val box = target.boundingBox
        val middle = box.center
        return listOf(middle, Vec3(middle.x, box.minY + SIGHT_FEET, middle.z)).any { point ->
            player.level().clip(ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
        }
    }

    private val mc
        get() = Minecraft.getInstance()

    /** Whether the last attack was held back by an [dev.delicate.event.events.AttackEvent] listener. */
    @JvmStatic
    var attackHeld = false

    /** Whether the click on a block going out now placed one on the client: set by MixinBlockItem, read after the click. */
    @JvmStatic
    var clickPlacedBlock = false

    /**
     * After a click on a block or entity, or an item use, with the client's predicted [result]: restarts the client's
     * attack timer to match the server. A 26.3 server restarts the attack strength after each click that succeeds with
     * a swing, which the client doesn't do itself. The server skips some, so the client may wait slightly longer than
     * needed, never less. Older servers restart nothing for a click ([ServerVersion]).
     */
    fun followServerReset(
        player: Player,
        result: InteractionResult,
    ) {
        if (!ServerVersion.restartsOnClicks()) return
        if (result is InteractionResult.Success && result.swingSource() != InteractionResult.SwingSource.NONE) player.resetOnlyAttackStrengthTicker()
    }

    /** Attacks the way a vanilla click does: the attack packet, then a main-hand swing. */
    fun attack(
        player: LocalPlayer,
        target: Entity,
    ): Boolean {
        val gameMode = mc.gameMode ?: return false
        if (!PacketLedger.mayHit(target.id) || !PacketLedger.canSend(PacketLedger.Category.ATTACK)) return false
        if (AntiCheatConfig.ncp && !NcpModel.canAttack(player, target)) return false

        // The server drops attack packets while a spear is held: a spear only hits with its jab.
        val held = player.mainHandItem
        if (held.has(DataComponents.PIERCING_WEAPON)) {
            if (player.cannotAttackWithItem(held, 0) || !spearMeets(player, held, target)) return false
            return sendJab(player, held)
        }

        gameMode.attack(player, target)
        // A held attack sends nothing, so it must not swing either: the punch resets the server's attack cooldown.
        if (attackHeld) return false
        swingAttack(player)
        return true
    }

    /**
     * Swings [hand] the way vanilla does after an attack or dig tick: the local animation, then the swing packet, which
     * anti-cheats count.
     */
    fun swingAttack(
        player: LocalPlayer,
        hand: InteractionHand = InteractionHand.MAIN_HAND,
    ) {
        player.swing(hand, false)
        player.connection.send(ServerboundSwingPacket(hand))
    }

    /**
     * Swings after a use or a place, on the client and with the swing packet, as vanilla's startUseItem does; [silent]
     * leaves out the local animation and sends the packet alone.
     */
    fun swingUse(
        player: LocalPlayer,
        hand: InteractionHand,
        silent: Boolean = false,
    ) {
        if (!silent) player.swing(hand, false)
        player.connection.send(ServerboundSwingPacket(hand))
    }

    /**
     * A dig or attack swing sent to the server without the local animation. Grim reads the held tool off the punch, so
     * a server-only slot goes out first.
     */
    fun packetSwing(player: LocalPlayer) {
        InventoryManager.sendServerSlot()
        player.connection.send(ServerboundSwingPacket(InteractionHand.MAIN_HAND))
    }

    /** A dig or attack swing: [packetSwing] when [silent], else [swingAttack]. */
    fun swing(
        player: LocalPlayer,
        silent: Boolean,
        hand: InteractionHand = InteractionHand.MAIN_HAND,
    ) = if (silent) packetSwing(player) else swingAttack(player, hand)

    /** Whether a ray from the eye along [yaw]/[pitch] meets [box] within [range]. */
    fun lookMeets(
        player: LocalPlayer,
        yaw: Float,
        pitch: Float,
        box: AABB,
        range: Double,
    ): Boolean {
        val eye = player.getEyePosition(1f)
        if (box.contains(eye)) return true

        val end = eye.add(dev.delicate.util.rotation.viewVector(pitch, yaw).scale(range))
        return box.clip(eye, end).isPresent
    }

    /** Whether the rotation the server already holds meets [box] within [range]. */
    fun heldLookMeets(
        player: LocalPlayer,
        box: AABB,
        range: Double,
    ): Boolean {
        val look = RotationManager.heldLook() ?: return false
        return lookMeets(player, look.x, look.y, box, range)
    }

    /**
     * Puts the hotbar spear in [slot] in hand on the server for one jab at [target]. The server judges it by the item
     * held before, so the jab has that item's damage and cooldown at the spear's reach (attribute swapping). The slot
     * goes back afterwards, on the next tick under Grim's experimental checks.
     */
    fun swapJab(
        player: LocalPlayer,
        target: Entity,
        slot: Int,
    ): Boolean {
        if (!PacketLedger.mayHit(target.id) || !PacketLedger.canSend(PacketLedger.Category.ATTACK)) return false
        if (AntiCheatConfig.ncp && !NcpModel.canAttack(player, target)) return false
        val spear = player.inventory.getItem(slot)
        if (!spearMeets(player, spear, target)) return false
        var sent = false
        InventoryManager.withServerSlot(slot) { sent = sendJab(player, spear) }
        return sent
    }

    /**
     * One jab with [spear] in the server's main hand: the STAB packet, before this tick's movement packet as vanilla
     * sends it (Grim `Post`), then the swing vanilla sends after a jab.
     */
    fun sendJab(
        player: LocalPlayer,
        spear: ItemStack,
    ): Boolean {
        val gameMode = mc.gameMode ?: return false
        val weapon = spear.get(DataComponents.PIERCING_WEAPON) ?: return false
        gameMode.piercingAttack(weapon)
        // 1.21.11 vanilla swings (animation and swing packet) right after the jab.
        player.swing(InteractionHand.MAIN_HAND)
        Spears.jabbed(player, spear)
        return true
    }

    /**
     * Whether a jab with [spear] would hit [target]: the server casts it along the look it holds, 2 to 4.5 blocks plus
     * our last move along that look, widened by its hitbox margin. [box] is where the target will be, [eye] the eye it
     * casts from, and [moved] our last move as the server took it. Blocks in the way are not checked.
     */
    fun spearMeets(
        player: LocalPlayer,
        spear: ItemStack,
        target: Entity,
        box: AABB = target.boundingBox,
        eye: Vec3 = player.getEyePosition(1f),
        moved: Vec3 = Vec3.ZERO,
    ): Boolean {
        val range = spear.get(DataComponents.ATTACK_RANGE) ?: return false
        // With no rotation sent since the last teleport, the server's look is the one the player has.
        val look = RotationManager.heldLook() ?: Vec2(player.yRot, player.xRot)
        val direction = dev.delicate.util.rotation.viewVector(look.y, look.x)
        val from = eye.add(direction.scale(range.effectiveMinRange(player).toDouble()))
        val to = eye.add(direction.scale(range.effectiveMaxRange(player) + maxOf(0.0, moved.dot(direction))))
        val margined = box.inflate(range.hitboxMargin().toDouble())
        return margined.contains(from) || margined.clip(from, to).isPresent
    }

    /** The hotbar slot of a spear without Lunge (a Lunge spear would throw you forward with each jab), or -1. */
    fun plainSpearSlot(player: LocalPlayer): Int = (0..8).firstOrNull { slot ->
        val stack = player.inventory.getItem(slot)
        stack.has(DataComponents.PIERCING_WEAPON) && Spears.lungeLevel(player, stack) == 0
    } ?: -1

    /** Grim `Hitboxes`/`Reach`: an attack sent now must meet the target along the look the server already holds. */
    fun canHit(
        player: LocalPlayer,
        target: Entity,
    ): Boolean {
        if (AntiCheatConfig.ncp && !NcpModel.canAttack(player, target)) return false
        // A spear's jab is always aimed by the server, whatever the anticheat settings.
        val held = player.mainHandItem
        if (held.has(DataComponents.PIERCING_WEAPON)) return spearMeets(player, held, target)
        if (!AntiCheatConfig.raytraceAttacks) return true
        // An eye inside the box or on one of its faces meets it from any look. A ray from a face never enters the box,
        // so without this the hit would never go out.
        if (target.boundingBox.inflate(EYE_ON_FACE).contains(player.eyePosition)) return true
        return heldLookMeets(player, target.boundingBox, player.entityInteractionRange())
    }
}
