package dev.delicate.ui.menu

import com.mojang.blaze3d.Blaze3D
import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import dev.delicate.gui.ClickGui
import dev.delicate.gui.GuiHint
import dev.delicate.gui.GuiTheme
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.setting.ModColor
import dev.delicate.render.ColorSync
import dev.delicate.render.FrameClock
import dev.delicate.render.Render2D
import dev.delicate.ui.account.AccountScreen
import dev.delicate.ui.licenses.LicensesScreen
import dev.delicate.util.UpdateCheck
import net.minecraft.SharedConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvents
import java.net.URI

/** Delicate's title screen, standing in for vanilla's (see `MixinGui`). */
class DelicateMainMenu : Screen(Component.literal("Delicate")) {
    private class Row(
        label: String,
        val action: () -> Unit,
    ) {
        val text: MutableComponent = Component.literal(label).setStyle(DISPLAY)
        var x = 0
        var y = 0
        var w = 0

        /** Eased 0..1 hover. */
        var hover = 0f

        fun contains(
            mx: Double,
            my: Double,
        ): Boolean = mx >= x - 4 && mx < x + w + 12 && my >= y - 3 && my < y + ROW_H - 3
    }

    private companion object {
        /** Google Sans Flex at a size meant for this screen, so the rows stay crisp instead of scaled. */
        val DISPLAY: Style = Style.EMPTY.withFont(FontDescription.Resource(Identifier.fromNamespaceAndPath("delicate", "google_sans_display")))

        const val ROW_H = 20
        const val LOGO_W = 124
        const val LOGO_GAP = 20
        const val RAIL_MIN = 28
        const val RAIL_MAX = 80
        const val FOOTER_MARGIN = 12

        /** Between the footer's links on the right. */
        const val FOOTER_GAP = 14

        /** How far a hovered row moves over to make room for the accent rule. */
        const val SLIDE = 9f
        const val RULE_H = 11f

        const val ANIM_RATE = 16f

        /** The update notice fades in slower than a hover, since it can turn up while the menu is open. */
        const val NOTICE_RATE = 5f

        // Entrance timings, in seconds from entranceAt.
        const val LOGO_DELAY = 0.1f
        const val ROW_DELAY = 0.25f
        const val ROW_STAGGER = 0.05f
        const val FOOTER_DELAY = 0.5f
        const val PART_S = 0.6f

        const val DISCORD_URL = "https://discord.gg/9jJ4WQMMdU"

        fun argb(
            c: ModColor,
            alpha: Int = 255,
        ): Int = (alpha shl 24) or (c.r shl 16) or (c.g shl 8) or c.b
    }

    private val rows =
        listOf(
            Row("Singleplayer") { open(SelectWorldScreen(this)) },
            Row("Multiplayer") { open(JoinMultiplayerScreen(this)) },
            Row("Accounts") { open(AccountScreen(this)) },
            Row("Options") { open(OptionsScreen(this, minecraft.options)) },
            Row("Modules") { open(ClickGui(this)) },
            Row("Quit") { minecraft.stop() },
        )

    private val clock = FrameClock()

    /** When the menu's own entrance (logo, rows, footer) begins. */
    private var entranceAt = System.nanoTime()

    /** The logo intro playing over the menu, if one is. */
    private var logoIntro: MenuIntro? = MenuIntro.atStartup()

    /** Whether an intro handed the logo over, so the logo shows at once instead of fading in again. */
    private var logoHandedOver = false

    private var railX = 0
    private var logoY = 0
    private var logoH = 0
    private var footerY = 0
    private var discordX = 0
    private var discordW = 0
    private var discordHover = 0f
    private var licensesX = 0
    private var licensesW = 0
    private var licensesHover = 0f
    private var noticeX = 0
    private var noticeY = 0

    /** The update notice's width, or 0 while there is none to click. */
    private var noticeW = 0
    private var noticeHover = 0f
    private var noticeFade = 0f

    /** Index into [rows] while driven from the keyboard; -1 once the mouse moves. */
    private var focus = -1
    private var lastMouseX = Int.MIN_VALUE
    private var lastMouseY = Int.MIN_VALUE

    override fun init() {
        clock.reset()
        railX = (width * 0.08f).toInt().coerceIn(RAIL_MIN, RAIL_MAX)
        footerY = height - FOOTER_MARGIN - font.lineHeight

        logoH = LOGO_W * MenuTextures.LOGO_H / MenuTextures.LOGO_W
        val rowsH = rows.size * ROW_H
        // The logo gives way on a short window rather than crowding the rows.
        val room = footerY - 16
        val showLogo = logoH + LOGO_GAP + rowsH <= room
        val block = rowsH + if (showLogo) logoH + LOGO_GAP else 0
        val top = ((room - block) / 2).coerceAtLeast(12)
        logoY = if (showLogo) top else -1

        var y = top + if (showLogo) logoH + LOGO_GAP else 0
        for (row in rows) {
            row.x = railX
            row.y = y
            row.w = font.width(row.text)
            y += ROW_H
        }

        discordW = font.fontWidth("Discord")
        discordX = width - railX - discordW
        licensesW = font.fontWidth("Licenses")
        licensesX = discordX - FOOTER_GAP - licensesW
    }

