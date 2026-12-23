package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.command.CommandLine
import dev.delicate.command.CommandManager
import dev.delicate.gui.font.drawFontText
import dev.delicate.gui.font.fontWidth
import dev.delicate.gui.kit.Ui
import dev.delicate.gui.kit.Widgets
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Search
import dev.delicate.module.modules.render.XRay
import dev.delicate.render.Render2D
import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.core.registries.BuiltInRegistries
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(ChatScreen::class)
abstract class MixinChatScreen {
    @Shadow
    protected open lateinit var input: EditBox

    private var suggestions: List<String> = emptyList()
    private var selectedIndex: Int = 0
    private var completingCommand: Boolean = true

    /** What has been typed of the word being completed, which every suggestion starts with. */
    private var typed: String = ""

    /** Where in the chat box the word being completed starts; Tab replaces from there. */
    private var replaceFrom: Int = 0

    /** The first suggestion shown, when there are more than fit. */
    private var firstShown: Int = 0

    private companion object {
        /** Suggestions shown at once; the list scrolls with the selection past this. */
        private const val MAX_ROWS = 8
        private const val ROW_H = 11
        private const val PAD = 3
    }

    @Inject(method = ["onEdited"], at = [At("HEAD")])
    private fun onTextUpdate(
        text: String,
        ci: CallbackInfo,
    ) {
        firstShown = 0
        if (!text.startsWith(CommandManager.PREFIX)) {
            suggestions = emptyList()
            return
        }
        val completion = CommandManager.complete(text.drop(CommandManager.PREFIX.length))
        suggestions = completion.options
        typed = completion.typed
        completingCommand = completion.naming
        replaceFrom = CommandManager.PREFIX.length + completion.start
        selectedIndex = 0
    }

    @Inject(method = ["keyPressed"], at = [At("HEAD")], cancellable = true)
    private fun onKeyPressed(
        key: KeyEvent,
        ci: CallbackInfoReturnable<Boolean>,
    ) {
        if (suggestions.isEmpty()) return
        when (key.input()) {
            InputConstants.KEY_TAB -> {
                val completed = CommandLine.quote(suggestions[selectedIndex])
                input.setValue(input.value.take(replaceFrom) + completed + " ")
                input.moveCursorToEnd(false)
                ci.returnValue = true
                ci.cancel()
            }

            InputConstants.KEY_UP -> {
                if (selectedIndex > 0) selectedIndex--
                ci.returnValue = true
                ci.cancel()
            }

            InputConstants.KEY_DOWN -> {
                if (selectedIndex < suggestions.size - 1) selectedIndex++
                ci.returnValue = true
                ci.cancel()
            }
        }
    }

    /** The bar chat is typed into, as a rounded field. */
    @WrapOperation(
        method = ["extractRenderState"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 0)],
    )
    private fun delicateChatField(
        context: GuiGraphicsExtractor,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        color: Int,
        original: Operation<Void>,
    ) {
        WidgetSkin.drawChatField(context, x1, y1, x2, y2)
    }

    @Inject(method = ["extractRenderState"], at = [At("TAIL")])
    private fun onRender(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        delta: Float,
        ci: CallbackInfo,
    ) {
        if (suggestions.isEmpty()) return

        val tr = Minecraft.getInstance().font
        val prefix = if (completingCommand) CommandManager.PREFIX else ""
        val shown = minOf(suggestions.size, MAX_ROWS)
        selectedIndex = selectedIndex.coerceIn(0, suggestions.size - 1)
        // Keep the selection in view as it moves past either end.
        if (selectedIndex < firstShown) firstShown = selectedIndex
        if (selectedIndex >= firstShown + shown) firstShown = selectedIndex - shown + 1
        firstShown = firstShown.coerceIn(0, suggestions.size - shown)

        val hint = "Tab"
        val hintW = Widgets.chipWidth(tr, hint)
        val textW = suggestions.maxOf { tr.fontWidth(prefix + it) }
        val scrollW = if (suggestions.size > shown) 4 else 0
        val boxW = PAD * 2 + 3 + textW + 8 + hintW + scrollW
        val screenH = Minecraft.getInstance().window.guiScaledHeight
        val boxH = shown * ROW_H + PAD * 2
        val x = 2
        val bottom = screenH - 16
        val top = bottom - boxH

        // Above the chat lines drawn before it, not under them.
        context.nextStratum()
        WidgetSkin.card(context, x.toFloat(), top.toFloat(), (x + boxW).toFloat(), bottom.toFloat())

        for (row in 0 until shown) {
            val i = firstShown + row
            val name = suggestions[i]
            val rowY = top + PAD + row * ROW_H
            val selected = i == selectedIndex
            val textY = rowY + (ROW_H - tr.lineHeight) / 2 + 1
            if (selected) {
                Render2D.fillRounded(
                    context,
                    (x + PAD).toFloat(),
                    rowY.toFloat(),
                    (x + boxW - PAD - scrollW).toFloat(),
                    (rowY + ROW_H).toFloat(),
                    Ui.controlRadius,
                    Ui.accentSoft,
                )
                Widgets.chip(context, tr, x + boxW - PAD - scrollW - hintW - 2, rowY + 1, ROW_H - 2, hint, Ui.textSecondary)
            }
            // What was typed in the accent, the rest of the word after it.
            val matched = (prefix + name.take(typed.length))
            val rest = name.drop(typed.length)
            var tx = x + PAD + 3
            context.drawFontText(tr, matched, tx, textY, if (selected) Ui.accentHover else Ui.accent, false)
            tx += tr.fontWidth(matched)
            context.drawFontText(tr, rest, tx, textY, if (selected) Ui.textPrimary else Ui.textSecondary, false)
        }
        if (scrollW > 0) {
            Widgets.scrollbar(
                context,
                (x + boxW - PAD - 2).toFloat(),
                (top + PAD).toFloat(),
                (bottom - PAD).toFloat(),
                suggestions.size.toFloat(),
                shown.toFloat(),
                firstShown.toFloat(),
                1f,
            )
        }
    }
}
