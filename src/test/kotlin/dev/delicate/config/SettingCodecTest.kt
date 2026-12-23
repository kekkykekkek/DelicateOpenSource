package dev.delicate.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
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
import dev.delicate.module.setting.alias
import dev.delicate.render.ColorSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingCodecTest {
    private fun roundTrip(
        from: Setting<*>,
        into: Setting<*>,
    ) {
        val obj = JsonObject()
        SettingCodec.write(obj, from)
        assertTrue(SettingCodec.read(into, SettingCodec.find(obj, into)!!, keyFormat = null))
    }

    @Test
    fun `every kind survives a save and load`() {
        roundTrip(BooleanSetting("B", "", true), BooleanSetting("B", "", false).also { assertFalse(it.value) })
        IntSetting("I", "", 3, 0, 9).let { into ->
            roundTrip(IntSetting("I", "", 7, 0, 9), into)
            assertEquals(7, into.value)
        }
        FloatSetting("F", "", 1f, 0f, 9f).let { into ->
            roundTrip(FloatSetting("F", "", 2.75f, 0f, 9f), into)
            assertEquals(2.75f, into.value)
        }
        EnumSetting("E", "", arrayOf("A", "B", "C"), 0).let { into ->
            roundTrip(EnumSetting("E", "", arrayOf("A", "B", "C"), 2), into)
            assertEquals("C", into.current)
        }
        StringSetting("S", "", "").let { into ->
            roundTrip(StringSetting("S", "", "hello"), into)
            assertEquals("hello", into.value)
        }
        EntityListSetting("L", "").let { into ->
            roundTrip(EntityListSetting("L", "", setOf("minecraft:zombie", "minecraft:creeper")), into)
            assertEquals(setOf("minecraft:creeper", "minecraft:zombie"), into.value)
        }
        ColorSetting("C", "").let { into ->
            val from = ColorSetting("C", "", ModColor(1, 2, 3, 4))
            from.source = ColorSource.ACCENT
            roundTrip(from, into)
            assertEquals(ModColor(1, 2, 3, 4), into.custom)
            assertEquals(ColorSource.ACCENT, into.source)
        }
    }

    @Test
    fun `saved values are clamped to the setting's range`() {
        val setting = IntSetting("I", "", 3, 0, 9)
        assertTrue(SettingCodec.read(setting, JsonPrimitive(50), keyFormat = null))
        assertEquals(9, setting.value)
    }

    @Test
    fun `a value that no longer fits is refused and the setting kept`() {
        val setting = EnumSetting("E", "", arrayOf("A", "B"), 1)
        assertFalse(SettingCodec.read(setting, JsonPrimitive("Gone"), keyFormat = null))
        assertEquals("B", setting.current)
    }

    @Test
    fun `a renamed setting still finds its old save`() {
        val obj = JsonObject().apply { addProperty("Old Name", true) }
        val renamed = BooleanSetting("New Name", "", false).alias("Old Name")
        assertEquals(JsonPrimitive(true), SettingCodec.find(obj, renamed))
        assertNull(SettingCodec.find(obj, BooleanSetting("Other", "", false)))
    }

    private val known: (ListKind, String) -> Boolean = { _, id -> id == "minecraft:stone" }

    private fun check(
        setting: Setting<*>,
        elem: JsonElement,
    ) = SettingCodec.check(setting, elem, known)

    private fun ids(vararg ids: String) = JsonArray().apply { ids.forEach(::add) }

    @Test
    fun `NaN and infinity are refused and the setting kept`() {
        val setting = FloatSetting("F", "", 1f, 0f, 9f)
        for (bad in listOf(JsonPrimitive(Float.NaN), JsonParser.parseString("Infinity"))) {
            assertFalse(SettingCodec.read(setting, bad, keyFormat = null), bad.toString())
            assertEquals(1f, setting.value)
            assertIs<Checked.Refused>(check(setting, bad))
        }
    }

    @Test
    fun `numbers past int range or with fractions are refused, not wrapped`() {
        val setting = IntSetting("I", "", 3, 0, 9)
        assertIs<Checked.Refused>(check(setting, JsonPrimitive(4294967301L)))
        assertIs<Checked.Refused>(check(setting, JsonPrimitive(2.5)))
        assertIs<Checked.Ok>(check(setting, JsonPrimitive(7)))
        assertTrue(SettingCodec.read(setting, JsonPrimitive(4294967301L), keyFormat = null))
        assertEquals(9, setting.value)
        assertIs<Checked.Refused>(check(KeybindSetting("K", ""), JsonPrimitive(1e20)))
    }

    @Test
    fun `a check refuses out-of-range numbers that a load clamps`() {
        assertIs<Checked.Refused>(check(IntSetting("I", "", 3, 0, 9), JsonPrimitive(50)))
    }

    @Test
    fun `lists are bounded and keep only ids this build knows`() {
        val setting = EntityListSetting("L", "", kind = ListKind.BLOCKS)
        val tooMany = ids(*Array(2_049) { "minecraft:block_$it" })
        assertIs<Checked.Refused>(check(setting, tooMany))
        assertFalse(SettingCodec.read(setting, tooMany, keyFormat = null))
        assertIs<Checked.Refused>(check(setting, ids("minecraft:" + "a".repeat(119))))
        val ok = assertIs<Checked.Ok>(check(setting, ids("minecraft:stone", "minecraft:not_a_block")))
        assertEquals(ids("minecraft:stone"), ok.value)
        assertEquals(1, ok.droppedIds)
        assertIs<Checked.Refused>(
            check(
                setting,
                JsonArray().apply {
                    add(1)
                    add(2)
                },
            ),
        )
    }

    @Test
    fun `text never passes the check`() {
        assertIs<Checked.Refused>(check(StringSetting("S", "", ""), JsonPrimitive("hello")))
    }

    @Test
    fun `colours outside 0 to 255 are refused`() {
        val setting = ColorSetting("C", "")
        assertIs<Checked.Refused>(check(setting, JsonObject().apply { addProperty("r", 300) }))
        assertIs<Checked.Ok>(
            check(
                setting,
                JsonObject().apply {
                    addProperty("r", 10)
                    addProperty("source", "ACCENT")
                },
            ),
        )
    }

    /** One setting of each kind, with a value it accepts and one it does not. */
    private fun everyKind(): List<Triple<Setting<*>, JsonElement, JsonElement>> = listOf(
        Triple(BooleanSetting("B", "", false), JsonPrimitive(true), JsonPrimitive("yes")),
        Triple(IntSetting("I", "", 3, 0, 9), JsonPrimitive(7), JsonPrimitive(12)),
        Triple(FloatSetting("F", "", 1f, 0.1f, 9f), JsonPrimitive(0.1f), JsonPrimitive(Float.NaN)),
        Triple(RangeSetting("R", "", 2, 4, 0, 10), JsonPrimitive("7-3"), JsonObject().apply { addProperty("min", -1) }),
        Triple(EnumSetting("E", "", arrayOf("A", "B"), 0), JsonPrimitive("B"), JsonPrimitive("C")),
        Triple(KeybindSetting("K", ""), JsonPrimitive(65), JsonPrimitive(2.5)),
        Triple(EntityListSetting("L", "", kind = ListKind.BLOCKS), ids("minecraft:stone", "minecraft:dirt"), JsonPrimitive("minecraft:stone")),
        Triple(
            ColorSetting("C", ""),
            JsonObject().apply {
                addProperty("r", 1)
                addProperty("g", 2)
                addProperty("b", 3)
                addProperty("a", 4)
                addProperty("source", "ACCENT")
                addProperty("defaultSource", "CUSTOM")
            },
            JsonObject().apply { addProperty("a", -1) },
        ),
    )

    private fun valueOf(setting: Setting<*>): Any? = when (setting) {
        is ColorSetting -> setting.custom.copy() to setting.source
        else -> setting.value
    }

    @Test
    fun `a check never changes the setting`() {
        for ((setting, good, bad) in everyKind() + Triple(StringSetting("S", "", "kept"), JsonPrimitive("x"), JsonNull.INSTANCE)) {
            val before = valueOf(setting)
            check(setting, good)
            check(setting, bad)
            assertEquals(before, valueOf(setting), setting.name)
        }
    }

    @Test
    fun `whatever the check accepts, a load applies`() {
        for ((setting, good, bad) in everyKind()) {
            assertIs<Checked.Refused>(check(setting, bad), setting.name)
            val ok = assertIs<Checked.Ok>(check(setting, good), setting.name)
            assertTrue(SettingCodec.read(setting, ok.value, keyFormat = null), setting.name)
        }
    }
}