    override fun extractBackground(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        delta: Float,
    ) {
        // The panorama unblurred, with only enough shade to carry the text.
        extractPanorama(context, delta)
        val shade = GlobalSettings.backgroundColor
        Render2D.gradientH(context, 0, 0, (width * 0.62f).toInt(), height, argb(shade, 0xC8), argb(shade, 0x00))
        Render2D.gradientV(context, 0, (height * 0.72f).toInt(), width, height, argb(shade, 0x00), argb(shade, 0x8C))
    }

    override fun extractRenderState(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        delta: Float,
    ) {
        clock.tick()
        // No world here to move the palette's rainbow and gradient on, so the menu does.
        ColorSync.beginFrame()

        if (mouseX != lastMouseX || mouseY != lastMouseY) {
            if (lastMouseX != Int.MIN_VALUE) focus = -1
            lastMouseX = mouseX
            lastMouseY = mouseY
        }

        logoIntro?.let {
            entranceAt = it.rowsStartAt()
            if (it.finished) {
                logoIntro = null
                logoHandedOver = true
            }
        }
        if (logoIntro == null) GuiHint.onMenu()
        val t = (System.nanoTime() - entranceAt) / 1.0e9f
        val hot = hotRow(mouseX.toDouble(), mouseY.toDouble())
        for (row in rows) row.hover = clock.approach(row.hover, if (row === hot) 1f else 0f, ANIM_RATE)

        if (logoY >= 0 && logoIntro == null) drawLogo(context, if (logoHandedOver) 1f else intro(t, LOGO_DELAY))
        drawRows(context, t)
        drawFooter(context, mouseX, mouseY, intro(t, FOOTER_DELAY))
        val slot = if (logoY >= 0) MenuIntro.Slot(railX.toFloat(), logoY.toFloat(), LOGO_W.toFloat(), logoH.toFloat()) else null
        logoIntro?.render(context, width, height, slot)
    }

    /** Eased 0..1 progress of an intro part that starts [delay] seconds in. */
    private fun intro(
        t: Float,
        delay: Float,
    ): Float = GlobalSettings.ease(((t - delay) / PART_S).coerceIn(0f, 1f))

    private fun hotRow(
        mx: Double,
        my: Double,
    ): Row? {
        if (focus in rows.indices) return rows[focus]
        return rows.firstOrNull { it.contains(mx, my) }
    }

    private fun drawLogo(
        context: GuiGraphicsExtractor,
        fade: Float,
    ) {
        val a = (fade * 255f).toInt().coerceIn(0, 255)
        if (a == 0) return
        val pose = context.pose()
        pose.pushMatrix()
        pose.translate(0f, (1f - fade) * 4f)
        context.blit(
            RenderPipelines.GUI_TEXTURED,
            MenuTextures.LOGO,
            railX,
            logoY,
            0f,
            0f,
            LOGO_W,
            logoH,
            MenuTextures.LOGO_W,
            MenuTextures.LOGO_H,
            MenuTextures.LOGO_W,
            MenuTextures.LOGO_H,
            (a shl 24) or 0xFFFFFF,
        )
        pose.popMatrix()
    }

    private fun drawRows(
        context: GuiGraphicsExtractor,
        t: Float,
    ) {
        val text = argb(GlobalSettings.textColor)
        val idle = Render2D.scaleAlpha(text, 0.62f)
        val accent = argb(GuiTheme.accent)
        val pose = context.pose()

        rows.forEachIndexed { i, row ->
            val fade = intro(t, ROW_DELAY + i * ROW_STAGGER)
            if (fade <= 0.002f) return@forEachIndexed
            pose.pushMatrix()
            pose.translate((fade - 1f) * 8f, 0f)

            val h = row.hover
            if (h > 0.01f) {
                val ruleH = RULE_H * h
                val mid = row.y + font.lineHeight / 2f + 1f
                pose.pushMatrix()
                pose.translate(row.x.toFloat(), mid - ruleH / 2f)
                pose.scale(1f, ruleH)
                Render2D.rect(context, 0, 0, 2, 1, Render2D.scaleAlpha(accent, h * fade))
                pose.popMatrix()
            }

            pose.pushMatrix()
            pose.translate(SLIDE * h, 0f)
            val color = Render2D.scaleAlpha(Render2D.lerpArgb(idle, text, h), fade)
            context.text(font, row.text, row.x, row.y, color, false)
            pose.popMatrix()

            pose.popMatrix()
        }
    }

