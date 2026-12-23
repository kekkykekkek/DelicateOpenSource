package dev.delicate.gui.windows.impl

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.command.CommandManager
import dev.delicate.config.ChatText
import dev.delicate.config.ConfigManager
import dev.delicate.config.ConfigShare
import dev.delicate.config.ImportSource
import dev.delicate.config.Pending
import dev.delicate.config.ShareCloud
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.kit.Anim
import dev.delicate.gui.kit.Cursors
import dev.delicate.gui.kit.Icons
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.gui.windows.HitZones
import dev.delicate.gui.windows.ShareCards
import dev.delicate.gui.windows.WindowBounds
import dev.delicate.gui.windows.WindowKit
import dev.delicate.gui.windows.WindowPage
import dev.delicate.gui.windows.WindowStyle
import dev.delicate.render.Render2D
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics

class ConfigWindow : WindowPage {
    override val id: String = "config"
    override val order: Int = 10
    override val title = "Configs"
    override val icon = Icons.FOLDER
    override val minW = 180
    override val minH = WindowStyle.CONFIG_MIN_H

    private var configName = "default"
    private var configNameFocused = false
    private var configList: List<String> = ConfigManager.list()
    private var configListScroll = 0
    private var newConfigMode = false
    private var newConfigName = ""
    private var newConfigFocused = false

    /** A share code typed or pasted in to import: short, or a whole DLC1 one. */
    private var pasteCode = ""
    private var pasteFocused = false

    /** The last config row clicked and when, so a second click on it loads it. */
    private var lastClicked: String? = null
    private var lastClickedAt = 0L

    private val zones = HitZones()
    private val listZones = mutableListOf<Pair<String, IntArray>>()

    /** What covers the window while it waits on the player: an import to apply, a share's code, or why something failed. */
    private sealed interface Card {
        class Preview(
            val pending: Pending,
        ) : Card

        class Share(
            val result: ConfigShare.ShareResult,
        ) : Card

        class Problem(
            val line: String,
        ) : Card
    }

    private var card: Card? = null

    /** An import or a share this window started is on its way. */
    private var importing = false
    private var sharing = false

    private fun open(next: Card?) {
        card = next
        ShareCards.reset(id)
        blur()
    }

