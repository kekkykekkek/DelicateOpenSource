package dev.delicate.module.modules.render

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.effect.ShaderLook
import dev.delicate.render.effect.SilhouetteRenderer
import dev.delicate.render.effect.SilhouetteStyle
import dev.delicate.util.input.Keys
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.Rarity
import net.minecraft.world.level.block.ShulkerBoxBlock

class ItemGlow :
    Module(
        name = "ItemGlow",
        description = "Soft neon glow, outline and tint around dropped items",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_GENERAL, PAGE_LOOK, PAGE_ITEMS)

    val allItems = bool("All Items", "Glow on every dropped item", true).on(page, PAGE_GENERAL)
    val defaultColor = color("Default Color", "Glow color for standard items", ModColor(255, 90, 150, 255)).on(page, PAGE_GENERAL)
    val useRarity = bool("Use Rarity", "Color non-special items by their vanilla rarity", false).on(page, PAGE_GENERAL)

    val shaderLook =
        ShaderLook(
            this,
            page,
            PAGE_LOOK,
            defaults = ShaderLook.Defaults(
                fillOpacity = 45,
                glowRadius = 14f,
                glowStrength = 1.1f,
                innerRadius = 4f,
                innerStrength = 0.6f,
                secondary = ModColor(255, 170, 220, 255),
            ),
        )

    private val style = SilhouetteStyle()

    val totems = bool("Totems", "Highlight Totems of Undying", true).on(page, PAGE_ITEMS)
    val totemColor = color("Totem Color", "Glow color for totems", ModColor(255, 215, 0, 255)).on(page, PAGE_ITEMS)

    val shulkers = bool("Shulkers", "Highlight all Shulker Boxes", true).on(page, PAGE_ITEMS)
    val shulkerColor = color("Shulker Color", "Glow color for shulkers", ModColor(255, 0, 255, 255)).on(page, PAGE_ITEMS)

    val books = bool("Enchanted Books", "Highlight Enchanted Books", true).on(page, PAGE_ITEMS)
    val bookColor = color("Book Color", "Glow color for enchanted books", ModColor(0, 255, 255, 255)).on(page, PAGE_ITEMS)

    val goldenApples = bool("Golden Apples", "Highlight Golden and Enchanted Golden Apples", true).on(page, PAGE_ITEMS)
    val gappleColor = color("GApple Color", "Glow color for golden apples", ModColor(255, 170, 0, 255)).on(page, PAGE_ITEMS)

    val netherite = bool("Netherite", "Highlight Netherite equipment and items", true).on(page, PAGE_ITEMS)
    val netheriteColor = color("Netherite Color", "Glow color for netherite", ModColor(160, 60, 255, 255)).on(page, PAGE_ITEMS)

    val crystals = bool("Crystals", "Highlight End Crystals and Respawn Anchors", true).on(page, PAGE_ITEMS)
    val crystalColor = color("Crystal Color", "Glow color for crystals", ModColor(255, 100, 200, 255)).on(page, PAGE_ITEMS)

    val allEnchanted = bool("All Enchanted", "Highlight any enchanted armor or tool", false).on(page, PAGE_ITEMS)
    val enchantedColor = color("Enchanted Color", "Glow color for enchanted items", ModColor(120, 150, 255, 255)).on(page, PAGE_ITEMS)

    val range = int("Range", "Max distance to highlight dropped items", 64, 8, 256).on(page, PAGE_ITEMS)

    fun composite() {
        if (!enabled) return
        shaderLook.applyTo(style)
        style.visibleOnly = false
        SilhouetteRenderer.composite(style, EntityMask.ITEMS)
    }

    fun glowColorFor(entity: Entity): Int? {
        if (!enabled || !SilhouetteRenderer.available) return null
        if (entity !is ItemEntity) return null

        val self = mc.player ?: return null
        val camPos = mc.gameRenderer.mainCamera().position()
        val maxDist = range.value.toDouble()
        if (entity.distanceToSqr(camPos) > maxDist * maxDist) return null

        val stack = entity.item
        return (rgbForStack(stack) ?: return null) or (0xFF shl 24)
    }

    /** Packed RGB of the glow for [stack], or null for none. */
    private fun rgbForStack(stack: ItemStack): Int? {
        if (stack.isEmpty) return null
        val item = stack.item

        if (totems.value && item === Items.TOTEM_OF_UNDYING) {
            return totemColor.value.rgb
        }

        if (shulkers.value && (item is BlockItem && item.block is ShulkerBoxBlock)) {
            return shulkerColor.value.rgb
        }

        if (books.value && item === Items.ENCHANTED_BOOK) {
            return bookColor.value.rgb
        }

        if (goldenApples.value && (item === Items.GOLDEN_APPLE || item === Items.ENCHANTED_GOLDEN_APPLE)) {
            return gappleColor.value.rgb
        }

        if (netherite.value && isNetherite(item)) {
            return netheriteColor.value.rgb
        }

        if (crystals.value && (item === Items.END_CRYSTAL || item === Items.RESPAWN_ANCHOR)) {
            return crystalColor.value.rgb
        }

        if (allEnchanted.value && isEnchanted(stack)) {
            return enchantedColor.value.rgb
        }

        if (allItems.value) {
            if (useRarity.value) {
                return when (stack.rarity) {
                    Rarity.COMMON -> 0xFFFFFF
                    Rarity.UNCOMMON -> 0xFFFF55
                    Rarity.RARE -> 0x55FFFF
                    Rarity.EPIC -> 0xFF55FF
                }
            }
            return defaultColor.value.rgb
        }

        return null
    }

    private fun isNetherite(item: Item): Boolean = item === Items.NETHERITE_INGOT ||
        item === Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE ||
        item === Items.NETHERITE_SWORD ||
        item === Items.NETHERITE_PICKAXE ||
        item === Items.NETHERITE_AXE ||
        item === Items.NETHERITE_SHOVEL ||
        item === Items.NETHERITE_HOE ||
        item === Items.NETHERITE_HELMET ||
        item === Items.NETHERITE_CHESTPLATE ||
        item === Items.NETHERITE_LEGGINGS ||
        item === Items.NETHERITE_BOOTS

    private fun isEnchanted(stack: ItemStack): Boolean {
        val enchantments = stack.get(DataComponents.ENCHANTMENTS)
        return enchantments != null && !enchantments.isEmpty
    }

    private companion object {
        const val PAGE_GENERAL = "General"
        const val PAGE_ITEMS = "Items"
        const val PAGE_LOOK = "Look"
    }
}
