package dev.delicate.module.modules.misc

import com.mojang.math.Axis
import dev.delicate.command.CommandManager
import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.event.events.VisualRangeEvent
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.render.drawNoBob
import dev.delicate.util.entity.PopTracker
import dev.delicate.util.input.Keys
import net.minecraft.client.model.geom.ModelLayers
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.player.PlayerModelType
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

class VisualRange :
    Module(
        name = "VisualRange",
        description = "Alerts when players enter or leave render distance and marks where they logged out",
        category = Category.MISC,
        key = Keys.UNKNOWN,
    ) {
    val alertEnter = bool("Alert Enter", "Announce players entering render distance", true)
    val alertLeave = bool("Alert Leave", "Announce players leaving render distance", true)
    val alertFriends = bool("Alert Friends", "Also announce friends", false)
    val onlyEnemies = bool("Only Enemies", "Announce only players on your enemy list. Enemies are always tagged, and ring a bell as they come in", false)
    val sound = bool("Sound", "Play a sound when a player comes into range, and a lower one when one logs out nearby", true)
    val cooldown = int("Cooldown", "Seconds before the same player alerts again", 10, 0, 120)

    val trackLogouts = bool("Logout Spots", "Record where players disappeared while still nearby", true)
    val spotTimeout = int("Spot Timeout", "Minutes a logout spot survives (0 = forever)", 30, 0, 240)
    val renderSpots = bool("Render Spots", "Draw logout spots in the world", true)
    val spotStyle =
        enum(
            "Spot Style",
            listOf(STYLE_BOX, STYLE_MODEL, STYLE_BOTH),
            2,
            "Box outlines where they stood; Model draws a see-through copy of them, in their skin, facing the way they were",
        ).visibleWhen { renderSpots.value }
    val spotTracers = bool("Spot Tracers", "Draw a line from your crosshair to each logout spot", false).visibleWhen { renderSpots.value }
    val spotNames = bool("Spot Names", "Draw the player name above a logout spot", true)
    val spotInfo =
        bool("Spot Info", "Add their health, totem pops and how long ago they left to the name", true).visibleWhen { spotNames.value }
    val spotColor = color("Spot Color", default = ModColor(r = 255, g = 210, b = 60, a = 140))
    val spotRange = int("Spot Range", "Max distance to draw a spot", 256, 32, 2048)

    private class Seen(
        val name: String,
        var x: Double,
        var y: Double,
        var z: Double,
        var health: Float,
        var yaw: Float,
        val skin: Identifier?,
        val slim: Boolean,
    )

    private class LogoutSpot(
        val name: String,
        val x: Double,
        val y: Double,
        val z: Double,
        val time: Long,
        val health: Float,
        val pops: Int,
        val yaw: Float,
        val skin: Identifier?,
        val slim: Boolean,
    )

    private val visible = HashMap<UUID, Seen>()
    private val spots = LinkedHashMap<UUID, LogoutSpot>()
    private val lastAlert = HashMap<UUID, Long>()

    private val present = HashSet<UUID>()
    private val projected = FloatArray(2)
    private val tracerStart = Vector3f()

    private var graceTicks = 0

    private var wideModel: PlayerModel? = null
    private var slimModel: PlayerModel? = null

    override fun onEnable() {
        graceTicks = 0

        onEvent<TickEvent> { event ->
            val world = event.mc.level ?: return@onEvent
            val self = event.mc.player ?: return@onEvent

            graceTicks++

            present.clear()

            for (player in world.players()) {
                if (player === self) continue
                if (player.uuid == self.uuid) continue

                present.add(player.uuid)

                val existing = visible[player.uuid]
                if (existing == null) {
                    val skin = player.skin
                    visible[player.uuid] =
                        Seen(
                            player.name.string,
                            player.x,
                            player.y,
                            player.z,
                            player.health + player.absorptionAmount,
                            player.yBodyRot,
                            skin.body().texturePath(),
                            skin.model() == PlayerModelType.SLIM,
                        )
                    onEnter(self, player)
                } else {
                    existing.x = player.x
                    existing.y = player.y
                    existing.z = player.z
                    existing.health = player.health + player.absorptionAmount
                    existing.yaw = player.yBodyRot
                }
            }

            val iterator = visible.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (present.contains(entry.key)) continue

                iterator.remove()
                onLeave(self, entry.key, entry.value)
            }

            expireSpots()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            if (!renderSpots.value || spotStyle.current == STYLE_MODEL || spots.isEmpty()) return@onEvent

            val self = mc.player ?: return@onEvent
            val rangeSq = (spotRange.value.toDouble() * spotRange.value.toDouble())
            val color = spotColor.value

            event.ctx.draw {
                for (spot in spots.values) {
                    if (self.distanceToSqr(spot.x, spot.y, spot.z) > rangeSq) continue

                    val box = AABB(spot.x - 0.4, spot.y, spot.z - 0.4, spot.x + 0.4, spot.y + 1.8, spot.z + 0.4)
                    if (!FrustumState.isVisible(box)) continue

                    BoxStyle.draw(this, box, color.rgb, color.a / 255f)
                }
            }
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (!renderSpots.value || spotStyle.current == STYLE_BOX || spots.isEmpty()) return@onEvent
            val self = mc.player ?: return@onEvent
            val rangeSq = (spotRange.value.toDouble() * spotRange.value.toDouble())
            val matrices = event.ctx.matrices()
            val collector = event.ctx.commandQueue()
            val cam = event.ctx.gameRenderer().mainCamera.position()
            val color = spotColor.value.argb

            for (spot in spots.values) {
                if (self.distanceToSqr(spot.x, spot.y, spot.z) > rangeSq) continue
                val box = AABB(spot.x - 0.4, spot.y, spot.z - 0.4, spot.x + 0.4, spot.y + 1.8, spot.z + 0.4)
                if (!FrustumState.isVisible(box)) continue

                val model = playerModel(spot.slim)
                matrices.pushPose()
                matrices.translate(spot.x - cam.x, spot.y - cam.y + MODEL_HEIGHT, spot.z - cam.z)
                matrices.scale(1f, -1f, -1f)
                matrices.rotateAround(Axis.YP.rotationDegrees(HALF_TURN - spot.yaw), 0f, 0f, 0f)
                model.resetPose()
                collector.order(0).submitModelPart(
                    model.root(),
                    matrices,
                    RenderTypes.itemEntityTranslucentCull(spot.skin ?: DEFAULT_SKIN),
                    FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY,
                    null,
                    color,
                    null,
                )
                matrices.popPose()
            }
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (!renderSpots.value || !spotTracers.value || spots.isEmpty()) return@onEvent
            val self = mc.player ?: return@onEvent
            val cam = event.ctx.gameRenderer().mainCamera
            val camPos = cam.position()
            val rangeSq = (spotRange.value.toDouble() * spotRange.value.toDouble())
            val color = spotColor.value

            // Just in front of the camera, so the line starts at the crosshair.
            val start = cam.rotation().transform(tracerStart.set(0f, 0f, -TRACER_NEAR))
            val startX = camPos.x + start.x
            val startY = camPos.y + start.y
            val startZ = camPos.z + start.z

            event.ctx.drawNoBob {
                for (spot in spots.values) {
                    if (self.distanceToSqr(spot.x, spot.y, spot.z) > rangeSq) continue
                    line(startX, startY, startZ, spot.x, spot.y + SPOT_MIDDLE, spot.z, color, TRACER_WIDTH)
                }
            }
        }

        onEvent<RenderHudEvent> { event ->
            if (!renderSpots.value || !spotNames.value || spots.isEmpty()) return@onEvent
            if (!CameraState.valid) return@onEvent

            val self = mc.player ?: return@onEvent
            val renderer = mc.font
            val camPos = CameraState.cameraPos
            val screenW = mc.window.guiScaledWidth
            val screenH = mc.window.guiScaledHeight
            val rangeSq = (spotRange.value.toDouble() * spotRange.value.toDouble())
            val argb = spotColor.value.argb

            for (spot in spots.values) {
                if (self.distanceToSqr(spot.x, spot.y, spot.z) > rangeSq) continue

                val x = (spot.x - camPos.x).toFloat()
                val y = (spot.y - camPos.y).toFloat() + 2.1f
                val z = (spot.z - camPos.z).toFloat()

                if (!CameraState.project(x, y, z, screenW, screenH, projected)) continue

                val label = if (spotInfo.value) infoLabel(self, spot) else "${spot.name} ${distanceTo(self, spot).roundToInt()}m"
                val width = renderer.fontWidth(label)

                event.context.drawFontShadow(
                    renderer,
                    label,
                    (projected[0] - width / 2f).toInt(),
                    projected[1].toInt(),
                    argb,
                )
            }
        }
    }

    private fun onEnter(
        self: LocalPlayer,
        player: Player,
    ) {
        val returning = spots.remove(player.uuid)

        if (graceTicks < GRACE_TICKS) return
        val kind = if (returning != null) VisualRangeEvent.Kind.RETURN else VisualRangeEvent.Kind.ENTER
        EventBus.post(VisualRangeEvent(player.uuid, player.name.string, kind, sqrt(self.distanceToSqr(player)).roundToInt(), bearing(self, player.x, player.z)))
        if (!alertEnter.value) return
        if (!shouldAlert(player.uuid)) return

        val distance = sqrt(self.distanceToSqr(player))
        val verb = if (returning != null) "logged back in" else "entered visual range"
        val enemy = EnemyManager.isEnemy(player.uuid)
        CommandManager.chat(
            "${if (enemy) ENEMY_TAG else ""}§c${player.name.string}§7 $verb §8· §f${distance.roundToInt()}m §7${bearing(self, player.x, player.z)}",
        )

        if (!sound.value) return
        if (enemy) self.playSound(SoundEvents.NOTE_BLOCK_BELL.value(), 1f, ENEMY_PITCH) else self.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 1f, 1.6f)
    }

    private fun onLeave(
        self: LocalPlayer,
        uuid: UUID,
        seen: Seen,
    ) {
        if (graceTicks < GRACE_TICKS) return

        val loggedOut = looksLikeLogout(uuid, self, seen)
        val kind = if (loggedOut) VisualRangeEvent.Kind.LOGOUT else VisualRangeEvent.Kind.LEAVE
        EventBus.post(VisualRangeEvent(uuid, seen.name, kind, sqrt(self.distanceToSqr(seen.x, seen.y, seen.z)).roundToInt(), bearing(self, seen.x, seen.z)))
        if (loggedOut && sound.value && (alertFriends.value || !FriendManager.isFriend(uuid))) {
            self.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, LOGOUT_PITCH)
        }

        if (loggedOut && trackLogouts.value) {
            spots[uuid] =
                LogoutSpot(
                    seen.name,
                    seen.x,
                    seen.y,
                    seen.z,
                    System.currentTimeMillis(),
                    seen.health,
                    PopTracker.count(uuid),
                    seen.yaw,
                    seen.skin,
                    seen.slim,
                )
        }

        if (!alertLeave.value) return
        if (!shouldAlert(uuid)) return

        val distance = sqrt(self.distanceToSqr(seen.x, seen.y, seen.z))
        val verb = if (loggedOut) "§elogged out" else "§7left visual range"

        val tag = if (EnemyManager.isEnemy(uuid)) ENEMY_TAG else ""
        CommandManager.chat(
            "$tag§f${seen.name}§7 $verb §8· §f${distance.roundToInt()}m §7${bearing(self, seen.x, seen.z)}",
        )
    }

    private fun looksLikeLogout(
        uuid: UUID,
        self: LocalPlayer,
        seen: Seen,
    ): Boolean {
        val handler = mc.connection

        if (handler != null && handler.onlinePlayers.size > 1) {
            return handler.getPlayerInfo(uuid) == null
        }

        val distance = sqrt(self.distanceToSqr(seen.x, seen.y, seen.z))
        val edge = mc.options.renderDistance().get() * 16.0
        return distance < edge * 0.75
    }

    /** Name, health and pops as they left, how long ago, and how far the spot is. */
    private fun infoLabel(
        self: LocalPlayer,
        spot: LogoutSpot,
    ): String {
        val minutes = (System.currentTimeMillis() - spot.time) / 60_000L
        val ago = if (minutes < 1L) "now" else "${minutes}m ago"
        val pops = if (spot.pops > 0) " -${spot.pops}" else ""
        return "${spot.name} ${spot.health.roundToInt()}hp$pops $ago ${distanceTo(self, spot).roundToInt()}m"
    }

    private fun playerModel(slim: Boolean): PlayerModel = if (slim) {
        slimModel ?: PlayerModel(mc.entityModels.bakeLayer(ModelLayers.PLAYER_SLIM), true).also { slimModel = it }
    } else {
        wideModel ?: PlayerModel(mc.entityModels.bakeLayer(ModelLayers.PLAYER), false).also { wideModel = it }
    }

    private fun shouldAlert(uuid: UUID): Boolean {
        if (!alertFriends.value && FriendManager.isFriend(uuid)) return false
        if (onlyEnemies.value && !EnemyManager.isEnemy(uuid)) return false

        val now = System.currentTimeMillis()
        val previous = lastAlert[uuid] ?: 0L
        if (now - previous < cooldown.value * 1000L) return false

        lastAlert[uuid] = now
        return true
    }

    private fun expireSpots() {
        if (spotTimeout.value == 0 || spots.isEmpty()) return

        val limit = spotTimeout.value * 60_000L
        val now = System.currentTimeMillis()

        val iterator = spots.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.time > limit) iterator.remove()
        }
    }

    private fun distanceTo(
        self: LocalPlayer,
        spot: LogoutSpot,
    ): Double = sqrt(self.distanceToSqr(spot.x, spot.y, spot.z))

    private fun bearing(
        self: LocalPlayer,
        x: Double,
        z: Double,
    ): String {
        val angle = Math.toDegrees(atan2(z - self.z, x - self.x)) - 90.0
        val normalized = ((angle % 360.0) + 360.0) % 360.0
        return COMPASS[(((normalized + 22.5) % 360.0) / 45.0).toInt() and 7]
    }

    fun spotCount(): Int = spots.size

    fun clearSpots() {
        spots.clear()
    }

    /** Where enemies logged out while VisualRange is on and tracking it: the feet of each, as last seen. */
    fun enemyLogouts(out: MutableList<Vec3>) {
        out.clear()
        if (!enabled || !trackLogouts.value) return
        for ((uuid, spot) in spots) if (!FriendManager.isFriend(uuid)) out.add(Vec3(spot.x, spot.y, spot.z))
    }

    fun listSpots(): List<String> = spots.values.map { spot ->
        "§f${spot.name}§7 at §f${spot.x.roundToInt()}§7, §f${spot.y.roundToInt()}§7, §f${spot.z.roundToInt()}"
    }

    override fun onDisable() {
        visible.clear()
        present.clear()
        lastAlert.clear()
        graceTicks = 0
    }

    override fun onReset(reason: ResetReason) {
        visible.clear()
        present.clear()
        lastAlert.clear()
        graceTicks = 0
        if (reason != ResetReason.RESPAWN) spots.clear()
    }

    private companion object {
        const val GRACE_TICKS = 40

        const val STYLE_BOX = "Box"
        const val STYLE_MODEL = "Model"
        const val STYLE_BOTH = "Both"

        /** Vanilla's living-entity model offset, flipped. */
        const val MODEL_HEIGHT = 1.501
        const val HALF_TURN = 180f
        const val FULL_BRIGHT = 0xF000F0

        const val TRACER_NEAR = 0.1f
        const val TRACER_WIDTH = 1.5f
        const val SPOT_MIDDLE = 0.9
        const val LOGOUT_PITCH = 0.6f
        const val ENEMY_PITCH = 1.2f
        const val ENEMY_TAG = "§4[Enemy] "

        val DEFAULT_SKIN: Identifier = Identifier.fromNamespaceAndPath("minecraft", "textures/entity/player/wide/steve.png")

        val COMPASS = arrayOf("S", "SW", "W", "NW", "N", "NE", "E", "SE")
    }
}
