package dev.delicate.util.player

import dev.delicate.module.Module
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

/** The digging settings the area miners share, and what they mean for a [MiningDriver] and the blocks it may take. */
class MiningSettings(
    module: Module,
    private val page: EnumSetting,
    mineSection: String,
    safetySection: String,
) {
    private val settings = module.settings

    val rotationSpeed =
        add(FloatSetting("Rotate Speed", "Degrees per tick the head turns. Lower looks human, but slows the first block", 180f, 5f, 180f).alias("RotateSpeed"), mineSection)
    val delay = add(IntSetting("Delay", "Ticks to wait after a block breaks before starting the next", 0, 0, 20), mineSection)
    val autoTool = add(BooleanSetting("Auto Tool", "Switch to the fastest tool for the target", true), mineSection)
    val swing = add(BooleanSetting("Swing", "Show the hand swing animation", true), mineSection)
    val noCooldown = add(BooleanSetting("No Cooldown", "Skip vanilla's pause between blocks", true), mineSection)
    val skipContainers =
        add(BooleanSetting("Skip Containers", "Leave anything with a block entity alone: chests, shulkers, spawners, signs", true), mineSection)

    val avoidLava = add(BooleanSetting("Avoid Lava", "Never break a block with lava behind it", true), safetySection)
    val avoidWater = add(BooleanSetting("Avoid Water", "Also refuse blocks holding water back", false), safetySection)
    val pauseOnUse = add(BooleanSetting("Pause On Use", "Stop while you are eating, drinking or blocking", true), safetySection)
    val pauseOnSneak = add(BooleanSetting("Pause On Sneak", "Stop while sneaking, so you can stand on an edge", true), safetySection)

    /** Hands [driver] this tick's choices; its priorities stay the module's. */
    fun configure(driver: MiningDriver) {
        driver.rotationSpeed = rotationSpeed.value
        driver.autoTool = autoTool.value
        driver.swing = swing.value
        driver.noCooldown = noCooldown.value
    }

    fun paused(player: LocalPlayer): Boolean = (pauseOnUse.value && player.isUsingItem) || (pauseOnSneak.value && player.isCrouching)

    /** Whether [pos] may be broken: not a container when those are skipped, and not holding back lava or water. */
    fun allows(
        world: Level,
        pos: BlockPos,
        state: BlockState,
    ): Boolean {
        if (skipContainers.value && state.hasBlockEntity()) return false
        if (!avoidLava.value && !avoidWater.value) return true

        for (face in Direction.entries) {
            val fluid = world.getFluidState(pos.relative(face))
            if (fluid.isEmpty) continue

            val block = fluid.createLegacyBlock().block
            if (avoidLava.value && block === Blocks.LAVA) return false
            if (avoidWater.value && block === Blocks.WATER) return false
        }
        return true
    }

    private fun <S : Setting<*>> add(
        setting: S,
        section: String,
    ): S {
        settings.add(setting)
        return setting.on(page, section)
    }
}
