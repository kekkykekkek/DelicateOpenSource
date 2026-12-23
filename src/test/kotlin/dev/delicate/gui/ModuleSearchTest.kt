package dev.delicate.gui

import dev.delicate.module.Category
import dev.delicate.module.Module
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModuleSearchTest {
    private class Renamed(
        name: String,
        override val oldNames: List<String>,
    ) : Module(name, "", Category.COMBAT)

    @Test
    fun `an old name finds the module`() {
        val gun = Renamed("SpearGun", listOf("AutoSpear"))
        assertTrue(ModuleSearch.matches(gun, "AutoSpear"))
        assertTrue(ModuleSearch.matches(gun, "auto spear"))
        assertTrue(ModuleSearch.matches(gun, "speargun"))
        assertFalse(ModuleSearch.matches(gun, "AutoLunge"))
        // It is the name that matched, so no setting is picked out.
        assertNull(ModuleSearch.openedBy(gun, "AutoSpear"))
    }
}
