package dev.delicate.module

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ModuleNamesTest {
    private class Sample(
        name: String,
        category: Category = Category.COMBAT,
        override val oldNames: List<String> = emptyList(),
    ) : Module(name, "", category)

    private val gun = Sample("SpearGun", oldNames = listOf("AutoSpear"))

    @Test
    fun `an old name finds the renamed module`() {
        for (typed in listOf("AutoSpear", "autospear", "SpearGun")) {
            assertSame(gun, ModuleNames.find(listOf(gun), typed), typed)
        }
    }

    @Test
    fun `a current name beats another module's old name`() {
        val a = Sample("Foo")
        val b = Sample("Bar", oldNames = listOf("Foo"))
        assertSame(a, ModuleNames.find(listOf(b, a), "Foo"))
    }

    @Test
    fun `a config saved under the old name still loads, and the new name wins when both are there`() {
        val old = JsonParser.parseString("""{"AutoSpear": {"enabled": true}}""").asJsonObject
        assertEquals(old.get("AutoSpear"), ModuleNames.entry(old, gun))

        val both = JsonParser.parseString("""{"AutoSpear": {"enabled": true}, "SpearGun": {"enabled": false}}""").asJsonObject
        assertSame(both.get("SpearGun"), ModuleNames.entry(both, gun))
        assertEquals(null, ModuleNames.entry(JsonObject(), gun))
    }
}
