package com.example.nopush

import dev.delicate.plugin.api.ExplosionPacket
import dev.delicate.plugin.api.ModuleCategory
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext
import dev.delicate.plugin.api.PluginModule
import dev.delicate.plugin.api.PushPacket
import dev.delicate.plugin.api.VelocityPacket

class NoPushPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        val module = NoPush(ctx)
        ctx.modules.register(module)
        ctx.events.onPacketIn { packet ->
            if (!module.enabled) return@onPacketIn
            val me = ctx.world.player() ?: return@onPacketIn
            when (packet) {
                is VelocityPacket -> if (packet.entityId == me.id) packet.cancel().also { module.blocked++ }
                is ExplosionPacket -> if (module.explosions.value) packet.cancel().also { module.blocked++ }
                is PushPacket -> if (packet.entityId == me.id && module.explosions.value) packet.cancel().also { module.blocked++ }
                else -> {}
            }
        }
    }
}

class NoPush(
    ctx: PluginContext,
) : PluginModule(ctx, "No Push", "Drops knockback packets aimed at you", ModuleCategory.MOVEMENT) {
    val explosions = bool("Explosions", "Also drop explosion packets", true)
    var blocked = 0

    override fun onTick() {
        info = "$blocked"
    }
}
