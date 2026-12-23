package dev.delicate.config

import dev.delicate.module.Category
import dev.delicate.module.Module
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportPreviewTest {
    private class Sample(
        name: String,
        category: Category = Category.MISC,
    ) : Module(name, "", category)

    private fun plan(
        vararg changes: Pair<Module, Boolean?>,
        unknown: List<String> = emptyList(),
    ) = ImportPlan(
        changes.map { (module, on) -> ImportPlan.ModuleChange(module, on, null, emptyList(), false) },
        null,
        null,
        unknown,
        emptyList(),
        emptyList(),
        0,
        null,
    )

    @Test
    fun `what turns on is counted against what is on now`() {
        val a = Sample("A")
        val b = Sample("B")
        val c = Sample("C")
        val preview = ImportPreview.of(plan(a to true, b to false, c to true), "shared") { it.name in setOf("B", "C") }
        assertEquals(listOf("A"), preview.turnsOn)
        assertEquals(1, preview.turnsOff)
        assertEquals(3, preview.modules)
    }

    @Test
    fun `risky modules are called out with why`() {
        assertEquals("combat", ImportRisk.reason(Sample("KillAura", Category.COMBAT)))
        assertEquals("combat", ImportRisk.reason(Sample("TriggerBot", Category.GHOST)))
        assertEquals("exploit", ImportRisk.reason(Sample("Timer", Category.EXPLOITS)))
        assertEquals("breaks or places blocks by itself", ImportRisk.reason(Sample("Nuker", Category.WORLD)))
        assertEquals("movement anticheats flag", ImportRisk.reason(Sample("Flight", Category.MOVEMENT)))
        assertEquals("sends data off this PC", ImportRisk.reason(Sample("WebhookAlerts", Category.CLIENT)))
        assertNull(ImportRisk.reason(Sample("Sprint", Category.MOVEMENT)))
        assertNull(ImportRisk.reason(Sample("ESP", Category.RENDER)))
        assertNull(ImportRisk.reason(Sample("AutoEat", Category.PLAYER)))

        val preview = ImportPreview.of(plan(Sample("KillAura", Category.COMBAT) to true, Sample("Sprint", Category.MOVEMENT) to true), "shared") { false }
        assertEquals(listOf("KillAura" to "combat"), preview.risky)
        assertTrue(preview.lines(colours = false).any { it.startsWith("Risky: KillAura (combat)") }, preview.lines(false).toString())
    }

    private fun binding(
        vararg binds: Triple<Module, Boolean, Int>,
    ) = ImportPlan(
        binds.map { (module, on, key) -> ImportPlan.ModuleChange(module, on, key, emptyList(), true) },
        null,
        null,
        emptyList(),
        emptyList(),
        emptyList(),
        0,
        "sdl",
    )

    @Test
    fun `a code that binds a risky module's key says so even when the module is off`() {
        val timer = Sample("Timer", Category.EXPLOITS)
        val sprint = Sample("Sprint", Category.MOVEMENT)
        val aura = Sample("KillAura", Category.COMBAT)
        val unbound = Sample("AutoEat", Category.PLAYER)
        // 26 is W's SDL scancode.
        val preview = ImportPreview.of(binding(Triple(sprint, false, 4), Triple(timer, false, 26), Triple(unbound, false, 0), Triple(aura, true, 7)), "shared") { false }
        assertEquals(listOf("Timer" to "exploit", "KillAura" to "combat", "Sprint" to null), preview.bound)
        assertEquals(emptyList(), preview.turnsOn.filter { it == "Timer" })
        assertTrue(preview.hasRisk)
        val line = preview.lines(colours = false).first { it.startsWith("Keys set for:") }
        assertEquals("Keys set for: Timer (risky: exploit), KillAura (risky: combat), Sprint", line)
        assertFalse(ImportPreview.of(binding(Triple(sprint, false, 4)), "shared") { false }.hasRisk)
    }

    @Test
    fun `no binds means no bind line`() {
        val preview = ImportPreview.of(plan(Sample("Timer", Category.EXPLOITS) to false), "shared") { false }
        assertEquals(emptyList(), preview.bound)
        assertFalse(preview.lines(colours = false).any { it.startsWith("Keys set for:") })
    }

    @Test
    fun `long lists are cut with a count`() {
        val preview = ImportPreview.of(plan(unknown = List(30) { "Gone$it" }), "§cbad§r") { false }
        val plain = preview.lines(colours = false)
        assertTrue(plain.any { "+22 more" in it }, plain.toString())
        assertFalse(plain.any { '§' in it }, plain.toString())
        assertTrue(plain.first().startsWith("Import preview for bad: "), plain.first())
        assertTrue(preview.lines(colours = true).first().startsWith("§5"))
    }

    @Test
    fun `the movement and utility cheats a code can switch on are on the risky list`() {
        for (name in listOf("NoFall", "NoSlow", "AntiHunger", "FastUse", "InventoryMove", "Step", "Speed", "Flight", "Scaffold")) {
            assertTrue(name in ImportRisk.NAMES, "$name is not on the risky list")
        }
        assertEquals("combat", ImportRisk.reason(Sample("Velocity", Category.COMBAT)))
    }

    @Test
    fun `every risky and guarded name is a real module`() {
        val sources =
            File("src/main/kotlin/dev/delicate/module/modules")
                .walk()
                .filter { it.isFile && it.extension == "kt" }
                .map { it.readText() }
                .toList()
        assertTrue(sources.size > 50, "found ${sources.size} module files")
        for (name in ImportRisk.NAMES.keys + ImportPlan.GUARDED) {
            assertTrue(sources.any { "name = \"$name\"" in it }, "no module is called $name")
        }
    }
}
