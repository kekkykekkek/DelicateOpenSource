package dev.delicate.module.setting

import dev.delicate.module.Faults
import dev.delicate.render.ColorSource
import dev.delicate.render.ColorSync
import dev.delicate.util.input.Keys
import dev.delicate.util.trimmedDecimal
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block

sealed class Setting<T>(
    val name: String,
    val description: String,
    initial: T,
) {
    /** The value the module reads. Setting a different one counts as a change. */
    open var value: T = initial
        set(new) {
            if (field == new) return
            field = new
            changed()
        }

    private val defaultValue: T = initial

    /** Goes up by one with every change, so a reader can tell whether anything moved since it last looked. */
    var revision = 0
        private set

    private var listeners: List<() -> Unit> = emptyList()

    /** Names this setting was saved under before, tried when a config lacks [name]. */
    var aliases: List<String> = emptyList()
        internal set

    /** Whether the GUI shows this setting. Hidden settings still save and load. */
    var visibility: () -> Boolean = { true }

    val isVisible: Boolean
        get() =
            try {
                visibility()
            } catch (_: Throwable) {
                true
            }

    /** Back to the value the module declared. */
    open fun reset() {
        value = defaultValue
    }

    /** Still at the value the module declared: a shared config leaves these out. */
    open val isDefault: Boolean get() = value == defaultValue

    internal fun addListener(listener: () -> Unit) {
        listeners = listeners + listener
    }

    /** Tells everyone watching that the value changed; called by the setter, and after an edit made in place. */
    fun changed() {
        revision++
        for (listener in listeners) {
            try {
                listener()
            } catch (t: Throwable) {
                Faults.report(this, t)
            }
        }
        onAnyChange?.invoke(this)
    }

    /** The value as text, in the form [parse] reads back. */
    abstract fun format(): String

    /** Sets the value from typed text: null when it took, otherwise what was wrong with it. */
    abstract fun parse(text: String): String?

    override fun toString() = name

    companion object {
        /** Told about every change to any setting; the config uses it to know there is something to save. */
        @JvmStatic
        var onAnyChange: ((Setting<*>) -> Unit)? = null

        /** Letters and digits only, lowercased: how typed names and options are compared. */
        fun normalize(text: String): String = text.filter { it.isLetterOrDigit() }.lowercase()
    }
}

/** Shows this setting only while [predicate] holds. */
fun <S : Setting<*>> S.visibleWhen(predicate: () -> Boolean): S = apply { visibility = predicate }

/** Shows this setting on [section] of a module's [page] selector, and only while [extra] holds. */
@JvmOverloads
fun <S : Setting<*>> S.on(
    page: EnumSetting,
    section: String,
    extra: () -> Boolean = { true },
): S = visibleWhen { page.current == section && extra() }

/** Runs [listener] after every change to this setting, whether from the GUI, a command or a config load. */
fun <S : Setting<*>> S.onChange(listener: () -> Unit): S = apply { addListener(listener) }

/** Keeps configs saved under [old] names loading into this setting after a rename. */
fun <S : Setting<*>> S.alias(vararg old: String): S = apply { aliases = aliases + old }

/** Lets a property stand for a setting's value: `var blur by bool(...)`. */
operator fun <T> Setting<T>.getValue(
    thisRef: Any?,
    property: kotlin.reflect.KProperty<*>,
): T = value

operator fun <T> Setting<T>.setValue(
    thisRef: Any?,
    property: kotlin.reflect.KProperty<*>,
    new: T,
) {
    value = new
}

class BooleanSetting(
    name: String,
    description: String,
    default: Boolean = false,
) : Setting<Boolean>(name, description, default) {
    fun toggle() {
        value = !value
    }

    override fun format() = if (value) "on" else "off"

    override fun parse(text: String): String? {
        value =
            when (Setting.normalize(text)) {
                "on", "true", "yes", "1", "enable", "enabled" -> true
                "off", "false", "no", "0", "disable", "disabled" -> false
                "toggle" -> !value
                else -> return "Use on, off or toggle"
            }
        return null
    }
}

class IntSetting(
    name: String,
    description: String,
    default: Int,
    val min: Int,
    val max: Int,
) : Setting<Int>(name, description, default) {
    val fraction get() = (value - min).toFloat() / (max - min).toFloat()

    fun setFromFraction(f: Float) {
        value = (min + (max - min) * f.coerceIn(0f, 1f)).toInt()
    }

    override fun format() = value.toString()

    override fun parse(text: String): String? {
        val number = text.trim().toIntOrNull() ?: return "$text is not a whole number"
        if (number !in min..max) return "$name goes from $min to $max"
        value = number
        return null
    }
}

