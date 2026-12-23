package dev.delicate.gametest

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext
import net.minecraft.client.Minecraft
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import java.util.UUID

// The API's lambdas carry a generic exception type Kotlin cannot infer; these pin it.
internal fun <T> TestServerContext.compute(action: (MinecraftServer) -> T): T = computeOnServer<T, RuntimeException> { action(it) }

internal fun TestServerContext.run(action: (MinecraftServer) -> Unit) = runOnServer<RuntimeException> { action(it) }

internal fun <T> ClientGameTestContext.client(action: (Minecraft) -> T): T = computeOnClient<T, RuntimeException> { action(it) }

/** The flat obsidian floor every test stands on, high in the air away from the generated terrain. */
internal object TestWorld {
    const val FLOOR = 100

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
