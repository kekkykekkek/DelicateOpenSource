package dev.delicate.command

import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.alias
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModuleSettingsTest {
    private class Sample : Module("Sample", "", Category.MISC) {
        val range = float("Place Range", "", 4.5f, 1f, 6f)
        val mode = enum("Swap Mode", listOf("Silent Swap", "Normal"))
        val second = color("Second Color").alias("Color2")
    }

    private val module = Sample()

    @Test
    fun `settings are found however the name is typed`() {
        for (typed in listOf("place-range", "PlaceRange", "place range", "PLACE_RANGE")) {
            assertSame(module.range, ModuleSettings.find(module, typed), typed)
        }
        assertNull(ModuleSettings.find(module, "break-range"))
        assertEquals("place-range", ModuleSettings.token(module.range.name))
    }

    @Test
    fun `a renamed setting is still found by its old name`() {
        assertSame(module.second, ModuleSettings.find(module, "second-color"))
        assertSame(module.second, ModuleSettings.find(module, "color2"))
    }

    @Test
    fun `the bind and hide rows are settings too`() {
        assertSame(module.hide, ModuleSettings.find(module, "hide"))
        assertSame(module.bind, ModuleSettings.find(module, "bind"))
    }

    @Test
    fun `suggestions name the settings, then their values`() {
        assertTrue("place-range" in ModuleSettings.suggest(module, listOf("pl")))
        assertEquals(listOf("4.5", "1", "6"), ModuleSettings.suggest(module, listOf("place-range", "")))
        assertEquals(listOf("silent-swap", "normal"), ModuleSettings.suggest(module, listOf("swap-mode", "")))
        assertEquals(emptyList(), ModuleSettings.suggest(module, listOf("place-range", "5", "")))
    }
}
