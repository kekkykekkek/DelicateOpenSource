package dev.delicate.module.setting

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.util.input.Keys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BindsTest {
    // Combo bits use GLFW numbering, so shared configs read the same in older clients.
    private val shift = 1
    private val ctrl = 2
    private val alt = 4

    @Test
    fun `a key with a combo packs and unpacks`() {
        val bind = Binds.key(InputConstants.KEY_R, ctrl or shift)
        assertEquals(InputConstants.KEY_R, Binds.code(bind))
        assertEquals(ctrl or shift, Binds.mods(bind))
        assertFalse(Binds.isMouse(bind))
        assertTrue(Binds.matches(bind, InputConstants.KEY_R, mouse = false))
        assertFalse(Binds.matches(bind, InputConstants.KEY_R, mouse = true))
    }

    @Test
    fun `a clash is the same key and combo, held or not`() {
        val r = Binds.key(InputConstants.KEY_R)
        assertTrue(Binds.sameTrigger(r, Binds.withHold(r, true)))
        assertFalse(Binds.sameTrigger(r, Binds.key(InputConstants.KEY_R, ctrl)))
        assertFalse(Binds.sameTrigger(r, Binds.mouse(InputConstants.KEY_R)))
        assertFalse(Binds.sameTrigger(Binds.NONE, Binds.NONE))
    }

    @Test
    fun `SDL modifiers become the combo bits, and caps and num lock never join`() {
        assertEquals(ctrl or alt, Binds.comboMods(InputConstants.MOD_CONTROL or InputConstants.MOD_ALT))
        assertEquals(shift, Binds.comboMods(InputConstants.MOD_SHIFT or InputConstants.MOD_CAPS_LOCK or InputConstants.MOD_NUM_LOCK))
    }

    @Test
    fun `SDL mouse buttons map onto the saved GLFW numbers`() {
        assertEquals(0, Binds.mouseFromSdl(InputConstants.MOUSE_BUTTON_LEFT))
        assertEquals(1, Binds.mouseFromSdl(InputConstants.MOUSE_BUTTON_RIGHT))
        assertEquals(2, Binds.mouseFromSdl(InputConstants.MOUSE_BUTTON_MIDDLE))
    }

    @Test
    fun `hold is a flag on top of the bind`() {
        val bind = Binds.mouse(3)
        val held = Binds.withHold(bind, true)
        assertTrue(Binds.isHold(held))
        assertTrue(Binds.isMouse(held))
        assertEquals(bind, Binds.withHold(held, false))
        assertEquals(Binds.NONE, Binds.withHold(Binds.NONE, true))
    }

    @Test
    fun `left and right click are never binds`() {
        assertFalse(Binds.isValid(Binds.mouse(0)))
        assertFalse(Binds.isValid(Binds.mouse(1)))
        assertTrue(Binds.isValid(Binds.mouse(2)))
        assertFalse(Binds.isValid(Binds.NONE))
    }

    @Test
    fun `a saved bind loads by the file's keys tag`() {
        // R: GLFW 82, SDL scancode 21.
        assertEquals(Binds.key(82, 0), Binds.load(Binds.key(82, 0), Keys.SDL_FORMAT), "this build's file keeps its code")
        assertEquals(Binds.key(82, 0), Binds.load(Binds.key(21, 0), Binds.SDL_TAG), "a 26.3 file converts from SDL")
        assertEquals(Binds.key(82, 0), Binds.load(Binds.key(82, 0), null), "an untagged older file is GLFW")
        assertEquals(Binds.NONE, Binds.load(-1, Binds.SDL_TAG), "no bind stays no bind")
    }
}
