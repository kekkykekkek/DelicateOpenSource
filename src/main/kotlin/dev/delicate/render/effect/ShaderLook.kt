package dev.delicate.render.effect

import dev.delicate.module.Module
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.on

/** The shader silhouette's settings, the same in every module that draws one: fill, outline, glow, inner glow and colour animation. */
class ShaderLook(
    module: Module,
    private val page: EnumSetting,
    section: String,
    /** Page section for Color Mode, Secondary, Speed and Glint Color, when the module keeps colours apart. */
    colorSection: String = section,
    /** Put before every setting's name, for a second look in the same module. */
    prefix: String = "",
    defaults: Defaults = Defaults(),
    /** What the blend colour is saved as; ESP named it "Secondary Color". */
    secondaryName: String = "Secondary",
    /** Whether the group shows at all, as when the module is in another render mode. */
    private val shown: () -> Boolean = { true },
) {
    /** The starting values that differ from module to module. */
    class Defaults(
        val fillOpacity: Int = 50,
        val glowRadius: Float = 8f,
        val glowStrength: Float = 0.6f,
        val innerGlow: Boolean = true,
        val innerRadius: Float = 5f,
        val innerStrength: Float = 0.45f,
        val secondary: ModColor = ModColor(85, 200, 255, 255),
    )

    private val settings = module.settings

    val fill = add(EnumSetting("${prefix}Fill", "What covers the inside; Glint is the enchantment shimmer", FILLS, FILL_FLAT), section)
    val fillOpacity =
        add(IntSetting("${prefix}Fill Opacity", "How strongly the inside is tinted", defaults.fillOpacity, 0, 255), section) { fill.value != FILL_NONE }
    val outline = add(BooleanSetting("${prefix}Outline", "A crisp line around the edge", true), section)
    val outlineWidth = add(FloatSetting("${prefix}Outline Width", "Width of the line, in pixels", 1.5f, 0.5f, 8f), section) { outline.value }
    val outlineOpacity = add(IntSetting("${prefix}Outline Opacity", "Opacity of the line", 255, 20, 255), section) { outline.value }
    val glow = add(BooleanSetting("${prefix}Glow", "A soft glow spreading out from the edge", true), section)
    val glowRadius =
        add(FloatSetting("${prefix}Glow Radius", "How far the glow reaches, in pixels", defaults.glowRadius, 1f, MAX_RADIUS), section) { glow.value }
    val glowStrength = add(FloatSetting("${prefix}Glow Strength", "How bright the glow is", defaults.glowStrength, 0.05f, 2f), section) { glow.value }
    val bloom = add(BooleanSetting("${prefix}Bloom", "A wide, soft halo beyond the glow, for a glowier look", false), section)
    val bloomRadius =
        add(FloatSetting("${prefix}Bloom Radius", "How far the bloom spreads, in pixels", 24f, 4f, MAX_BLOOM_RADIUS), section) { bloom.value }
    val bloomStrength =
        add(FloatSetting("${prefix}Bloom Strength", "How bright the bloom is", 0.5f, 0.05f, 2f), section) { bloom.value }
    val innerGlow = add(BooleanSetting("${prefix}Inner Glow", "Glow running inward from the edge too", defaults.innerGlow), section)
    val innerRadius =
        add(FloatSetting("${prefix}Inner Radius", "How far the inner glow reaches, in pixels", defaults.innerRadius, 1f, MAX_RADIUS), section) {
            innerGlow.value
        }
    val innerStrength =
        add(FloatSetting("${prefix}Inner Strength", "How bright the inner glow is", defaults.innerStrength, 0.05f, 2f), section) { innerGlow.value }
    val colorMode =
        add(EnumSetting("${prefix}Color Mode", "Static, rainbow, or a wave or pulse into the secondary colour", COLOR_MODES, 0), colorSection)
    val secondary =
        add(ColorSetting("$prefix$secondaryName", "Colour the wave and pulse modes blend into", defaults.secondary), colorSection) {
            colorMode.value >= COLOR_WAVE
        }
    val speed =
        add(FloatSetting("${prefix}Speed", "Animation speed", 1f, 0.1f, 5f), colorSection) {
            colorMode.value != 0 || fill.value >= FILL_GRADIENT
        }
    val glint =
        add(ColorSetting("${prefix}Glint Color", "Colour of the shimmer; its alpha sets how bright", ModColor(170, 90, 255, 255)), colorSection) {
            fill.value == FILL_GLINT
        }

    /** Copies these settings into [style]; whether it draws through walls stays the caller's. */
    fun applyTo(style: SilhouetteStyle) {
        style.fill = SilhouetteStyle.Fill.entries[fill.value]
        style.fillAlpha = fillOpacity.value / 255f
        style.outlineWidth = if (outline.value) outlineWidth.value else 0f
        style.outlineAlpha = outlineOpacity.value / 255f
        style.glowRadius = if (glow.value) glowRadius.value else 0f
        style.glowStrength = glowStrength.value
        style.bloomRadius = if (bloom.value) bloomRadius.value else 0f
        style.bloomStrength = bloomStrength.value
        style.innerRadius = if (innerGlow.value) innerRadius.value else 0f
        style.innerStrength = innerStrength.value
        style.colorMode = SilhouetteStyle.ColorMode.entries[colorMode.value]
        style.secondary = secondary.value
        style.speed = speed.value
        style.glint = glint.value
    }

    private fun <S : Setting<*>> add(
        setting: S,
        section: String,
        extra: () -> Boolean = { true },
    ): S {
        settings.add(setting)
        return setting.on(page, section) { shown() && extra() }
    }

    private companion object {
        val FILLS = SilhouetteStyle.Fill.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }.toTypedArray()
        val FILL_NONE = SilhouetteStyle.Fill.NONE.ordinal
        val FILL_FLAT = SilhouetteStyle.Fill.FLAT.ordinal
        val FILL_GRADIENT = SilhouetteStyle.Fill.GRADIENT.ordinal
        val FILL_GLINT = SilhouetteStyle.Fill.GLINT.ordinal

        val COLOR_MODES = SilhouetteStyle.ColorMode.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }.toTypedArray()
        val COLOR_WAVE = SilhouetteStyle.ColorMode.WAVE.ordinal

        val MAX_RADIUS = SilhouetteRenderer.MAX_RADIUS.toFloat()
        val MAX_BLOOM_RADIUS = SilhouetteRenderer.MAX_BLOOM_RADIUS.toFloat()
    }
}
