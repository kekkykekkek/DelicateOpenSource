package dev.delicate.module.modules.misc

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.mixin.accessor.AbstractContainerScreenAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.Render2D
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.ItemEnchantments
import java.util.WeakHashMap
import kotlin.math.max

/** A search box over container screens that picks out matching items, inside shulker boxes and bundles too. */
class ChestSearch :
    Module(
        name = "ChestSearch",
        description = "A search box on containers that highlights matching items, including what is inside shulker boxes",
        category = Category.MISC,
    ) {
    private val inventory = bool("Inventory", "Also put the box on your own inventory screen", false)
    private val enchantments = bool("Enchantments", "Match enchantment names too, on items and books", true)
    private val keepQuery = bool("Keep Query", "Remember the search from one container to the next", true)
    private val dim = int("Dim", "How dark items that do not match get", 170, 0, 255)
    private val frame = color("Frame", "Edge drawn around items that match", ModColor(119, 68, 255, 255))

    private var query = ""
    private var box: EditBox? = null
    private var boxScreen: Screen? = null

    /** Screens already given listeners: a resize runs init again, and listeners must not pile up. */
    private val hooked = WeakHashMap<Screen, Unit>()

    override fun onRegister() {
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ -> if (enabled) attach(screen) }
    }

    override fun onDisable() {
        box = null
        boxScreen = null
    }

    private fun attach(screen: Screen) {
        if (screen !is AbstractContainerScreen<*> || screen is CreativeModeInventoryScreen) return
        if (screen is InventoryScreen && !inventory.value) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = screen as AbstractContainerScreenAccessor
        val top = max(2, accessor.getTopPos() - BOX_HEIGHT - 2)
        val field = EditBox(mc.font, accessor.getLeftPos(), top, accessor.getImageWidth(), BOX_HEIGHT, Component.empty())
        field.setMaxLength(MAX_LENGTH)
        field.setHint(Component.literal("Search").withStyle(ChatFormatting.DARK_GRAY))
        if (!keepQuery.value) query = ""
        field.setValue(query)
        field.setResponder { query = it }
        Screens.getWidgets(screen).add(field)
        box = field
        boxScreen = screen

        if (hooked.put(screen, Unit) != null) return
        // While the box has focus every key but Escape is the box's, so the inventory key types instead of closing.
        ScreenKeyboardEvents.allowKeyPress(screen).register { current, event ->
            val focused = box?.takeIf { current === boxScreen && it.isFocused } ?: return@register true
            if (event.key() == InputConstants.KEY_ESCAPE) return@register true
            if (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER) focused.isFocused = false else focused.keyPressed(event)
            false
        }
        ScreenEvents.afterExtract(screen).register { current, context, _, _, _ -> if (enabled && current === boxScreen) highlight(current, context) }
    }

    private fun highlight(
        screen: Screen,
        context: GuiGraphicsExtractor,
    ) {
        val wanted = query.trim().lowercase()
        if (wanted.isEmpty() || screen !is AbstractContainerScreen<*>) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val accessor = screen as AbstractContainerScreenAccessor
        val left = accessor.getLeftPos()
        val top = accessor.getTopPos()
        val edge = frame.value.argb
        val shade = (dim.value shl 24) or SHADE_RGB

        Render2D.batch {
            for (slot in screen.menu.slots) {
                val stack = slot.item
                if (!slot.isActive || stack.isEmpty) continue
                val x = left + slot.x
                val y = top + slot.y
                if (matches(stack, wanted, true)) {
                    Render2D.rect(context, x - 1, y - 1, x + 17, y, edge)
                    Render2D.rect(context, x - 1, y + 16, x + 17, y + 17, edge)
                    Render2D.rect(context, x - 1, y, x, y + 16, edge)
                    Render2D.rect(context, x + 16, y, x + 17, y + 16, edge)
                } else if (dim.value > 0) {
                    Render2D.rect(context, x, y, x + 16, y + 16, shade)
                }
            }
        }
    }

    private fun matches(
        stack: ItemStack,
        wanted: String,
        nested: Boolean,
    ): Boolean {
        if (stack.hoverName.string.lowercase().contains(wanted)) return true
        if (BuiltInRegistries.ITEM.getKey(stack.item).path.contains(wanted.replace(' ', '_'))) return true
        if (enchantments.value && (enchanted(stack.get(DataComponents.ENCHANTMENTS), wanted) || enchanted(stack.get(DataComponents.STORED_ENCHANTMENTS), wanted))) {
            return true
        }
        if (!nested) return false
        stack.get(DataComponents.CONTAINER)?.let { contents -> if (contents.nonEmptyItemCopyStream().anyMatch { matches(it, wanted, false) }) return true }
        stack.get(DataComponents.BUNDLE_CONTENTS)?.let { contents -> if (contents.itemCopies().anyMatch { matches(it, wanted, false) }) return true }
        return false
    }

    private fun enchanted(
        enchantments: ItemEnchantments?,
        wanted: String,
    ): Boolean {
        if (enchantments == null || enchantments.isEmpty) return false
        val key = wanted.replace(' ', '_')
        return enchantments.keySet().any { holder -> holder.unwrapKey().map { it.identifier().path.contains(key) }.orElse(false) }
    }

    private companion object {
        const val BOX_HEIGHT = 14
        const val MAX_LENGTH = 64
        const val SHADE_RGB = 0x101014
    }
}