    override fun render(
        context: GuiGraphics,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
    ) {
        zones.clear()
        listZones.clear()
        // While a card is open, it is all there is: nothing under it is drawn or clickable.
        card?.let { return drawCard(context, tr, bounds, mouseX, mouseY, it) }
        val pad = WindowStyle.PAD
        val left = bounds.x + pad
        val right = bounds.right - pad
        var y = bounds.y + pad

        // The config to load or save, and the two buttons that do it.
        val saveW = Widgets.buttonWidth(tr, "Save", Icons.SAVE)
        val loadW = Widgets.buttonWidth(tr, "Load", Icons.DOWNLOAD)
        val fieldW = (right - left - saveW - loadW - 8).coerceAtLeast(40)
        val fieldHovered = mouseX >= left && mouseX < left + fieldW && mouseY >= y && mouseY < y + ROW
        Widgets.field(context, tr, left, y, fieldW, ROW, configName, "Config name", configNameFocused, Anim.bool(id to "field", fieldHovered, Anim.FAST))
        zones.add("input", left, y, fieldW, ROW)
        if (fieldHovered) context.requestCursor(Cursors.TEXT)
        var bx = left + fieldW + 4
        bx += WindowKit.button(context, tr, zones, id, "load", bx, y, "Load", Icons.DOWNLOAD, mouseX, mouseY, h = ROW) + 4
        WindowKit.button(context, tr, zones, id, "save", bx, y, "Save", Icons.SAVE, mouseX, mouseY, Widgets.Style.PRIMARY, h = ROW)
        y += ROW + 6

        if (newConfigMode) {
            val createW = Widgets.buttonWidth(tr, "Create")
            val cancelW = Widgets.buttonWidth(tr, "Cancel")
            val newW = (right - left - createW - cancelW - 8).coerceAtLeast(40)
            Widgets.field(context, tr, left, y, newW, ROW, newConfigName, "New config name", newConfigFocused, 0f, Icons.PLUS)
            zones.add("new_input", left, y, newW, ROW)
            var nbx = left + newW + 4
            nbx += WindowKit.button(context, tr, zones, id, "create", nbx, y, "Create", null, mouseX, mouseY, Widgets.Style.PRIMARY, enabled = newConfigName.isNotBlank(), h = ROW) + 4
            WindowKit.button(context, tr, zones, id, "cancel", nbx, y, "Cancel", null, mouseX, mouseY, Widgets.Style.GHOST, h = ROW)
            y += ROW + 6
        }

        // Every saved config. The one in use is marked; a double click loads one.
        val footerY = bounds.bottom - pad - WindowStyle.BTN_H
        val pasteY = footerY - 6 - ROW
        WindowKit.section(context, tr, left, y, right - left, "Saved", configList.size)
        y += WindowStyle.SECTION_H + 2
        val listTop = y
        val listBottom = pasteY - 6
        WindowKit.well(context, tr, left, listTop, right - left, listBottom - listTop, if (configList.isEmpty()) "No configs saved yet" else null, Icons.FOLDER)
        zones.add("list_area", left, listTop, right - left, (listBottom - listTop).coerceAtLeast(0))

        if (configList.isNotEmpty() && listBottom > listTop) {
            val inner = listBottom - listTop - 4
            val visibleCount = (inner / WindowStyle.ROW_H).coerceAtLeast(1)
            configListScroll = configListScroll.coerceIn(0, (configList.size - visibleCount).coerceAtLeast(0))
            Render2D.pushScissor(context, left, listTop + 2, right, listBottom - 2)
            val active = ConfigManager.activeName()
            configList.forEachIndexed { idx, name ->
                val ry = listTop + 2 + (idx - configListScroll) * WindowStyle.ROW_H
                if (ry + WindowStyle.ROW_H < listTop || ry > listBottom) return@forEachIndexed
                val selected = name == configName
                val hovered = mouseX >= left && mouseX < right && mouseY >= ry && mouseY < ry + WindowStyle.ROW_H && mouseY >= listTop && mouseY < listBottom
                WindowKit.row(context, left + 2, ry, right - left - 4, WindowStyle.ROW_H, selected, Anim.bool(id to "row:$name", hovered, Anim.FAST))
                val textY = ry + (WindowStyle.ROW_H - tr.lineHeight) / 2
                context.drawFontShadow(tr, Widgets.fitHead(tr, name, right - left - 60), left + 10, textY, if (selected) Ui.textPrimary else Ui.textSecondary)
                if (name == active) {
                    val chip = "In use"
                    val chipH = tr.lineHeight + 2
                    Widgets.chip(context, tr, right - 6 - Widgets.chipWidth(tr, chip), ry + (WindowStyle.ROW_H - chipH) / 2, chipH, chip, Ui.accent, Ui.accentSoft)
                }
                listZones.add(name to intArrayOf(left, ry, right - left, WindowStyle.ROW_H))
                if (hovered) context.requestCursor(Cursors.HAND)
            }
            Render2D.popScissor(context)
            Widgets.scrollbar(context, right - 4f, listTop + 3f, listBottom - 3f, configList.size.toFloat(), visibleCount.toFloat(), configListScroll.toFloat(), 1f)
        }

        // A share code to import: typed, or pasted with Ctrl+V. Empty, Import reads the clipboard.
        val busy = ShareCloud.busy
        val importW = maxOf(Widgets.buttonWidth(tr, "Import", Icons.UPLOAD), Widgets.buttonWidth(tr, "Fetching...", Icons.UPLOAD))
        val pasteW = (right - left - importW - 4).coerceAtLeast(40)
        val pasteHovered = mouseX >= left && mouseX < left + pasteW && mouseY >= pasteY && mouseY < pasteY + ROW
        Widgets.field(context, tr, left, pasteY, pasteW, ROW, shown(tr, pasteW), "Paste a share code", pasteFocused, Anim.bool(id to "paste", pasteHovered, Anim.FAST))
        zones.add("paste_input", left, pasteY, pasteW, ROW)
        if (pasteHovered) context.requestCursor(Cursors.TEXT)
        val importLabel = if (importing) "Fetching..." else "Import"
        WindowKit.button(context, tr, zones, id, "import", right - importW, pasteY, importLabel, Icons.UPLOAD, mouseX, mouseY, Widgets.Style.PRIMARY, enabled = !busy, w = importW, h = ROW)

        // New and Refresh on the left; sharing on the right. Too narrow for words, they keep only their icons.
        val shareLabel = if (sharing) "Sharing..." else "Share"
        val words = WindowKit.fits(tr, listOf("New" to Icons.PLUS, "" to Icons.REFRESH, shareLabel to Icons.SHARE), right - left - 8)
        fun label(text: String) = if (words) text else ""
        var fx = left
        fx += WindowKit.button(context, tr, zones, id, "new", fx, footerY, label("New"), Icons.PLUS, mouseX, mouseY) + 4
        WindowKit.button(context, tr, zones, id, "refresh", fx, footerY, "", Icons.REFRESH, mouseX, mouseY)
        val shareW = Widgets.buttonWidth(tr, label(shareLabel), Icons.SHARE)
        WindowKit.button(context, tr, zones, id, "share", right - shareW, footerY, label(shareLabel), Icons.SHARE, mouseX, mouseY, enabled = !busy)
    }

