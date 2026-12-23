package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen

/** Lets the third-person camera sit inside blocks, and at a distance of your choosing. */
class ViewClip :
    Module(
        name = "ViewClip",
        description = "Third-person camera passes through blocks, at any distance",
        category = Category.RENDER,
    ) {
    private val clip = bool("Clip", "Let the camera pass through blocks instead of stopping at them", true)
    private val distance = float("Distance", "How far behind you the third-person camera sits", 4f, 1f, 20f)
    private val scroll = bool("Scroll", "In third person, the mouse wheel moves the camera in and out instead of changing slot", true)
    private val scrollKey =
        keybind("Scroll Key", "Hold to scroll the camera; unbound, the wheel always does it in third person").visibleWhen { scroll.value }

    /** The distance vanilla starts its pull-in ray-cast from. */
    fun startDistance(vanilla: Float): Float = if (enabled) distance.value else vanilla

    /** Takes a wheel step in third person. Returns true when it was used, so the hotbar keeps its slot. */
    fun onScroll(amount: Double): Boolean {
        if (!enabled || !scroll.value || amount == 0.0 || mc.gui.screen() != null) return false
        if (mc.options.cameraType.isFirstPerson) return false
        if (scrollKey.isBound && !scrollKey.isDown()) return false
        distance.value = (distance.value - amount.toFloat() * SCROLL_STEP).coerceIn(distance.min, distance.max)
        return true
    }

    /** What the camera ends up at once vanilla has done its collision pass. */
    fun finalDistance(collided: Float): Float = if (enabled && clip.value) distance.value else collided

    private companion object {
        const val SCROLL_STEP = 0.5f
    }
}
