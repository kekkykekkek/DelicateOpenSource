package dev.delicate.module.modules.player

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.kit.Kit
import dev.delicate.kit.KitManager
import dev.delicate.kit.KitTransfer
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.player.MoveKeys
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

/** Sets a shulker box down, takes what your kit is short of, picks the box back up and switches off. */
class Regear :
    Module(
        name = "Regear",
        description = "Sets a shulker box down, refills your kit from it and picks it back up",
        category = Category.PLAYER,
    ) {
    private val placeMode = enum("Mode", MODES, 0, "Strict waits for the turn, Packet does not")
    private val rotateSpeed = float("Rotate Speed", "Degrees per tick while aiming", 120f, 20f, 180f)
    private val silent = bool("Silent", "Swap slots by packet only, leaving your visible hand unchanged", true)
    private val delay = int("Delay", "Milliseconds between clicks in the box", 60, 0, 500)
    private val moving =
        enum(
            "Moving",
            InventoryManager.ClickPolicy.labels,
            0,
            "Grim cancels inventory clicks while you sprint or hold a movement key. Pause lets go " +
                "of movement for one tick to click; Wait clicks only once you stop; Off clicks anyway",
        )
    private val equip = bool("Equip", "Put on armour that came out of the box", true)
    private val pickUp =
        bool(
            "Pick Up",
            "Mine the box and collect it once you have what you need, sneaking over to it if it rolls out of reach",
            true,
        )

    private enum class Step(
        val doing: String,
    ) {
        PLACE("setting the box down"),
        RETURN("tidying the hotbar"),
        OPEN("opening the box"),
        TAKE("taking from the box"),
        EQUIP("putting armour on"),
        MINE("mining the box"),
        COLLECT("collecting the box"),
    }

    private val driver = MiningDriver(this)
    private var transfer = KitTransfer(null)
    private var kitName = ""
    private var step = Step.PLACE
    private var cell: BlockPos? = null
    private var ticks = 0
    private var totalTicks = 0
    private var openCooldown = 0
    private var openedAt = 0L
    private var nextClickAt = 0L
    private var clicks = 0

    /** Shulker boxes on you once the box is mined: one more means it has been picked back up. */
    private var boxesBefore = 0

    /** A hotbar item moved aside to make room for the box: the main-inventory slot it waits in, and the hotbar slot it left. */
    private var borrowed: Pair<Int, Int>? = null

    /** Where the mined box's drop lies, out of reach, while you are walked over to it; null the rest of the time. */
    private var fetchTo: Vec3? = null

    override val info: String?
        get() = KitManager.current()?.name

    override fun onEnable() {
        val player = mc.player
        val world = mc.level
        if (player == null || world == null) return disable()
        val kit = KitManager.current() ?: return stop("No kit picked. Save one with ${CommandManager.PREFIX}kit save <name>")
        transfer = KitTransfer(kit)
        kitName = kit.name
        if (transfer.needs(player.inventory).isEmpty()) return stop("${kit.name} is already full")
        if (boxSlot(player) < 0) return stop("No shulker box on you holds anything ${kit.name} is short of")
        cell = pickCell(world, player) ?: return stop("No room beside you to set a shulker box down")

        step = Step.PLACE
        ticks = 0
        totalTicks = 0
        openCooldown = 0
        nextClickAt = 0L
        clicks = 0
        borrowed = null
        fetchTo = null
        driver.reset()
        driver.rotationSpeed = rotateSpeed.value
        driver.rotationPriority = ROTATION_PRIORITY

        onEvent<PreTickEvent> { event ->
            val current = event.mc.player
            val level = event.mc.level
            val pos = cell
            if (current == null || level == null || pos == null) return@onEvent disable()
            tick(level, current, pos)
        }

        // Keys only, held as a player would, in the camera's frame: the move fix carries them to any server-side aim.
        onEvent<MovementInputEvent> { event ->
            val target = fetchTo ?: return@onEvent
            val player = mc.player ?: return@onEvent
            val (forward, sideways) = MoveKeys.toward(RotationManager.cameraYaw(player), target.subtract(player.position()))
            event.forward = forward
            event.sideways = sideways
            // Sneaking keeps you from walking off an edge after it.
            event.sneak = true
            event.sprint = false
        }
    }

    override fun onDisable() {
        driver.stop()
        val player = mc.player
        if (player != null && step == Step.TAKE && player.containerMenu is ShulkerBoxMenu) player.closeContainer()
        step = Step.PLACE
        cell = null
        borrowed = null
        fetchTo = null
    }

    override fun onReset(reason: ResetReason) {
        if (enabled) disable()
    }

    private fun tick(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (openCooldown > 0) openCooldown--
        if (++ticks > STEP_TIMEOUT || ++totalTicks > TOTAL_TIMEOUT) return stop("Gave up while ${step.doing}")
        when (step) {
            Step.PLACE -> place(world, player, pos)
            Step.RETURN -> giveBack(player)
            Step.OPEN -> open(world, player, pos)
            Step.TAKE -> take(player)
            Step.EQUIP -> wear(player)
            Step.MINE -> mine(world, player, pos)
            Step.COLLECT -> collect(world, player, pos)
        }
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (world.getBlockState(pos).block is ShulkerBoxBlock) {
            // Shown at once, and only the server's word makes it a box that can be opened.
            if (BlockPlacer.awaitingServer(pos)) return
            return advance(if (borrowed != null) Step.RETURN else Step.OPEN)
        }
        if (ActionScheduler.hasPending(this)) return
        val slot = boxSlot(player)
        if (slot < 0) return stop("The shulker box is gone")
        if (slot !in Kit.HOTBAR) return toHotbar(player, slot)

        // Against the floor, so the lid opens upward into the space kept free for it.
        val below = pos.below()
        val target = PlacementTarget(pos, below, Direction.UP, Vec3.atCenterOf(below).add(0.0, HALF, 0.0))
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = if (placeMode.current == MODE_PACKET) PlaceMode.PACKET else PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            speed = rotateSpeed.value,
            silentSlot = slot,
            silent = silent.value,
            serverSlot = silent.value,
        )
    }

    /** A box in the main inventory swaps into the hotbar; whatever it pushes out is put back once the box is down. */
    private fun toHotbar(
        player: LocalPlayer,
        slot: Int,
    ) {
        if (player.containerMenu !== player.inventoryMenu) return
        if (!InventoryManager.readyToClick(player, policy())) return
        val kit = KitManager.current()
        val hotbar =
            Kit.HOTBAR.firstOrNull { player.inventory.getItem(it).isEmpty }
                ?: Kit.HOTBAR.firstOrNull { kit?.slots?.containsKey(it) != true }
                ?: Kit.HOTBAR.last
        if (!player.inventory.getItem(hotbar).isEmpty) borrowed = slot to hotbar
        mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, slot, hotbar, ContainerInput.SWAP, player)
    }

    private fun giveBack(player: LocalPlayer) {
        val (main, hotbar) = borrowed ?: return advance(Step.OPEN)
        if (player.containerMenu !== player.inventoryMenu) return
        if (!InventoryManager.readyToClick(player, policy())) return
        mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, main, hotbar, ContainerInput.SWAP, player)
        borrowed = null
        advance(Step.OPEN)
    }

    private fun open(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (player.containerMenu is ShulkerBoxMenu) {
            openedAt = System.currentTimeMillis()
            return advance(Step.TAKE)
        }
        if (world.getBlockState(pos).block !is ShulkerBoxBlock) return stop("The shulker box is gone")
        val face = BlockBreaker.bestFace(world, player, pos)
        val hit = Vec3.atCenterOf(pos).add(face.unitVec3.scale(HALF))
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, hit)
        RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotateSpeed.value)
        // A sneaking click would set down what is in hand instead of opening the box.
        if (openCooldown > 0 || !RotationManager.isSettled(this) || player.isShiftKeyDown) return
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hit, face, pos, false))
        openCooldown = OPEN_RETRY_TICKS
    }

    private fun take(player: LocalPlayer) {
        val menu = player.containerMenu as? ShulkerBoxMenu ?: return advance(Step.OPEN)
        RotationManager.withdraw(this)
        val now = System.currentTimeMillis()
        val settle = if (AntiCheatConfig.ncp) maxOf(OPEN_SETTLE_MS, NcpModel.containerClickDelay()) else OPEN_SETTLE_MS
        if (menu.stateId == 0 || now - openedAt < settle || now < nextClickAt) return

        val click = transfer.next(player, menu, BOX_SLOTS)
        if (click == null) {
            player.closeContainer()
            return advance(Step.EQUIP)
        }
        if (!InventoryManager.readyToClick(player, policy())) return
        mc.gameMode?.handleContainerInput(menu.containerId, click.slot, click.button, click.input, player)
        clicks++
        nextClickAt = now + delay.value
    }

    /** Armour the box gave up is put on with a shift-click, a piece at a time. */
    private fun wear(player: LocalPlayer) {
        val after = if (pickUp.value) Step.MINE else null
        val kit = KitManager.current()
        if (!equip.value || kit == null) return advanceOrFinish(after)
        if (player.containerMenu !== player.inventoryMenu) return
        val now = System.currentTimeMillis()
        if (now < nextClickAt) return

        val inventory = player.inventory
        val from =
            Kit.ARMOR.firstNotNullOfOrNull { worn ->
                val item = kit.slots[worn]?.takeIf { inventory.getItem(worn).isEmpty } ?: return@firstNotNullOfOrNull null
                (Kit.MAIN + Kit.HOTBAR).firstOrNull { item.matches(inventory.getItem(it)) }
            } ?: return advanceOrFinish(after)
        if (!InventoryManager.readyToClick(player, policy())) return
        // The player's own menu numbers the hotbar after the main inventory.
        val menuSlot = if (from in Kit.HOTBAR) from + HOTBAR_MENU_OFFSET else from
        mc.gameMode?.handleContainerInput(player.inventoryMenu.containerId, menuSlot, 0, ContainerInput.QUICK_MOVE, player)
        nextClickAt = now + delay.value
    }

    private fun mine(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        val state = world.getBlockState(pos)
        if (state.isAir) {
            driver.stop()
            boxesBefore = boxCount(player)
            return advance(Step.COLLECT)
        }
        // Not the box any more: whatever stands there now is not ours to break.
        if (state.block !is ShulkerBoxBlock) return finish()
        driver.setTarget(pos)
        driver.tick(world, player)
    }

    /**
     * Done once the box is back in your inventory rather than when its drop is seen. A drop that landed out of reach is
     * walked to, and past [COLLECT_TICKS] its position is reported.
     */
    private fun collect(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (boxCount(player) > boxesBefore) return finish()
        val drop = world.getEntitiesOfClass(ItemEntity::class.java, AABB(pos).inflate(DROP_RADIUS)).firstOrNull { it.item.`is`(ItemTags.SHULKER_BOXES) }
        fetchTo = drop?.takeIf { it.onGround() && !inReach(player, it) }?.position()
        if (ticks < COLLECT_TICKS) return
        fetchTo = null
        val at = drop?.blockPosition() ?: pos
        finish("the box was not picked back up, it is at ${at.x}, ${at.y}, ${at.z}")
    }

    /** Whether [drop] is where vanilla picks items up: your box grown by a block across and half a block up and down. */
    private fun inReach(
        player: LocalPlayer,
        drop: ItemEntity,
    ): Boolean = player.boundingBox.inflate(PICKUP_REACH, PICKUP_HEIGHT, PICKUP_REACH).intersects(drop.boundingBox)

    private fun boxCount(player: LocalPlayer): Int = (Kit.HOTBAR + Kit.MAIN + Kit.OFFHAND).count { player.inventory.getItem(it).`is`(ItemTags.SHULKER_BOXES) }

    private fun advance(next: Step) {
        step = next
        ticks = 0
        fetchTo = null
    }

    private fun advanceOrFinish(next: Step?) = if (next == null) finish() else advance(next)

    private fun finish(problem: String? = null) {
        val done = "§5[Regear] §7Topped up §f$kitName §7in §f$clicks §7click${if (clicks == 1) "" else "s"}"
        CommandManager.chat(if (problem == null) done else "$done§7, but §c$problem")
        disable()
    }

    private fun stop(reason: String) {
        CommandManager.chat("§5[Regear] §c$reason")
        disable()
    }

    private fun policy() = InventoryManager.ClickPolicy.of(moving.current)

    /** The slot of the shulker box that serves the most slots still short, the hotbar winning a tie; -1 when none serves any. */
    private fun boxSlot(player: LocalPlayer): Int {
        val needs = transfer.needs(player.inventory)
        var best = -1
        var bestScore = 0
        for (slot in Kit.HOTBAR + Kit.MAIN) {
            val stack = player.inventory.getItem(slot)
            if (!stack.`is`(ItemTags.SHULKER_BOXES)) continue
            val contents = stack.get(DataComponents.CONTAINER)?.nonEmptyItemCopyStream()?.toList() ?: continue
            val score = needs.count { need -> contents.any(need) }
            if (score > bestScore) {
                bestScore = score
                best = slot
            }
        }
        return best
    }

    /** The nearest free cell beside you, at your feet or a block up (the rim of a hole), with a floor under it and room for the lid. */
    private fun pickCell(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val feet = player.blockPosition()
        val eyes = player.eyePosition
        return BlockPos
            .betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 1, 1))
            .map { it.immutable() }
            .filter { (it.x != feet.x || it.z != feet.z) && fits(world, player, it) }
            .minByOrNull { Vec3.atCenterOf(it).distanceToSqr(eyes) }
    }

    private fun fits(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val below = pos.below()
        val above = pos.above()
        if (!BlockPlacer.canOccupy(world, pos)) return false
        if (!world.getBlockState(below).isFaceSturdy(world, below, Direction.UP)) return false
        if (!world.getBlockState(above).getCollisionShape(world, above).isEmpty) return false
        if (!player.isWithinBlockInteractionRange(below, 0.0) || !player.isWithinBlockInteractionRange(pos, 0.0)) return false
        if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(world, player, below, Direction.UP)) return false
        return !AntiCheatConfig.ncp || NcpModel.blockVisible(world, player, below)
    }

    private companion object {
        const val MODE_PACKET = "Packet"
        val MODES = listOf("Strict", MODE_PACKET)

        const val ROTATION_PRIORITY = 5

        /** Ticks one step may take, and the whole run, before it gives up: mining a box bare-handed takes about sixty. */
        const val STEP_TIMEOUT = 160
        const val TOTAL_TIMEOUT = 800
        const val OPEN_RETRY_TICKS = 20

        /** Milliseconds a box stays open before the first click, for its contents to arrive. */
        const val OPEN_SETTLE_MS = 100L

        /** Ticks to wait for the box to come back: its toss and landing, a walk over to it, its pickup delay, a late break. */
        const val COLLECT_TICKS = 100

        /** Vanilla's pickup box, grown from yours. */
        const val PICKUP_REACH = 1.0
        const val PICKUP_HEIGHT = 0.5
        const val BOX_SLOTS = 27
        const val HOTBAR_MENU_OFFSET = 36
        const val DROP_RADIUS = 2.5
        const val HALF = 0.5
    }
}
