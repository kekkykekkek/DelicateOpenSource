package dev.delicate.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import dev.delicate.account.SecretStore
import dev.delicate.module.setting.Binds
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.ColorSetting
import dev.delicate.module.setting.EntityListSetting
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.module.setting.IntSetting
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.ListKind
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.RangeSetting
import dev.delicate.module.setting.Setting
import dev.delicate.module.setting.StringSetting
import dev.delicate.render.ColorSource
import net.minecraft.resources.Identifier
import java.math.BigDecimal

/** What [SettingCodec.check] made of one value from a share code: the value to load, or why it does not fit. */
sealed interface Checked {
    /** [value] fits as it is; [droppedIds] ids in a list were left out because this build does not have them. */
    class Ok(
        val value: JsonElement,
        val droppedIds: Int = 0,
    ) : Checked

    class Refused(
        val reason: String,
    ) : Checked
}

/** How one setting is written to JSON and read back; configs and share codes both use it. */
object SettingCodec {
    /** The most ids a list setting takes from a config or a code, and the longest id. */
    const val MAX_LIST_ENTRIES = 2_048
    const val MAX_ID_CHARS = 128

    fun write(
        obj: JsonObject,
        setting: Setting<*>,
    ) {
        when (setting) {
            is BooleanSetting -> obj.addProperty(setting.name, setting.value)

            is IntSetting -> obj.addProperty(setting.name, setting.value)

            is FloatSetting -> obj.addProperty(setting.name, setting.value)

            is RangeSetting ->
                obj.add(
                    setting.name,
                    JsonObject().apply {
                        addProperty("min", setting.low)
                        addProperty("max", setting.high)
                    },
                )

            is EnumSetting -> obj.addProperty(setting.name, setting.current)

            is StringSetting -> obj.addProperty(setting.name, if (setting.secret) SecretStore.seal(setting.value) else setting.value)

            is KeybindSetting -> obj.addProperty(setting.name, setting.value)

            is EntityListSetting -> obj.add(setting.name, JsonArray().apply { setting.value.sorted().forEach(::add) })

            is ColorSetting -> {
                val c = JsonObject()
                c.addProperty("r", setting.custom.r)
                c.addProperty("g", setting.custom.g)
                c.addProperty("b", setting.custom.b)
                c.addProperty("a", setting.custom.a)
                c.addProperty("source", setting.source.name)
                c.addProperty("defaultSource", setting.defaultSource.name)
                obj.add(setting.name, c)
            }
        }
    }

    /** What [obj] saved for [setting], under its name or one it had before. */
    fun find(
        obj: JsonObject,
        setting: Setting<*>,
    ): JsonElement? = obj.get(setting.name) ?: setting.aliases.firstNotNullOfOrNull { obj.get(it) }

    /**
     * Applies one saved value, clamped to the setting's range; false when it does not fit. Clamps the exact value, so
     * an out-of-range number never wraps.
     */
    fun read(
        setting: Setting<*>,
        elem: JsonElement,
        keyFormat: String?,
    ): Boolean = runCatching {
        when (setting) {
            is BooleanSetting -> setting.value = elem.asBoolean

            is IntSetting -> setting.value = clamped(elem, setting.min, setting.max)

            is FloatSetting -> {
                val number = elem.asDouble
                require(number.isFinite())
                setting.value = number.toFloat().coerceIn(setting.min, setting.max)
            }

            is RangeSetting -> setting.value = readRange(elem, setting)

            is EnumSetting -> {
                val idx = setting.values.indexOf(elem.asString)
                require(idx >= 0)
                setting.value = idx
            }

            // A secret sealed on another computer or Windows account opens nowhere else: it comes back empty.
            is StringSetting -> setting.value = (if (setting.secret) SecretStore.open(elem.asString).orEmpty() else elem.asString).take(setting.maxLength)

            is KeybindSetting -> setting.value = Binds.load(elem.asInt, keyFormat)

            is EntityListSetting -> {
                val ids = elem.asJsonArray
                require(ids.size() <= MAX_LIST_ENTRIES)
                setting.value = ids.mapTo(LinkedHashSet()) { id -> id.asString.also { require(it.length <= MAX_ID_CHARS) } }
            }

            is ColorSetting -> {
                val c = elem.asJsonObject
                val own = setting.custom
                setting.setCustom(
                    ModColor(
                        c.get("r")?.let { clamped(it, 0, 255) } ?: own.r,
                        c.get("g")?.let { clamped(it, 0, 255) } ?: own.g,
                        c.get("b")?.let { clamped(it, 0, 255) } ?: own.b,
                        c.get("a")?.let { clamped(it, 0, 255) } ?: own.a,
                    ),
                )
                // Saves from before the palette carry neither, and were all Custom.
                val saved = ColorSource.of(c.get("source")?.asString ?: ColorSource.CUSTOM.name)
                val savedDefault = ColorSource.of(c.get("defaultSource")?.asString ?: ColorSource.CUSTOM.name)
                setting.loadSource(saved, savedDefault)
            }
        }
    }.isSuccess

