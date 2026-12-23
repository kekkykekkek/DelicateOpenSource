package dev.delicate.module.modules.client

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.alias
import dev.delicate.util.rotation.RotationManager

/** Shared rotation settings. Applied while enabled; disabling restores the (Grim-safe) defaults. */
class Rotations :
    Module(
        name = "Rotations",
        description = "Shared rotation behaviour: move fix, smoothing and GCD",
        category = Category.CLIENT,
        bindable = false,
    ) {
    val moveFix =
        enum(
            "Move Fix",
            listOf("Silent", "Strict", "Off"),
            0,
            "How movement is squared with a silent aim. Grim simulates your reported keys under " +
                "the aimed yaw, so Off flags whenever you move while aiming. Silent keeps you " +
                "steering by the camera (within 22.5 degrees); Strict steers by the aim",
        ).alias("MoveFix")

    val quantize =
        bool(
            "GCD",
            "Snap every rotation step to your mouse sensitivity's real resolution, as a mouse would",
            true,
        )

    val smoothing =
        float("Smoothing", "Share of the remaining turn dropped each tick. Higher eases out longer", 0.55f, 0f, 0.9f)

    val acceleration =
        float("Acceleration", "How fast a turn may speed up from a standstill", 0.3f, 0.05f, 1f)

    val restoreSpeed =
        float("Restore Speed", "Degrees per tick when handing the view back", 45f, 5f, 180f)

    val showRotation =
        bool(
            "Show Rotation",
            "In third person, draw your head where the server has it while a silent aim is on, " +
                "which is what other players see. Your camera stays yours",
            true,
        )

    override fun onEnable() {
        apply()
        onEvent<PreTickEvent> { apply() }
    }

    override fun onDisable() = RotationManager.restoreDefaults()

    private fun apply() {
        RotationManager.moveFix =
            when (moveFix.current) {
                "Strict" -> RotationManager.MoveFix.STRICT
                "Off" -> RotationManager.MoveFix.OFF
                else -> RotationManager.MoveFix.SILENT
            }
        RotationManager.quantize = quantize.value
        RotationManager.smoothing = smoothing.value
        RotationManager.acceleration = acceleration.value
        RotationManager.restoreSpeed = restoreSpeed.value
        RotationManager.showRotation = showRotation.value
    }
}
