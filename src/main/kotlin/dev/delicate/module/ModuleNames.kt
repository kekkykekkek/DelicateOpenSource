package dev.delicate.module

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Modules by name, current or one they had before a rename, so old configs, codes, binds and commands still reach them. */
object ModuleNames {
    /**
     * The module called [name], ignoring case. Current names come before old ones, and built-in modules before plugins.
     * A plugin's module can also be named by its [key], `<plugin id>:<name>`.
     */
    fun find(
        modules: List<Module>,
        name: String,
    ): Module? {
        if (':' in name) {
            val squeezed = name.replace(" ", "")
            return modules.firstOrNull { it.pluginOwner != null && key(it).replace(" ", "").equals(squeezed, ignoreCase = true) }
        }
        return modules.firstOrNull { it.pluginOwner == null && it.name.equals(name, ignoreCase = true) }
            ?: modules.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: modules.firstOrNull { module -> module.oldNames.any { it.equals(name, ignoreCase = true) } }
    }

    /** What configs and codes save [module] under: its name, or `<plugin id>:<name>` for a plugin's, so the two never clash. */
    fun key(module: Module): String = module.pluginOwner?.let { "$it:${module.name}" } ?: module.name

    /** What [modulesObj] saved for [module]: under its [key], or else the first old name it was saved under. */
    fun entry(
        modulesObj: JsonObject,
        module: Module,
    ): JsonElement? = modulesObj.get(key(module)) ?: module.oldNames.firstNotNullOfOrNull { modulesObj.get(it) }
}
