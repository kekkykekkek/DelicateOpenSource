package dev.delicate.hud.parts

import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendManager
import dev.delicate.gui.HudEditor
import dev.delicate.hud.HudPart
import dev.delicate.hud.HudTheme
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NameProtect
import dev.delicate.module.setting.ModColor
import dev.delicate.render.ColorSource
import dev.delicate.render.ColorSync
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.player.Player
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Who is in render distance, nearest first. */
class RadarPart(owner: Module) :
    HudPart(
        owner = owner,
        id = "radar",
        displayName = "Radar",
        anchorH = HudEditor.HAnchor.RIGHT,
        anchorV = HudEditor.VAnchor.TOP,
        offsetX = 2,
        offsetY = 160,
        defaultOn = false,
    ) {
    private val limit = int("Limit", "How many players to list at most", 10, 1, 32)
    private val health = bool("Health", "Show each player remaining health", true)
    private val hideFriends = bool("Hide Friends", "Leave friends out of the list", false)

    private val rows = Rows()
    private val nearby = ArrayList<Player>(32)

    /** Friends and enemies are named in the palette's Friend and Enemy colours; scratch for resolving them. */
    private val relationColor = ModColor()

    override fun measure(tr: Font) {
        collect()
        measureRows(tr, rows)
    }

    override fun paint(
        context: GuiGraphicsExtractor,
        tr: Font,
        theme: HudTheme,
    ) = paintRows(context, tr, theme, rows)

    private fun collect() {
        rows.clear()
        nearby.clear()

        val self = mc.player ?: return
        val level = mc.level ?: return

        for (player in level.players()) {
            if (player === self) continue
            if (hideFriends.value && FriendManager.isFriend(player.uuid)) continue
            nearby.add(player)
        }

        nearby.sortBy { distanceTo(self, it) }

        val shown = minOf(nearby.size, limit.value)
        for (i in 0 until shown) {
            val player = nearby[i]
            val relation =
                when {
                    FriendManager.isFriend(player.uuid) -> ColorSource.FRIEND
                    EnemyManager.isEnemy(player.uuid) -> ColorSource.ENEMY
                    else -> null
                }
            val distance = distanceTo(self, player)

            val detail =
                if (health.value) {
                    val hp = (player.health + player.absorptionAmount).roundToInt()
                    "${distance.roundToInt()}m  ${hp}hp"
                } else {
                    "${distance.roundToInt()}m"
                }

            rows.add(
                displayName(player),
                detail,
                labelArgb = relation?.let { ColorSync.resolve(it, 0xFF, relationColor).argb } ?: OTHER,
                valueArgb = if (health.value) ramp(1f - healthFraction(player)) else 0,
            )
        }

        // A count only helps once the list is actually cut short.
        if (nearby.size > shown) rows.add("", "+${nearby.size - shown} more", valueArgb = MORE)
    }

    /** Same rule as the tags: NameProtect decides what the radar is allowed to say. */
    private fun displayName(player: Player): String {
        val actual = player.gameProfile.name
        val protect = ModuleManager.get<NameProtect>() ?: return actual
        if (!protect.hud.value) return actual
        return protect.nameFor(player) ?: actual
    }

    private fun healthFraction(player: Player): Float {
        val max = player.maxHealth
        if (max <= 0f) return 1f
        return (player.health / max).coerceIn(0f, 1f)
    }

    private fun distanceTo(
        self: Player,
        other: Player,
    ): Float {
        val dx = other.x - self.x
        val dy = other.y - self.y
        val dz = other.z - self.z
        return sqrt(dx * dx + dy * dy + dz * dz).toFloat()
    }

    private companion object {
        /** Anyone neither a friend nor an enemy. */
        const val OTHER = 0xFFFFFFFF.toInt()
        const val MORE = 0xFF8A8A98.toInt()
    }
}
