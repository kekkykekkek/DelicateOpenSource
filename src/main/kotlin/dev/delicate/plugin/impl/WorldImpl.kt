package dev.delicate.plugin.impl

import dev.delicate.DelicateMod
import dev.delicate.plugin.api.EntityView
import dev.delicate.plugin.api.PlayerView
import dev.delicate.plugin.api.PluginWorld
import dev.delicate.util.combat.CombatManager
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries

class WorldImpl : PluginWorld {
    private var lookups = 0
    private var lookupTick = -1L

    override fun player(): PlayerView? = DelicateMod.mc.player?.let { Views.player(it) }

    override fun entities(range: Double): List<EntityView> {
        val player = DelicateMod.mc.player ?: return emptyList()
        val level = DelicateMod.mc.level ?: return emptyList()
        val r = range.coerceIn(0.0, MAX_RANGE)
        return level
            .entitiesForRendering()
            .asSequence()
            .filter { it !== player && it.distanceTo(player) <= r }
            .sortedBy { it.distanceToSqr(player) }
            .take(MAX_ENTITIES)
            .map { Views.entity(it, player) }
            .toList()
    }

    override fun fightTarget(): EntityView? {
        val player = DelicateMod.mc.player ?: return null
        return CombatManager.getTarget()?.let { Views.entity(it, player) }
    }

    override fun blockAt(
        x: Int,
        y: Int,
        z: Int,
    ): String? {
        val level = DelicateMod.mc.level ?: return null
        val tick = PluginRuntime.ticks
        if (tick != lookupTick) {
            lookupTick = tick
            lookups = 0
        }
        check(++lookups <= MAX_LOOKUPS) { "at most $MAX_LOOKUPS block lookups a tick" }
        val pos = BlockPos(x, y, z)
        if (!level.isLoaded(pos)) return null
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).block).toString()
    }

    override fun dimension(): String? = DelicateMod.mc.level
        ?.dimension()
        ?.identifier()
        ?.toString()

    private companion object {
        const val MAX_RANGE = 256.0
        const val MAX_ENTITIES = 256
        const val MAX_LOOKUPS = 256
    }
}
