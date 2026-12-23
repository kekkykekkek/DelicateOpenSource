package dev.delicate.module.modules.render

import dev.delicate.config.ConfigManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.friend.FriendManager
import dev.delicate.gui.ClickGui
import dev.delicate.gui.GuiPage
import dev.delicate.gui.HudEditor
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.ColorSource
import dev.delicate.render.Render2D
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.oneDecimal
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import kotlin.math.roundToInt

class TargetHud :
    Module(
        name = "TargetHud",
        description = "Shows the current target's model, name, distance, ping and health",
        category = Category.RENDER,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_LOOK)

    private val mode =
        enum(
            "Mode",
            listOf("Auto", "Combat", "Nearest"),
            description = "Auto uses the combat target and falls back to the nearest player",
        ).on(page, PAGE_GENERAL)
    private val range = float("Range", "Search range for the nearest player", 32f, 4f, 128f).on(page, PAGE_GENERAL)
    private val linger = int("Linger", "Keep the last target on screen for this long (ms)", 1000, 0, 5000).on(page, PAGE_GENERAL)

    private val showModel = bool("Model", "Draw the target's player model", true).on(page, PAGE_GENERAL)
    private val showName = bool("Name", "Draw the target's name", true).on(page, PAGE_GENERAL)
    private val showDistance = bool("Distance", "Draw the distance to the target", true).on(page, PAGE_GENERAL)
    private val showPing = bool("Ping", "Draw the target's latency", true).on(page, PAGE_GENERAL)
    private val showHealth = bool("Health", "Draw the health value and bar", true).on(page, PAGE_GENERAL)

    private val modelScale = float("Model Scale", "Size of the rendered model", 1.0f, 0.5f, 2.0f).on(page, PAGE_LOOK)
    private val minWidth = int("Width", "Minimum panel width", 108, 70, 220).on(page, PAGE_LOOK)

    private val bgColor = color("Background", default = ModColor(0, 0, 0, 150)).on(page, PAGE_LOOK)
    private val borderColor = color("Border", default = ModColor(85, 85, 255, 255)).on(page, PAGE_LOOK)
    private val nameColor = color("Name Color", default = ModColor(255, 255, 255, 255)).on(page, PAGE_LOOK)
    private val friendColor = color("Friend Color", default = ModColor(100, 255, 100, 255), sync = ColorSource.FRIEND).on(page, PAGE_LOOK)
    private val infoColor = color("Info Color", default = ModColor(170, 170, 170, 255)).on(page, PAGE_LOOK)

    private var lastTarget: LivingEntity? = null
    private var lastSeen = 0L

    override fun onEnable() {
        if (!ConfigManager.applying) HudEditor.targetHud.placeOnShow = true
        onEvent<RenderHudEvent> { event ->
            val self = mc.player ?: return@onEvent
            val el = HudEditor.targetHud
            val screenW = mc.window.guiScaledWidth
            val screenH = mc.window.guiScaledHeight

            val target = resolveTarget(self)
            if (target == null) {
                el.layout(screenW, screenH)
                return@onEvent
            }

            draw(event.context, mc.font, self, target, screenW, screenH)
        }
    }

    override fun onDisable() {
        forget()
    }

    override fun onReset(reason: ResetReason) {
        forget()
    }

    private fun forget() {
        lastTarget = null
        lastSeen = 0L
    }

    private fun resolveTarget(self: Player): LivingEntity? {
        previewTarget()?.let { return it }

        val now = System.currentTimeMillis()
        val live = selectTarget(self)
        if (live != null) {
            lastTarget = live
            lastSeen = now
            return live
        }

        val held = lastTarget
        if (held != null && !held.isRemoved && now - lastSeen <= linger.value) return held
        lastTarget = null
        return null
    }

    private fun previewTarget(): LivingEntity? {
        val screen = mc.gui.screen()
        return if (screen is ClickGui && screen.currentPage == GuiPage.HUD_EDITOR) mc.player else null
    }

    private fun selectTarget(self: Player): LivingEntity? {
        val combat = CombatManager.getTarget()?.takeIf { it.isAlive && !it.isRemoved }
        return when (mode.current) {
            "Combat" -> combat
            "Nearest" -> nearestPlayer(self)
            else -> combat ?: nearestPlayer(self)
        }
    }

    private fun nearestPlayer(self: Player): LivingEntity? {
        val world = mc.level ?: return null
        val rangeSq = (range.value * range.value).toDouble()
        var best: Player? = null
        var bestDist = Double.MAX_VALUE

        for (player in world.players()) {
            if (player === self || !player.isAlive || player.isSpectator) continue
            val dist = self.distanceToSqr(player)
            if (dist > rangeSq || dist >= bestDist) continue
            best = player
            bestDist = dist
        }
        return best
    }

    private fun draw(
        context: GuiGraphicsExtractor,
        tr: Font,
        self: Player,
        target: LivingEntity,
        screenW: Int,
        screenH: Int,
    ) {
        val name = if (showName.value) displayName(target) else ""
        val distText = if (showDistance.value) "${oneDecimal(self.distanceTo(target))}m" else ""
        val ping = if (showPing.value) pingOf(target) else -1
        val pingText = if (showPing.value) (if (ping < 0) "-" else "${ping}ms") else ""
        val hpText = if (showHealth.value) oneDecimal(target.health + target.absorptionAmount) else ""

        val lineH = tr.lineHeight + 1
        val topRow = rowWidth(tr, name, distText)
        val bottomRow = rowWidth(tr, pingText, hpText)

        var contentW = maxOf(topRow, bottomRow, 40)
        var contentH = 0
        if (topRow > 0) contentH += lineH
        if (bottomRow > 0) contentH += lineH
        if (showHealth.value) contentH += BAR_H + 1
        if (contentH == 0) contentH = lineH

        val modelBlock = if (showModel.value) MODEL_W + MODEL_GAP else 0
        val innerH = maxOf(contentH, if (showModel.value) MODEL_H else 0)

        val el = HudEditor.targetHud
        val width = maxOf(PAD * 2 + modelBlock + contentW, minWidth.value)
        contentW = width - PAD * 2 - modelBlock
        el.w = width
        el.h = innerH + PAD * 2
        el.layout(screenW, screenH)
        if (el.placeOnShow) HudEditor.findRoom(el, screenW, screenH)

        // Drawn at its natural size and scaled about its top-left corner to the size set in the HUD editor.
        val scaled = el.scale != 1f
        if (scaled) {
            val pose = context.pose()
            pose.pushMatrix()
            pose.translate(el.x.toFloat(), el.y.toFloat())
            pose.scale(el.scale, el.scale)
            pose.translate(-el.x.toFloat(), -el.y.toFloat())
        }

        val x = el.x
        val y = el.y
        val x1 = x.toFloat()
        val y1 = y.toFloat()
        val x2 = (x + el.w).toFloat()
        val y2 = (y + el.h).toFloat()
        Render2D.batch {
            Render2D.softShadow(context, x1, y1 + 1f, x2, y2 + 1f, RADIUS, SHADOW_BLUR, C_SHADOW)
            Render2D.fillRounded(context, x1, y1, x2, y2, RADIUS, bgColor.value.argb)
        }
        Render2D.strokeRounded(context, x1, y1, x2, y2, RADIUS, borderColor.value.argb)

        if (showModel.value) {
            val x1 = x + PAD
            val y1 = y + PAD
            val x2 = x1 + MODEL_W
            val y2 = y + el.h - PAD
            val size = ((y2 - y1) * 0.5f * modelScale.value).roundToInt().coerceAtLeast(1)
            val centerX = (x1 + x2) / 2f
            val centerY = (y1 + y2) / 2f
            Render2D.model(context, x1, y1, x2, y2, size, centerX, centerY, target)
        }

        val contentX = x + PAD + modelBlock
        var rowY = y + PAD + (innerH - contentH) / 2

        if (topRow > 0) {
            val nameArgb = if (target is Player && FriendManager.isFriend(target.uuid)) {
                friendColor.value.argb
            } else {
                nameColor.value.argb
            }
            if (name.isNotEmpty()) context.drawFontShadow(tr, name, contentX, rowY, nameArgb)
            if (distText.isNotEmpty()) {
                context.drawFontShadow(tr, distText, contentX + contentW - tr.fontWidth(distText), rowY, infoColor.value.argb)
            }
            rowY += lineH
        }

        if (bottomRow > 0) {
            if (pingText.isNotEmpty()) context.drawFontShadow(tr, pingText, contentX, rowY, pingColor(ping))
            if (hpText.isNotEmpty()) {
                val frac = healthFraction(target)
                context.drawFontShadow(tr, hpText, contentX + contentW - tr.fontWidth(hpText), rowY, healthColor(frac))
            }
            rowY += lineH
        }

        if (showHealth.value) {
            val frac = healthFraction(target)
            val bx1 = contentX.toFloat()
            val by1 = rowY.toFloat()
            val bx2 = (contentX + contentW).toFloat()
            val by2 = (rowY + BAR_H).toFloat()
            val r = BAR_H / 2f
            Render2D.fillRounded(context, bx1, by1, bx2, by2, r, C_BAR_BG)
            if (frac > 0f) {
                // Never narrower than its own rounded ends, and a touch deeper at the start.
                val fx = maxOf(bx1 + (bx2 - bx1) * frac, bx1 + BAR_H)
                val colour = healthColor(frac)
                Render2D.fillRoundedH(context, bx1, by1, fx, by2, r, Render2D.shade(colour, 0.78f), colour)
            }
        }
        if (scaled) context.pose().popMatrix()
    }

    private fun rowWidth(
        tr: Font,
        left: String,
        right: String,
    ): Int {
        val lw = if (left.isEmpty()) 0 else tr.fontWidth(left)
        val rw = if (right.isEmpty()) 0 else tr.fontWidth(right)
        if (lw == 0 && rw == 0) return 0
        return lw + rw + if (lw > 0 && rw > 0) ROW_GAP else 0
    }

    private fun healthFraction(target: LivingEntity): Float {
        val max = target.maxHealth
        if (max <= 0f) return 0f
        return (target.health / max).coerceIn(0f, 1f)
    }

    private fun pingOf(target: LivingEntity): Int {
        if (target !is Player) return -1
        val handler = mc.connection ?: return -1
        return handler.getPlayerInfo(target.uuid)?.latency ?: -1
    }

    private fun healthColor(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val r: Int
        val g: Int
        if (f > 0.5f) {
            r = ((1f - f) * 2f * 255f).roundToInt()
            g = 255
        } else {
            r = 255
            g = (f * 2f * 255f).roundToInt()
        }
        return argb(r.coerceIn(0, 255), g.coerceIn(0, 255), 60)
    }

    private fun pingColor(ping: Int): Int = when {
        ping < 0 -> infoColor.value.argb
        ping < 60 -> argb(85, 255, 85)
        ping < 120 -> argb(255, 255, 85)
        ping < 250 -> argb(255, 170, 0)
        else -> argb(255, 85, 85)
    }

    private fun argb(
        r: Int,
        g: Int,
        b: Int,
    ): Int = (255 shl 24) or (r shl 16) or (g shl 8) or b

    /** The readout is a HUD surface, so NameProtect decides what it is allowed to say. */
    private fun displayName(target: net.minecraft.world.entity.LivingEntity): String {
        val actual = target.name.string
        val protect = ModuleManager.get<NameProtect>() ?: return actual
        if (!protect.hud.value) return actual
        return protect.nameFor(target) ?: actual
    }

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_LOOK = "Look"

        const val PAD = 3
        const val ROW_GAP = 6
        const val MODEL_W = 32
        const val MODEL_GAP = 3
        const val MODEL_H = 44
        const val BAR_H = 5
        const val RADIUS = 5f
        const val SHADOW_BLUR = 8f
        const val C_BAR_BG = 0x26FFFFFF
        const val C_SHADOW = 0x59000000
    }
}
