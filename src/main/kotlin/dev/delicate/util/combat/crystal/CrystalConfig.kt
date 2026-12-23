package dev.delicate.util.combat.crystal

/** The reach and self-damage limits [CrystalGeometry] judges crystal spots by. */
class CrystalConfig {
    var placeRange = 5.0f
    var breakRange = 5.0f
    var wallRange = 6f
    var breakWallRange = 6f
    var vanillaReach = true

    /** Only click a base's top face when the eye is above it (Grim PositionPlace). */
    var strictDirection = true

    /** Cosine of the widest angle off the look a spot may be; -1 allows any. */
    var viewCos = -1.0
    var maxSelfDamage = 8.0f
}