class FloatSetting(
    name: String,
    description: String,
    default: Float,
    val min: Float,
    val max: Float,
) : Setting<Float>(name, description, default) {
    val fraction get() = (value - min) / (max - min)

    fun setFromFraction(f: Float) {
        value = min + (max - min) * f.coerceIn(0f, 1f)
    }

    override fun format() = trimmedDecimal(value)

    override fun parse(text: String): String? {
        val number = text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() } ?: return "$text is not a number"
        if (number < min || number > max) return "$name goes from ${trimmedDecimal(min)} to ${trimmedDecimal(max)}"
        value = number
        return null
    }
}

/**
 * A span of whole numbers between [lowest] and [highest], picked with two handles on one slider. The value is always in
 * bounds, low end first.
 */
class RangeSetting(
    name: String,
    description: String,
    defaultLow: Int,
    defaultHigh: Int,
    val lowest: Int,
    val highest: Int,
) : Setting<IntRange>(name, description, ordered(defaultLow, defaultHigh, lowest, highest)) {
    override var value: IntRange
        get() = super.value
        set(new) {
            super.value = ordered(new.first, new.last, lowest, highest)
        }

    /** The low end of the span. */
    val low: Int get() = value.first

    /** The high end of the span. */
    val high: Int get() = value.last

    /** Moves the low end, never past the high one. */
    fun setLow(v: Int) {
        value = v.coerceIn(lowest, high)..high
    }

    /** Moves the high end, never below the low one. */
    fun setHigh(v: Int) {
        value = low..v.coerceIn(low, highest)
    }

    fun fractionOf(v: Int): Float = if (highest == lowest) 0f else (v - lowest).toFloat() / (highest - lowest).toFloat()

    /** The whole number at [f] along the slider, rounded down like [IntSetting.setFromFraction]. */
    fun valueAt(f: Float): Int = (lowest + (highest - lowest) * f.coerceIn(0f, 1f)).toInt()

    /** A number picked at random from the span, both ends included. */
    fun pick(): Int = value.random()

    override fun format() = "$low-$high"

    /** "50-120", "50 120" or "50..120" for a span, or one number such as "80" for a span of just that. */
    override fun parse(text: String): String? {
        val (a, b) = bounds(text) ?: return "Use two whole numbers, as in $lowest-$highest, or one"
        if (a !in lowest..highest || b !in lowest..highest) return "$name goes from $lowest to $highest"
        value = minOf(a, b)..maxOf(a, b)
        return null
    }

    companion object {
        private val SPAN = Regex("""(-?\d+)\s*(?:\.\.|-|–|,|to|\s)\s*(-?\d+)""")

        /** The two numbers [text] names, in the order written; one number counts for both. Null when it is not a span. */
        fun bounds(text: String): Pair<Int, Int>? {
            val trimmed = text.trim()
            trimmed.toIntOrNull()?.let { return it to it }
            val match = SPAN.matchEntire(trimmed) ?: return null
            val a = match.groupValues[1].toIntOrNull() ?: return null
            val b = match.groupValues[2].toIntOrNull() ?: return null
            return a to b
        }

        /** [a] to [b] put in order and inside [lowest]..[highest]. */
        fun ordered(
            a: Int,
            b: Int,
            lowest: Int,
            highest: Int,
        ): IntRange = minOf(a, b).coerceIn(lowest, highest)..maxOf(a, b).coerceIn(lowest, highest)
    }
}

data class ModColor(
    var r: Int = 119,
    var g: Int = 68,
    var b: Int = 255,
    var a: Int = 255,
) {
    val argb: Int get() = (a shl 24) or rgb

    /** Packed 0xRRGGBB, without alpha. */
    val rgb: Int get() = (r shl 16) or (g shl 8) or b

    /** Packed ARGB with [alpha] in place of this colour's own. */
    fun argb(alpha: Int): Int = (alpha.coerceIn(0, 255) shl 24) or rgb

    fun channel(i: Int) = when (i) {
        0 -> r
        1 -> g
        2 -> b
        else -> a
    }

    fun setChannel(
        i: Int,
        v: Int,
    ) {
        when (i) {
            0 -> r = v
            1 -> g = v
            2 -> b = v
            else -> a = v
        }
    }

    fun fractionOf(i: Int) = channel(i) / 255f

    fun setFromFraction(
        i: Int,
        f: Float,
    ) = setChannel(i, (f.coerceIn(0f, 1f) * 255f).toInt())
}

