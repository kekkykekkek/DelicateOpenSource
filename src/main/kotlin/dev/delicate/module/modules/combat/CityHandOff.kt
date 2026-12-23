package dev.delicate.module.modules.combat

import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.SpeedMine
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level

/**
 * AutoCity's Double Mine: hands SpeedMine two surround blocks to break together. The second follows once the first dig
 * is running, as SpeedMine only pairs with a dig under way.
 */
internal class CityHandOff(
    private val picker: CityPicker,
) {
    private var first: BlockPos? = null
    private var second: BlockPos? = null

    /** SpeedMine, when it can take the pair: on, in Packet mode, with Double Mine on. */
    fun speedMine(): SpeedMine? = ModuleManager.get<SpeedMine>()?.takeIf { it.acceptsRequests() && it.cfg.doubleMine.value }

    /** Whether a pair handed over is still SpeedMine's to break. */
    fun active(): Boolean = first != null || second != null

    /**
     * Hands [pick] and a second block over, or keeps feeding the pair. False when SpeedMine has nothing to do here, so
     * AutoCity's own dig takes over.
     */
    fun tick(
        player: LocalPlayer,
        world: Level,
        target: Player,
        speedMine: SpeedMine,
        pick: () -> CityPick?,
    ): Boolean {
        // Broken, or dropped by SpeedMine: no longer ours to wait on.
        first = first?.takeIf { !world.getBlockState(it).isAir && speedMine.isMining(it) }
        second = second?.takeIf { !world.getBlockState(it).isAir && speedMine.isMining(it) }
        val held = first
        if (held != null) {
            val partner = second
            if (partner == null && speedMine.digging()) {
                picker.partner(player, world, target, held)?.let { if (speedMine.request(it)) second = it }
            }
            return true
        }
        if (second != null) return true
        // A floor block Base Place waits on keeps AutoCity's own dig, which tells it when the opening is clear.
        val next = pick()?.takeIf { !it.opening } ?: return false
        if (!speedMine.request(next.pos)) return false
        first = next.pos
        return true
    }

    fun clear() {
        first = null
        second = null
    }
}
