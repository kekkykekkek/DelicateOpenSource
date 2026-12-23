package dev.delicate.gui.windows.impl

import dev.delicate.DelicateMod
import dev.delicate.config.ConfigManager
import dev.delicate.friend.EnemyManager
import dev.delicate.friend.FriendEntry
import dev.delicate.friend.FriendManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.windows.HitZones
import dev.delicate.gui.windows.WindowBounds
import dev.delicate.gui.windows.WindowKit
import dev.delicate.gui.windows.WindowPage
import dev.delicate.gui.windows.WindowStyle
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.util.UUID

/** Friends and enemies: one list at a time on top, picked with the switch, and the players online below to add to it. */
class FriendsWindow : WindowPage {
    override val id: String = "friends"
    override val order: Int = 20
    override val title = "Friends"
    override val icon = Icons.USERS
    override val minW = 170
    override val minH = WindowStyle.FRIENDS_MIN_H

    /** The top list and the buttons work on enemies instead of friends. */
    private var enemies = false

    private var listScroll = 0
    private var onlineScroll = 0
    private var selectedListed: UUID? = null
    private var selectedOnline: UUID? = null

    /** The last online row clicked and when, so a second click on it adds or removes that player. */
    private var lastClicked: UUID? = null
    private var lastClickedAt = 0L

    private val zones = HitZones()
    private val listedRows = mutableListOf<Pair<UUID, IntArray>>()
    private val onlineRows = mutableListOf<Pair<UUID, IntArray>>()

    private data class OnlinePlayer(
        val uuid: UUID,
        val name: String,
    )

    override fun render(
        context: GuiGraphicsExtractor,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    ) {
        zones.clear()
        listedRows.clear()
        onlineRows.clear()

        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad
        val listed = listed()
        val online = onlinePlayers()
        if (selectedListed != null && listed.none { it.uuid == selectedListed }) selectedListed = null
        if (selectedOnline != null && online.none { it.uuid == selectedOnline }) selectedOnline = null

        // Add whoever is picked from the online list; remove whoever is picked from the top list; switch between the two lists.
        var y = bounds.y + pad
        var bx = left
        val canAdd = selectedOnline?.let { !isListed(it) } == true
        val other = if (enemies) "Friends" else "Enemies"
        val words = WindowKit.fits(tr, listOf("Add" to Icons.USER_PLUS, "Remove" to Icons.USER_MINUS, other to Icons.USERS), right - left)
        bx += WindowKit.button(context, tr, zones, id, "add", bx, y, if (words) "Add" else "", Icons.USER_PLUS, mouseX, mouseY, Widgets.Style.PRIMARY, enabled = canAdd) + 4
        bx += WindowKit.button(context, tr, zones, id, "remove", bx, y, if (words) "Remove" else "", Icons.USER_MINUS, mouseX, mouseY, Widgets.Style.DANGER, enabled = selectedListed != null) + 4
        bx += WindowKit.button(context, tr, zones, id, "switch", bx, y, if (words) other else "", Icons.USERS, mouseX, mouseY, Widgets.Style.NORMAL)
        // Both lists are kept apart from the config profiles, the same whichever one is loaded.
        val status = Widgets.fitHead(tr, "Kept for every config", right - bx - 6)
        if (status.isNotEmpty()) context.drawFontShadow(tr, status, right - tr.fontWidth(status), y + (WindowStyle.BTN_H - tr.lineHeight) / 2, Ui.textTertiary)
        y += WindowStyle.BTN_H + 6

        // The two lists share what is left, half each.
        val bottom = bounds.bottom - pad
        val each = ((bottom - y - 4) / 2).coerceAtLeast(WindowStyle.SECTION_H)
        val label = if (enemies) "Enemies" else "Friends"
        val empty = if (enemies) "No enemies yet. Pick a player below and press Add." else "No friends yet. Pick a player below and press Add."
        drawList(
            context, tr, left, y, right, each, label, listed.size, empty,
            listed.map { it.uuid to it.lastName }, selectedListed, listScroll, "listed", listedRows, mouseX, mouseY,
        ) { uuid -> "#" + uuid.toString().takeLast(6) to Ui.textTertiary }.also { listScroll = it }
        y += each + 4
        drawList(
            context, tr, left, y, right, bottom - y, "Online", online.size, "Nobody else is online",
            online.map { it.uuid to it.name }, selectedOnline, onlineScroll, "online_list", onlineRows, mouseX, mouseY,
        ) { uuid ->
            when {
                FriendManager.isFriend(uuid) -> "Friend" to Ui.success
                EnemyManager.isEnemy(uuid) -> "Enemy" to Ui.danger
                else -> null
            }
        }.also { onlineScroll = it }
    }

