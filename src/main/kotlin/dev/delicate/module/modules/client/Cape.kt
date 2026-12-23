package dev.delicate.module.modules.client

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.CapeTextures
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Avatar
import net.minecraft.world.entity.player.PlayerSkin

/** Wears a cape read from a PNG on disk. */
class Cape :
    Module(
        name = "Cape",
        description = "Wears a custom cape from a PNG in config/delicate/capes",
        category = Category.CLIENT,
        bindable = false,
    ) {
    val file = enum("Cape", CapeTextures.names(), 0, "Which PNG in config/delicate/capes to wear")
    val applyTo = enum("Apply To", listOf("Self", "Everyone"), 0, "Who is given the cape")
    val replaceReal = bool("Replace Real", "Override a cape the player already has", true)
    val elytra = bool("Elytra", "Use the same texture for the elytra", false)

    override fun onEnable() {
        refresh()

        val names = file.values
        if (names.size == 1 && names[0] == CapeTextures.NONE) {
            mc.player?.displayClientMessage(
                Component.literal("Cape: drop a 64x32 cape PNG in ${CapeTextures.folder().path}, then toggle this back on"),
                false,
            )
        }
    }

    /** Re-reads the folder and drops every uploaded texture. */
    private fun refresh() {
        CapeTextures.invalidate()
        file.replaceValues(CapeTextures.names())
    }

    /** Called from the render-state extraction for every avatar drawn, once per frame. */
    fun apply(
        entity: Avatar,
        state: AvatarRenderState,
    ) {
        if (!appliesTo(entity)) return

        val skin = state.skin
        if (!replaceReal.value && skin.cape() != null) return

        val texture = CapeTextures.asset(file.current) ?: return

        state.skin =
            PlayerSkin(
                skin.body(),
                texture,
                if (elytra.value) texture else skin.elytra(),
                skin.model(),
                skin.secure(),
            )

        state.showCape = true
    }

    private fun appliesTo(entity: Avatar): Boolean {
        if (applyTo.current == "Everyone") return true
        val self = mc.player ?: return false
        return entity.uuid == self.uuid
    }
}
