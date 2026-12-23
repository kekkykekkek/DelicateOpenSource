package dev.delicate.module.modules.render

import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockBreaker
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.block.BlockAndTintGetter
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState

class XRay :
    Module(
        name = "XRay",
        description = "Hides every block except the ones in the list",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val fluids = bool("Fluids", "Keep water and lava visible", false)
    val fullbright = bool("Fullbright", "Light everything up while on", true)
    val glow = bool("Glow", "Render listed blocks at full light, as if emissive", true)

    val exposedOnly =
        bool(
            "Exposed Only",
            "Only show a listed block that touches air or another see-through block. Anti-xray fills buried stone with " +
                "fake ores, but has to send exposed blocks as they are. Chests and spawners always show",
            false,
        )

    val reveal =
        bool(
            "Reveal",
            "Click a sweep of blocks in reach so Paper's anti-xray sends what really surrounds each one, two blocks out " +
                "by default. Holds off while you or a module mine, as a click would disturb the dig",
            false,
        )
    val revealMode =
        enum(
            "Reveal Mode",
            listOf(REVEAL_ABORT, REVEAL_PUNCH),
            0,
            "Abort sends one packet that starts no dig. Punch starts and aborts a dig, for servers that only answer a " +
                "real start; Grim's FastBreak counts each start",
        ).visibleWhen { reveal.value }
    val revealDelay = int("Reveal Delay", "Milliseconds between clicks", 100, 0, 1000).visibleWhen { reveal.value }
    val revealSpacing =
        int("Reveal Spacing", "Blocks between clicked blocks. Paper reveals 2 blocks around each one by default, so 4 or 5 leaves no gaps", 4, 2, 8)
            .visibleWhen { reveal.value }

    val blocks = blocks("Blocks", "The blocks left in view; everything else is hidden", DEFAULTS.toSet())

    override fun onRegister() {
        instance = this
        watch(blocks, fluids, glow, exposedOnly) { if (enabled) rebuild() }
    }

    /** Reveal: the blocks of the current sweep, the next one to click, and where the sweep was laid out. */
    private val sweep = ArrayList<BlockPos>()
    private var sweepIndex = 0
    private var sweepOrigin: BlockPos? = null
    private var sweepSpacing = 0
    private var lastReveal = 0L

    override fun onEnable() {
        rebuild()

        // Tick start, with the other digs: a click after the movement packet trips Grim `Post`.
        onEvent<PreTickEvent> { event ->
            if (!reveal.value) return@onEvent
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            revealNext(player, level)
        }
    }

    override fun onDisable() {
        sweep.clear()
        sweepOrigin = null
        rebuild()
    }

    fun rebuild() {
        mc.levelExtractor.allChanged()
    }

    /** Asked for every block as chunks are meshed, on the builder threads too. */
    fun isTarget(block: Block): Boolean = blocks.has(block)

    /** Exposed Only: a listed block shut in on every side, which anti-xray may have made up. */
    fun hides(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
    ): Boolean {
        if (!enabled || !exposedOnly.value || state.hasBlockEntity() || !isTarget(state.block)) return false
        for (direction in Direction.entries) {
            if (!level.getBlockState(pos.relative(direction)).canOcclude()) return false
        }
        return true
    }

    /** Reveal: clicks the next block of the sweep around the player, once the delay has passed. */
    private fun revealNext(
        player: LocalPlayer,
        level: ClientLevel,
    ) {
        val gameMode = mc.gameMode ?: return
        if (player.abilities.instabuild || gameMode.isDestroying || CombatCoordinator.ownDigActive()) return
        val now = System.currentTimeMillis()
        if (now - lastReveal < revealDelay.value) return

        val origin = player.blockPosition()
        if (origin != sweepOrigin || revealSpacing.value != sweepSpacing) layOutSweep(player, origin)

        while (sweepIndex < sweep.size) {
            val pos = sweep[sweepIndex]
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) {
                sweepIndex++
                continue
            }
            val state = level.getBlockState(pos)
            // Air reveals nothing new, and a block one click breaks must not be clicked at all.
            if (state.isAir || !state.fluidState.isEmpty || state.getDestroyProgress(player, level, pos) >= 1f) {
                sweepIndex++
                continue
            }
            val punch = revealMode.current == REVEAL_PUNCH
            if (!PacketLedger.canSend(PacketLedger.Category.ACTION, if (punch) 2 else 1)) return
            if (punch) start(level, pos, BlockBreaker.bestFace(level, player, pos))
            // DOWN: an abort on any other face binds the next start to that face (Grim PositionBreakB).
            player.connection.send(ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN))
            sweepIndex++
            lastReveal = now
            return
        }
    }

    /** A grid of blocks around [origin], nearest first; the sweep stays done until the player moves a block. */
    private fun layOutSweep(
        player: LocalPlayer,
        origin: BlockPos,
    ) {
        sweep.clear()
        sweepIndex = 0
        sweepOrigin = origin
        sweepSpacing = revealSpacing.value
        val step = sweepSpacing
        val radius = kotlin.math.ceil(player.blockInteractionRange()).toInt()
        val reach = -(radius / step) * step..radius
        for (dx in reach step step) {
            for (dy in reach step step) {
                for (dz in reach step step) {
                    sweep.add(origin.offset(dx, dy, dz))
                }
            }
        }
        sweep.sortBy { it.distSqr(origin) }
    }

    /** A START through vanilla's prediction handler, so it carries the next sequence id (Grim `BadPacketsH`). */
    private fun start(
        level: ClientLevel,
        pos: BlockPos,
        face: Direction,
    ) {
        val gameMode = mc.gameMode ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        (gameMode as InteractionManagerAccessor).invokeStartPrediction(level) { sequence ->
            ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, face, sequence)
        }
    }

    companion object {
        @JvmStatic
        var instance: XRay? = null
            private set

        @JvmStatic
        val active: Boolean get() = instance?.enabled == true

        private const val REVEAL_ABORT = "Abort"
        private const val REVEAL_PUNCH = "Punch"

        val DEFAULTS =
            listOf(
                "minecraft:coal_ore",
                "minecraft:deepslate_coal_ore",
                "minecraft:iron_ore",
                "minecraft:deepslate_iron_ore",
                "minecraft:copper_ore",
                "minecraft:deepslate_copper_ore",
                "minecraft:gold_ore",
                "minecraft:deepslate_gold_ore",
                "minecraft:redstone_ore",
                "minecraft:deepslate_redstone_ore",
                "minecraft:lapis_ore",
                "minecraft:deepslate_lapis_ore",
                "minecraft:diamond_ore",
                "minecraft:deepslate_diamond_ore",
                "minecraft:emerald_ore",
                "minecraft:deepslate_emerald_ore",
                "minecraft:nether_gold_ore",
                "minecraft:nether_quartz_ore",
                "minecraft:ancient_debris",
                "minecraft:chest",
                "minecraft:trapped_chest",
                "minecraft:ender_chest",
                "minecraft:spawner",
                "minecraft:end_portal_frame",
            )
    }
}
