package dev.delicate.util.combat

/**
 * SpearGun's side of a crystal fight. A spear and crystals share the target's hurt cooldown and the same hand, so they
 * take turns: on foot AutoCrystal goes first, being the bigger hit; gliding, the spear keeps the hand.
 */
object SpearCrystals {
    /** Ticks the turn stays with AutoCrystal after its last crystal to place: its spot holds that crystal till it breaks. */
    const val CRYSTAL_GRACE_TICKS = 10

    /** Whether AutoCrystal has the turn: on foot, with a crystal to place in the last [CRYSTAL_GRACE_TICKS] ticks. */
    fun crystalTurn(
        onFoot: Boolean,
        shotTick: Int,
        now: Int,
    ): Boolean = onFoot && now - shotTick in 0..CRYSTAL_GRACE_TICKS
}
