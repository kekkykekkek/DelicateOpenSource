package dev.delicate.util.entity

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.player.Player
import java.util.UUID
import kotlin.math.abs

/** Tells players apart from the things that only look like players. */
object BotDetector : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    /** Set by the AntiBot module. Everything here answers false while it is off. */
    var enabled = false
    var checkTabList = true
    var checkName = true
    var checkStacked = true
    var checkMotionless = false
    var checkZeroPing = false
    var motionlessTicks = 100

    private val tracks = HashMap<UUID, Track>()

    /** Verdicts are settled once a tick and read many times per frame. */
    private val verdicts = HashMap<UUID, Boolean>()

    private class Track {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var yaw = 0f
        var stillTicks = 0
        var seen = false
    }

    private val NAME = Regex("^[A-Za-z0-9_]{3,16}$")

    fun tick() {
        verdicts.clear()
        if (!enabled) {
            tracks.clear()
            return
        }

        val level = mc.level ?: return
        val self = mc.player

        for (track in tracks.values) track.seen = false

        for (player in level.players()) {
            if (player === self) continue

            val track = tracks.getOrPut(player.uuid) { Track() }
            track.seen = true

            val moved =
                abs(player.x - track.x) > MOVE_EPSILON ||
                    abs(player.y - track.y) > MOVE_EPSILON ||
                    abs(player.z - track.z) > MOVE_EPSILON ||
                    abs(player.yRot - track.yaw) > TURN_EPSILON

            track.stillTicks = if (moved) 0 else track.stillTicks + 1
            track.x = player.x
            track.y = player.y
            track.z = player.z
            track.yaw = player.yRot
        }

        tracks.entries.removeIf { !it.value.seen }
    }

    fun isBot(player: Player): Boolean {
        if (!enabled) return false
        if (player === mc.player) return false
        // Practice targets are deliberately bot-like; they are opted into, not detected.
        if (FakePlayerRegistry.isFake(player)) return false

        verdicts[player.uuid]?.let { return it }

        val verdict = classify(player)
        verdicts[player.uuid] = verdict
        return verdict
    }

    /** The first check that fires, for a notification or a nametag tag. Null for a real player. */
    fun reason(player: Player): String? {
        if (!enabled || player === mc.player) return null
        if (FakePlayerRegistry.isFake(player)) return null

        val connection = mc.connection
        val info = connection?.getPlayerInfo(player.uuid)

        if (checkTabList && connection != null && info == null) return "no tab entry"
        if (checkName && !NAME.matches(player.gameProfile.name)) return "invalid name"
        if (checkZeroPing && info != null && info.latency == 0) return "zero ping"
        if (checkStacked && isStacked(player)) return "stacked"
        if (checkMotionless && (tracks[player.uuid]?.stillTicks ?: 0) >= motionlessTicks) return "motionless"

        return null
    }

    private fun classify(player: Player) = reason(player) != null

    /** Bot swarms are spawned at one position and never separate. */
    private fun isStacked(player: Player): Boolean {
        val level = mc.level ?: return false

        for (other in level.players()) {
            if (other === player) continue
            if (abs(other.x - player.x) > STACK_EPSILON) continue
            if (abs(other.z - player.z) > STACK_EPSILON) continue
            if (abs(other.y - player.y) > STACK_EPSILON) continue
            return true
        }

        return false
    }

    override fun onReset(reason: ResetReason) {
        tracks.clear()
        verdicts.clear()
    }

    private const val MOVE_EPSILON = 0.01
    private const val TURN_EPSILON = 0.05f
    private const val STACK_EPSILON = 0.12
}
