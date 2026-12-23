package dev.delicate.module.modules.combat

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.input.Keys
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

/**
 * Puts a block in the space you stand in: the server is told you jumped, the block goes where your feet were, and a
 * move it rejects sends you back inside the block.
 */
class Burrow :
    Module(
        name = "Burrow",
        description = "Glitches a block into your feet",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val mode =
        enum(
            "Mode",
            listOf(MODE_BLOCK, MODE_WEB, MODE_SKULL),
            1,
            "Web puts a cobweb in your feet: no glitch, works on any server. Block and Skull glitch a block in with a fake " +
                "jump; vanilla and Paper leave you standing on top of it and Grim refuses it, so they only suit older anticheats",
        )
    val block =
        enum(
            "Block",
            listOf(BLOCK_OBSIDIAN, BLOCK_ENDER_CHEST, BLOCK_ANY),
            0,
            "Obsidian prefers obsidian, then crying obsidian, then ender chests. Ender Chest uses only ender chests. Any " +
                "also takes other solid blocks",
        ).visibleWhen { mode.current == MODE_BLOCK }
    val trigger =
        enum(
            "Trigger",
            listOf(TRIGGER_INSTANT, TRIGGER_JUMP),
            0,
            "Instant fakes the jump with packets in a single tick. Jump really jumps and places at the top",
        ).visibleWhen { mode.current != MODE_WEB }
    val triggerHeight =
        float("Trigger Height", "How far up a real jump must be before the block goes in", 1.12f, 0.5f, 1.3f)
            .visibleWhen { mode.current != MODE_WEB && trigger.current == TRIGGER_JUMP }
    val rubberbandHeight =
        float("Rubberband Height", "How far the last move claims to go. Vanilla accepts up to about 22 blocks after a fake jump, so it must be more", 30f, 23f, 100f)
            .visibleWhen { mode.current != MODE_WEB }
    val rubberbandDown =
        bool("Rubberband Down", "Claim the move downwards instead of up", false).visibleWhen { mode.current != MODE_WEB }
    val center = bool("Center", "Move to the middle of the block first, so the block lands under you", true)
    val onlyInHoles = bool("Only In Holes", "Only burrow while standing in a hole", false)
    val breakCrystals = bool("Break Crystals", "Hit end crystals in the way first", true)
    val rotate = bool("Rotate", "Look down at the block on the server while placing", true)
    val ignoreHead =
        bool("Ignore Head Block", "Burrow even with a block over your head, where the fake jump may be refused", false)
            .visibleWhen { mode.current != MODE_WEB }
    val reburrow =
        bool("Re-Burrow", "Stay on and burrow again whenever the block is mined out from under you", false)
    val retryDelay = int("Retry Delay", "Milliseconds between tries while Re-Burrow is on", 500, 100, 3000).visibleWhen { reburrow.value }

    private val timer = Timer()
    private var startY = Double.NaN
    private var feet: BlockPos? = null

    /** The block just glitched in, while we wait to see where the server puts us; and how long we have waited. */
    private var checking: BlockPos? = null
    private var checkTicks = 0

    /** Where we last ended up burrowed, so Re-Burrow only retries when that block is mined out. */
    private var burrowedAt: BlockPos? = null

    override fun onEnable() {
        timer.reset()
        startY = Double.NaN
        feet = null
        checking = null
        burrowedAt = null
        val first = mc.player
        if (first != null && !reburrow.value) {
            val reason = refusal(first, first.level())
            if (reason != null) {
                CommandManager.chat("§5[Burrow] §c$reason")
                disable()
                return
            }
        }

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent

            if (checking != null) {
                check(player, world)
                return@onEvent
            }
            if (reburrow.value) {
                val held = burrowedAt
                // Still in our block, or moved off it: nothing to redo.
                if (held != null && (!world.getBlockState(held).canBeReplaced() || player.blockPosition() != held)) return@onEvent
                if (!timer.passed(retryDelay.value.toLong()) || refusal(player, world) != null) return@onEvent
            }

            if (mode.current == MODE_WEB) {
                if (rotate.value) {
                    // Look down first and place once the server has the look (Grim RotationPlace).
                    RotationManager.submit(this, player.yRot, DOWN, CombatPriority.SELF_FILL)
                    if (!RotationManager.isSettled(this)) return@onEvent
                }
                val placed = place(player, world, player.blockPosition(), faked = false)
                RotationManager.withdraw(this)
                if (placed) CommandManager.chat("§5[Burrow] §aWebbed in")
                finish()
                return@onEvent
            }

            if (trigger.current == TRIGGER_JUMP) {
                jumpTrigger(player, world)
                return@onEvent
            }

            if (!player.onGround()) return@onEvent
            val target = player.blockPosition()
            if (center.value) centre(player)
            fakeJump(player)
            if (place(player, world, target, faked = true)) {
                rubberband(player)
                startCheck(target)
            } else {
                finish()
            }
        }
    }

    private fun startCheck(target: BlockPos) {
        checking = target
        checkTicks = 0
    }

    /** Waits for the server's verdict: inside the block, or put back on top of it. */
    private fun check(
        player: LocalPlayer,
        world: Level,
    ) {
        val target = checking ?: return
        checkTicks++
        val inside = player.blockPosition() == target && player.y < target.y + INSIDE_MARGIN && !world.getBlockState(target).canBeReplaced()
        if (inside) {
            checking = null
            burrowedAt = target
            CommandManager.chat("§5[Burrow] §aBurrowed")
            finish()
            return
        }
        if (checkTicks < VERDICT_TICKS) return
        checking = null
        burrowedAt = null
        val placed = !world.getBlockState(target).canBeReplaced()
        CommandManager.chat(
            if (placed) {
                "§5[Burrow] §cThe server put you back on top of the block, so it doesn't allow burrowing here. Web mode works on any server"
            } else {
                "§5[Burrow] §cThe block didn't go in"
            },
        )
        // Retrying would only stack blocks under you.
        disable()
    }

    /** Jump trigger: jump for real, then place once high enough and snap back down. */
    private fun jumpTrigger(
        player: LocalPlayer,
        world: Level,
    ) {
        val start = feet
        if (start == null) {
            if (!player.onGround()) return
            if (center.value) centre(player)
            feet = player.blockPosition()
            startY = player.y
            player.jumpFromGround()
            return
        }
        if (player.y < startY + triggerHeight.value) {
            // Landed without reaching the height: start over.
            if (player.onGround() && player.y <= startY + 0.01) feet = null
            return
        }
        feet = null
        if (place(player, world, start, faked = false)) {
            rubberband(player)
            startCheck(start)
        } else {
            finish()
        }
    }

    /** Why burrowing cannot work here, or null. */
    private fun refusal(
        player: LocalPlayer,
        world: Level,
    ): String? {
        val pos = player.blockPosition()
        if (!world.getBlockState(pos).canBeReplaced()) return "Already burrowed"
        if (onlyInHoles.value && !Holes.isHole(world, pos)) return "Not in a hole"
        if (!Holes.isSolid(world, pos.below()) && mode.current != MODE_WEB) return "Nothing under you to place against"
        if (mode.current != MODE_WEB && !ignoreHead.value && (Holes.isSolid(world, pos.above(2)) || Holes.isSolid(world, pos.above()))) {
            return "Not enough room over your head"
        }
        if (itemSlot(player) == NO_ITEM) return "No ${itemName()} in your hotbar"
        return null
    }

    private fun finish() {
        timer.reset()
        if (reburrow.value) return
        disable()
    }

    private fun centre(player: LocalPlayer) {
        val pos = player.blockPosition()
        player.setPos(pos.x + 0.5, player.y, pos.z + 0.5)
    }

    /** The four steps of a real jump's rise, sent at once. */
    private fun fakeJump(player: LocalPlayer) {
        for (step in JUMP_STEPS) move(player, player.y + step)
    }

    private fun rubberband(player: LocalPlayer) {
        val offset = if (rubberbandDown.value) -rubberbandHeight.value.toDouble() else rubberbandHeight.value.toDouble()
        move(player, player.y + offset)
    }

    private fun move(
        player: LocalPlayer,
        y: Double,
    ) {
        val packet =
            if (rotate.value) {
                ServerboundMovePlayerPacket.PosRot(player.x, y, player.z, player.yRot, DOWN, false, player.horizontalCollision)
            } else {
                ServerboundMovePlayerPacket.Pos(player.x, y, player.z, false, player.horizontalCollision)
            }
        player.connection.send(packet)
    }

    /** Clears crystals off [pos], then places the burrow item there against the block below. */
    private fun place(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
        faked: Boolean,
    ): Boolean {
        val interaction = mc.gameMode ?: return false
        if (!world.getBlockState(pos).canBeReplaced()) return false
        if (breakCrystals.value) {
            for (crystal in world.getEntitiesOfClass(EndCrystal::class.java, AABB(pos))) {
                interaction.attack(player, crystal)
                Interactions.swingAttack(player)
            }
        }
        val slot = itemSlot(player)
        if (slot == NO_ITEM) {
            CommandManager.chat("§5[Burrow] §cNo ${itemName()} in your hotbar")
            return false
        }
        val below = pos.below()
        val hit = BlockHitResult(Vec3(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5), Direction.UP, below, false)
        val hand = if (slot == OFFHAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
        val use = {
            interaction.useItemOn(player, hand, hit)
            Interactions.swingUse(player, hand)
        }
        if (slot == OFFHAND || slot == player.inventory.selectedSlot) {
            use()
            return true
        }
        // The fake jump has already gone; a refused swap leaves us mid-air on the server, so still rubberband back.
        return InventoryManager.swapUnlessHeld(slot, use) || faked
    }

    private fun itemSlot(player: LocalPlayer): Int {
        if (accepts(player.offhandItem)) return OFFHAND
        for (item in priority()) {
            val slot = InventoryManager.findHotbarSlot(item)
            if (slot >= 0) return slot
        }
        if (mode.current == MODE_BLOCK && block.current == BLOCK_ANY) {
            val slot = InventoryManager.findHotbarSlot { accepts(it) }
            if (slot >= 0) return slot
        }
        return NO_ITEM
    }

    private fun accepts(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        if (priority().any { stack.`is`(it) }) return true
        if (mode.current != MODE_BLOCK || block.current != BLOCK_ANY) return false
        val item = stack.item as? BlockItem ?: return false
        return item.block.defaultBlockState().isCollisionShapeFullBlock(mc.level ?: return false, BlockPos.ZERO)
    }

    private fun priority(): List<net.minecraft.world.item.Item> = when {
        mode.current == MODE_WEB -> listOf(Items.COBWEB)
        mode.current == MODE_SKULL -> SKULLS
        block.current == BLOCK_ENDER_CHEST -> listOf(Items.ENDER_CHEST)
        else -> listOf(Items.OBSIDIAN, Items.CRYING_OBSIDIAN, Items.ENDER_CHEST)
    }

    private fun itemName(): String = when {
        mode.current == MODE_WEB -> "cobweb"
        mode.current == MODE_SKULL -> "mob head"
        block.current == BLOCK_ENDER_CHEST -> "ender chest"
        block.current == BLOCK_ANY -> "solid block"
        else -> "obsidian or ender chest"
    }

    override fun onDisable() {
        RotationManager.withdraw(this)
    }

    override fun onReset(reason: ResetReason) {
        feet = null
        checking = null
        burrowedAt = null
        startY = Double.NaN
    }

    private companion object {
        const val MODE_BLOCK = "Block"
        const val MODE_WEB = "Web"
        const val MODE_SKULL = "Skull"
        const val BLOCK_OBSIDIAN = "Obsidian"
        const val BLOCK_ENDER_CHEST = "Ender Chest"
        const val BLOCK_ANY = "Any"
        const val TRIGGER_INSTANT = "Instant"
        const val TRIGGER_JUMP = "Jump"
        const val NO_ITEM = -1
        const val OFFHAND = -2
        const val DOWN = 90f

        /** Standing this far up a block still counts as inside it (a skull is half a block tall). */
        const val INSIDE_MARGIN = 0.4

        /** Ticks to wait for the server's teleport back before calling the attempt failed. */
        const val VERDICT_TICKS = 10

        /** Heights a real jump passes through on its way up, tick by tick. */
        val JUMP_STEPS = doubleArrayOf(0.42, 0.75, 1.01, 1.16)

        val SKULLS =
            listOf(
                Items.SKELETON_SKULL,
                Items.WITHER_SKELETON_SKULL,
                Items.ZOMBIE_HEAD,
                Items.CREEPER_HEAD,
                Items.PLAYER_HEAD,
                Items.PIGLIN_HEAD,
                Items.DRAGON_HEAD,
            )
    }
}