    private fun drawFooter(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        fade: Float,
    ) {
        if (fade <= 0.002f) return
        val text = argb(GlobalSettings.textColor)
        val dim = Render2D.scaleAlpha(text, 0.42f * fade)

        val brand = DelicateMod.NAME
        val version = "  ${DelicateMod.VERSION}  ·  Minecraft ${SharedConstants.getCurrentVersion().name()}"
        val versionX = railX + font.fontWidth(brand)
        context.drawFontShadow(font, brand, railX, footerY, Render2D.scaleAlpha(argb(GuiTheme.accent), fade))
        context.drawFontShadow(font, version, versionX, footerY, dim)
        drawNotice(context, mouseX, mouseY, versionX + font.fontWidth(version), fade)

        val over = footerLink(mouseX, mouseY, discordX, discordW)
        discordHover = clock.approach(discordHover, if (over) 1f else 0f, ANIM_RATE)
        context.drawFontShadow(font, "Discord", discordX, footerY, Render2D.lerpArgb(dim, Render2D.scaleAlpha(text, fade), discordHover))
        val overLicenses = footerLink(mouseX, mouseY, licensesX, licensesW)
        licensesHover = clock.approach(licensesHover, if (overLicenses) 1f else 0f, ANIM_RATE)
        context.drawFontShadow(font, "Licenses", licensesX, footerY, Render2D.lerpArgb(dim, Render2D.scaleAlpha(text, fade), licensesHover))
    }

    /** "Update to 1.2.0" after the version once [UpdateCheck] finds a newer release, or above the footer when that line is full. */
    private fun drawNotice(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        afterVersion: Int,
        fade: Float,
    ) {
        noticeW = 0
        val newer = UpdateCheck.newer?.takeIf { GlobalSettings.updateNotice } ?: return
        noticeFade = clock.approach(noticeFade, 1f, NOTICE_RATE)
        val alpha = fade * noticeFade
        if (alpha <= 0.002f) return

        val label = "Update to $newer"
        val sep = "  ·  "
        noticeW = font.fontWidth(label)
        val inline = afterVersion + font.fontWidth(sep)
        val text = argb(GlobalSettings.textColor)
        if (inline + noticeW <= licensesX - FOOTER_GAP) {
            context.drawFontShadow(font, sep, afterVersion, footerY, Render2D.scaleAlpha(text, 0.42f * alpha))
            noticeX = inline
            noticeY = footerY
        } else {
            noticeX = railX
            noticeY = footerY - font.lineHeight - 5
        }

        val over = footerLink(mouseX, mouseY, noticeX, noticeW, noticeY)
        noticeHover = clock.approach(noticeHover, if (over) 1f else 0f, ANIM_RATE)
        val color = Render2D.lerpArgb(argb(GuiTheme.accent), text, noticeHover)
        context.drawFontShadow(font, label, noticeX, noticeY, Render2D.scaleAlpha(color, alpha))
    }

    private fun footerLink(
        mouseX: Int,
        mouseY: Int,
        x: Int,
        w: Int,
        y: Int = footerY,
    ): Boolean = mouseX >= x - 4 && mouseX < x + w + 4 && mouseY >= y - 3 && mouseY < y + font.lineHeight + 3

    private fun open(screen: Screen) {
        minecraft.setScreenAndShow(screen)
    }

    private fun playClick() {
        minecraft.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f))
    }

    override fun mouseClicked(
        click: MouseButtonEvent,
        doubled: Boolean,
    ): Boolean {
        logoIntro?.let {
            it.skip()
            return true
        }
        if (click.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            val onLogo = logoY >= 0 && click.x >= railX && click.x < railX + LOGO_W && click.y >= logoY && click.y < logoY + logoH
            if (onLogo) {
                MenuIntro.replay()?.let {
                    logoIntro = it
                    logoHandedOver = false
                    return true
                }
            }
            rows.firstOrNull { it.contains(click.x, click.y) }?.let {
                playClick()
                it.action()
                return true
            }
            if (discordHover > 0.5f) {
                playClick()
                Blaze3D.openUri(URI(DISCORD_URL))
                return true
            }
            if (footerLink(click.x.toInt(), click.y.toInt(), licensesX, licensesW)) {
                playClick()
                open(LicensesScreen(this))
                return true
            }
            if (noticeW > 0 && footerLink(click.x.toInt(), click.y.toInt(), noticeX, noticeW, noticeY)) {
                playClick()
                Blaze3D.openUri(URI(UpdateCheck.INSTALL_URL))
                return true
            }
        }
        return super.mouseClicked(click, doubled)
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        logoIntro?.let {
            it.skip()
            return true
        }
        val back = input.hasShiftDown()
        when (input.key()) {
            InputConstants.KEY_DOWN -> moveFocus(1)

            InputConstants.KEY_UP -> moveFocus(-1)

            InputConstants.KEY_TAB -> moveFocus(if (back) -1 else 1)

            InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER, InputConstants.KEY_SPACE -> {
                if (focus !in rows.indices) return false
                playClick()
                rows[focus].action()
            }

            else -> return super.keyPressed(input)
        }
        return true
    }

    private fun moveFocus(step: Int) {
        focus =
            if (focus !in rows.indices) {
                if (step > 0) 0 else rows.lastIndex
            } else {
                (focus + step).mod(rows.size)
            }
    }

    override fun isPauseScreen(): Boolean = false

    /** Escape does nothing: there is nowhere behind the title screen to go back to. */
    override fun onClose() {}
}