    /** A titled list of players in a well, and the scroll it settled on. */
    private fun drawList(
        context: GuiGraphicsExtractor,
        tr: Font,
        left: Int,
        top: Int,
        right: Int,
        height: Int,
        label: String,
        count: Int,
        empty: String,
        rows: List<Pair<UUID, String>>,
        selected: UUID?,
        scrollIn: Int,
        zone: String,
        out: MutableList<Pair<UUID, IntArray>>,
        mouseX: Int,
        mouseY: Int,
        tag: (UUID) -> Pair<String, Int>?,
    ): Int {
        WindowKit.section(context, tr, left, top, right - left, label, count)
        val listTop = top + WindowStyle.SECTION_H + 2
        val listBottom = top + height
        WindowKit.well(context, tr, left, listTop, right - left, listBottom - listTop, if (rows.isEmpty()) empty else null)
        zones.add(zone, left, listTop, right - left, (listBottom - listTop).coerceAtLeast(0))
        if (rows.isEmpty() || listBottom - listTop < 6) return 0

        val visible = ((listBottom - listTop - 4) / WindowStyle.ROW_H).coerceAtLeast(1)
        val scroll = scrollIn.coerceIn(0, (rows.size - visible).coerceAtLeast(0))
        Render2D.pushScissor(context, left, listTop + 2, right, listBottom - 2)
        rows.forEachIndexed { idx, (uuid, name) ->
            val ry = listTop + 2 + (idx - scroll) * WindowStyle.ROW_H
            if (ry + WindowStyle.ROW_H < listTop || ry > listBottom) return@forEachIndexed
            val isSelected = uuid == selected
            val hovered = mouseX >= left && mouseX < right && mouseY >= ry && mouseY < ry + WindowStyle.ROW_H && mouseY >= listTop && mouseY < listBottom
            WindowKit.row(context, left + 2, ry, right - left - 4, WindowStyle.ROW_H, isSelected, Anim.bool(id to uuid, hovered, Anim.FAST))
            val textY = ry + (WindowStyle.ROW_H - tr.lineHeight) / 2
            context.drawFontShadow(tr, Widgets.fitHead(tr, name, right - left - 70), left + 10, textY, if (isSelected) Ui.textPrimary else Ui.textSecondary)
            tag(uuid)?.let { (text, color) ->
                context.drawFontShadow(tr, text, right - 8 - tr.fontWidth(text), textY, color)
            }
            out.add(uuid to intArrayOf(left, ry, right - left, WindowStyle.ROW_H))
            if (hovered) context.requestCursor(Cursors.HAND)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, right - 4f, listTop + 3f, listBottom - 3f, rows.size.toFloat(), visible.toFloat(), scroll.toFloat(), 1f)
        return scroll
    }

    override fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        when (zones.at(mouseX, mouseY)) {
            "add" -> {
                selectedOnline?.let { uuid -> onlinePlayers().firstOrNull { it.uuid == uuid } }?.let { add(it) }
                return true
            }

            "remove" -> {
                selectedListed?.let { remove(it) }
                return true
            }

            "switch" -> {
                enemies = !enemies
                selectedListed = null
                listScroll = 0
                return true
            }
        }

        listedRows.firstOrNull { (_, z) -> HitZones.inside(z, mouseX, mouseY) }?.let { (uuid, _) ->
            selectedListed = uuid
            return true
        }

        onlineRows.firstOrNull { (_, z) -> HitZones.inside(z, mouseX, mouseY) }?.let { (uuid, _) ->
            val now = System.currentTimeMillis()
            // A second click on the same player adds them to the list on top, or takes them off again.
            if (uuid == lastClicked && now - lastClickedAt < DOUBLE_CLICK_MS) {
                if (isListed(uuid)) remove(uuid) else onlinePlayers().firstOrNull { it.uuid == uuid }?.let { add(it) }
            }
            lastClicked = uuid
            lastClickedAt = now
            selectedOnline = uuid
            return true
        }

        return bounds.contains(mouseX, mouseY)
    }

    private fun listed(): List<FriendEntry> = if (enemies) EnemyManager.all() else FriendManager.all()

    private fun isListed(uuid: UUID): Boolean = if (enemies) EnemyManager.isEnemy(uuid) else FriendManager.isFriend(uuid)

    private fun add(player: OnlinePlayer) {
        if (enemies) {
            EnemyManager.add(player.uuid, player.name)
        } else {
            FriendManager.add(player.uuid, player.name)
            ConfigManager.save(ConfigManager.activeName())
        }
        selectedListed = player.uuid
    }

    private fun remove(uuid: UUID) {
        if (enemies) {
            EnemyManager.remove(uuid)
        } else {
            FriendManager.remove(uuid)
            ConfigManager.save(ConfigManager.activeName())
        }
        if (selectedListed == uuid) selectedListed = null
    }

    override fun mouseScrolled(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        if (zones.hit("listed", mouseX, mouseY)) {
            listScroll = (listScroll - vertical.toInt()).coerceAtLeast(0)
            return true
        }
        if (zones.hit("online_list", mouseX, mouseY)) {
            onlineScroll = (onlineScroll - vertical.toInt()).coerceAtLeast(0)
            return true
        }
        return false
    }

    private fun onlinePlayers(): List<OnlinePlayer> {
        val client = DelicateMod.mc
        val selfUuid = client.player?.uuid
        return client.connection
            ?.onlinePlayers
            ?.asSequence()
            ?.mapNotNull { entry ->
                val profile = entry.profile
                val uuid = profile.id ?: return@mapNotNull null
                val name = profile.name ?: return@mapNotNull null
                if (uuid == selfUuid) return@mapNotNull null
                OnlinePlayer(uuid, name)
            }?.sortedBy { it.name.lowercase() }
            ?.toList()
            ?: emptyList()
    }

    private companion object {
        const val DOUBLE_CLICK_MS = 350L
    }
}
