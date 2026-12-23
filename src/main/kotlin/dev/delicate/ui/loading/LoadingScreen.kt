package dev.delicate.ui.loading

import com.mojang.blaze3d.platform.NativeImage
import dev.delicate.config.GlobalSettings
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.GuiPipeline
import net.minecraft.client.renderer.texture.MipmapStrategy
import net.minecraft.client.renderer.texture.TextureContents
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.client.renderer.texture.TextureProvider
import net.minecraft.client.renderer.texture.TextureProvider2d
import net.minecraft.client.renderer.texture.TextureResources
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.resources.ResourceManager
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Delicate's loading screen: the client's background, the crystal D and a thin progress line, which fade into the main
 * menu's intro.
 */
object LoadingScreen {
    val MARK: Identifier = Identifier.fromNamespaceAndPath("delicate", "loading/mark")

    /** The mod icon: the crystal D with its sparkle, 256 pixels square. */
    private const val MARK_PATH = "/assets/logo.png"
    private const val MARK_PX = 256

    /** The mark's height as a share of the screen's shorter side, at most this many GUI units. */
    private const val MARK_SHARE = 0.22f
    private const val MARK_MAX = 64

    fun registerTextures(textures: TextureManager) {
        textures.registerProvider(MARK, MarkProvider)
    }

    /** The colour behind everything: the client's background, opaque. */
    fun background(): Int {
        val c = GlobalSettings.backgroundColor
        return c.argb(255)
    }

    /** The mark, centred a little above the middle; [color] carries vanilla's fade in its alpha. */
    fun drawMark(
        context: GuiGraphicsExtractor,
        color: Int,
    ) {
        val size = markSize(context)
        val x = (context.guiWidth() - size) / 2
        val y = markTop(context)
        context.blit(GuiPipeline.TEXTURED, MARK, x, y, 0f, 0f, size, size, MARK_PX, MARK_PX, MARK_PX, MARK_PX, color or 0xFFFFFF)
    }

    /** The progress line under the mark: a faint track with the accent filling it. */
    fun drawProgress(
        context: GuiGraphicsExtractor,
        progress: Float,
        fade: Float,
    ) {
        if (fade <= 0.004f) return
        val size = markSize(context)
        val w = (size * 1.5f).roundToInt().coerceAtLeast(40)
        val x0 = (context.guiWidth() - w) / 2
        val y0 = markTop(context) + size + 14
        val alpha = (fade * 255f).roundToInt().coerceIn(0, 255)
        context.fill(x0, y0, x0 + w, y0 + 1, (alpha * 0x1C / 255 shl 24) or 0xFFFFFF)
        val filled = (w * progress.coerceIn(0f, 1f)).roundToInt()
        if (filled > 0) {
            val a = GlobalSettings.accentColor
            context.fill(x0, y0, x0 + filled, y0 + 1, a.argb(alpha))
        }
    }

    private fun markSize(context: GuiGraphicsExtractor): Int = (minOf(context.guiWidth(), context.guiHeight()) * MARK_SHARE).roundToInt().coerceIn(24, MARK_MAX)

    private fun markTop(context: GuiGraphicsExtractor): Int = (context.guiHeight() - markSize(context)) / 2 - 8

    /** Read from the jar rather than the resource manager, which is what is still loading. */
    private object MarkProvider : TextureProvider<TextureContents, TextureResources> by TextureProvider2d.INSTANCE {
        @Throws(IOException::class)
        override fun prepareState(
            resourceManager: ResourceManager,
            identifier: Identifier,
        ): TextureContents {
            val stream = LoadingScreen::class.java.getResourceAsStream(MARK_PATH) ?: throw IOException("Missing $MARK_PATH")
            return stream.use { TextureContents(NativeImage.read(it), TextureMetadataSection(true, true, MipmapStrategy.MEAN, 0f)) }
        }
    }
}