    /** The pasted code as it fits the field: a whole DLC1 code runs to thousands of characters, so its middle is left out. */
    private fun shown(
        tr: Font,
        width: Int,
    ): String {
        if (tr.width(pasteCode) <= width - FIELD_INSET) return pasteCode
        return pasteCode.take(SHOWN_HEAD) + "..." + pasteCode.takeLast(SHOWN_TAIL)
    }

    private fun drawCard(
        context: GuiGraphics,
        tr: Font,
        bounds: WindowBounds,
        mouseX: Int,
        mouseY: Int,
        shown: Card,
    ) {
        when (shown) {
            is Card.Preview -> {
                val preview = shown.pending.preview
                val apply = if (preview.hasRisk) Widgets.Style.DANGER else Widgets.Style.PRIMARY
                ShareCards.draw(
                    context, tr, zones, id, bounds, "Import as ${ChatText.shownName(shown.pending.profile)}?", null, preview.lines(colours = false),
                    listOf(ShareCards.Button("card_apply", "Apply", apply), ShareCards.Button("card_cancel", "Cancel", Widgets.Style.GHOST)),
                    mouseX, mouseY,
                ) { it.startsWith("Risky:") }
            }

            is Card.Share -> {
                val result = shown.result
                val code = result.code
                val close = ShareCards.Button("card_close", "Close", Widgets.Style.GHOST)
                val copyLong = ShareCards.Button("card_copy_long", "Copy long code", Widgets.Style.NORMAL)
                when {
                    code != null -> {
                        val takeDown =
                            if (result.canTakeDown) {
                                "Take it down with ${CommandManager.PREFIX}config unshare $code"
                            } else {
                                "This config was shared before, so this PC cannot take the code down."
                            }
                        ShareCards.draw(
                            context, tr, zones, id, bounds, "Shared: ${result.what}", code,
                            listOf("It is public: anyone with this code can load this config.", ConfigShare.EXPIRY, takeDown),
                            listOf(ShareCards.Button("card_copy", "Copy code", Widgets.Style.PRIMARY), copyLong, close), mouseX, mouseY,
                        )
                    }

                    // Too big to share at all: a long code that size would not import either.
                    result.longCode.length > ShareCloud.MAX_CODE_CHARS ->
                        ShareCards.draw(context, tr, zones, id, bounds, "Could not share", null, listOf(result.problem.orEmpty()), listOf(close), mouseX, mouseY)

                    else ->
                        ShareCards.draw(
                            context, tr, zones, id, bounds, "Could not share online", null,
                            listOf(result.problem.orEmpty(), "The long code works without the server."), listOf(copyLong, close), mouseX, mouseY,
                        )
                }
            }

            is Card.Problem ->
                ShareCards.draw(context, tr, zones, id, bounds, "Nothing changed", null, listOf(shown.line), listOf(ShareCards.Button("card_close", "Close", Widgets.Style.GHOST)), mouseX, mouseY) {
                    true
                }
        }
    }

