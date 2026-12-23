package dev.delicate.util.player

import dev.delicate.module.setting.StringSetting
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.ItemStack

/** An item list typed into a text setting: ids separated by commas, spaces or semicolons, `minecraft:` optional. */
class ItemList(
    private val setting: StringSetting,
) {
    private var parsedFrom: String? = null
    private var ids: Set<String> = emptySet()

    val isEmpty: Boolean get() = refreshed().isEmpty()

    operator fun contains(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        return BuiltInRegistries.ITEM.getKey(stack.item).toString() in refreshed()
    }

    private fun refreshed(): Set<String> {
        val raw = setting.value
        if (raw != parsedFrom) {
            parsedFrom = raw
            ids =
                raw
                    .split(',', ' ', ';')
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .map { if (':' in it) it else "minecraft:$it" }
                    .toSet()
        }
        return ids
    }
}