class ColorSetting(
    name: String,
    description: String,
    default: ModColor = ModColor(),
    /** Where the colour comes from until the user picks otherwise: a friend colour starts on the palette's Friend. */
    val defaultSource: ColorSource = ColorSource.CUSTOM,
    /** False for colours read straight from [custom], like the GUI theme's, which a palette source would not reach. */
    val syncable: Boolean = true,
) : Setting<ModColor>(name, description, default) {
    /** Where the colour comes from. Custom is this setting's own picker. */
    var source: ColorSource = defaultSource
        set(new) {
            if (field == new) return
            field = new
            changed()
        }

    /** The colour the picker edits; change it through [setRgb], [setAlpha] or [setCustom] so watchers hear of it. */
    val custom: ModColor get() = super.value

    /** Its own scratch, so two synced settings read in one frame cannot alias. */
    private val resolved = ModColor()

    /** Scratch for [at], apart from [resolved] so a caller can hold both. */
    private val placed = ModColor()

    /** A copy, because the picker writes into the stored colour in place. */
    private val defaultColor = default.copy()

    fun setRgb(
        r: Int,
        g: Int,
        b: Int,
    ) {
        val c = custom
        if (c.r == r && c.g == g && c.b == b) return
        c.r = r
        c.g = g
        c.b = b
        changed()
    }

    fun setAlpha(a: Int) {
        val clamped = a.coerceIn(0, 255)
        if (custom.a == clamped) return
        custom.a = clamped
        changed()
    }

    /** Copies all four channels of [color] into the picker's colour. */
    fun setCustom(color: ModColor) {
        val c = custom
        if (c == color) return
        c.r = color.r.coerceIn(0, 255)
        c.g = color.g.coerceIn(0, 255)
        c.b = color.b.coerceIn(0, 255)
        c.a = color.a.coerceIn(0, 255)
        changed()
    }

    override fun reset() {
        setCustom(defaultColor)
        source = defaultSource
    }

    override val isDefault: Boolean get() = source == defaultSource && custom == defaultColor

    /**
     * Applies a saved source, given the default it was saved under. A colour left on its old default follows today's
     * default instead. Call after the channels are loaded.
     */
    fun loadSource(
        saved: ColorSource,
        savedDefault: ColorSource,
    ) {
        source = if (saved == savedDefault && custom == defaultColor) defaultSource else saved
    }

    /**
     * The colour for something at [phase]: when synced to the rainbow or gradient, each unit of phase moves along the
     * sweep by the palette's Spread. Any other source gives [value]. Pass something that changes steadily with place,
     * like `x + z`.
     */
    fun at(phase: Double): ModColor {
        if (source != ColorSource.RAINBOW && source != ColorSource.GRADIENT) return value
        return ColorSync.resolve(source, super.value.a, placed, phase)
    }

    /** The colour to draw with: the stored one, or whatever the palette currently means. */
    override var value: ModColor
        get() {
            val own = super.value
            if (source == ColorSource.CUSTOM) return own
            return ColorSync.resolve(source, own.a, resolved)
        }
        set(value) {
            super.value = value
        }

    override fun format(): String {
        if (source != ColorSource.CUSTOM) return if (custom.a == 255) source.display else "${source.display}, alpha ${custom.a}"
        val c = custom
        val hex = "#%02X%02X%02X".format(c.r, c.g, c.b)
        return if (c.a == 255) hex else hex + "%02X".format(c.a)
    }

    override fun parse(text: String): String? {
        val trimmed = text.trim()
        if (syncable) {
            ColorSource.entries.firstOrNull { Setting.normalize(it.display) == Setting.normalize(trimmed) }?.let {
                source = it
                return null
            }
        }
        val sources = if (syncable) " or one of: " + ColorSource.entries.joinToString(", ") { it.display.lowercase() } else ""
        val parsed = parseColor(trimmed) ?: return "Use #RRGGBB, #RRGGBBAA or r,g,b[,a]$sources"
        setCustom(parsed)
        source = ColorSource.CUSTOM
        return null
    }

    private fun parseColor(text: String): ModColor? {
        if (text.startsWith("#")) {
            val hex = text.drop(1)
            val digits = if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex
            if (digits.length != 6 && digits.length != 8) return null
            val packed = digits.toLongOrNull(16) ?: return null
            return if (digits.length == 6) {
                ModColor((packed shr 16 and 0xFF).toInt(), (packed shr 8 and 0xFF).toInt(), (packed and 0xFF).toInt(), custom.a)
            } else {
                ModColor((packed shr 24 and 0xFF).toInt(), (packed shr 16 and 0xFF).toInt(), (packed shr 8 and 0xFF).toInt(), (packed and 0xFF).toInt())
            }
        }
        val parts = text.split(',').map { it.trim().toIntOrNull() ?: return null }
        if (parts.size !in 3..4 || parts.any { it !in 0..255 }) return null
        return ModColor(parts[0], parts[1], parts[2], parts.getOrElse(3) { custom.a })
    }
}