    /** Reads the pasted code, or the clipboard's when nothing is pasted, and shows what it would do; nothing changes yet. */
    private fun importPasted() {
        val text = pasteCode
        pasteFocused = false
        importing = true
        val source = if (text.isBlank()) ImportSource.Clipboard(null) else ImportSource.pasted(text)
        ConfigShare.prepare(source) { result ->
            importing = false
            open(result.fold({ Card.Preview(it) }, { Card.Problem("Could not import: ${it.message}") }))
        }
    }

    private fun share() {
        sharing = true
        ConfigShare.share { result ->
            sharing = false
            CommandManager.chat(ConfigShare.shareLine(result))
            open(Card.Share(result))
        }
    }

    private fun applyPreview(pending: Pending) {
        ConfigShare
            .apply(pending)
            .onSuccess {
                open(null)
                CommandManager.chat("§5Imported§r ${it.modules} modules, ${it.settings} settings as §f${it.profile}§r. Your previous config is still saved as §f${it.previous}§r.")
                pasteCode = ""
                configList = ConfigManager.list()
                configName = ConfigManager.activeName()
            }.onFailure { open(Card.Problem("Could not import: ${it.message}")) }
    }

    private fun closeCard() {
        if (card is Card.Preview) ConfigShare.cancel()
        open(null)
    }

    private fun cardClicked(
        shown: Card,
        mouseX: Double,
        mouseY: Double,
    ) {
        when (zones.at(mouseX, mouseY)) {
            "card_apply" -> (shown as? Card.Preview)?.let { applyPreview(it.pending) }
            "card_cancel", "card_close" -> closeCard()
            "card_copy" -> (shown as? Card.Share)?.result?.code?.let { DelicateMod.mc.keyboardHandler.clipboard = it }
            "card_copy_long" -> (shown as? Card.Share)?.result?.let { DelicateMod.mc.keyboardHandler.clipboard = it.longCode }
        }
    }

    override fun mouseClicked(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        card?.let {
            cardClicked(it, mouseX, mouseY)
            return bounds.contains(mouseX, mouseY)
        }
        configNameFocused = zones.hit("input", mouseX, mouseY)
        newConfigFocused = zones.hit("new_input", mouseX, mouseY)
        pasteFocused = zones.hit("paste_input", mouseX, mouseY)

        when (zones.at(mouseX, mouseY)) {
            "load" -> ConfigManager.load(configName)

            "save" -> {
                ConfigManager.save(configName)
                configList = ConfigManager.list()
            }

            "new" -> {
                newConfigMode = true
                newConfigName = ""
                newConfigFocused = true
            }

            "refresh" -> configList = ConfigManager.list()

            // The whole config as a short code from the share server, and back: see ConfigShare.
            "share" -> if (!ShareCloud.busy) share()

            "import" -> if (!ShareCloud.busy) importPasted()

            "create" -> createConfig()

            "cancel" -> cancelNew()

            else -> {
                val row = listZones.firstOrNull { (_, z) -> HitZones.inside(z, mouseX, mouseY) }?.first
                if (row != null) {
                    val now = System.currentTimeMillis()
                    if (row == lastClicked && now - lastClickedAt < DOUBLE_CLICK_MS) ConfigManager.load(row)
                    lastClicked = row
                    lastClickedAt = now
                    configName = row
                }
            }
        }
        return bounds.contains(mouseX, mouseY)
    }

