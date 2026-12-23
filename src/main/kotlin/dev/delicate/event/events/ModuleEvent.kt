package dev.delicate.event.events

import dev.delicate.module.Module

/** [module] was switched on or off, after its own onEnable or onDisable ran. */
class ModuleToggleEvent(
    val module: Module,
    val enabled: Boolean,
)
