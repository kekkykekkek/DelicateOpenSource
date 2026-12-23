package dev.delicate.module.modules.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.AttackEvent
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.LocalPlayerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.movement.ElytraFly
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes

/** Holds your swings back until they will actually land as critical hits. */
class Criticals :
    Module(
        name = "Criticals",
        description = "Holds attacks until they land as fully charged critical hits",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf("Jump", "Wait", "Packet"),
            0,
            "Jump: hop, then swing on the way down. Wait: only swing when you are already falling. " +
                "Packet: fake a short fall with two extra movement packets; Grim simulates each as a tick " +
                "(Simulation, Timer, and Post when you stand still), so use Jump or Wait there",
        )

    val maxHold =
        int(
            "Max Hold",
            "Ms a swing may be held before it is released uncritted (0 = hold forever)",
            600,
            0,
            3000,
        )

    val stopSprint = bool("Stop Sprint", "Drop sprint for the hit, which vanilla requires for a crit", true)
    val onlyLiving = bool("Only Living", "Ignore entities that cannot be crit anyway", true)

    val offset =
        float(
            "Offset",
            "Height of the faked hop in Packet mode; vanilla rejects anything at or above 0.0625",
            0.01f,
            0.001f,
            0.06f,
        )

    private var holdingSince = 0L

    /** When the last swing came in, so a hold nobody is still clicking for can be let go. */
    private var lastAttack = 0L
    private var wantJump = false
    private var lastJump = 0L

    /** Keeps sprint released until the held hit goes out. */
    private var holdSprintOff = false

    override fun onEnable() {
        reset()

        onEvent<AttackEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (event.player !== player) return@onEvent
            if (onlyLiving.value && event.target !is LivingEntity) return@onEvent

            lastAttack = System.currentTimeMillis()

            if (hopeless(player)) {
                release()
                return@onEvent
            }

            // Short of charge the swing is only held back. Max Hold counts the fall alone, or it would run out just
            // before the crit it waited for.
            if (!charged(player)) {
                event.cancelled = true
                return@onEvent
            }

            if (expired()) {
                release()
                return@onEvent
            }

            if (falling(player)) {
                if (stopSprint.value && sprintMustWait(player)) {
                    hold(event)
                    return@onEvent
                }
                release()
                return@onEvent
            }

            // Charged but still grounded: make the fall, or wait for one.
            when (mode.current) {
                "Packet" -> {
                    if (stopSprint.value && sprintMustWait(player)) {
                        hold(event)
                        return@onEvent
                    }
                    sendHop(player)
                    release()
                }

                "Wait" -> hold(event)

                else -> {
                    requestJump(player)
                    hold(event)
                }
            }
        }

        onEvent<PreTickEvent> {
            if (holdingSince == 0L || maxHold.value == 0) return@onEvent
            if (System.currentTimeMillis() - lastAttack >= maxHold.value) release()
        }

        // Low priority, so it has the last word over Sprint on the sprint key.
        onEvent<MovementInputEvent>(EventBus.Priority.LOW) { event ->
            if (holdSprintOff) event.sprint = false

            if (!wantJump) return@onEvent
            wantJump = false
            event.jump = true
        }
    }

    /**
     * KillAura's next swing is [ticks] away. In Jump mode the hop goes early enough that the fall is under way as the
     * weapon charges, for a crit every recharge.
     */
    fun swingIn(
        player: LocalPlayer,
        ticks: Int,
    ) {
        if (!enabled || mode.current != "Jump") return
        if (!player.onGround() || hopeless(player)) return
        if (ticks > riseTicks(player)) return
        requestJump(player)
    }

    /** Moves from a jump to the first one that falls, when a swing crits: 7 for a plain jump, more with Jump Boost. */
    private fun riseTicks(player: LocalPlayer): Int {
        val boost = player.getEffect(MobEffects.JUMP_BOOST)?.let { 0.1 * (it.amplifier + 1) } ?: 0.0
        var rise = player.getAttributeValue(Attributes.JUMP_STRENGTH) + boost
        val gravity = player.getAttributeValue(Attributes.GRAVITY)
        var moves = 1
        while (rise > 0.0 && moves < MAX_RISE_TICKS) {
            rise = (rise - gravity) * AIR_DRAG
            moves++
        }
        return moves
    }

    /** Drops sprint for the hit. */
    private fun sprintMustWait(player: LocalPlayer): Boolean {
        if (!player.isSprinting) return false

        if (!AntiCheatConfig.experimental) {
            dropSprint(player)
            return false
        }

        player.isSprinting = false
        holdSprintOff = true
        return true
    }

    /**
     * Nothing that follows can produce a crit, so let the swing through. Flying with no fall under way is one, as a
     * jump only climbs; a dive still crits.
     */
    private fun hopeless(player: LocalPlayer): Boolean = player.onClimbable() ||
        player.isInWater ||
        player.isPassenger() ||
        player.isMobilityRestricted() ||
        (flying(player) && !falling(player)) ||
        // An AutoMace smash: held for charge it would only land without the smash.
        ModuleManager.get<AutoMace>()?.striking == true

    private fun flying(player: LocalPlayer): Boolean = player.isFallFlying ||
        player.abilities.flying ||
        ModuleManager.get<ElytraFly>()?.chestFlying(player) == true

    private fun charged(player: LocalPlayer): Boolean = player.getAttackStrengthScale(0.5f) >= CHARGED

    private fun falling(player: LocalPlayer): Boolean = player.fallDistance > 0.0 && !player.onGround()

    private fun hold(event: AttackEvent) {
        if (holdingSince == 0L) holdingSince = System.currentTimeMillis()
        event.cancelled = true
    }

    private fun release() {
        holdingSince = 0L
        holdSprintOff = false
    }

    /** Gives up on a swing that has been held too long. */
    private fun expired(): Boolean {
        if (maxHold.value == 0) return false
        if (holdingSince == 0L) return false
        return System.currentTimeMillis() - holdingSince >= maxHold.value
    }

    /** Asks for a jump on the next input poll rather than forcing one now. */
    private fun requestJump(player: LocalPlayer) {
        if (!player.onGround()) return

        val now = System.currentTimeMillis()
        if (now - lastJump < JUMP_COOLDOWN_MS) return

        lastJump = now
        wantJump = true
    }

    /** Up and straight back down. */
    private fun sendHop(player: LocalPlayer) {
        val network = player.connection
        val step = offset.value.toDouble()

        network.send(
            ServerboundMovePlayerPacket.Pos(player.x, player.y + step, player.z, false, false),
        )
        network.send(
            ServerboundMovePlayerPacket.Pos(player.x, player.y, player.z, false, false),
        )
    }

    /** Clearing the flag alone would only reach the server on the next `sendMovementPackets`. */
    private fun dropSprint(player: LocalPlayer) {
        if (!player.isSprinting) return

        player.isSprinting = false

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = player as LocalPlayerAccessor
        if (!accessor.getWasSprinting()) return

        player.connection.send(
            ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.STOP_SPRINTING),
        )
        accessor.setWasSprinting(false)
    }

    private fun reset() {
        holdingSince = 0L
        lastAttack = 0L
        wantJump = false
        lastJump = 0L
        holdSprintOff = false
    }

    override fun onDisable() = reset()

    override fun onReset(reason: ResetReason) = reset()

    private companion object {
        /** `attack()` only grants the crit bonus on a charged swing. */
        const val CHARGED = 0.9f

        /** Mirrors vanilla's 10-tick `jumpingCooldown`. */
        const val JUMP_COOLDOWN_MS = 500L

        /** Vertical speed kept each tick in the air, after gravity. */
        const val AIR_DRAG = 0.98

        /** A cap on the rise, for attribute values no jump could have. */
        const val MAX_RISE_TICKS = 40
    }
}