    private fun createConfig() {
        if (newConfigName.isBlank()) return
        if (!ConfigManager.save(newConfigName)) {
            CommandManager.chat("§c$newConfigName is one of Delicate's own files; pick another name")
            return
        }
        configName = newConfigName
        configList = ConfigManager.list()
        cancelNew()
    }

    private fun cancelNew() {
        newConfigMode = false
        newConfigName = ""
        newConfigFocused = false
    }

    override fun wantsTextInput(): Boolean = configNameFocused || newConfigFocused || pasteFocused

    override fun blur() {
        configNameFocused = false
        newConfigFocused = false
        pasteFocused = false
    }

    override fun charTyped(
        chr: Char?,
        modifiers: Int,
    ): Boolean {
        if (card != null || chr == null || chr.isISOControl()) return false
        when {
            configNameFocused -> {
                if (configName.length < MAX_NAME) configName += chr
                return true
            }

            newConfigFocused -> {
                if (newConfigName.length < MAX_NAME) newConfigName += chr
                return true
            }

            pasteFocused -> {
                if (pasteCode.length < MAX_CODE && !chr.isWhitespace()) pasteCode += chr
                return true
            }
        }
        return false
    }

    override fun keyPressed(
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean {
        // A card takes the keys: Escape closes it, and Enter never applies an import by accident.
        if (card != null) {
            if (keyCode == InputConstants.KEY_ESCAPE) {
                closeCard()
                return true
            }
            return false
        }
        when {
            configNameFocused -> {
                when (keyCode) {
                    InputConstants.KEY_BACKSPACE -> if (configName.isNotEmpty()) configName = configName.dropLast(1)
                    InputConstants.KEY_ESCAPE, InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> configNameFocused = false
                }
                return true
            }

            newConfigFocused -> {
                when (keyCode) {
                    InputConstants.KEY_BACKSPACE -> if (newConfigName.isNotEmpty()) newConfigName = newConfigName.dropLast(1)
                    InputConstants.KEY_ESCAPE -> cancelNew()
                    InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> createConfig()
                }
                return true
            }

            pasteFocused -> {
                when {
                    keyCode == InputConstants.KEY_V && controlDown() ->
                        pasteCode = DelicateMod.mc.keyboardHandler.clipboard.filterNot { it.isWhitespace() }.take(MAX_CODE)

                    // A whole code is one long word: Backspace takes it all, as there is no cursor to edit it with.
                    keyCode == InputConstants.KEY_BACKSPACE -> pasteCode = if (pasteCode.length > MAX_TYPED) "" else pasteCode.dropLast(1)

                    keyCode == InputConstants.KEY_ESCAPE -> pasteFocused = false

                    keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER -> if (!ShareCloud.busy) importPasted()
                }
                return true
            }
        }
        return false
    }

    private fun controlDown(): Boolean = InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_LCONTROL) || InputConstants.isKeyDown(net.minecraft.client.Minecraft.getInstance().window, InputConstants.KEY_RCONTROL)

    override fun mouseScrolled(
        bounds: WindowBounds,
        mouseX: Double,
        mouseY: Double,
        horizontal: Double,
        vertical: Double,
    ): Boolean {
        if (card != null) return bounds.contains(mouseX, mouseY) && ShareCards.scroll(id, -vertical.toInt())
        if (!zones.hit("list_area", mouseX, mouseY)) return false
        configListScroll = (configListScroll - vertical.toInt()).coerceAtLeast(0)
        return true
    }

    private companion object {
        const val ROW = 18
        const val MAX_NAME = 48
        const val DOUBLE_CLICK_MS = 350L

        /** A whole DLC1 code is held whole, up to the one size limit; the field shows its ends. */
        const val MAX_CODE = ShareCloud.MAX_CODE_CHARS

        /** Longer than any short code typed by hand: a pasted whole code. */
        const val MAX_TYPED = 16
        const val SHOWN_HEAD = 14
        const val SHOWN_TAIL = 8
        const val FIELD_INSET = 12
    }
}
