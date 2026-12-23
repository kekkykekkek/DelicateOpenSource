package dev.delicate.util.combat

import net.minecraft.world.entity.LivingEntity

enum class TargetType {
    PLAYER,
    FAKE_PLAYER,
    HOSTILE,
    PASSIVE,
}

class TargetInfo {
    var entity: LivingEntity? = null
        private set

    var type: TargetType = TargetType.PLAYER
        internal set

    var distance: Double = 0.0
        internal set

    var health: Float = 0f
        internal set

    var absorption: Float = 0f
        internal set

    var armor: Int = 0
        internal set

    var isFriend: Boolean = false
        internal set

    var predictedX: Double = 0.0
        internal set

    var predictedY: Double = 0.0
        internal set

    var predictedZ: Double = 0.0
        internal set

    val effectiveHealth: Float get() = health + absorption

    val isValid: Boolean get() = entity?.isAlive == true

    internal fun bind(target: LivingEntity?) {
        entity = target
    }

    fun clear() {
        entity = null
        distance = 0.0
        health = 0f
        absorption = 0f
        armor = 0
        isFriend = false
    }
}
