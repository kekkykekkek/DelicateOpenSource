package dev.delicate.module.modules.render

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.event.ResetReason
import dev.delicate.event.events.ClientTickEvent
import dev.delicate.gui.ContainerPeekScreen
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.tooltip.ContainerPreview
import dev.delicate.render.tooltip.MapPreview
import dev.delicate.util.DyeColors
import dev.delicate.util.input.Keys
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.fabricmc.fabric.api.client.rendering.v1.ClientTooltipComponentCallback
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffectUtil
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect
import net.minecraft.world.level.block.ShulkerBoxBlock
import java.util.Locale

/**
 * Previews of shulker boxes, the ender chest and maps in their tooltips, and a read-only peek
 * window for containers.
 */
class Tooltips :
    Module(
        name = "Tooltips",
        description = "Previews shulker boxes, your ender chest, maps and books in their tooltips, and adds food values and effects",
        category = Category.RENDER,
    ) {
    val display = enum("Display", DISPLAYS, 0, "Show previews always, or only while holding a key")
    val shulkers = bool("Shulkers", "Show the contents of shulker boxes", true)
    val enderChest = bool("Ender Chest", "Show your ender chest as it was when you last opened it", true)
    val maps = bool("Maps", "Show the picture on filled maps", true)
    val mapSize = float("Map Size", "Size of the map preview", 1f, 0.5f, 2f).visibleWhen { maps.value }
    val tint = bool("Tint", "Colour the slots to match the shulker box", true).visibleWhen { shulkers.value }
    val totals = bool("Totals", "Add a line with the slots used and the item count", true)
    val hideList = bool("Hide Item List", "Drop vanilla's five-line contents list while the preview shows", true)
    val peek = bool("Peek", "Pick-block (middle click) on a shulker or ender chest opens it read-only; sends nothing", true)
    val food = bool("Food", "Add the hunger and saturation a food restores", true)
    val effects = bool("Effects", "List what eating gives you, suspicious stew included", true)
    val books = bool("Books", "Show the start of a book's first page", true)
    val bookLines = int("Book Lines", "Lines of the first page to show", 6, 1, 14).visibleWhen { books.value }

    /** The ender chest's slots as last seen, or null before it has been opened this session. */
    private var enderChestItems: List<ItemStack>? = null

    override fun onRegister() {
        ClientTooltipComponentCallback.EVENT.register { component ->
            component as? ContainerPreview ?: component as? MapPreview
        }

        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!enabled) return@register
            infoLines(stack, lines)
            editLines(stack, lines)
        }
    }

    override fun onEnable() {
        onEvent<ClientTickEvent> { rememberEnderChest() }
    }

    /** `ItemStack.getTooltipImage` head: the preview for [stack], or null to leave vanilla's. */
    fun tooltipImage(stack: ItemStack): TooltipComponent? {
        if (!enabled || !showing()) return null

        return when {
            shulkers.value && isShulker(stack) -> contents(stack)?.let { ContainerPreview(it, tintFor(stack)) }

            enderChest.value && stack.`is`(Items.ENDER_CHEST) ->
                enderChestItems?.let { ContainerPreview(it, ENDER_CHEST_TINT) }

            maps.value -> stack.get(DataComponents.MAP_ID)?.let { MapPreview(it, mapSize.value) }

            else -> null
        }
    }

    /** Pick-block on [slot] in [screen]: opens a peek window when the slot holds a previewable container. */
    fun onPickInContainer(
        screen: Screen,
        slot: Slot?,
    ): Boolean {
        if (!enabled || !peek.value || slot == null || !slot.hasItem()) return false
        val player = mc.player ?: return false
        // Pick-block clones stacks in creative; leave that alone.
        if (player.hasInfiniteMaterials()) return false
        if (screen is AbstractContainerScreen<*> && !screen.menu.carried.isEmpty) return false

        return openPeek(screen, slot.item)
    }

    /** Opens the peek window for the shulker or ender chest in either hand, over the world. */
    fun peekHeld(): Boolean {
        val player = mc.player ?: return false
        return openPeek(null, player.mainHandItem) || openPeek(null, player.offhandItem)
    }

    private fun openPeek(
        parent: Screen?,
        stack: ItemStack,
    ): Boolean {
        val items =
            when {
                isShulker(stack) -> contents(stack) ?: return false
                stack.`is`(Items.ENDER_CHEST) -> enderChestItems ?: return false
                else -> return false
            }

        mc.gui.setScreen(ContainerPeekScreen(parent, stack.hoverName, items, ::openPeek))
        return true
    }

    private fun editLines(
        stack: ItemStack,
        lines: MutableList<Component>,
    ) {
        val items =
            when {
                shulkers.value && isShulker(stack) -> contents(stack)
                enderChest.value && stack.`is`(Items.ENDER_CHEST) -> enderChestItems
                else -> null
            }
        val previewable = items != null || (maps.value && stack.has(DataComponents.MAP_ID))
        if (!previewable) return

        if (!showing()) {
            lines += Component.literal("Hold ${DISPLAYS[display.value].removePrefix("Hold ")} to preview").withStyle(ChatFormatting.DARK_GRAY)
            return
        }

        if (items == null) return

        if (hideList.value) {
            lines.removeIf { line ->
                val key = (line.contents as? TranslatableContents)?.key
                key == CONTAINER_ITEM_LINE || key == CONTAINER_MORE_LINE
            }
        }

        if (totals.value) {
            val used = items.count { !it.isEmpty }
            val count = items.sumOf { it.count }
            lines += Component.literal("$used of $SLOTS slots · ${"%,d".format(Locale.ROOT, count)} items").withStyle(ChatFormatting.GRAY)
        }
    }

    /** Food values, eating effects and a book's first page, under the item's own lines. */
    private fun infoLines(
        stack: ItemStack,
        lines: MutableList<Component>,
    ) {
        if (food.value) {
            stack.get(DataComponents.FOOD)?.let {
                lines += Component.literal("+${it.nutrition()} hunger, +${"%.1f".format(Locale.ROOT, it.saturation())} saturation").withStyle(ChatFormatting.GRAY)
            }
        }
        if (effects.value) {
            // Vanilla lists stew effects in creative only.
            if (mc.player?.hasInfiniteMaterials() != true) {
                stack.get(DataComponents.SUSPICIOUS_STEW_EFFECTS)?.effects()?.forEach { lines += effectLine(MobEffectInstance(it.effect(), it.duration())) }
            }
            stack.get(DataComponents.CONSUMABLE)?.onConsumeEffects()?.forEach { effect ->
                if (effect is ApplyStatusEffectsConsumeEffect) effect.effects().forEach { lines += effectLine(it) }
            }
        }
        if (books.value) {
            bookPreview(stack)?.let { text ->
                mc.font.splitter
                    .splitLines(text, BOOK_WIDTH, Style.EMPTY)
                    .take(bookLines.value)
                    .forEach { lines += Component.literal(it.getString(Int.MAX_VALUE)).withStyle(ChatFormatting.GRAY) }
            }
        }
    }

    /** "Regeneration II (0:05)", coloured as the potion tooltip colours it. */
    private fun effectLine(effect: MobEffectInstance): Component {
        var line: MutableComponent = Component.translatable(effect.descriptionId)
        if (effect.amplifier > 0) line = Component.translatable("potion.withAmplifier", line, Component.translatable("potion.potency.${effect.amplifier}"))
        if (!effect.endsWithin(INSTANT_TICKS)) line = Component.translatable("potion.withDuration", line, MobEffectUtil.formatDuration(effect, 1f, TICK_RATE))
        return line.withStyle(effect.effect.value().category.tooltipFormatting)
    }

    private fun bookPreview(stack: ItemStack): FormattedText? {
        stack.get(DataComponents.WRITTEN_BOOK_CONTENT)?.let { return it.pages().firstOrNull()?.raw() }
        stack.get(DataComponents.WRITABLE_BOOK_CONTENT)?.let { book -> return book.pages().firstOrNull()?.raw()?.let { FormattedText.of(it) } }
        return null
    }

    /** Copies the ender chest's slots whenever its screen is open, so changes made in it count. */
    private fun rememberEnderChest() {
        val screen = mc.gui.screen() as? ContainerScreen ?: return
        if ((screen.title.contents as? TranslatableContents)?.key != ENDER_CHEST_TITLE) return

        val container = screen.menu.container
        if (container.containerSize < SLOTS) return
        enderChestItems = List(SLOTS) { container.getItem(it).copy() }
    }

    private fun showing(): Boolean {
        val keys =
            when (display.value) {
                DISPLAY_SHIFT -> SHIFT_KEYS
                DISPLAY_ALT -> ALT_KEYS
                DISPLAY_CTRL -> CTRL_KEYS
                else -> return true
            }
        val window = mc.window.handle()
        return keys.any { Keys.isDown(it) }
    }

    private fun isShulker(stack: ItemStack): Boolean = (stack.item as? BlockItem)?.block is ShulkerBoxBlock

    private fun contents(stack: ItemStack): List<ItemStack>? {
        val container = stack.get(DataComponents.CONTAINER) ?: return null
        val items = container.itemCopies().toList()
        return List(SLOTS) { items.getOrNull(it) ?: ItemStack.EMPTY }
    }

    /** The dye colour washed toward white, so items stay readable on it; undyed boxes are purple. */
    private fun tintFor(stack: ItemStack): Int {
        if (!tint.value) return WHITE
        val block = (stack.item as? BlockItem)?.block as? ShulkerBoxBlock
        val rgb = block?.color?.let(DyeColors::diffuse) ?: UNDYED_SHULKER
        return lighten(rgb and 0xFFFFFF, 0.45f)
    }

    private fun lighten(
        rgb: Int,
        amount: Float,
    ): Int {
        fun channel(shift: Int): Int {
            val c = rgb shr shift and 0xFF
            return (c + (255 - c) * amount).toInt().coerceIn(0, 255) shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    override fun onReset(reason: ResetReason) {
        // Another server, or another account, has another ender chest.
        if (reason == ResetReason.DISCONNECT) enderChestItems = null
    }

    companion object {
        private val DISPLAYS = listOf("Always", "Hold Shift", "Hold Alt", "Hold Ctrl")
        private const val DISPLAY_SHIFT = 1
        private const val DISPLAY_ALT = 2
        private const val DISPLAY_CTRL = 3

        private val SHIFT_KEYS = intArrayOf(InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT)
        private val ALT_KEYS = intArrayOf(InputConstants.KEY_LALT, InputConstants.KEY_RALT)
        private val CTRL_KEYS = intArrayOf(InputConstants.KEY_LCONTROL, InputConstants.KEY_RCONTROL)

        private const val SLOTS = 27

        private const val CONTAINER_ITEM_LINE = "item.container.item_count"
        private const val CONTAINER_MORE_LINE = "item.container.more_items"
        private const val ENDER_CHEST_TITLE = "container.enderchest"

        private const val BOOK_WIDTH = 160
        private const val INSTANT_TICKS = 20
        private const val TICK_RATE = 20f

        private const val WHITE = 0xFFFFFF
        private const val UNDYED_SHULKER = 0x976997
        private const val ENDER_CHEST_TINT = 0x5FB39A
    }
}
