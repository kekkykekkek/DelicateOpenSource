package dev.delicate.module.setting

import dev.delicate.module.Module
import dev.delicate.render.ColorSource

/** A module's settings declared in a class of their own, with the module's builders; each joins [module]'s list as it is made. */
abstract class SettingGroup(
    module: Module,
) {
    private val settings = module.settings

    protected fun bool(
        name: String,
        description: String = "",
        default: Boolean = false,
    ) = BooleanSetting(name, description, default).also { settings.add(it) }

    protected fun int(
        name: String,
        description: String = "",
        default: Int,
        min: Int,
        max: Int,
    ) = IntSetting(name, description, default, min, max).also { settings.add(it) }

    protected fun float(
        name: String,
        description: String = "",
        default: Float,
        min: Float,
        max: Float,
    ) = FloatSetting(name, description, default, min, max).also { settings.add(it) }

    protected fun color(
        name: String,
        description: String = "",
        default: ModColor = ModColor(),
        sync: ColorSource = ColorSource.CUSTOM,
    ) = ColorSetting(name, description, default, sync).also { settings.add(it) }

    protected fun enum(
        name: String,
        values: List<String>,
        default: Int = 0,
        description: String = "",
    ) = EnumSetting(name, description, values.toTypedArray(), default).also { settings.add(it) }

    /** A block picker, saved as registry ids. */
    protected fun blocks(
        name: String,
        description: String = "",
        default: Set<String> = emptySet(),
    ) = EntityListSetting(name, description, default, ListKind.BLOCKS).also { settings.add(it) }

    /** A Page selector: declare it before the settings, then place each with `.on(page, section)`. */
    protected fun pages(vararg sections: String) = enum("Page", sections.toList(), 0, "Which group of settings to show")
}
