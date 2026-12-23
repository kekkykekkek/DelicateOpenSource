package dev.delicate.command.commands

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.exceptions.CommandSyntaxException
import dev.delicate.DelicateMod
import dev.delicate.command.Command
import net.minecraft.commands.arguments.item.ItemParser
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.NbtOps
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.tags.EnchantmentTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper

/** Hotbar slot index to the inventory menu slot a creative packet names. */
private const val HOTBAR_MENU_START = 36
private const val HOTBAR_SIZE = 9
private const val CHAT_LIMIT = 240

/** Puts [stack] into hotbar [slot] in creative mode, on both sides. */
private fun creativeSet(
    slot: Int,
    stack: ItemStack,
) {
    val mc = DelicateMod.mc
    val player = mc.player ?: return
    player.inventory.setItem(slot, stack)
    mc.gameMode?.handleCreativeModeItemAdd(stack, HOTBAR_MENU_START + slot)
}

class NbtCommand : Command("nbt", "Show the held item's data, or copy it", ".nbt [copy]", "components") {
    override fun execute(args: List<String>) {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        val stack = player.mainHandItem
        if (stack.isEmpty) return error("Hold an item first")
        val ops = player.registryAccess().createSerializationContext(NbtOps.INSTANCE)
        val tag = ItemStack.CODEC.encodeStart(ops, stack).result().orElse(null) ?: return error("This item could not be written out")
        val text = tag.toString()
        if (args.firstOrNull()?.lowercase() == "copy") {
            mc.keyboardHandler.clipboard = text
            chat("§aCopied §f${text.length} §acharacters of item data")
            return
        }
        val shown = if (text.length > CHAT_LIMIT) text.take(CHAT_LIMIT) + "§7... (${text.length} long, §f.nbt copy§7 for all of it)" else text
        chat("§f$shown")
    }
}

class GiveCommand : Command("give", "Creative mode: give yourself any item, with components", ".give <item[components]> [count]", "i") {
    override fun execute(args: List<String>) {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        if (!player.hasInfiniteMaterials()) return error("Only works in creative mode")
        if (args.isEmpty()) return error("Usage: $usage")
        val count = args.last().toIntOrNull()
        val itemText = (if (count != null && args.size > 1) args.dropLast(1) else args).joinToString(" ")
        val stack =
            try {
                ItemParser(player.registryAccess()).parse(StringReader(itemText)).let { net.minecraft.commands.arguments.item.ItemInput(it.item(), it.components()).createItemStack(count ?: 1, false) }
            } catch (e: CommandSyntaxException) {
                return error(e.message ?: "Could not read §f$itemText")
            }
        val slot = (0 until HOTBAR_SIZE).firstOrNull { player.inventory.getItem(it).isEmpty } ?: player.inventory.selectedSlot
        creativeSet(slot, stack)
        chat("§aGave §f${stack.count}x ${stack.hoverName.string} §ain slot §f${slot + 1}")
    }
}

class EnchantCommand : Command("enchant", "Creative mode: enchant the held item, past the normal levels too", ".enchant <enchantment|all> [level]") {
    override fun execute(args: List<String>) {
        val mc = DelicateMod.mc
        val player = mc.player ?: return
        if (!player.hasInfiniteMaterials()) return error("Only works in creative mode")
        val name = args.firstOrNull()?.lowercase() ?: return error("Usage: $usage")
        val level = args.getOrNull(1)?.let { it.toIntOrNull() ?: return error("§f$it §cis not a level") }
        if (level != null && level !in 1..MAX_LEVEL) return error("Levels go from 1 to $MAX_LEVEL")
        val stack = player.mainHandItem.copy()
        if (stack.isEmpty) return error("Hold an item first")

        val registry = player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
        val chosen: List<Holder<Enchantment>> =
            if (name == "all") {
                registry.listElements().filter { !it.`is`(EnchantmentTags.CURSE) && it.value().canEnchant(stack) }.toList()
            } else {
                val id = Identifier.tryParse(if (':' in name) name else "minecraft:$name") ?: return error("Unknown enchantment §f$name")
                listOf(registry.get(ResourceKey.create(Registries.ENCHANTMENT, id)).orElse(null) ?: return error("Unknown enchantment §f$name"))
            }
        if (chosen.isEmpty()) return error("Nothing applies to this item")

        EnchantmentHelper.updateEnchantments(stack) { enchantments ->
            for (holder in chosen) enchantments.set(holder, level ?: holder.value().maxLevel)
        }
        creativeSet(player.inventory.selectedSlot, stack)
        chat("§aEnchanted with §f${chosen.size} §aenchantment${if (chosen.size == 1) "" else "s"}")
    }

    private companion object {
        const val MAX_LEVEL = 255
    }
}
