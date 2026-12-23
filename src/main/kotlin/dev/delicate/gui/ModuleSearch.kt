package dev.delicate.gui

import dev.delicate.module.Module
import dev.delicate.module.setting.Setting

/** What the ClickGUI's search finds: a module by its name, a name it had before or its settings' names, ignoring case and spacing. */
internal object ModuleSearch {
    private var cachedFor: String? = null
    private val hits = HashMap<Module, List<Setting<*>>>()

    /** The query as compared: letters and digits only, so "place range" finds PlaceRange. */
    private fun key(text: String) = Setting.normalize(text)

    fun matches(
        module: Module,
        query: String,
    ): Boolean = nameMatches(module, query) || settingHits(module, query).isNotEmpty()

    private fun nameMatches(
        module: Module,
        query: String,
    ): Boolean {
        val wanted = key(query)
        // A query of only symbols falls back to a plain match rather than matching everything.
        if (wanted.isEmpty()) return module.name.contains(query, ignoreCase = true)
        return key(module.name).contains(wanted) || module.oldNames.any { key(it).contains(wanted) }
    }

    /** Whether [setting]'s name holds the query, to pick it out in the list. */
    fun hits(
        setting: Setting<*>,
        query: String,
    ): Boolean {
        val wanted = key(query)
        return wanted.isNotEmpty() && key(setting.name).contains(wanted)
    }

    /** The settings that brought [module] into the results when its own name did not; null otherwise. */
    fun openedBy(
        module: Module,
        query: String,
    ): List<Setting<*>>? {
        if (query.isBlank() || nameMatches(module, query)) return null
        return settingHits(module, query).takeIf { it.isNotEmpty() }
    }

    private fun settingHits(
        module: Module,
        query: String,
    ): List<Setting<*>> {
        if (query != cachedFor) {
            hits.clear()
            cachedFor = query
        }
        return hits.getOrPut(module) { module.settings.filter { hits(it, query) } }
    }
}
