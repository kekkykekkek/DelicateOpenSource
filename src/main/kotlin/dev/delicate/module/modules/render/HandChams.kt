package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.effect.ShaderLook
import dev.delicate.render.effect.SilhouetteRenderer
import dev.delicate.render.effect.SilhouetteStyle
import dev.delicate.util.input.Keys

class HandChams :
    Module(
        name = "HandChams",
        description = "Shader glow, outline and tint over your first-person hands and held items",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_LOOK, PAGE_COLORS)

    val color = color("Color", default = ModColor(190, 150, 255, 255)).on(page, PAGE_COLORS)
    val shaderLook =
        ShaderLook(
            this,
            page,
            PAGE_LOOK,
            PAGE_COLORS,
            defaults = ShaderLook.Defaults(fillOpacity = 70, glowRadius = 10f, glowStrength = 0.7f, innerRadius = 6f, innerStrength = 0.5f),
        )

    private val style = SilhouetteStyle()

    fun maskColor(): Int? {
        if (!enabled || !SilhouetteRenderer.available) return null
        return (0xFF shl 24) or (color.value.rgb)
    }

    fun composite() {
        val mask = EntityMask.takeHand() ?: return
        if (!enabled) return
        shaderLook.applyTo(style)
        style.visibleOnly = false
        SilhouetteRenderer.composite(style, mask)
    }

    private companion object {
        const val PAGE_LOOK = "Look"
        const val PAGE_COLORS = "Colors"
    }
}
