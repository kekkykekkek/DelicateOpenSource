package dev.delicate.module.modules.player

import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.event.events.TotemPopEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.ThreatModel
import dev.delicate.util.input.Keys
import dev.delicate.util.player.OffhandManager
import dev.delicate.util.player.TotemDeathReport
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.HitResult

/** The offhand's one owner: crystals by default, a totem locked in near death, a gapple to eat behind a sword. */
class Offhand :
    Module(
        name = "Offhand",
        description = "Crystals in the offhand, a totem locked in near death, a gapple when you eat holding a sword",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    val main =
        enum(
            "Main",
            listOf(MAIN_CRYSTAL, MAIN_TOTEM, MAIN_GAPPLE, MAIN_SHIELD),
            0,
            "What the offhand holds whenever nothing below needs it. Crystal keeps your main hand free for a sword",
        )

    val totemHealth =
        float(
            "Totem Health",
            "At or under this much health, absorption included, a totem goes in and stays in: nothing swaps it out, " +
                "not even a gapple. It comes out once you are a heart above this",
            6f,
            1f,
            20f,
        )

    val lethal =
        bool("Lethal", "Also lock a totem in while one crystal could take the rest of your health", true)

    val fallDistance = float("Fall Distance", "Falling further than this locks a totem in", 10f, 1f, 50f)

    private val elytra =
        bool("Elytra", "Lock a totem in while you wear an elytra: with no chestplate on, a crystal hits far harder", true)

    val swordGap =
        bool(
            "Sword Gap",
            "Holding right click with a sword puts a gapple in the offhand, unless a totem is locked in",
            true,
        )

    val gapWeapons =
        bool("Any Weapon", "Sword Gap works with an axe or a mace in hand too. Not a trident or spear: right click uses those", true)
            .visibleWhen { swordGap.value }

    val gapTools =
        bool("Tools", "Sword Gap works with a pickaxe, or a totem, in hand too: neither does anything on right click", false)
            .visibleWhen { swordGap.value }

    private val gapCrystals =
        bool("Crystals", "Sword Gap works with crystals in hand too, while you aim at no block they could go on", true)
            .visibleWhen { swordGap.value }

    private val safeInBlocks =
        bool(
            "Safe In Blocks",
            "Eat even with the totem locked in while you stand inside blast-proof blocks, phased into three or more or " +
                "into bedrock, where no crystal's blast reaches you",
            false,
        )

    private val crapple =
        bool("Crapple", "Eat plain golden apples before enchanted ones, keeping the enchanted ones for when it counts", false)

    private val gapKey =
        keybind("Gapple Key", "Hold to put a gapple in your offhand to eat, whatever you hold, unless a totem is locked in")

    private val containers =
        bool(
            "Containers",
            "Keep the offhand managed while a chest, shulker or other container is open, through its own copy of your slots",
            true,
        )

    private val spare =
        bool(
            "Spare",
            "Keep one totem in an empty hotbar slot, so the swap after a pop is the offhand key, which goes out at once " +
                "even while you move. Without one the swap is an inventory click that waits for a tick you stand still. " +
                "Only an empty slot is used",
            true,
        )

    val instant =
        bool(
            "Instant",
            "Put the next totem in the moment one pops, or the moment a crystal that could kill you appears, instead of " +
                "at the next tick. Grim's Post check flags a swap sent between ticks. Off still swaps at the very next " +
                "tick, with no swap delay",
            false,
        )

    private val deathReport =
        bool(
            "Death Report",
            "When you die with a totem in hand, say in chat how long after your last pop it was and what your ping " +
                "was: a hit that lands before the server sees the swap kills through a totem you appear to hold",
            true,
        )

    /** Whether the totem is locked in: held through Totem Health plus a heart, so it never flickers at the line. */
    var totemLocked = false
        private set

    override fun onEnable() {
        totemLocked = false

        onEvent<TotemPopEvent> { event ->
            if (event.player !== mc.player) return@onEvent
            totemLocked = true
            OffhandManager.onPopped(instant.value)
        }
        onEvent<EntityDeathEvent> { event ->
            val player = mc.player ?: return@onEvent
            if (event.entity === player && deathReport.value) TotemDeathReport.report(player)
        }
        // Instant: a crystal that could kill you gets the totem in before the next tick does.
        onEvent<EntitySpawnEvent> { event ->
            val player = mc.player ?: return@onEvent
            val crystal = event.entity as? EndCrystal ?: return@onEvent
            if (!instant.value || !lethal.value || player.distanceToSqr(crystal) > THREAT_RANGE * THREAT_RANGE) return@onEvent
            if (!OffhandManager.lethalAt(player, crystal.position(), LETHAL_MARGIN)) return@onEvent
            totemLocked = true
            OffhandManager.request(this, OffhandManager.Priority.SURVIVAL, Items.TOTEM_OF_UNDYING)
            OffhandManager.swapNow()
        }
        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent

            OffhandManager.containerSwaps = containers.value
            if (spare.value) OffhandManager.keepSpare(player)
            totemLocked = mustHoldTotem(player)
            val eat = wantsGap(player)
            when {
                // Inside blast-proof blocks nothing reaches you, so eating to heal is the safe move even this low.
                totemLocked && eat && safeInBlocks.value && shielded(player, level) ->
                    OffhandManager.request(this, OffhandManager.Priority.SURVIVAL, *gapples(player))

                totemLocked -> OffhandManager.request(this, OffhandManager.Priority.SURVIVAL, Items.TOTEM_OF_UNDYING)

                eat -> OffhandManager.request(this, OffhandManager.Priority.EAT, *gapples(player))

                else -> OffhandManager.request(this, OffhandManager.Priority.PREFERENCE, *restingItem(player))
            }
        }
    }

    /** Safe In Blocks: three or more of the cells you stand in are blast-proof, or one is bedrock. */
    private fun shielded(
        player: LocalPlayer,
        level: Level,
    ): Boolean {
        val box = player.boundingBox.deflate(CELL_INSET)
        var proof = 0
        for (pos in BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            val state = level.getBlockState(pos)
            if (state.`is`(Blocks.BEDROCK)) return true
            if (Holes.blastResistant(state)) proof++
        }
        return proof >= SHIELDED_CELLS
    }

    override fun onDisable() {
        OffhandManager.containerSwaps = false
        OffhandManager.release(this)
        totemLocked = false
    }

    private fun mustHoldTotem(player: LocalPlayer): Boolean {
        val line = totemHealth.value + if (totemLocked) RELEASE_MARGIN else 0f
        if (player.health + player.absorptionAmount <= line) return true
        if (player.fallDistance >= fallDistance.value) return true
        if (elytra.value && player.getItemBySlot(EquipmentSlot.CHEST).`is`(Items.ELYTRA)) return true
        return lethal.value && ThreatModel.lethalSoon(THREAT_RANGE, LETHAL_MARGIN)
    }

    /** Right click held behind a sword, with a gapple to hand: a bite already going keeps going. */
    private fun wantsGap(player: LocalPlayer): Boolean {
        if (mc.gui.screen() != null) return false
        if (gapKeyHeld() && (isGap(player.offhandItem.item) || OffhandManager.has(*GAPPLES))) return true
        if (!swordGap.value) return false
        if (player.isUsingItem && player.usedItemHand == InteractionHand.OFF_HAND && isGap(player.offhandItem.item)) return true
        if (!mc.options.keyUse.isDown || !gapHand(player.mainHandItem)) return false
        return isGap(player.offhandItem.item) || OffhandManager.has(*GAPPLES)
    }

    private fun gapKeyHeld(): Boolean = gapKey.isDown()

    /** Main if there is any, then crystals, totems and gapples in that order: one choice, so the slot never trades between them. */
    private fun restingItem(player: LocalPlayer): Array<Item> {
        val chain =
            when (main.current) {
                MAIN_TOTEM -> arrayOf(TOTEM, CRYSTAL, GAPPLES)
                MAIN_GAPPLE -> arrayOf(gapples(player), CRYSTAL, TOTEM)
                MAIN_SHIELD -> arrayOf(SHIELD, CRYSTAL, TOTEM, GAPPLES)
                else -> arrayOf(CRYSTAL, TOTEM, GAPPLES)
            }
        for (items in chain) {
            if (items.any { player.offhandItem.`is`(it) } || OffhandManager.has(*items)) return items
        }
        return chain.first()
    }

    /** What the main hand may hold for Sword Gap: right click on it does nothing a gapple would get in the way of. */
    private fun gapHand(stack: ItemStack): Boolean {
        if (stack.`is`(ItemTags.SWORDS)) return true
        if (gapWeapons.value && (stack.`is`(ItemTags.AXES) || stack.`is`(Items.MACE))) return true
        // Aimed at a block, right click would put a crystal down rather than reach the offhand.
        if (gapCrystals.value && stack.`is`(Items.END_CRYSTAL) && mc.hitResult?.type != HitResult.Type.BLOCK) return true
        return gapTools.value && (stack.`is`(ItemTags.PICKAXES) || stack.`is`(Items.TOTEM_OF_UNDYING))
    }

    /** Crapple narrows the choice to plain golden apples while there are any. */
    private fun gapples(player: LocalPlayer): Array<Item> {
        if (!crapple.value) return GAPPLES
        return if (player.offhandItem.`is`(Items.GOLDEN_APPLE) || OffhandManager.has(Items.GOLDEN_APPLE)) CRAPPLES else GAPPLES
    }

    private fun isGap(item: Item): Boolean = item == Items.ENCHANTED_GOLDEN_APPLE || item == Items.GOLDEN_APPLE

    companion object {
        const val MAIN_CRYSTAL = "Crystal"
        const val MAIN_TOTEM = "Totem"
        const val MAIN_GAPPLE = "Gapple"
        const val MAIN_SHIELD = "Shield"

        private val GAPPLES = arrayOf(Items.ENCHANTED_GOLDEN_APPLE, Items.GOLDEN_APPLE)
        private val CRAPPLES = arrayOf(Items.GOLDEN_APPLE)
        private val CRYSTAL = arrayOf(Items.END_CRYSTAL)
        private val TOTEM = arrayOf(Items.TOTEM_OF_UNDYING)
        private val SHIELD = arrayOf(Items.SHIELD)

        /** One heart above Totem Health before a locked totem may come out. */
        private const val RELEASE_MARGIN = 2f

        /** Health kept beyond a crystal's predicted damage before it counts as lethal. */
        private const val LETHAL_MARGIN = 2f

        private const val THREAT_RANGE = 6.0

        /** Keeps a box off cells it only brushes. */
        private const val CELL_INSET = 0.001

        /** Blast-proof cells around you for Safe In Blocks. */
        private const val SHIELDED_CELLS = 3
    }
}
