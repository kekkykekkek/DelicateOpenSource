package dev.delicate.plugin.api

/** What a plugin may see of the world. */
@RequiresPermission("world.read")
interface PluginWorld {
    /** You, or null outside a world. */
    fun player(): PlayerView?

    /** Entities within [range] blocks of you, nearest first; at most 256, range up to 256. */
    fun entities(range: Double): List<EntityView>

    /** The player you are fighting, as every Delicate combat module shares it. */
    fun fightTarget(): EntityView?

    /** Block id such as "minecraft:stone", or null where not loaded; 256 lookups a tick. */
    fun blockAt(
        x: Int,
        y: Int,
        z: Int,
    ): String?

    /** Such as "minecraft:overworld", or null outside a world. */
    fun dimension(): String?
}

@RequiresPermission("world.read")
class PlayerView internal constructor(
    val id: Int,
    val name: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float,
    val pitch: Float,
    val health: Float,
    val maxHealth: Float,
    val food: Int,
    val onGround: Boolean,
    val sneaking: Boolean,
    val sprinting: Boolean,
    val selectedSlot: Int,
)

@RequiresPermission("world.read")
class EntityView internal constructor(
    val id: Int,
    /** Such as "minecraft:zombie". */
    val type: String,
    val name: String,
    val isPlayer: Boolean,
    val isFriend: Boolean,
    val x: Double,
    val y: Double,
    val z: Double,
    val minX: Double,
    val minY: Double,
    val minZ: Double,
    val maxX: Double,
    val maxY: Double,
    val maxZ: Double,
    /** NaN for things that have no health. */
    val health: Float,
    val maxHealth: Float,
    val armor: Int,
    /** Blocks from you. */
    val distance: Double,
)
