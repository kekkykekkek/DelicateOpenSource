package dev.delicate.module.setting

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.DelicateMod
import dev.delicate.command.commands.BindCommand
import dev.delicate.util.input.Keys
import org.lwjgl.glfw.GLFW

/**
 * A bind packed into one Int: a GLFW key or mouse button in the low bits, then flags for mouse, the
 * Ctrl/Shift/Alt/Super combo and hold. [NONE] is no bind. Mouse buttons and combo bits use GLFW numbering for
 * compatibility with older configs.
 */
object Binds {
    const val NONE = Keys.UNKNOWN

    private const val CODE_MASK = 0xFFFF
    private const val MOUSE = 1 shl 16
    private const val MODS_SHIFT = 17
    private const val MODS_MASK = 0xF
    private const val HOLD = 1 shl 21

    private const val SHIFT = 1
    private const val CTRL = 2
    private const val ALT = 4
    private const val SUPER = 8

    /** The combo an input event's SDL modifiers make; Caps and Num Lock are left out. */
    fun comboMods(sdlMods: Int): Int {
        var combo = 0
        if (sdlMods and InputConstants.MOD_SHIFT != 0) combo = combo or SHIFT
        if (sdlMods and InputConstants.MOD_CONTROL != 0) combo = combo or CTRL
        if (sdlMods and InputConstants.MOD_ALT != 0) combo = combo or ALT
        if (sdlMods and InputConstants.MOD_SUPER != 0) combo = combo or SUPER
        return combo
    }

    fun key(
        code: Int,
        combo: Int = 0,
    ): Int = code or ((combo and MODS_MASK) shl MODS_SHIFT)

    /** [button] in GLFW numbering; input events go through [mouseFromSdl] first. */
    fun mouse(
        button: Int,
        combo: Int = 0,
    ): Int = MOUSE or button or ((combo and MODS_MASK) shl MODS_SHIFT)

    /** 1.21.11 input is GLFW, which binds are saved in, so a button already has its saved number. Kept for callers. */
    fun mouseFromSdl(button: Int): Int = button

    fun code(bind: Int): Int = bind and CODE_MASK

    fun isMouse(bind: Int): Boolean = bind != NONE && bind and MOUSE != 0

    fun mods(bind: Int): Int = if (bind == NONE) 0 else (bind ushr MODS_SHIFT) and MODS_MASK

    fun isHold(bind: Int): Boolean = bind != NONE && bind and HOLD != 0

    fun withHold(
        bind: Int,
        hold: Boolean,
    ): Int = when {
        bind == NONE -> NONE
        hold -> bind or HOLD
        else -> bind and HOLD.inv()
    }

    /** A bind that can fire: a mouse button past left and right, or a real key. */
    fun isValid(bind: Int): Boolean = if (isMouse(bind)) code(bind) in FIRST_MOUSE_BUTTON..LAST_MOUSE_BUTTON else bind != NONE && code(bind) != Keys.UNKNOWN

    fun matches(
        bind: Int,
        code: Int,
        mouse: Boolean,
    ): Boolean = isValid(bind) && isMouse(bind) == mouse && code(bind) == code

    /** Whether [a] and [b] fire on the same press: one key or button with the same combo; hold does not matter. */
    fun sameTrigger(
        a: Int,
        b: Int,
    ): Boolean = isValid(a) && isValid(b) && isMouse(a) == isMouse(b) && code(a) == code(b) && mods(a) == mods(b)

    /** Whether the bind's key or button is held now; the combo's modifiers are not checked. */
    fun isDown(bind: Int): Boolean {
        if (!isValid(bind)) return false
        if (!isMouse(bind)) return Keys.isDown(code(bind))
        return GLFW.glfwGetMouseButton(DelicateMod.mc.window.handle(), code(bind)) == GLFW.GLFW_PRESS
    }

    /**
     * A saved bind as this client uses it. [native] is true for a file tagged with this build's key format (GLFW codes,
     * kept as they are); otherwise the codes are GLFW from an untagged older file, run through [Keys.fromGlfw].
     * A 26.3 file ("sdl" tag) needs [load] with the tag so its SDL scancodes are converted.
     */
    fun load(
        saved: Int,
        native: Boolean,
    ): Int = load(saved, if (native) Keys.SDL_FORMAT else null)

    /** A saved bind, by the file's "keys" tag: this build's format as is, "sdl" (26.3) converted from SDL scancodes, none from GLFW. */
    fun load(
        saved: Int,
        format: String?,
    ): Int {
        // A packed bind is never negative; older configs saved no bind as -1.
        if (saved <= NONE) return NONE
        if (isMouse(saved)) return if (isValid(saved)) saved else NONE
        val code =
            when (format) {
                Keys.SDL_FORMAT -> code(saved)
                SDL_TAG -> Keys.fromSdl(code(saved))
                else -> Keys.fromGlfw(code(saved))
            }
        if (code == Keys.UNKNOWN) return NONE
        return withHold(key(code, mods(saved)), isHold(saved))
    }

    /** The "keys" tag 26.3 wrote on configs whose binds are SDL scancodes. */
    const val SDL_TAG = "sdl"

    fun isModifierKey(code: Int): Boolean = code in MODIFIER_KEYS

    /** "ctrl+shift+r", "mouse4", or "none". */
    fun name(bind: Int): String {
        if (!isValid(bind)) return "none"
        val mods = mods(bind)
        val prefix =
            buildString {
                if (mods and CTRL != 0) append("ctrl+")
                if (mods and SHIFT != 0) append("shift+")
                if (mods and ALT != 0) append("alt+")
                if (mods and SUPER != 0) append("super+")
            }
        val main = if (isMouse(bind)) "mouse${code(bind) + 1}" else BindCommand.keyName(code(bind))
        return prefix + main
    }

    /** How the GUI and HUD show a bind: "CTRL+R", "HOLD MOUSE4". */
    fun label(bind: Int): String = ((if (isHold(bind)) "hold " else "") + name(bind)).uppercase()

    /** Reads [name]'s format back; null when it names no key. Left and right click are not bindable. */
    fun parse(text: String): Int? {
        val parts = text.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var mods = 0
        for (part in parts.dropLast(1)) {
            mods =
                mods or
                when (part) {
                    "ctrl", "control" -> CTRL
                    "shift" -> SHIFT
                    "alt" -> ALT
                    "super", "win", "cmd" -> SUPER
                    else -> return null
                }
        }
        val main = parts.last()
        if (main.startsWith("mouse")) {
            val button = main.removePrefix("mouse").toIntOrNull()?.minus(1) ?: return null
            return if (button in FIRST_MOUSE_BUTTON..LAST_MOUSE_BUTTON) mouse(button, mods) else null
        }
        val code = BindCommand.KEY_MAP[main] ?: return null
        return key(code, mods)
    }

    /** Middle click and the side buttons, GLFW-numbered; left and right stay the game's and the GUI's. */
    const val FIRST_MOUSE_BUTTON = 2
    private const val LAST_MOUSE_BUTTON = 7

    private val MODIFIER_KEYS =
        setOf(
            InputConstants.KEY_LSHIFT,
            InputConstants.KEY_RSHIFT,
            InputConstants.KEY_LCONTROL,
            InputConstants.KEY_RCONTROL,
            InputConstants.KEY_LALT,
            InputConstants.KEY_RALT,
            InputConstants.KEY_LSUPER,
            InputConstants.KEY_RSUPER,
        )
}
