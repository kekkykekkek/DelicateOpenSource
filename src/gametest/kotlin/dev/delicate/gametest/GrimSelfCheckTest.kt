package dev.delicate.gametest

import dev.delicate.util.anticheat.GrimSelfCheck
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.Options
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.world.entity.decoration.ArmorStand

/** Plain vanilla movement (walking, sprinting, jumping, sneaking, turning) must never trip the Grim self-check. */
class GrimSelfCheckTest : FabricClientGameTest {
    override fun runTest(context: ClientGameTestContext) {
        TestWorld.create(context).use { world ->
            val server = world.server
            TestWorld.buildFloor(server)
            server.runCommand("difficulty peaceful")
            server.runCommand("gamemode survival @a")
            server.runCommand("tp @a 10 ${TestWorld.FLOOR + 1} -34 0 0")
            context.waitTicks(40)

            GrimSelfCheck.clearFlags()
            GrimSelfCheck.enabled = true
            try {
                val start = context.client { it.player!!.position() }
                val input = context.input
                input.holdKeyFor(Options::keyUp, 40)

                input.holdKey(Options::keySprint)
                input.holdKeyFor(Options::keyUp, 40)
                input.releaseKey(Options::keySprint)

                repeat(3) {
                    input.holdKey(Options::keyUp)
                    input.pressKey(Options::keyJump)
                    context.waitTicks(12)
                    input.releaseKey(Options::keyUp)
                }

                input.holdKey(Options::keyShift)
                input.holdKeyFor(Options::keyDown, 30)
                input.releaseKey(Options::keyShift)

                for (yaw in listOf(90f, 180f, -90f, 0f)) {
                    // This version's TestInput has no lookAt, so turn the player the way vanilla does: set its
                    // rotation on the client thread, which is what the look packets are built from.
                    context.client { mc ->
                        mc.player!!.yRot = yaw
                        mc.player!!.xRot = 20f
                    }
                    input.holdKeyFor(Options::keyLeft, 10)
                }
                input.pressMouse(0)
                context.waitTicks(20)

                val moved = context.client { it.player!!.position().distanceTo(start) }
                if (moved < 5.0) throw AssertionError("The player only moved $moved blocks, so the run proves nothing")

                val flagged = GrimSelfCheck.flags.values.filter { !it.experimental }
                if (flagged.isNotEmpty()) {
                    throw AssertionError("Vanilla movement flagged: " + flagged.joinToString { "${it.check} x${it.count}: ${it.detail}" })
                }

                // And the check is live: two attacks with no swing between them is what Grim's PacketOrderB catches.
                server.runCommand("execute at @p run summon minecraft:armor_stand ~ ~ ~2")
                context.waitTicks(10)
                context.client { mc ->
                    val stand = mc.level!!.entitiesForRendering().first { it is ArmorStand }
                    mc.player!!.connection.send(ServerboundInteractPacket.createAttackPacket(stand, false))
                    mc.player!!.connection.send(ServerboundInteractPacket.createAttackPacket(stand, false))
                }
                context.waitTicks(2)
                if ("PacketOrderB" !in GrimSelfCheck.flags) throw AssertionError("An attack without a swing went unflagged")
            } finally {
                GrimSelfCheck.enabled = false
            }
        }
    }
}
