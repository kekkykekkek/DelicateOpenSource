package dev.delicate.gametest

import dev.delicate.util.combat.DamageManager
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import org.slf4j.LoggerFactory
import java.util.UUID
import kotlin.math.abs

/**
 * Compares DamageManager's crystal damage with a real explosion. A sturdy zombie stands in for the target, as player
 * damage only adds difficulty scaling.
 */
class CrystalDamageTest : FabricClientGameTest {
    private val logger = LoggerFactory.getLogger("Delicate/CrystalDamageTest")

    /** A target at the origin of its lane, and what stands around it. */
    private class Case(
        val name: String,
        /** Where the crystal sits relative to the target's block. */
        val dx: Int,
        val dz: Int,
        val armored: Boolean = false,
        /** Obsidian placed relative to the target's block, at floor height + 1 unless given. */
        val blocks: List<Triple<Int, Int, Int>> = emptyList(),
    )

    private val cases =
        listOf(
            Case("open ground, 2 away", 2, 0),
            Case("open ground, 4 away", 4, 0),
            Case("open ground, 7 away", 7, 0),
            Case("behind a low wall", 3, 0, blocks = (-1..1).map { Triple(1, 0, it) }),
            Case("in a hole, crystal on the diagonal", 1, 1, blocks = listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 0, 1), Triple(0, 0, -1))),
            Case("Protection IV netherite, 3 away", 3, 0, armored = true),
        )

    override fun runTest(context: ClientGameTestContext) {
        context.worldBuilder().create().use { world ->
            val server = world.server
            TestWorld.buildFloor(server)
            server.runCommand("difficulty normal")
            server.runCommand("gamemode creative @a")
            server.runCommand("tp @a 14 ${TestWorld.FLOOR + 1} -20")
            context.waitTicks(40)

            val misses = ArrayList<String>()
            cases.forEachIndexed { i, case ->
                val result = run(context, server, case, laneX = i * 8 - 8)
                logger.info(result.second)
                if (!result.first) misses.add(result.second)
            }
            if (misses.isNotEmpty()) throw AssertionError("Crystal damage predictions off:\n" + misses.joinToString("\n"))
        }
    }

    /** Places the case, predicts on the client, blows the crystal on the server, and compares. */
    private fun run(
        context: ClientGameTestContext,
        server: TestServerContext,
        case: Case,
        laneX: Int,
    ): Pair<Boolean, String> {
        val y = TestWorld.FLOOR + 1
        for ((bx, by, bz) in case.blocks) server.runCommand("setblock ${laneX + bx} ${y + by} $bz minecraft:obsidian")

        val ids = server.compute { s -> spawn(s, case, laneX, y) }
        val target = TestWorld.clientEntity(context, ids.first) as LivingEntity
        val crystal = TestWorld.clientEntity(context, ids.second)
        context.waitTicks(5)

        val predicted = context.client { DamageManager.calculateCrystalDamage(crystal.position(), target) }
        val before = server.compute { s -> (s.overworld().getEntity(ids.first) as LivingEntity).health }
        server.run { s ->
            val level = s.overworld()
            (level.getEntity(ids.second) as EndCrystal).hurtServer(level, level.damageSources().generic(), 1f)
        }
        context.waitTicks(3)
        val after = server.compute { s -> (s.overworld().getEntity(ids.first) as LivingEntity).health }
        val actual = before - after

        server.run { s -> s.overworld().getEntity(ids.first)?.discard() }
        for ((bx, by, bz) in case.blocks) server.runCommand("setblock ${laneX + bx} ${y + by} $bz minecraft:air")

        val ok = abs(predicted - actual) <= TOLERANCE + actual * 0.02f
        return ok to "%-36s predicted %6.2f  actual %6.2f".format(case.name, predicted, actual)
    }

    private fun spawn(
        server: MinecraftServer,
        case: Case,
        laneX: Int,
        y: Int,
    ): Pair<UUID, UUID> {
        val level = server.overworld()
        val zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND)!!
        zombie.setPos(laneX + 0.5, y.toDouble(), 0.5)
        zombie.isNoAi = true
        zombie.setPersistenceRequired()
        zombie.getAttribute(Attributes.MAX_HEALTH)!!.baseValue = 1000.0
        zombie.health = 1000f
        if (case.armored) {
            val protection = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION)
            for ((slot, item) in listOf(
                EquipmentSlot.HEAD to Items.NETHERITE_HELMET,
                EquipmentSlot.CHEST to Items.NETHERITE_CHESTPLATE,
                EquipmentSlot.LEGS to Items.NETHERITE_LEGGINGS,
                EquipmentSlot.FEET to Items.NETHERITE_BOOTS,
            )) {
                val stack = ItemStack(item)
                stack.enchant(protection, 4)
                zombie.setItemSlot(slot, stack)
            }
        }
        level.addFreshEntity(zombie)

        val crystal = EntityTypes.END_CRYSTAL.create(level, EntitySpawnReason.COMMAND)!!
        crystal.setPos(laneX + case.dx + 0.5, y.toDouble(), case.dz + 0.5)
        crystal.setShowBottom(false)
        level.addFreshEntity(crystal)
        return zombie.uuid to crystal.uuid
    }

    private companion object {
        /** Health points: a quarter of a heart, for float rounding between the two sides. */
        const val TOLERANCE = 0.5f
    }
}
