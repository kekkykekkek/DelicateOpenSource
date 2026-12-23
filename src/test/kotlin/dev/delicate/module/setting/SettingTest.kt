package dev.delicate.module.setting

import dev.delicate.render.ColorSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingTest {
    @Test
    fun `listeners hear real changes only`() {
        val setting = IntSetting("Range", "", 4, 1, 6)
        var heard = 0
        setting.onChange { heard++ }

        setting.value = 4
        assertEquals(0, heard)
        assertEquals(0, setting.revision)

        setting.value = 5
        setting.value = 5
        assertEquals(1, heard)
        assertEquals(1, setting.revision)

        setting.reset()
        assertEquals(2, heard)
        assertEquals(4, setting.value)
    }

    @Test
    fun `numbers parse inside their range and refuse outside it`() {
        val whole = IntSetting("Delay", "", 2, 0, 10)
        assertNull(whole.parse("7"))
        assertEquals(7, whole.value)
        assertNotNull(whole.parse("11"))
        assertNotNull(whole.parse("seven"))
        assertEquals(7, whole.value)

        val decimal = FloatSetting("Range", "", 4.5f, 1f, 6f)
        assertNull(decimal.parse("5,25"))
        assertEquals(5.25f, decimal.value)
        assertEquals("5.25", decimal.format())
        assertNotNull(decimal.parse("NaN"))
        assertNotNull(decimal.parse("6.5"))
    }

    @Test
    fun `booleans take the usual words`() {
        val toggle = BooleanSetting("Rotate", "", false)
        assertNull(toggle.parse("on"))
        assertTrue(toggle.value)
        assertNull(toggle.parse("toggle"))
        assertFalse(toggle.value)
        assertNull(toggle.parse("TRUE"))
        assertTrue(toggle.value)
        assertNotNull(toggle.parse("maybe"))
        assertEquals("on", toggle.format())
    }

    @Test
    fun `enum options match without case or spaces`() {
        val mode = EnumSetting("Mode", "", arrayOf("Silent Swap", "Normal", "Off"), 1)
        assertNull(mode.parse("silent-swap"))
        assertEquals("Silent Swap", mode.current)
        assertNull(mode.parse("OFF"))
        assertEquals(2, mode.value)
        assertNotNull(mode.parse("sideways"))
        assertEquals("Off", mode.format())
    }

    @Test
    fun `text is capped at its length`() {
        val text = StringSetting("Message", "", "", 5)
        assertNull(text.parse("hello"))
        assertNotNull(text.parse("hello!"))
        assertEquals("hello", text.value)
    }

    @Test
    fun `colours parse hex, channels and palette sources`() {
        val color = ColorSetting("Fill", "", ModColor(10, 20, 30, 40))
        var heard = 0
        color.onChange { heard++ }

        assertNull(color.parse("#FF8000"))
        assertEquals(ModColor(255, 128, 0, 40), color.custom)
        assertEquals("#FF800028", color.format())

        assertNull(color.parse("#11223344"))
        assertEquals(ModColor(0x11, 0x22, 0x33, 0x44), color.custom)

        assertNull(color.parse("1, 2, 3"))
        assertEquals(ModColor(1, 2, 3, 0x44), color.custom)

        assertNull(color.parse("rainbow"))
        assertEquals(ColorSource.RAINBOW, color.source)
        assertNotNull(color.parse("#12"))

        val before = heard
        color.setRgb(1, 2, 3)
        assertEquals(before, heard)
        color.setAlpha(300)
        assertEquals(255, color.custom.a)

        color.reset()
        assertEquals(ModColor(10, 20, 30, 40), color.custom)
        assertEquals(ColorSource.CUSTOM, color.source)
        assertTrue(color.isDefault)
    }

    @Test
    fun `every change reaches the global hook`() {
        val seen = ArrayList<String>()
        Setting.onAnyChange = { seen.add(it.name) }
        try {
            val a = BooleanSetting("A", "", false)
            val b = IntSetting("B", "", 1, 0, 3)
            a.toggle()
            b.value = 2
            b.value = 2
            assertEquals(listOf("A", "B"), seen)
        } finally {
            Setting.onAnyChange = null
        }
    }

    @Test
    fun `aliases are kept in order`() {
        val setting = BooleanSetting("Swing", "", true).alias("Swing Hand", "Hand Swing")
        assertEquals(listOf("Swing Hand", "Hand Swing"), setting.aliases)
    }
}
