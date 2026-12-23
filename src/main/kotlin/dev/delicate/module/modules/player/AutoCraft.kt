package dev.delicate.module.modules.player

import dev.delicate.event.events.PreTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.ItemList
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.StackedItemContents
import net.minecraft.world.inventory.AbstractCraftingMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.display.RecipeDisplay
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry
import net.minecraft.world.item.crafting.display.RecipeDisplayId
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.SlotDisplayContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/** Crafts listed items through the recipe book: in the inventory's grid when they fit, otherwise at a crafting table. */
class AutoCraft :
    Module(
        name = "AutoCraft",
        description = "Crafts the items you list, opening a nearby crafting table when they need one",
        category = Category.PLAYER,
    ) {
    private val items =
        text(
            "Items",
            "Item ids to craft, separated by commas; the minecraft: prefix is optional. Only recipes your recipe book knows",
            "",
            512,
        )
    private val anyBed = bool("Any Bed", "Craft beds of whatever colour your wool allows", true)
    private val keep = int("Keep", "Stop once you carry this many of an item. 0 crafts until you run out", 8, 0, 576)
    private val craftAll = bool("Craft All", "Fill the grid with as many sets as the ingredients allow, as shift-clicking the recipe does", true)
    private val delay = int("Delay", "Milliseconds between crafting steps", 120, 0, 1000)
    private val autoOpen = bool("Auto Open", "Open a crafting table in reach when something needs one", true)
    private val range = float("Range", "How far a crafting table may be", 4.5f, 2f, 6f).visibleWhen { autoOpen.value }
    private val autoClose = bool("Auto Close", "Close a table this opened once nothing is left to craft", true).visibleWhen { autoOpen.value }
    private val inventoryPolicy =
        enum(
            "Click Policy",
            InventoryManager.ClickPolicy.labels,
            1,
            "Grim cancels inventory clicks while you move. Wait crafts once you stop; Pause lets go of movement for a tick; Off clicks anyway",
        )

    private val listed = ItemList(items)
    private val timer = Timer()
    private val openTimer = Timer()
    private val contents = StackedItemContents()

    /** Each recipe's output, resolved once per recipe book: resolving a display builds item stacks. */
    private val outputs = HashMap<RecipeDisplayId, ItemStack>()
    private var outputsFor: Any? = null

    private var tablePos: BlockPos? = null

    /** The crafting table on screen is one this opened, so it may close it. */
    private var opened = false

    override fun onEnable() {
        tablePos = null
        opened = false
        outputs.clear()
        outputsFor = null

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent

            val menu = player.containerMenu
            if (menu is CraftingMenu) {
                tablePos = null
                RotationManager.withdraw(this)
                if (timer.passed(delay.value.toLong())) craft(player, level, menu)
                return@onEvent
            }
            // The table's screen arrives a round trip after the click; only then does a missing one mean it was closed.
            if (opened && openTimer.passed(OPEN_RETRY_MS)) opened = false
            if (menu !== player.inventoryMenu || event.mc.gui.screen() != null) return@onEvent

            // The inventory's own grid first; a table only for what it cannot take.
            if (timer.passed(delay.value.toLong()) && craft(player, level, menu)) return@onEvent
            if (autoOpen.value) open(player, level)
        }
    }

    override fun onDisable() {
        tablePos = null
        opened = false
    }

    /** One crafting step in [menu]; false when there is nothing left to do in it. */
    private fun craft(
        player: LocalPlayer,
        level: Level,
        menu: AbstractCraftingMenu,
    ): Boolean {
        val gameMode = mc.gameMode ?: return false
        if (!menu.carried.isEmpty) return true

        val result = menu.resultSlot.item
        if (!result.isEmpty && wanted(result)) {
            click(player) { gameMode.handleContainerInput(menu.containerId, menu.resultSlot.index, 0, ContainerInput.QUICK_MOVE, player) }
            return true
        }

        val entry = nextRecipe(player, level, menu)
        if (entry != null) {
            click(player) { gameMode.handlePlaceRecipe(menu.containerId, entry.id(), craftAll.value) }
            return true
        }

        // Leftovers from a set that did not complete go back before the grid is left.
        val leftover = menu.inputGridSlots.firstOrNull { it.hasItem() }
        if (leftover != null) {
            click(player) { gameMode.handleContainerInput(menu.containerId, leftover.index, 0, ContainerInput.QUICK_MOVE, player) }
            return true
        }

        if (opened && autoClose.value && menu is CraftingMenu) {
            player.closeContainer()
            opened = false
        }
        return false
    }

    private fun click(
        player: LocalPlayer,
        action: () -> Unit,
    ) {
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(inventoryPolicy.current))) return
        action()
        timer.reset()
    }

    /** The first wanted recipe the grid fits and the inventory can pay for. */
    private fun nextRecipe(
        player: LocalPlayer,
        level: Level,
        menu: AbstractCraftingMenu,
    ): RecipeDisplayEntry? = findRecipe(player, level, menu.gridWidth, menu.gridHeight) { menu.fillCraftSlotsStackedContents(it) }

    private fun findRecipe(
        player: LocalPlayer,
        level: Level,
        width: Int,
        height: Int,
        extra: (StackedItemContents) -> Unit = {},
    ): RecipeDisplayEntry? {
        if (listed.isEmpty && !anyBed.value) return null

        contents.clear()
        player.inventory.fillStackedContents(contents)
        extra(contents)

        val collections = player.recipeBook.collections
        if (collections !== outputsFor) {
            outputs.clear()
            outputsFor = collections
        }
        val context = SlotDisplayContext.fromLevel(level)
        for (collection in collections) {
            for (entry in collection.recipes) {
                val output = outputs.getOrPut(entry.id()) { entry.resultItems(context).firstOrNull() ?: ItemStack.EMPTY }
                if (output.isEmpty || !wanted(output) || !fits(entry.display(), width, height) || !underKeep(player, output)) continue
                if (entry.canCraft(contents)) return entry
            }
        }
        return null
    }

    private fun fits(
        display: RecipeDisplay,
        width: Int,
        height: Int,
    ): Boolean = when (display) {
        is ShapedCraftingRecipeDisplay -> display.width() <= width && display.height() <= height
        is ShapelessCraftingRecipeDisplay -> display.ingredients().size <= width * height
        else -> false
    }

    private fun wanted(stack: ItemStack): Boolean = stack in listed || (anyBed.value && stack.`is`(ItemTags.BEDS))

    private fun underKeep(
        player: LocalPlayer,
        output: ItemStack,
    ): Boolean {
        if (keep.value == 0) return true
        var count = 0
        for (i in 0 until player.inventory.containerSize) {
            val stack = player.inventory.getItem(i)
            if (ItemStack.isSameItem(stack, output)) count += stack.count
        }
        return count < keep.value
    }

    /** Turns to the nearest crafting table in reach and opens it once the server holds the look. */
    private fun open(
        player: LocalPlayer,
        level: Level,
    ) {
        if (player.isShiftKeyDown || !openTimer.passed(OPEN_RETRY_MS)) {
            tablePos = null
            return
        }
        // Only a recipe the 2x2 grid cannot take is worth a table; the inventory grid handles the rest.
        val entry = findRecipe(player, level, TABLE_GRID, TABLE_GRID)
        if (entry == null || fits(entry.display(), 2, 2)) {
            tablePos = null
            RotationManager.withdraw(this)
            openTimer.reset()
            return
        }

        val pos = tablePos?.takeIf { usable(player, level, it) } ?: nearestTable(player, level)
        tablePos = pos
        if (pos == null) {
            RotationManager.withdraw(this)
            return
        }

        val face = faceToward(player, pos)
        val hit = Vec3.atCenterOf(pos).add(face.stepX * 0.5, face.stepY * 0.5, face.stepZ * 0.5)
        val (yaw, pitch) = RotationUtil.rotationsTo(player.eyePosition, hit)
        RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY)

        if (!Interactions.heldLookMeets(player, AABB(pos), player.blockInteractionRange())) return
        mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hit, face, pos, false))
        Interactions.swingUse(player, InteractionHand.MAIN_HAND)
        opened = true
        openTimer.reset()
    }

    private fun nearestTable(
        player: LocalPlayer,
        level: Level,
    ): BlockPos? {
        val reach = ceil(range.value.toDouble()).toInt()
        val origin = player.blockPosition()
        var best: BlockPos? = null
        var bestDistance = Double.MAX_VALUE
        for (pos in BlockPos.betweenClosed(origin.offset(-reach, -reach, -reach), origin.offset(reach, reach, reach))) {
            if (!level.getBlockState(pos).`is`(Blocks.CRAFTING_TABLE) || !usable(player, level, pos)) continue
            val distance = player.eyePosition.distanceToSqr(Vec3.atCenterOf(pos))
            if (distance < bestDistance) {
                bestDistance = distance
                best = pos.immutable()
            }
        }
        return best
    }

    private fun usable(
        player: LocalPlayer,
        level: Level,
        pos: BlockPos,
    ): Boolean {
        if (!level.getBlockState(pos).`is`(Blocks.CRAFTING_TABLE)) return false
        if (player.eyePosition.distanceTo(Vec3.atCenterOf(pos)) > range.value) return false
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return false
        return !AntiCheatConfig.ncp || NcpModel.blockVisible(level, player, pos)
    }

    /** The face of [pos] turned most toward the eye, among those it can see when Strict Direction is on. */
    private fun faceToward(
        player: LocalPlayer,
        pos: BlockPos,
    ): Direction {
        val level = mc.level
        val eye = player.eyePosition
        var best = Direction.UP
        var bestDot = -Double.MAX_VALUE
        for (face in Direction.entries) {
            if (level != null && AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, pos, face)) continue
            val center = Vec3.atCenterOf(pos)
            val dot = (eye.x - center.x) * face.stepX + (eye.y - center.y) * face.stepY + (eye.z - center.z) * face.stepZ
            if (dot > bestDot) {
                bestDot = dot
                best = face
            }
        }
        return best
    }

    private companion object {
        const val TABLE_GRID = 3
        const val OPEN_RETRY_MS = 1000L
        const val ROTATION_PRIORITY = 5
    }
}
