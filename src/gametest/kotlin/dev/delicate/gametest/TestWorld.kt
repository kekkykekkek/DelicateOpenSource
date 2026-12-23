package dev.delicate.gametest

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.levelgen.presets.WorldPresets
import java.util.UUID

// The API's lambdas carry a generic exception type Kotlin cannot infer; these pin it. T is bounded by Any because
// computeOnServer/computeOnClient declare <T> non-null here.
internal fun <T : Any> TestServerContext.compute(action: (MinecraftServer) -> T): T = computeOnServer<T, RuntimeException> { action(it) }

internal fun TestServerContext.run(action: (MinecraftServer) -> Unit) = runOnServer<RuntimeException> { action(it) }

internal fun <T : Any> ClientGameTestContext.client(action: (Minecraft) -> T): T = computeOnClient<T, RuntimeException> { action(it) }

/** The flat obsidian floor every test stands on, high in the air away from the generated terrain. */
internal object TestWorld {
    const val FLOOR = 100

    /**
     * The world both tests run in: superflat, no structures. A default world generates real terrain for the spawn
     * area, and on a CI runner's four cores that does not finish inside the API's world-load timeout -- the run
     * sticks at "Preparing spawn area: 16%" until the test gives up. Nothing here uses the terrain: [buildFloor]
     * lays its own obsidian at [FLOOR] and clears the air above it, so a flat world is both faster and more
     * predictable than hoping the generated surface stays clear of it.
     */
    fun create(context: ClientGameTestContext): TestSingleplayerContext {
        val builder =
            context.worldBuilder().adjustSettings { state ->
                // Take the preset from the registry, not from state.normalPresetList: that list is filled in as the
                // world-creation screen loads, so on a slow CI runner it can still be empty here, and picking from
                // it then leaves the default world in place without saying so. getOrThrow fails loudly instead.
                val flat =
                    state.settings
                        .worldgenLoadContext()
                        .lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT)
                state.worldType = WorldCreationUiState.WorldTypeEntry(flat)
                state.isGenerateStructures = false
                state.isBonusChest = false
            }
        return builder.create()
    }

    fun buildFloor(server: TestServerContext) {
        server.runCommand("gamerule spawn_mobs false")
        server.runCommand("gamerule advance_time false")
        // Midnight: a zombie in daylight burns, and the burn's hurt cooldown would eat part of the next hit.
        server.runCommand("time set midnight")
        server.runCommand("fill -12 $FLOOR -40 40 $FLOOR 40 minecraft:obsidian")
        server.runCommand("fill -12 ${FLOOR + 1} -40 40 ${FLOOR + 12} 40 minecraft:air")
    }

    /** The client's copy of the server entity [id], once it has arrived. */
    fun clientEntity(
        context: ClientGameTestContext,
        id: UUID,
    ): Entity {
        context.waitFor({ mc -> find(mc, id) != null }, 100)
        return context.client { mc -> find(mc, id)!! }
    }

    private fun find(
        mc: Minecraft,
        id: UUID,
    ): Entity? = mc.level?.entitiesForRendering()?.firstOrNull { it.uuid == id }
}
