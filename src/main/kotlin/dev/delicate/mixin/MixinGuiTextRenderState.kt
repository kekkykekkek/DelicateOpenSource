package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.DelicateMod
import dev.delicate.gui.font.SharpFonts
import net.minecraft.client.gui.Font
import net.minecraft.client.renderer.state.gui.GuiTextRenderState
import net.minecraft.util.FormattedCharSequence
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import kotlin.math.roundToInt

/** Text drawn bigger or smaller than the GUI is laid out from a copy of its font made at that size; see [SharpFonts.forPose]. */
@Mixin(GuiTextRenderState::class)
abstract class MixinGuiTextRenderState {
    @WrapOperation(
        method = ["ensurePrepared"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/Font;prepareText(Lnet/minecraft/util/FormattedCharSequence;FFIZZI)Lnet/minecraft/client/gui/Font\$PreparedText;",
            ),
        ],
    )
    private fun delicateSharpScaledText(
        font: Font,
        text: FormattedCharSequence,
        x: Float,
        y: Float,
        color: Int,
        dropShadow: Boolean,
        includeEmpty: Boolean,
        backgroundColor: Int,
        original: Operation<Font.PreparedText>,
    ): Font.PreparedText {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val pose = ((this as Any) as GuiTextRenderState).pose
        var px = x
        var py = y
        if (pose.m01() == 0f && pose.m10() == 0f && pose.m00() > 0f && pose.m11() > 0f) {
            val gui = DelicateMod.mc.window.guiScale.coerceAtLeast(1).toFloat()
            px = delicateOnPixel(x, pose.m00(), pose.m20(), gui)
            py = delicateOnPixel(y, pose.m11(), pose.m21(), gui)
        }
        return original.call(font, SharpFonts.forPose(pose, text), px, py, color, dropShadow, includeEmpty, backgroundColor)
    }

    private fun delicateOnPixel(
        v: Float,
        scale: Float,
        offset: Float,
        gui: Float,
    ): Float {
        val screen = (scale * v + offset) * gui
        return v + (screen.roundToInt() - screen) / (scale * gui)
    }
}
