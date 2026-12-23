package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.input.Keys

class AspectRatio :
    Module(
        name = "AspectRatio",
        description = "Projects the world at a different aspect ratio than the window, as stretched resolutions do",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val preset = enum("Preset", PRESET_NAMES, 0, "A common ratio, or Custom to pick your own with the slider")
    val ratio = float("Ratio", "Width over height, 1.78 being 16:9", 1.78f, 0.5f, 4f).visibleWhen { preset.value == CUSTOM }

    fun apply(vanilla: Float): Float {
        if (!enabled) return vanilla
        val chosen = if (preset.value == CUSTOM) ratio.value else PRESET_RATIOS[preset.value]
        return if (chosen > 0f) chosen else vanilla
    }

    private companion object {
        val PRESET_NAMES = listOf("Custom", "4:3", "5:4", "1:1", "16:10", "16:9", "21:9", "32:9")
        val PRESET_RATIOS = floatArrayOf(0f, 4f / 3f, 5f / 4f, 1f, 16f / 10f, 16f / 9f, 21f / 9f, 32f / 9f)
        const val CUSTOM = 0
    }
}
