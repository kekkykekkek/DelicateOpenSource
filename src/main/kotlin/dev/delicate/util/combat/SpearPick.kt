package dev.delicate.util.combat

/** The sums SpearGun picks its spear and its next target by, kept apart from the game so they can be checked alone. */
object SpearPick {
    /**
     * Roughly what a charge takes off a target, to compare spears by: 1 + the closing speed in m/s times the spear's
     * [multiplier], plus Sharpness. A glide closes at about [GLIDE_CLOSING], a sprint at [SPRINT_CLOSING], and when
     * [lunging] a Lunge spear adds [LUNGE_PER_LEVEL] a level.
     */
    fun chargeScore(
        multiplier: Float,
        sharpness: Int,
        lungeLevel: Int,
        gliding: Boolean,
        lunging: Boolean,
    ): Double {
        val closing =
            when {
                gliding -> GLIDE_CLOSING
                lunging -> SPRINT_CLOSING + lungeLevel * LUNGE_PER_LEVEL
                else -> SPRINT_CLOSING
            }
        return 1.0 + closing * multiplier + sharpnessBonus(sharpness)
    }

    /** Sharpness adds half a point a level, plus half a point. */
    fun sharpnessBonus(level: Int): Double = if (level > 0) 0.5 * level + 0.5 else 0.0

    /** A spear with [usesLeft] at or under [minDurability] is left alone, so it does not break mid-fight. */
    fun durable(
        usesLeft: Int,
        minDurability: Int,
    ): Boolean = usesLeft > minDurability

    /**
     * How open a player is to a finishing charge, lowest first: [JUST_POPPED] in the last [POP_WINDOW_MS], [NO_TOTEM]
     * armoured but holding no totem, and [GUARDED] for anyone else.
     */
    fun exposure(
        poppedAgoMs: Long?,
        armoured: Boolean,
        holdsTotem: Boolean,
    ): Int = when {
        poppedAgoMs != null && poppedAgoMs in 0..POP_WINDOW_MS -> JUST_POPPED
        armoured && !holdsTotem -> NO_TOTEM
        else -> GUARDED
    }

    /** The candidate with the lowest [exposure], then the lowest [metric]. */
    fun <T> best(
        candidates: List<T>,
        exposure: (T) -> Int,
        metric: (T) -> Double,
    ): T? = candidates.minWithOrNull(compareBy(exposure).thenBy(metric))

    const val JUST_POPPED = 0
    const val NO_TOTEM = 1
    const val GUARDED = 2

    /** A totem's absorption lasts 5 s. */
    const val POP_WINDOW_MS = 5000L

    /** About what a glider closes on its target at, in m/s: a pass at 1 block a tick. */
    const val GLIDE_CLOSING = 20.0

    /** A sprint, in m/s. */
    const val SPRINT_CLOSING = 5.6

    /** Lunge III throws you about 27.5 m/s. */
    const val LUNGE_PER_LEVEL = 9.2
}