    /**
     * Whether a share-code value fits [setting] exactly. Unlike [read] nothing is clamped: anything of the wrong type,
     * out of range or too long is refused, and text settings never travel. Never changes the setting; whatever it
     * accepts, [read] applies.
     */
    fun check(
        setting: Setting<*>,
        elem: JsonElement,
        known: (ListKind, String) -> Boolean,
    ): Checked = try {
        checkOrThrow(setting, elem, known)
    } catch (e: Exception) {
        Checked.Refused("does not fit ${setting.name}")
    }

    private fun checkOrThrow(
        setting: Setting<*>,
        elem: JsonElement,
        known: (ListKind, String) -> Boolean,
    ): Checked {
        val refused = Checked.Refused("does not fit ${setting.name}")
        return when (setting) {
            is BooleanSetting -> if (elem.isJsonPrimitive && elem.asJsonPrimitive.isBoolean) Checked.Ok(elem) else refused

            is IntSetting -> exact(elem)?.takeIf { it in setting.min..setting.max }?.let { Checked.Ok(JsonPrimitive(it)) } ?: refused

            is FloatSetting -> {
                if (!isNumber(elem) || !elem.asDouble.isFinite()) return refused
                val number = elem.asDouble.toFloat()
                if (number.isFinite() && number in setting.min..setting.max) Checked.Ok(JsonPrimitive(number)) else refused
            }

            is RangeSetting -> {
                val (a, b) = span(elem) ?: return refused
                val inside = setting.lowest..setting.highest
                if (a !in inside || b !in inside) return refused
                Checked.Ok(
                    JsonObject().apply {
                        addProperty("min", minOf(a, b))
                        addProperty("max", maxOf(a, b))
                    },
                )
            }

            is EnumSetting -> if (isText(elem) && elem.asString in setting.values) Checked.Ok(elem) else refused

            is KeybindSetting -> exact(elem)?.let { Checked.Ok(JsonPrimitive(it)) } ?: refused

            is StringSetting -> Checked.Refused("text never travels in a share code")

            is EntityListSetting -> {
                if (!elem.isJsonArray) return refused
                val ids = elem.asJsonArray
                if (ids.size() > MAX_LIST_ENTRIES) return refused
                val kept = JsonArray()
                var dropped = 0
                for (id in ids) {
                    if (!isText(id)) return refused
                    val text = id.asString
                    if (text.length > MAX_ID_CHARS || Identifier.tryParse(text) == null) return refused
                    if (known(setting.kind, text)) kept.add(text) else dropped++
                }
                Checked.Ok(kept, dropped)
            }

            is ColorSetting -> {
                if (!elem.isJsonObject) return refused
                val c = elem.asJsonObject
                for (channel in listOf("r", "g", "b", "a")) {
                    val value = c.get(channel) ?: continue
                    if (exact(value)?.takeIf { it in 0..255 } == null) return refused
                }
                for (key in listOf("source", "defaultSource")) {
                    val value = c.get(key) ?: continue
                    if (!isText(value)) return refused
                }
                Checked.Ok(c.deepCopy())
            }
        }
    }

    private fun isNumber(elem: JsonElement) = elem.isJsonPrimitive && elem.asJsonPrimitive.isNumber

    private fun isText(elem: JsonElement) = elem.isJsonPrimitive && elem.asJsonPrimitive.isString

    /** [elem] as an Int when it is a number with no fraction inside Int's range, else null. Gson's asInt would wrap or cut it. */
    internal fun exactInt(elem: JsonElement): Int? = exact(elem)

    private fun exact(elem: JsonElement): Int? {
        if (!isNumber(elem)) return null
        return runCatching { elem.asBigDecimal.stripTrailingZeros().takeIf { it.scale() <= 0 }?.intValueExact() }.getOrNull()
    }

    /** [elem] as a whole number clamped into [min]..[max] from its exact value. */
    private fun clamped(
        elem: JsonElement,
        min: Int,
        max: Int,
    ): Int {
        val number = elem.asBigDecimal
        return when {
            number > BigDecimal.valueOf(max.toLong()) -> max
            number < BigDecimal.valueOf(min.toLong()) -> min
            else -> number.toInt()
        }
    }

    /** The two ends a share code gives a span: {"min", "max"}, one whole number for both, or text such as "50-120". */
    private fun span(elem: JsonElement): Pair<Int, Int>? {
        if (elem.isJsonObject) {
            val o = elem.asJsonObject
            return (exact(o.get("min") ?: return null) ?: return null) to (exact(o.get("max") ?: return null) ?: return null)
        }
        if (isNumber(elem)) return exact(elem)?.let { it to it }
        if (isText(elem)) return RangeSetting.bounds(elem.asString)
        return null
    }

    /**
     * A span saved as {"min", "max"}. A single number is used for both ends, and text such as "50-120" is parsed as a
     * command would.
     */
    private fun readRange(
        elem: JsonElement,
        setting: RangeSetting,
    ): IntRange {
        val lo = setting.lowest
        val hi = setting.highest
        if (elem.isJsonObject) {
            val o = elem.asJsonObject
            return clamped(o.get("min"), lo, hi)..clamped(o.get("max"), lo, hi)
        }
        val primitive = elem.asJsonPrimitive
        if (primitive.isNumber) return clamped(primitive, lo, hi).let { it..it }
        val (a, b) = RangeSetting.bounds(primitive.asString) ?: throw IllegalArgumentException("not a span")
        return minOf(a, b)..maxOf(a, b)
    }
}
