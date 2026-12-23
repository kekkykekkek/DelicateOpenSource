package dev.delicate.module.modules.combat

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.mixin.accessor.MinecraftClientAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.input.Keys
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.HitResult
import kotlin.random.Random

/** Clicks for you while the button is held. */
class AutoClicker :
    Module(
        name = "AutoClicker",
        description = "Holds down a click at a chosen rate",
        category = Category.GHOST,
        key = Keys.UNKNOWN,
    ) {
    private val mode =
        enum("Mode", listOf("Attack", "Use", "Both"), 0, "Which button to repeat")

    private val minCps = int("Min CPS", "Slowest clicks per second", 8, 1, 20)
    private val maxCps = int("Max CPS", "Fastest clicks per second", 12, 1, 20)

    private val whileHeld =
        bool("While Held", "Only click while you are holding the button yourself", true)

    private val skipBlocks =
        bool("Skip Blocks", "Leave mining alone: repeated clicks restart the break", true)
            .visibleWhen { mode.value != 1 }

    private val requireTarget =
        bool("Require Target", "Only click when the crosshair is on something", false)

    private val attackTimer = Timer()
    private val useTimer = Timer()

    private var attackInterval = 0L
    private var useInterval = 0L

    override fun onEnable() {
        attackTimer.reset()
        useTimer.reset()
        attackInterval = nextInterval()
        useInterval = nextInterval()

        onEvent<ClientTickEvent> { event ->
            val mc = event.mc
            if (mc.player == null || mc.gui.screen() != null) return@onEvent

            if (mode.value != 1) clickAttack(mc)
            if (mode.value != 0) clickUse(mc)
        }
    }

    private fun clickAttack(mc: Minecraft) {
        if (whileHeld.value && !mc.options.keyAttack.isDown) return

        val hit = mc.hitResult
        if (requireTarget.value && (hit == null || hit.type == HitResult.Type.MISS)) return
        if (skipBlocks.value && hit != null && hit.type == HitResult.Type.BLOCK) return

        if (!attackTimer.passed(attackInterval)) return

        attackTimer.reset()
        attackInterval = nextInterval()

        @Suppress("CAST_NEVER_SUCCEEDS")
        (mc as MinecraftClientAccessor).delicateStartAttack()
    }

    private fun clickUse(mc: Minecraft) {
        if (whileHeld.value && !mc.options.keyUse.isDown) return

        val hit = mc.hitResult
        if (requireTarget.value && (hit == null || hit.type == HitResult.Type.MISS)) return

        if (!useTimer.passed(useInterval)) return

        useTimer.reset()
        useInterval = nextInterval()

        @Suppress("CAST_NEVER_SUCCEEDS")
        (mc as MinecraftClientAccessor).delicateStartUseItem()
    }

    /** A fresh gap every click, so the rate wanders inside the band rather than sitting on it. */
    private fun nextInterval(): Long {
        val low = minOf(minCps.value, maxCps.value)
        val high = maxOf(minCps.value, maxCps.value)
        val cps = if (low == high) low else Random.nextInt(low, high + 1)
        return (1000L / cps)
    }
}
