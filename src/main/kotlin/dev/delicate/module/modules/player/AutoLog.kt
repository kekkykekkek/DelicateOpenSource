package dev.delicate.module.modules.player

import dev.delicate.event.events.TickEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.misc.AutoReconnect
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import dev.delicate.util.ServerQueue
import dev.delicate.util.combat.ThreatModel
import dev.delicate.util.input.Keys
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.monster.warden.Warden
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT
import net.minecraft.world.item.Items
import kotlin.math.floor

class AutoLog :
    Module(
        name = "AutoLog",
        description = "Disconnects automatically under dangerous conditions",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_COMBAT, PAGE_HAZARDS, PAGE_MISC)

    private val healthEnabled = bool("Health", "Logout below health threshold", true).on(page, PAGE_COMBAT)
    private val healthThreshold = float("Health Threshold", "HP at which to logout", 6f, 0.5f, 20f).alias("HealthThreshold").on(page, PAGE_COMBAT)

    private val totemsEnabled = bool("Totems", "Logout when totems run low", true).on(page, PAGE_COMBAT)
    private val totemThreshold = int("Totem Threshold", "Min totems before logout", 1, 0, 36).alias("TotemThreshold").on(page, PAGE_COMBAT)

    private val playersEnabled = bool("Player Nearby", "Logout when a non-friend approaches", false).alias("PlayerNearby").on(page, PAGE_COMBAT)
    private val enemiesEnabled =
        bool("Enemy Nearby", "Logout when a player on your enemy list comes within Player Range, even with Player Nearby off", false)
            .on(page, PAGE_COMBAT)
    private val playerRange = float("Player Range", "Distance to detect players", 16f, 4f, 64f).alias("PlayerRange").on(page, PAGE_COMBAT)

    private val crystalsEnabled = bool("Crystal", "Logout when an end crystal spawns nearby", true).on(page, PAGE_COMBAT)
    private val crystalRange = float("Crystal Range", "Distance to detect crystals", 6f, 2f, 12f).alias("CrystalRange").on(page, PAGE_COMBAT)

    private val lethalCrystal =
        bool("Lethal Crystal", "Logout when a crystal nearby would take the rest of your health", false).on(page, PAGE_COMBAT)

    private val totemPop = bool("Totem Pop", "Logout the moment you pop a totem", false).on(page, PAGE_COMBAT)

    private val yLevel = bool("Y Level", "Logout when you fall below a height", false).on(page, PAGE_HAZARDS)
    private val yLevelAt = int("Below Y", "Height to logout under", 0, -64, 320).on(page, PAGE_HAZARDS) { yLevel.value }

    private val elytra = bool("Elytra", "Logout mid-flight when the elytra or rockets run low", false).on(page, PAGE_HAZARDS)
    private val elytraDurability = int("Elytra Durability", "Durability left to logout at", 20, 1, 200).on(page, PAGE_HAZARDS) { elytra.value }
    private val rockets = int("Rockets", "Rockets left to logout at while flying; 0 ignores rockets", 3, 0, 64).on(page, PAGE_HAZARDS) { elytra.value }

    private val wardens = bool("Wardens", "Logout when a warden comes within Player Range", false).on(page, PAGE_HAZARDS)
    private val tntMinecarts = bool("TNT Minecarts", "Logout when a TNT minecart comes within Crystal Range", false).on(page, PAGE_HAZARDS)

    private val graceTicks = int("Grace Ticks", "Ticks after join before checks run", 40, 0, 200).alias("GraceTicks").on(page, PAGE_MISC)

    private val logCoords = bool("Log Coords", "Put your coordinates in the disconnect message", true).on(page, PAGE_MISC)
    private val stopReconnect =
        bool("Stop Reconnect", "Keep AutoReconnect from putting you straight back; it stays on for later disconnects", true).on(page, PAGE_MISC)
    private val disableAfter = bool("Disable After", "Switch AutoLog off once it has logged you out", true).on(page, PAGE_MISC)

    private var ticksSinceEnable = 0
    private var popped = false

    private fun registerTickListener() {
        onEvent<TickEvent> { event ->
            val mc = event.mc
            val player =
                mc.player ?: run {
                    ticksSinceEnable = 0
                    return@onEvent
                }
            val world =
                mc.level ?: run {
                    ticksSinceEnable = 0
                    return@onEvent
                }

            // A queue holds you as a spectator, and logging out there costs the place in line. The grace starts over
            // once the queue lets you in.
            if (ServerQueue.inQueue || player.isSpectator) {
                ticksSinceEnable = 0
                return@onEvent
            }

            ticksSinceEnable++
            if (ticksSinceEnable < graceTicks.value) return@onEvent
            if (!player.isAlive) return@onEvent

            if (healthEnabled.value) {
                val hp = player.health + player.absorptionAmount
                if (hp <= healthThreshold.value) {
                    logout("low health (${"%.1f".format(hp)} HP)")
                    return@onEvent
                }
            }

            if (totemPop.value && popped) {
                popped = false
                logout("totem popped")
                return@onEvent
            }

            if (yLevel.value && player.y < yLevelAt.value) {
                logout("below Y ${yLevelAt.value}")
                return@onEvent
            }

            if (elytra.value && player.isFallFlying) {
                val chest = player.getItemBySlot(EquipmentSlot.CHEST)
                if (chest.`is`(Items.ELYTRA) && chest.maxDamage - chest.damageValue <= elytraDurability.value) {
                    logout("elytra nearly broken")
                    return@onEvent
                }
                if (rockets.value > 0 && countItem(player, Items.FIREWORK_ROCKET) <= rockets.value) {
                    logout("out of rockets")
                    return@onEvent
                }
            }

            if (lethalCrystal.value && ThreatModel.lethalWithin(LETHAL_RANGE, 0f)) {
                logout("lethal crystal")
                return@onEvent
            }

            if (totemsEnabled.value && countTotems(player) <= totemThreshold.value) {
                logout("totems depleted")
                return@onEvent
            }

            if (crystalsEnabled.value) {
                val rangeSq = (crystalRange.value * crystalRange.value).toDouble()
                for (entity in world.entitiesForRendering()) {
                    if (entity !is EndCrystal) continue
                    if (player.distanceToSqr(entity) <= rangeSq) {
                        logout("crystal at ${entity.blockPosition().toShortString()}")
                        return@onEvent
                    }
                }
            }

            if (wardens.value || tntMinecarts.value) {
                val wardenSq = (playerRange.value * playerRange.value).toDouble()
                val tntSq = (crystalRange.value * crystalRange.value).toDouble()
                for (entity in world.entitiesForRendering()) {
                    if (wardens.value && entity is Warden && player.distanceToSqr(entity) <= wardenSq) {
                        logout("warden nearby")
                        return@onEvent
                    }
                    if (tntMinecarts.value && entity is MinecartTNT && player.distanceToSqr(entity) <= tntSq) {
                        logout("TNT minecart nearby")
                        return@onEvent
                    }
                }
            }

            if (playersEnabled.value || enemiesEnabled.value) {
                val rangeSq = (playerRange.value * playerRange.value).toDouble()
                for (other in world.players()) {
                    if (other === player) continue
                    if (other.isSpectator) continue
                    if (FriendManager.isFriend(other.uuid)) continue
                    val enemy = EnemyManager.isEnemy(other.uuid)
                    if (!playersEnabled.value && !enemy) continue
                    if (player.distanceToSqr(other) <= rangeSq) {
                        logout("${if (enemy) "Enemy " else ""}${other.name.string} nearby")
                        return@onEvent
                    }
                }
            }
        }
    }

    override fun onEnable() {
        registerTickListener()
        ticksSinceEnable = 0
        popped = false
        onEvent<TotemPopEvent> { event -> if (event.player === mc.player) popped = true }
    }

    override fun onDisable() {
        ticksSinceEnable = 0
    }

    private fun countTotems(player: Player): Int = countItem(player, Items.TOTEM_OF_UNDYING)

    private fun countItem(
        player: Player,
        item: net.minecraft.world.item.Item,
    ): Int {
        var count = 0
        val inv = player.inventory
        for (i in 0 until inv.containerSize) {
            if (inv.getItem(i).item == item) count += inv.getItem(i).count
        }
        return count
    }

    private fun logout(reason: String) {
        val net = mc.connection ?: return
        val player = mc.player
        if (stopReconnect.value) ModuleManager.get<AutoReconnect>()?.skipNext()
        if (disableAfter.value) disable()
        val coords =
            if (logCoords.value && player != null) {
                " at ${floor(player.x).toInt()} ${floor(player.y).toInt()} ${floor(player.z).toInt()}"
            } else {
                ""
            }
        net.connection.disconnect(Component.literal("§5[Delicate]§r AutoLog: $reason$coords"))
    }

    private companion object {
        const val PAGE_COMBAT = "Combat"
        const val PAGE_HAZARDS = "Hazards"
        const val PAGE_MISC = "Misc"

        /** A crystal blast reaches 12 blocks. */
        const val LETHAL_RANGE = 12.0
    }
}