/**
 * A single line of text, edited inline in the ClickGUI. A [secret] one is sealed in saved configs and never shown in
 * full. Share codes leave out every text setting.
 */
class StringSetting(
    name: String,
    description: String,
    default: String = "",
    val maxLength: Int = 128,
    val secret: Boolean = false,
) : Setting<String>(name, description, default.take(maxLength)) {
    override fun format() = if (secret) masked(value) else value

    override fun parse(text: String): String? {
        if (secret && Setting.normalize(text) in setOf("clear", "none")) {
            value = ""
            return null
        }
        if (text.length > maxLength) return "$name takes at most $maxLength characters"
        value = text
        return null
    }

    companion object {
        /** How a secret shows: set or not, and its last few characters, enough to tell two apart. */
        fun masked(value: String): String = when {
            value.isEmpty() -> ""
            value.length <= SHOWN_TAIL * 2 -> "set"
            else -> "set (...${value.takeLast(SHOWN_TAIL)})"
        }

        private const val SHOWN_TAIL = 4
    }
}

class EnumSetting(
    name: String,
    description: String,
    values: Array<out String>,
    default: Int = 0,
) : Setting<Int>(name, description, default.coerceIn(0, (values.size - 1).coerceAtLeast(0))) {
    var values: Array<out String> = values
        private set

    val current: String get() = values[value.coerceIn(0, values.size - 1)]

    fun next() {
        value = (value + 1) % values.size
    }

    /** Swaps the option list for one discovered at runtime, keeping the selection if its label survives the swap. */
    fun replaceValues(next: List<String>) {
        if (next.isEmpty()) return

        val selected = current
        values = next.toTypedArray()
        value = next.indexOf(selected).coerceAtLeast(0)
    }

    override fun format() = current

    override fun parse(text: String): String? {
        val wanted = Setting.normalize(text)
        val index = values.indexOfFirst { Setting.normalize(it) == wanted }
        if (index < 0) return "$name is one of: ${values.joinToString(", ")}"
        value = index
        return null
    }
}

/**
 * A key or mouse button, packed as [Binds] describes. [combos] also allows a Ctrl/Shift/Alt combo and hold, which only
 * a module's own toggle bind acts on.
 */
class KeybindSetting(
    name: String,
    description: String,
    default: Int = Keys.UNKNOWN,
    val combos: Boolean = false,
) : Setting<Int>(name, description, default) {
    val isBound: Boolean get() = Binds.isValid(value)

    /** Presses not yet taken, counted from the input callback so a tap shorter than a tick still counts. */
    private var presses = 0

    fun clear() {
        value = Keys.UNKNOWN
    }

    /** Whether the key or button is held right now. */
    fun isDown(): Boolean = isBound && Binds.isDown(value)

    /**
     * Whether it is held: from a press with no screen open until release. The window sends the release itself when it
     * loses focus, so this never sticks.
     */
    var held = false
        private set

    /** The key or button went down with no screen open; [dev.delicate.module.ModuleManager] calls this. */
    fun pressed() {
        presses++
        held = true
    }

    fun released() {
        held = false
    }

    /** Whether it was pressed since the last call, which forgets the presses. */
    fun takePress(): Boolean {
        val any = presses > 0
        presses = 0
        return any
    }

    override fun format() = if (isBound) Binds.label(value) else "none"

    override fun parse(text: String): String? {
        if (Setting.normalize(text) in setOf("none", "clear", "unbind")) {
            clear()
            return null
        }
        value = Binds.parse(text) ?: return "Unknown key $text"
        return null
    }
}

