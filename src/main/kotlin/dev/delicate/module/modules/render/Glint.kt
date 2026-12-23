package dev.delicate.module.modules.render

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import dev.delicate.DelicateMod
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.renderer.feature.ItemFeatureRenderer
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import kotlin.math.max
import kotlin.math.roundToInt

/** Recolours the enchantment glint. */
class Glint :
    Module(
        name = "Glint",
        description = "Recolours the enchantment glint on items and armour",
        category = Category.RENDER,
    ) {
    private val itemColor = color("Color", "Glint colour on items", ModColor(119, 68, 255, 255))
    private val separateArmor = bool("Armor Color", "Give worn armour its own glint colour", false)
    private val armorColor = color("Armor", "Glint colour on worn armour", ModColor(255, 70, 200, 255)).visibleWhen { separateArmor.value }
    private val strength = float("Strength", "How bright the glint is, as a multiple of vanilla's", 1f, 0.2f, 2.5f)

    private var itemSource: NativeImage? = null
    private var armorSource: NativeImage? = null

    /** What the registered copies were painted from; a change repaints them. */
    private var paintedItem = 0
    private var paintedArmor = 0
    private var paintedStrength = Float.NaN

    override fun onEnable() {
        paintedStrength = Float.NaN
        onEvent<ClientTickEvent> {
            if (mc.gui.overlay() != null) return@onEvent
            if (itemSource == null && armorSource == null) {
                itemSource = readSource(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM)
                armorSource = readSource(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR)
                paintedStrength = Float.NaN
            }
            repaintIfChanged()
        }
    }

    override fun onDisable() {
        val textures = mc.textureManager
        // Vanilla's lookup finds nothing under the name and loads the real one again.
        if (itemSource != null) textures.release(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM)
        if (armorSource != null) textures.release(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR)
        itemSource?.close()
        armorSource?.close()
        itemSource = null
        armorSource = null
    }

    private fun repaintIfChanged() {
        val item = itemColor.value.argb
        val armor = if (separateArmor.value) armorColor.value.argb else item
        val gain = strength.value
        if (item == paintedItem && armor == paintedArmor && gain == paintedStrength) return
        paintedItem = item
        paintedArmor = armor
        paintedStrength = gain

        itemSource?.let { paint(ItemFeatureRenderer.ENCHANTED_GLINT_ITEM, it, item, gain) }
        armorSource?.let { paint(ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR, it, armor, gain) }
    }

    private fun readSource(id: Identifier): NativeImage? {
        // Release first, so a copy left registered by an earlier session is not what gets read.
        mc.textureManager.release(id)
        return runCatching { mc.resourceManager.open(id).use { NativeImage.read(it) } }
            .onFailure { DelicateMod.logger.warn("[Glint] Could not read $id", it) }
            .getOrNull()
    }

    /** Registers [source] painted in [argb] under [id], in place of whatever is there. */
    private fun paint(
        id: Identifier,
        source: NativeImage,
        argb: Int,
        gain: Float,
    ) {
        val r = (argb shr 16 and 0xFF) / 255f
        val g = (argb shr 8 and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val painted = NativeImage(source.width, source.height, false)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val pixel = source.getPixel(x, y)
                // The glint's shape is its brightness; its purple is only vanilla's choice of colour.
                val light = max(pixel shr 16 and 0xFF, max(pixel shr 8 and 0xFF, pixel and 0xFF)) * gain
                val alpha = pixel ushr 24
                painted.setPixel(x, y, (alpha shl 24) or (channel(light * r) shl 16) or (channel(light * g) shl 8) or channel(light * b))
            }
        }
        mc.textureManager.register(id, GlintTexture(id.path, painted))
    }

    private fun channel(value: Float): Int = value.roundToInt().coerceIn(0, 255)

    /** Vanilla's glint is drawn blurred ("blur": true in its metadata); a dynamic texture is not by default. */
    private class GlintTexture(
        label: String,
        image: NativeImage,
    ) : DynamicTexture({ "delicate glint $label" }, image) {
        init {
            sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR)
        }
    }
}
