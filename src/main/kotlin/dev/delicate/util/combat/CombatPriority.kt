package dev.delicate.util.combat

/** Rotation and hotbar priorities for every combat role. A role's base priority is raised by an urgency boost. */
object CombatPriority {
    const val UTILITY = 2
    const val AURA = 10
    const val CRYSTAL = 20
    const val CITY = 22
    const val HOLE_FILL = 35
    const val AIM = 40
    const val SELF_FILL = 44
    const val SELF_TRAP = 45
    const val BLOCKER = 46
    const val TRAP = 50
    const val WEB = 50
    const val SURROUND = 60
    const val BED = 60
    const val QUIVER = 60
    const val MACE = 70

    /** SpearGun's aim while charging: the charge hits along the look the server holds. */
    const val SPEAR = 70

    /** SpearGun locked on in flight: above ElytraTarget's mace climb, which holds the look from far out. */
    const val SPEAR_CHASE = 71

    /** AutoLunge turning the server's look the tick before a dash; only for that tick. */
    const val LUNGE = 30

    /** A confident kill or totem pop in progress: outranks rebuilding a ring, not staying alive. */
    const val LETHAL_BOOST = 45

    /** A time-critical setup step, such as the tick a mined block drops. */
    const val TIMING_BOOST = 15

    fun boosted(
        base: Int,
        lethal: Boolean,
        timing: Boolean = false,
    ): Int = base + (if (lethal) LETHAL_BOOST else 0) + (if (timing) TIMING_BOOST else 0)
}
