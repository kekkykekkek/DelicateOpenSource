package dev.delicate.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ListKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportPlanTest {
    private class Sample(
        name: String = "Sample",
        override val oldNames: List<String> = emptyList(),
    ) : Module(name, "", Category.MISC) {
        val range = float("Place Range", "", 4.5f, 1f, 6f)
        val mode = enum("Mode", listOf("A", "B"))
        val blocks = blocks("Blocks")
        val swap = keybind("Swap Key")
    }

    private val sample = Sample()
    private val spam = Sample("Spam")
    private val gun = Sample("SpearGun", listOf("AutoSpear"))
    private val modules = listOf<Module>(sample, spam, gun)
    private val known: (ListKind, String) -> Boolean = { _, id -> id in setOf("minecraft:stone", "minecraft:dirt") }

    private fun code(modules: String = """"Sample": {"enabled": true}""", extra: String = ""): JsonObject = JsonParser.parseString("""{"format": 1, "client": "Delicate", "modules": {$modules}$extra}""").asJsonObject

    private fun build(root: JsonObject) = ImportPlan.build(root, modules, known)

    private val full: JsonObject
        get() = code(
            """"Sample": {"enabled": true, "key": 65, "settings": {"Place Range": 5.5, "Mode": "B", "Blocks": ["minecraft:stone", "minecraft:nope"], "Swap Key": 66}},
               "Spam": {"enabled": true}, "Nope": {"enabled": true}""",
            """, "keys": "sdl", "hud": {"watermark": {"anchorH": "LEFT", "anchorV": "TOP", "offsetX": 4, "offsetY": 5, "scale": 1.5}},
               "searchBlocks": ["minecraft:stone"]""",
        )

    /** Every Sample setting's value, to show a plan never moved one. */
    private fun values() = modules.map { m -> m.enabled to m.settings.map { it.value } + m.key }

    @Test
    fun `a valid code plans every change and touches nothing`() {
        val before = values()
        val plan = build(full)
        assertEquals(before, values())
        val change = plan.changes.single()
        assertEquals(sample, change.module)
        assertEquals(true, change.enabled)
        assertEquals(65, change.key)
        assertTrue(change.withBinds)
        assertEquals(listOf("Place Range", "Mode", "Blocks", "Swap Key"), change.values.map { it.first.name })
        assertEquals(JsonArray().apply { add("minecraft:stone") }, change.values.first { it.first === sample.blocks }.second)
        assertEquals(4, plan.settingCount)
        assertTrue(plan.binds)
        assertEquals("sdl", plan.keyFormat)
        assertEquals(1, plan.droppedIds)
        assertNotNull(plan.hud)
        assertNotNull(plan.legacy)
        assertEquals(emptyList(), plan.refused)
    }

    @Test
    fun `names from a code are cleaned before they are shown`() {
        assertEquals("KillAura", ChatText.shownName("§4Kill‮Aura§r"))
        assertEquals("A".repeat(24) + "...", ChatText.shownName("A".repeat(40)))
        assertEquals("?", ChatText.shownName("\u0000§"))
        val problem = assertFailsWith<ImportProblem> { build(code(""""§kEvil": 5""")) }
        assertEquals("the code is damaged (Evil)", problem.message)
    }

    /** Every place in [elem], as the steps to it: member names and array indices. */
    private fun paths(elem: JsonElement): List<List<Any>> {
        val found = ArrayList<List<Any>>()
        fun walk(
            at: JsonElement,
            path: List<Any>,
        ) {
            when {
                at.isJsonObject -> for ((k, v) in at.asJsonObject.entrySet()) {
                    found.add(path + k)
                    walk(v, path + k)
                }

                at.isJsonArray -> at.asJsonArray.forEachIndexed { i, v ->
                    found.add(path + i)
                    walk(v, path + i)
                }
            }
        }
        walk(elem, emptyList())
        return found
    }

    private fun replaced(
        root: JsonObject,
        path: List<Any>,
        with: JsonElement,
    ): JsonObject {
        val copy = root.deepCopy()
        var at: JsonElement = copy
        for (step in path.dropLast(1)) at = if (step is Int) at.asJsonArray[step] else at.asJsonObject[step as String]
        when (val last = path.last()) {
            is Int -> at.asJsonArray[last] = with
            else -> at.asJsonObject.add(last as String, with)
        }
        return copy
    }

    @Test
    fun `every wrong type anywhere is refused cleanly`() {
        val swaps = listOf(JsonNull.INSTANCE, JsonArray(), JsonObject(), JsonPrimitive("x"), JsonPrimitive(1e20), JsonPrimitive(true), JsonPrimitive(Double.NaN))
        val before = values()
        val valid = full
        var tried = 0
        for (path in paths(valid)) {
            for (swap in swaps) {
                val thrown = runCatching { build(replaced(valid, path, swap)) }.exceptionOrNull()
                assertTrue(thrown == null || thrown is ImportProblem, "$path = $swap threw $thrown")
                assertEquals(before, values(), "$path = $swap changed a setting")
                tried++
            }
        }
        assertTrue(tried > 100, "only $tried mutations")
    }

    @Test
    fun `a newer format is refused with the update hint`() {
        val problem = assertFailsWith<ImportProblem> { build(code(extra = "").apply { addProperty("format", 2) }) }
        assertEquals("made by a newer Delicate (format 2); update to import it", problem.message)
    }

    @Test
    fun `a bad value refuses only its setting`() {
        val plan = build(code(""""Sample": {"settings": {"Place Range": "far", "Mode": "B"}}"""))
        assertEquals(listOf("Sample / Place Range"), plan.refused)
        assertEquals(listOf(sample.mode), plan.changes.single().values.map { it.first })
    }

    @Test
    fun `guarded and unknown modules are listed, never changed`() {
        val plan = build(code(""""Spam": {"enabled": true}, "Nope": {"enabled": true}"""))
        assertEquals(listOf("Spam"), plan.guarded)
        assertEquals(listOf("Nope"), plan.unknown)
        assertTrue(plan.changes.isEmpty())
    }

    @Test
    fun `an old name maps to the renamed module and the current name wins`() {
        val old = build(code(""""AutoSpear": {"enabled": true}"""))
        assertEquals(gun, old.changes.single().module)
        assertEquals(true, old.changes.single().enabled)
        val both = build(code(""""AutoSpear": {"enabled": true}, "SpearGun": {"enabled": false}"""))
        assertEquals(false, both.changes.single().enabled)
    }

    @Test
    fun `binds travel only with the key field`() {
        val with = build(code(""""Sample": {"key": 65}""")).changes.single()
        assertTrue(with.withBinds)
        assertEquals(65, with.key)
        val without = build(code(""""Sample": {"settings": {"Swap Key": 66}}"""))
        assertFalse(without.changes.single().withBinds)
        assertTrue(without.changes.single().values.isEmpty())
        assertEquals(listOf("Sample / Swap Key"), without.refused)
    }

    @Test
    fun `the keys field says how binds convert`() {
        assertEquals("sdl", build(code(extra = """, "keys": "sdl"""")).keyFormat)
        assertEquals(null, build(code()).keyFormat)
        assertEquals("glfw", build(code(extra = """, "keys": "glfw"""")).keyFormat)
    }

    @Test
    fun `hud values are clamped and bad entries dropped`() {
        fun one(fields: String): JsonObject? {
            val (cleaned, dropped) = ImportPlan.cleanHud(JsonParser.parseString("""{"el": {$fields}}""").asJsonObject)
            assertEquals(cleaned.has("el"), dropped.isEmpty())
            return cleaned.getAsJsonObject("el")
        }
        // Gson reads a bare NaN in text as a string, so the number is built in code.
        val nan = ImportPlan.cleanHud(JsonObject().apply { add("el", JsonObject().apply { addProperty("scale", Double.NaN) }) }).first
        assertEquals(1.0, nan.getAsJsonObject("el").get("scale").asDouble)
        assertNull(one(""""scale": NaN"""), "NaN as text is not a number")
        assertEquals(3.0, one(""""scale": 10""")!!.get("scale").asDouble)
        assertEquals(0.5, one(""""scale": 0.1""")!!.get("scale").asDouble)
        assertEquals(8192, one(""""offsetX": 1e9""")!!.get("offsetX").asInt)
        assertEquals(-8192, one(""""offsetY": -1e9""")!!.get("offsetY").asInt)
        assertNull(one(""""scale": "big""""))
        assertEquals(listOf("el"), ImportPlan.cleanHud(JsonParser.parseString("""{"el": {"scale": "big"}}""").asJsonObject).second)
        assertEquals(JsonParser.parseString("""{"x": 10, "y": 20}"""), one(""""x": 10, "y": 20"""))
        val anchored = one(""""anchorH": "LEFT", "anchorV": "TOP", "offsetX": 5, "offsetY": 6""")!!
        assertFalse(anchored.has("scale"))
        assertEquals("LEFT", anchored.get("anchorH").asString)
        assertEquals(6, anchored.get("offsetY").asInt)
    }

    @Test
    fun `legacy block lists keep only known ids`() {
        val plan = build(code(extra = """, "searchBlocks": ["minecraft:stone", "x:y", "minecraft:nope"]"""))
        assertEquals(JsonArray().apply { add("minecraft:stone") }, plan.legacy!!.get("searchBlocks"))
        assertEquals(2, plan.droppedIds)
    }
}
