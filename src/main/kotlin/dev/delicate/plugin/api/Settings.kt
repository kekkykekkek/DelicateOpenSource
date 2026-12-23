package dev.delicate.plugin.api

import dev.delicate.config.ConfigManager
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.StringSetting
import dev.delicate.module.setting.ColorSetting as HostColorSetting
import dev.delicate.module.setting.FloatSetting as HostFloatSetting
import dev.delicate.module.setting.IntSetting as HostIntSetting

enum class ModuleCategory { MOVEMENT, COMBAT, GHOST, EXPLOITS, RENDER, PLAYER, WORLD, MISC, CLIENT }

class BoolSetting internal constructor(
    private val host: BooleanSetting,
) {
    var value: Boolean
        get() = host.value
        set(v) {
            host.value = v
            ConfigManager.markDirty()
        }
}

class IntSetting internal constructor(
    private val host: HostIntSetting,
) {
    val min: Int get() = host.min
    val max: Int get() = host.max
    var value: Int
        get() = host.value
        set(v) {
            host.value = v.coerceIn(host.min, host.max)
            ConfigManager.markDirty()
        }
}

class FloatSetting internal constructor(
    private val host: HostFloatSetting,
) {
    val min: Float get() = host.min
    val max: Float get() = host.max
    var value: Float
        get() = host.value
        set(v) {
            if (!v.isNaN()) host.value = v.coerceIn(host.min, host.max)
            ConfigManager.markDirty()
        }
}

class ChoiceSetting internal constructor(
    private val host: EnumSetting,
) {
    val options: List<String> get() = host.values.toList()
    var value: String
        get() = host.current
        set(v) {
            val index = host.values.indexOf(v)
            if (index >= 0) host.value = index
            ConfigManager.markDirty()
        }
}

class ColorSetting internal constructor(
    private val host: HostColorSetting,
) {
    /** ARGB. */
    var value: Int
        get() = host.value.argb
        set(v) {
            host.custom.a = (v ushr 24) and 0xFF
            host.custom.r = (v shr 16) and 0xFF
            host.custom.g = (v shr 8) and 0xFF
            host.custom.b = v and 0xFF
            ConfigManager.markDirty()
        }
}

class TextSetting internal constructor(
    private val host: StringSetting,
) {
    var value: String
        get() = host.value
        set(v) {
            host.value = v.take(host.maxLength)
            ConfigManager.markDirty()
        }
}
