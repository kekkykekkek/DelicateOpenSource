package dev.delicate.gui

import dev.delicate.module.setting.ListKind
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/** Every entity type the game knows, for the entity picker, sorted by the name players see. */
object EntityTypes {
    class Entry(
        val id: String,
        val name: String,
    ) {
        /** Lower-case name and id together, so "golem" and "iron_golem" both find Iron Golem. */
        val search = "${name.lowercase()} $id"
    }

    /** Built on first use: the registry is complete by the time anyone opens the GUI. */
    private val all: List<Entry> by lazy {
        BuiltInRegistries.ENTITY_TYPE
            .map { type -> Entry(idOf(type), type.description.string) }
            .sortedBy { it.name.lowercase() }
    }

    /** The id a picker stores for [type], e.g. "minecraft:zombie". */
    fun idOf(type: EntityType<*>): String = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()

    private val blocks: List<Entry> by lazy {
        BuiltInRegistries.BLOCK
            .filter { !it.defaultBlockState().isAir }
            .map { block -> Entry(BuiltInRegistries.BLOCK.getKey(block).toString(), block.name.string) }
            .sortedBy { it.name.lowercase() }
    }

    private val items: List<Entry> by lazy {
        BuiltInRegistries.ITEM
            .filter { it != Items.AIR }
            .map { item -> Entry(BuiltInRegistries.ITEM.getKey(item).toString(), ItemStack(item).hoverName.string) }
            .sortedBy { it.name.lowercase() }
    }

    private var lastQuery: String? = null
    private var lastKind = ListKind.ENTITIES
    private var lastMatches: List<Entry> = emptyList()

    /** The entries of [kind]'s registry whose name or id contains [query]. */
    fun matching(
        kind: ListKind,
        query: String,
    ): List<Entry> {
        if (kind == ListKind.ENTITIES) return matching(query)
        if (query == lastQuery && kind == lastKind) return lastMatches
        val source = if (kind == ListKind.BLOCKS) blocks else items
        val q = query.trim().lowercase()
        lastMatches = if (q.isEmpty()) source else source.filter { q in it.search }
        lastQuery = query
        lastKind = kind
        return lastMatches
    }

    /** The types whose name or id contains [query]; the GUI asks every frame, so the last answer is kept. */
    fun matching(query: String): List<Entry> {
        if (query == lastQuery && lastKind == ListKind.ENTITIES) return lastMatches
        val q = query.trim().lowercase()
        lastMatches = if (q.isEmpty()) all else all.filter { q in it.search }
        lastQuery = query
        lastKind = ListKind.ENTITIES
        return lastMatches
    }
}
