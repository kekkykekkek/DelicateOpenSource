package dev.delicate.ui.account

import com.mojang.blaze3d.Blaze3D
import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.account.Account
import dev.delicate.account.AccountManager
import dev.delicate.account.MicrosoftAuth
import dev.delicate.account.ProxyEntry
import dev.delicate.account.ProxyManager
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.drawFontShadowMono
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.render.Render2D
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.net.URI

/** Saved accounts to switch between, and the proxy server connections go through. */
class AccountScreen(
    private val parent: Screen?,
) : Screen(Component.literal("Accounts")) {
    private enum class Tab { ACCOUNTS, PROXIES }

    private enum class Field(
        val placeholder: String,
        val maxLength: Int,
        val secret: Boolean = false,
    ) {
        LOGIN("Offline name, or a session token", TOKEN_LENGTH),
        ADDRESS("host:port", ADDRESS_LENGTH),
        USERNAME("Username (optional)", ADDRESS_LENGTH),
        PASSWORD("Password (optional)", ADDRESS_LENGTH, secret = true),
    }

    private class Hit(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val action: () -> Unit,
    )

    private var tab = Tab.ACCOUNTS
    private var selected = -1
    private var focus: Field? = Field.LOGIN
    private val text = HashMap<Field, String>()
    private var proxyType = ProxyEntry.Type.SOCKS5
    private var status = ""
    private var statusColor = 0
    private var busy = false
    private var signingIn = false
    private var deviceCode: MicrosoftAuth.DeviceCode? = null
    private var scroll = 0

    /** Everything clickable this frame, rebuilt as it draws. */
    private val hits = ArrayList<Hit>()
    private var listBox = IntArray(4)

    override fun init() {
        AccountManager.ensureLoaded()
        ProxyManager.ensureLoaded()
        minecraft.onTextInputFocusChange(this, true)
    }

    override fun removed() {
        minecraft.onTextInputFocusChange(this, false)
        super.removed()
    }

    private fun value(field: Field) = text[field] ?: ""

    private fun say(
        message: String,
        good: Boolean,
    ) {
        status = message
        statusColor = if (good) Ui.success else Ui.danger
    }

    override fun extractRenderState(context: GuiGraphicsExtractor) {
        val mouseX = context.mouseX()
        val mouseY = context.mouseY()
        Anim.frame()
        hits.clear()
        val tr = font
        val cardW = minOf(width - 24, CARD_W)
        val cardH = minOf(height - 24, CARD_H)
        val x = (width - cardW) / 2
        val y = (height - cardH) / 2
        Widgets.panel(context, x, y, x + cardW, y + cardH, Ui.radius.toFloat())

        var hy = y + PAD
        context.drawFontShadowMono(tr, "SESSION", x + PAD, hy, Ui.accent)
        val tabsW = TAB_W * 2
        val tabsX = x + cardW - PAD - tabsW
        val labels = listOf("Accounts", "Proxies")
        val hovered = if (mouseY >= hy - 3 && mouseY < hy - 3 + BUTTON_H) Widgets.segmentAt(tabsX, tabsW, 2, mouseX.toDouble()) else -1
        Widgets.segmented(context, tr, tabsX, hy - 3, tabsW, BUTTON_H, labels, Anim.value("account-tab", tab.ordinal.toFloat(), Anim.FAST), hovered, tab.ordinal)
        hits.add(Hit(tabsX, hy - 3, TAB_W, BUTTON_H) { switchTab(Tab.ACCOUNTS) })
        hits.add(Hit(tabsX + TAB_W, hy - 3, TAB_W, BUTTON_H) { switchTab(Tab.PROXIES) })
        hy += tr.lineHeight + 6
        val lede =
            if (tab == Tab.ACCOUNTS) {
                "Playing as ${minecraft.user.name}. Switch before joining a server."
            } else {
                ProxyManager.active?.let { "Connecting through ${it.label}." } ?: "Connecting directly, no proxy."
            }
        context.drawFontShadow(tr, Widgets.fitHead(tr, lede, cardW - PAD * 2), x + PAD, hy, Ui.textSecondary)
        hy += tr.lineHeight + 8
        Widgets.separator(context, x + PAD, x + cardW - PAD, hy)

        val bodyTop = hy + 8
        val bodyBottom = y + cardH - PAD - BUTTON_H - 8
        val listW = (cardW * LIST_SHARE).toInt()
        drawList(context, mouseX, mouseY, x + PAD, bodyTop, listW, bodyBottom - bodyTop)

        val formX = x + PAD + listW + PAD
        val formW = x + cardW - PAD - formX
        if (tab == Tab.ACCOUNTS) drawAccountForm(context, mouseX, mouseY, formX, bodyTop, formW) else drawProxyForm(context, mouseX, mouseY, formX, bodyTop, formW)

        val doneW = Widgets.buttonWidth(tr, "Done").coerceAtLeast(MIN_BUTTON_W)
        val doneX = x + cardW - PAD - doneW
        val doneY = y + cardH - PAD - BUTTON_H
        button(context, mouseX, mouseY, doneX, doneY, doneW, "Done", Widgets.Style.PRIMARY) { onClose() }
        if (status.isNotEmpty()) context.drawFontShadow(tr, Widgets.fitHead(tr, status, doneX - x - PAD * 2), x + PAD, doneY + (BUTTON_H - tr.lineHeight) / 2, statusColor)
    }

    private fun rows(): List<Pair<String, String>> = if (tab == Tab.ACCOUNTS) {
        AccountManager.accounts.map { account ->
            val kind =
                when (account.type) {
                    Account.Type.OFFLINE -> "Offline"
                    Account.Type.SESSION -> "Session token"
                    Account.Type.MICROSOFT -> "Microsoft"
                }
            account.name to if (AccountManager.isCurrent(account)) "$kind · in use" else kind
        }
    } else {
        ProxyManager.proxies.map { proxy ->
            val login = if (proxy.username.isNotEmpty()) "${proxy.username}, " else ""
            "${proxy.host}:${proxy.port}" to "$login${proxy.type.name}${if (proxy === ProxyManager.active) " · in use" else ""}"
        }
    }

    private fun drawList(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ) {
        val tr = font
        listBox = intArrayOf(x, y, w, h)
        Render2D.fillRounded(context, x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), Ui.controlRadius, Ui.surfaceSunken)
        val rows = rows()
        if (rows.isEmpty()) {
            val empty = if (tab == Tab.ACCOUNTS) "No accounts saved yet" else "No proxies saved yet"
            context.drawFontShadow(tr, Widgets.fitHead(tr, empty, w - 12), x + 6, y + 6, Ui.textTertiary)
            return
        }
        val visible = (h / ROW_H).coerceAtLeast(1)
        scroll = scroll.coerceIn(0, (rows.size - visible).coerceAtLeast(0))
        Render2D.pushScissor(context, x, y, x + w, y + h)
        for (i in scroll until minOf(rows.size, scroll + visible)) {
            val ry = y + (i - scroll) * ROW_H
            val hot = mouseX >= x && mouseX < x + w && mouseY >= ry && mouseY < ry + ROW_H
            val hover = Anim.bool("account-row" to i, hot, Anim.FAST)
            if (i == selected || hover > 0.01f) {
                val fill = if (i == selected) Ui.accentSoft else Ui.fade(Ui.hoverOverlay, hover)
                Render2D.fillRounded(context, (x + 2).toFloat(), (ry + 1).toFloat(), (x + w - 2).toFloat(), (ry + ROW_H - 1).toFloat(), Ui.controlRadius, fill)
            }
            val (title, detail) = rows[i]
            context.drawFontShadow(tr, Widgets.fitHead(tr, title, w - 14), x + 7, ry + 4, if (i == selected) Ui.textPrimary else Ui.textSecondary)
            context.drawFontShadow(tr, Widgets.fitHead(tr, detail, w - 14), x + 7, ry + 5 + tr.lineHeight, Ui.textTertiary)
            if (hot) context.requestCursor(Cursors.HAND)
        }
        Render2D.popScissor(context)
        Widgets.scrollbar(context, (x + w - 4).toFloat(), (y + 2).toFloat(), (y + h - 2).toFloat(), rows.size.toFloat(), visible.toFloat(), scroll.toFloat(), 1f)
    }

    private fun drawAccountForm(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        x: Int,
        y: Int,
        w: Int,
    ) {
        var fy = y
        caption(context, "Add an account", x, fy)
        fy += font.lineHeight + 4
        field(context, mouseX, mouseY, Field.LOGIN, x, fy, w)
        fy += FIELD_H + 6
        val half = (w - 6) / 2
        button(context, mouseX, mouseY, x, fy, half, "Add Offline") { addOffline() }
        button(context, mouseX, mouseY, x + half + 6, fy, w - half - 6, if (busy) "Checking..." else "Add Token") { addToken() }
        fy += BUTTON_H + 10

        caption(context, "Microsoft sign-in", x, fy)
        fy += font.lineHeight + 4
        if (signingIn) {
            button(context, mouseX, mouseY, x, fy, w, "Cancel Sign-In", Widgets.Style.DANGER) { MicrosoftAuth.cancel() }
        } else {
            button(context, mouseX, mouseY, x, fy, w, "Sign In With Microsoft", Widgets.Style.PRIMARY) { startMicrosoft() }
        }
        fy += BUTTON_H + 4
        deviceCode?.let { code ->
            button(context, mouseX, mouseY, x, fy, w, "Open ${code.uri.removePrefix("https://")} and enter ${code.userCode}") {
                Blaze3D.openUri(URI(code.directUri))
            }
            fy += BUTTON_H + 4
        }
        note(context, "Approve the sign-in in your browser; nothing else is needed. Tokens are kept in config/delicate/accounts.json.", x, fy, w)
        fy += (font.lineHeight + 2) * 2 + 8

        val account = AccountManager.accounts.getOrNull(selected) ?: return
        caption(context, account.name, x, fy)
        fy += font.lineHeight + 4
        button(context, mouseX, mouseY, x, fy, half, "Log In", Widgets.Style.PRIMARY) { login(account) }
        button(context, mouseX, mouseY, x + half + 6, fy, w - half - 6, "Remove", Widgets.Style.DANGER) {
            AccountManager.remove(account)
            selected = -1
        }
    }

    private fun drawProxyForm(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        x: Int,
        y: Int,
        w: Int,
    ) {
        var fy = y
        caption(context, "Add a proxy", x, fy)
        fy += font.lineHeight + 4
        val typeW = Widgets.buttonWidth(font, "SOCKS5").coerceAtLeast(MIN_BUTTON_W)
        button(context, mouseX, mouseY, x, fy, typeW, proxyType.name) {
            proxyType = if (proxyType == ProxyEntry.Type.SOCKS5) ProxyEntry.Type.HTTP else ProxyEntry.Type.SOCKS5
        }
        field(context, mouseX, mouseY, Field.ADDRESS, x + typeW + 6, fy, w - typeW - 6)
        fy += FIELD_H + 4
        val half = (w - 6) / 2
        field(context, mouseX, mouseY, Field.USERNAME, x, fy, half)
        field(context, mouseX, mouseY, Field.PASSWORD, x + half + 6, fy, w - half - 6)
        fy += FIELD_H + 6
        button(context, mouseX, mouseY, x, fy, half, "Add") { addProxy() }
        button(context, mouseX, mouseY, x + half + 6, fy, w - half - 6, "Connect Directly", enabled = ProxyManager.active != null) {
            ProxyManager.use(null)
            say("Connecting directly from now on", true)
        }
        fy += BUTTON_H + 4
        note(context, "Applies to the server list and every server joined after it is chosen; this machine is always direct.", x, fy, w)
        fy += (font.lineHeight + 2) * 2 + 10

        val proxy = ProxyManager.proxies.getOrNull(selected) ?: return
        caption(context, proxy.label, x, fy)
        fy += font.lineHeight + 4
        button(context, mouseX, mouseY, x, fy, half, "Use", Widgets.Style.PRIMARY, enabled = ProxyManager.active !== proxy) {
            ProxyManager.use(proxy)
            say("Connecting through ${proxy.label} from now on", true)
        }
        button(context, mouseX, mouseY, x + half + 6, fy, w - half - 6, "Remove", Widgets.Style.DANGER) {
            ProxyManager.remove(proxy)
            selected = -1
        }
    }

    private fun caption(
        context: GuiGraphicsExtractor,
        label: String,
        x: Int,
        y: Int,
    ) = context.drawFontShadow(font, label, x, y, Ui.textPrimary)

    private fun note(
        context: GuiGraphicsExtractor,
        label: String,
        x: Int,
        y: Int,
        w: Int,
    ) {
        Widgets.wrap(font, label, w).take(2).forEachIndexed { i, line ->
            context.drawFontShadow(font, line, x, y + i * (font.lineHeight + 2), Ui.textTertiary)
        }
    }

    private fun field(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        field: Field,
        x: Int,
        y: Int,
        w: Int,
    ) {
        val hot = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + FIELD_H
        val shown = if (field.secret) "*".repeat(value(field).length) else value(field)
        Widgets.field(context, font, x, y, w, FIELD_H, shown, field.placeholder, focus == field, Anim.bool("account-field" to field, hot, Anim.FAST))
        hits.add(Hit(x, y, w, FIELD_H) { focus = field })
    }

    private fun button(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        x: Int,
        y: Int,
        w: Int,
        label: String,
        style: Widgets.Style = Widgets.Style.NORMAL,
        enabled: Boolean = true,
        action: () -> Unit,
    ) {
        val hot = enabled && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + BUTTON_H
        Widgets.button(context, font, x, y, w, BUTTON_H, label, style = style, hover = Anim.bool("account-button" to label, hot, Anim.FAST), enabled = enabled)
        if (hot) context.requestCursor(Cursors.HAND)
        if (enabled) hits.add(Hit(x, y, w, BUTTON_H, action))
    }

    private fun switchTab(next: Tab) {
        if (tab == next) return
        tab = next
        selected = -1
        scroll = 0
        status = ""
        focus = if (next == Tab.ACCOUNTS) Field.LOGIN else Field.ADDRESS
    }

    private fun addOffline() {
        val problem = AccountManager.addOffline(value(Field.LOGIN))
        if (problem != null) {
            say(problem, false)
            return
        }
        say("Saved ${value(Field.LOGIN).trim()}", true)
        text[Field.LOGIN] = ""
    }

    private fun addToken() {
        if (busy) return
        busy = true
        say("Checking the token with Mojang...", true)
        AccountManager.addSession(value(Field.LOGIN)) { problem ->
            busy = false
            if (problem != null) {
                say(problem, false)
            } else {
                say("Saved ${AccountManager.accounts.last().name}", true)
                text[Field.LOGIN] = ""
            }
        }
    }

    private fun login(account: Account) {
        if (account.type != Account.Type.MICROSOFT) {
            val problem = AccountManager.login(account)
            if (problem != null) say(problem, false) else say("Playing as ${account.name}", true)
            return
        }
        if (busy) return
        busy = true
        say("Signing in to ${account.name}...", true)
        AccountManager.loginMicrosoft(account) { problem ->
            busy = false
            if (problem != null) say(problem, false) else say("Playing as ${account.name}", true)
        }
    }

    /** Microsoft's device code: the user approves the sign-in in their own browser while this polls. */
    private fun startMicrosoft() {
        if (signingIn) return
        signingIn = true
        say("Asking Microsoft for a code...", true)
        MicrosoftAuth.requestCode().whenComplete { code, error ->
            minecraft.execute {
                if (error != null) {
                    signingIn = false
                    say(MicrosoftAuth.describe(error), false)
                    return@execute
                }
                deviceCode = code
                minecraft.keyboardHandler.clipboard = code.userCode
                Blaze3D.openUri(URI(code.directUri))
                say("Code ${code.userCode} copied; approve the sign-in in your browser", true)
                MicrosoftAuth.awaitApproval(code).whenComplete { result, failure ->
                    minecraft.execute {
                        signingIn = false
                        deviceCode = null
                        if (failure != null) {
                            say(MicrosoftAuth.describe(failure), false)
                        } else {
                            say("Saved ${AccountManager.addMicrosoft(result).name}; Log In to play as them", true)
                        }
                    }
                }
            }
        }
    }

    private fun addProxy() {
        val problem = ProxyManager.add(proxyType, value(Field.ADDRESS), value(Field.USERNAME), value(Field.PASSWORD))
        if (problem != null) {
            say(problem, false)
            return
        }
        say("Saved ${ProxyManager.proxies.last().label}", true)
        text[Field.ADDRESS] = ""
        text[Field.USERNAME] = ""
        text[Field.PASSWORD] = ""
    }

    override fun mouseClicked(
        click: MouseButtonEvent,
        doubled: Boolean,
    ): Boolean {
        if (click.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(click, doubled)
        val mx = click.x
        val my = click.y
        hits.lastOrNull { mx >= it.x && mx < it.x + it.w && my >= it.y && my < it.y + it.h }?.let {
            it.action()
            return true
        }
        val (lx, ly, lw, lh) = listBox.toList()
        if (mx >= lx && mx < lx + lw && my >= ly && my < ly + lh) {
            val i = scroll + ((my - ly) / ROW_H).toInt()
            if (i < rows().size) {
                selected = i
                if (doubled) activate(i)
                return true
            }
        }
        focus = null
        return super.mouseClicked(click, doubled)
    }

    /** A double-click logs into an account or starts using a proxy. */
    private fun activate(i: Int) {
        if (tab == Tab.ACCOUNTS) {
            AccountManager.accounts.getOrNull(i)?.let { login(it) }
        } else {
            ProxyManager.proxies.getOrNull(i)?.let {
                ProxyManager.use(it)
                say("Connecting through ${it.label} from now on", true)
            }
        }
    }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        scroll -= vertical.toInt()
        return true
    }

    override fun charTyped(event: CharacterEvent): Boolean {
        val field = focus ?: return false
        if (!event.isAllowedChatCharacter) return false
        val current = value(field)
        if (current.length < field.maxLength) text[field] = current + event.codepointAsString()
        return true
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        val field = focus
        if (field != null) {
            when {
                input.key() == InputConstants.KEY_BACKSPACE -> {
                    val current = value(field)
                    text[field] = if (input.hasControlDown()) "" else current.dropLast(1)
                    return true
                }

                input.isPaste -> {
                    val pasted = minecraft.keyboardHandler.clipboard.replace("\n", "").replace("\r", "").trim()
                    text[field] = (value(field) + pasted).take(field.maxLength)
                    return true
                }

                input.key() == InputConstants.KEY_RETURN || input.key() == InputConstants.KEY_NUMPADENTER -> {
                    if (field == Field.LOGIN) {
                        if (value(field).length > MAX_NAME) addToken() else addOffline()
                    } else {
                        addProxy()
                    }
                    return true
                }

                input.key() == InputConstants.KEY_TAB -> {
                    val order = if (tab == Tab.ACCOUNTS) listOf(Field.LOGIN) else listOf(Field.ADDRESS, Field.USERNAME, Field.PASSWORD)
                    focus = order[(order.indexOf(field) + 1).mod(order.size)]
                    return true
                }
            }
        }
        return super.keyPressed(input)
    }

    override fun onClose() {
        if (signingIn) MicrosoftAuth.cancel()
        minecraft.gui.setScreen(parent)
    }

    override fun isPauseScreen(): Boolean = false

    private companion object {
        const val CARD_W = 520
        const val CARD_H = 340
        const val PAD = 14
        const val ROW_H = 24
        const val BUTTON_H = 18
        const val FIELD_H = 18
        const val TAB_W = 70
        const val MIN_BUTTON_W = 64
        const val LIST_SHARE = 0.38f
        const val TOKEN_LENGTH = 4096
        const val ADDRESS_LENGTH = 128

        /** The longest a player name can be; anything longer in the login box is a token. */
        const val MAX_NAME = 16
    }
}
