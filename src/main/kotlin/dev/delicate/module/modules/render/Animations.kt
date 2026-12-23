package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import net.minecraft.client.renderer.entity.state.EndCrystalRenderState
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.HumanoidRenderState
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player

/**
 * How end crystals and players move on screen. Only the render state is edited, so the entities themselves are
 * unaffected.
 */
class Animations :
    Module(
        name = "Animations",
        description = "Changes how end crystals spin and how players walk, crouch and size up on screen",
        category = Category.RENDER,
    ) {
    private val page = pages(PAGE_CRYSTALS, PAGE_PLAYERS)

    private val crystalSpeed =
        float("Crystal Speed", "How fast end crystals spin and bob; 0 holds them still", 1f, 0f, 4f).on(page, PAGE_CRYSTALS)
    private val crystalScale = float("Crystal Scale", "Size end crystals are drawn at", 1f, 0.3f, 2f).on(page, PAGE_CRYSTALS)

    private val players = bool("Players", "Change how players are drawn", false).on(page, PAGE_PLAYERS)
    private val self = bool("Self", "Your own model too, in third person", false).on(page, PAGE_PLAYERS) { players.value }
    private val still =
        bool("Still Limbs", "Arms and legs stay put while players walk", false).on(page, PAGE_PLAYERS) { players.value }
    private val crouch = bool("Crouch", "Draw every player crouching", false).on(page, PAGE_PLAYERS) { players.value }
    private val playerScale =
        float("Player Scale", "Size players are drawn at", 1f, 0.5f, 1.5f).on(page, PAGE_PLAYERS) { players.value }

    /** Called by `MixinEntityRenderer` once vanilla has filled [state] for [entity]. */
    fun decorate(
        entity: Entity,
        state: EntityRenderState,
    ) {
        if (!enabled) return

        if (state is EndCrystalRenderState) {
            // Spin and bob both run off the crystal's age.
            state.ageInTicks *= crystalSpeed.value
            return
        }

        if (!players.value || entity !is Player) return
        if (entity === mc.player && !self.value) return

        if (state is LivingEntityRenderState) {
            if (still.value) {
                state.walkAnimationPos = 0f
                state.walkAnimationSpeed = 0f
            }
            state.scale *= playerScale.value
        }
        if (crouch.value && state is HumanoidRenderState) state.isCrouching = true
    }

    /** The size to draw an end crystal at, or null to leave it alone. Beams to the dragon keep their length. */
    fun crystalScaleFor(state: EndCrystalRenderState): Float? {
        if (!enabled || crystalScale.value == 1f || state.beamOffset != null) return null
        return crystalScale.value
    }

    private companion object {
        const val PAGE_CRYSTALS = "Crystals"
        const val PAGE_PLAYERS = "Players"
    }
}