/** Which registry a list setting picks from. */
enum class ListKind(
    val noun: String,
) {
    ENTITIES("entity"),
    BLOCKS("block"),
    ITEMS("item"),
}

/** A chosen set of registry ids ("minecraft:zombie"); the ClickGUI opens it into a filter box and a checklist of [kind]. */
class EntityListSetting(
    name: String,
    description: String,
    default: Set<String> = emptySet(),
    val kind: ListKind = ListKind.ENTITIES,
) : Setting<Set<String>>(name, description, default.toSet()) {
    /** What the checklist is filtered by. Not saved; the GUI types into it like any text row. */
    val filter = StringSetting("Filter", "Type to narrow the list", "", 32)

    /** First checklist row shown, for scrolling a long list. Not saved. */
    var scroll = 0

    operator fun contains(id: String) = id in value

    fun toggle(id: String) {
        value = if (id in value) value - id else value + id
    }

    /** [value] resolved to registry entries, kept with the set it came from so a change rebuilds it. */
    private class Lookup<T>(
        val ids: Set<String>,
        val entries: Set<T>,
    )

    // Volatile and immutable: chunk builder threads ask about blocks while the GUI edits the list.
    @Volatile
    private var types: Lookup<EntityType<*>>? = null

    @Volatile
    private var blocks: Lookup<Block>? = null

    @Volatile
    private var items: Lookup<Item>? = null

    /** Whether [type] is ticked. Modules ask for every entity every frame, so the answer is cached. */
    fun has(type: EntityType<*>): Boolean = type in lookup(types, BuiltInRegistries.ENTITY_TYPE) { types = it }.entries

    /** Whether [block] is ticked, for a block list. */
    fun has(block: Block): Boolean = block in lookup(blocks, BuiltInRegistries.BLOCK) { blocks = it }.entries

    /** Whether [item] is ticked, for an item list. */
    fun has(item: Item): Boolean = item in lookup(items, BuiltInRegistries.ITEM) { items = it }.entries

    private inline fun <T : Any> lookup(
        cached: Lookup<T>?,
        registry: Registry<T>,
        store: (Lookup<T>) -> Unit,
    ): Lookup<T> {
        val ids = value
        if (cached != null && cached.ids === ids) return cached
        val entries = ids.mapNotNullTo(HashSet()) { id -> Identifier.tryParse(id)?.let { registry.getOptional(it).orElse(null) } }
        return Lookup(ids, entries).also(store)
    }

    /** Every id [kind] can hold, for suggestions. */
    fun registryIds(): List<String> = registry().keySet().map { it.toString() }

    override fun format() = if (value.isEmpty()) "none" else value.sorted().joinToString(", ") { it.removePrefix("minecraft:") }

    /** "clear", ids with + or - to add or remove them, or plain ids to make the list exactly those. */
    override fun parse(text: String): String? {
        val tokens = text.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return "Name at least one ${kind.noun}"
        if (tokens.size == 1 && Setting.normalize(tokens[0]) == "clear") {
            value = emptySet()
            return null
        }
        val signed = tokens.any { it.startsWith('+') || it.startsWith('-') }
        val next = if (signed) LinkedHashSet(value) else LinkedHashSet()
        for (token in tokens) {
            val bare = token.removePrefix("+").removePrefix("-")
            val id = resolve(bare) ?: return "Unknown ${kind.noun} $bare"
            if (token.startsWith('-')) next.remove(id) else next.add(id)
        }
        value = next
        return null
    }

    private fun resolve(text: String): String? {
        val id = Identifier.tryParse(if (':' in text) text else "minecraft:$text") ?: return null
        return id.toString().takeIf { registry().containsKey(id) }
    }

    private fun registry(): Registry<*> = registryOf(kind)

    companion object {
        /** Whether this build has [id] in [kind]'s registry: what an imported list keeps. */
        fun isKnown(
            kind: ListKind,
            id: String,
        ): Boolean = Identifier.tryParse(id)?.let { registryOf(kind).containsKey(it) } ?: false

        private fun registryOf(kind: ListKind): Registry<*> = when (kind) {
            ListKind.ENTITIES -> BuiltInRegistries.ENTITY_TYPE
            ListKind.BLOCKS -> BuiltInRegistries.BLOCK
            ListKind.ITEMS -> BuiltInRegistries.ITEM
        }
    }
}
