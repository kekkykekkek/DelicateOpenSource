package dev.delicate.module

import dev.delicate.module.setting.BooleanSetting
import dev.delicate.util.player.Teleports
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import kotlin.math.floor

/** Something that switches a module off by itself; see [DisableTriggers]. */
enum class DisableTrigger(
    val label: String,
    val description: String,
) {
    LEAVE(
        "On Leave",
        "Switch off once you are off the block you turned it on in: walked, knocked or teleported away. A jump that " +
            "lands back in it does not count",
    ),
    JUMP("On Jump", "Switch off as you jump up off that block"),
    PEARL("On Pearl", "Switch off when you throw an ender pearl to travel. One thrown at your feet to phase does not count"),
    CHORUS("On Chorus", "Switch off when you finish a chorus fruit"),
    LAGBACK("On Lagback", "Switch off when the server sets you back"),
    DEATH("On Death", "Switch off when you die"),
}

/** The "switch off when..." settings shared by every module that builds around you, made with [Module.disableTriggers]. */
class DisableTriggers internal constructor(
    private val master: BooleanSetting,
    private val triggers: Map<DisableTrigger, BooleanSetting>,
) {
    private var spot: BlockPos? = null
    private var armedMs = 0L

    /** The block the module was turned on in, once known. */
    val anchor: BlockPos? get() = spot

    /** Whether the module is tied to [anchor]: it switches off when you leave it, so work belongs around it. */
    val keepsSpot: Boolean get() = master.value && on(DisableTrigger.LEAVE)

    /** Starts over: a new spot, and only what happens from now on counts. */
    fun arm() {
        spot = null
        armedMs = System.currentTimeMillis()
    }

    /** The trigger that fires this tick, or null. */
    fun check(player: LocalPlayer): DisableTrigger? {
        if (!master.value) return null
        if (on(DisableTrigger.DEATH) && player.isDeadOrDying) return DisableTrigger.DEATH

        val home = spot ?: if (player.onGround()) spotOf(player).also { spot = it } else null
        if (home != null) {
            if (on(DisableTrigger.LEAVE) && left(player, home)) return DisableTrigger.LEAVE
            if (on(DisableTrigger.JUMP) && floor(player.y).toInt() > home.y) return DisableTrigger.JUMP
        }

        if (on(DisableTrigger.PEARL) && Teleports.lastPearlMs > armedMs) return DisableTrigger.PEARL
        if (on(DisableTrigger.CHORUS) && Teleports.lastChorusMs > armedMs) return DisableTrigger.CHORUS
        if (on(DisableTrigger.LAGBACK) && Teleports.lastLagbackMs() > armedMs) return DisableTrigger.LAGBACK
        return null
    }

    private fun on(trigger: DisableTrigger): Boolean = triggers[trigger]?.value == true

    /**
     * Off the spot: no longer over its column, or standing on the ground at another height. Being in the air over it
     * still counts as being there.
     */
    private fun left(
        player: LocalPlayer,
        home: BlockPos,
    ): Boolean {
        val box = player.boundingBox
        val over = box.maxX > home.x && box.minX < home.x + 1 && box.maxZ > home.z && box.minZ < home.z + 1
        if (!over) return true
        return player.onGround() && floor(player.y).toInt() != home.y
    }

    companion object {
        fun spotOf(player: LocalPlayer): BlockPos = BlockPos.containing(player.x, player.y, player.z)
    }
}
