package dev.delicate.util.input

import com.mojang.blaze3d.platform.InputConstants
import org.lwjgl.sdl.SDLMouse

/**
 * Key codes. Minecraft uses SDL scancodes since 26.3 (`InputConstants.KEY_*`); this adds the unbound value, a few
 * numpad keys vanilla has no constant for, display names, and conversion of older GLFW binds.
 */
object Keys {
    /** No key bound. Vanilla's `InputConstants.UNKNOWN` carries the same value. */
    const val UNKNOWN = 0

    /** SDL scancodes vanilla names nothing for. */
    const val NUMPAD_DIVIDE = 84
    const val NUMPAD_SUBTRACT = 86
    const val NUMPAD_DECIMAL = 99

    /** What a config marks itself with when its binds are SDL scancodes. */
    const val SDL_FORMAT = "sdl"

    fun isDown(key: Int): Boolean = key != UNKNOWN && InputConstants.isKeyDown(key)

    /**
     * Whether an SDL mouse button (`InputConstants.MOUSE_BUTTON_*`) is held now; the mouse handler doesn't track this.
     */
    fun isMouseDown(button: Int): Boolean = button > 0 && SDLMouse.SDL_GetMouseState(null, null) and (1 shl (button - 1)) != 0

    /** What the key prints as on the user's layout, or vanilla's fallback name. */
    fun name(key: Int): String = InputConstants.Type.KEYBOARD.getOrCreate(key).displayName.string

    /**
     * The SDL scancode for a GLFW key code, or [UNKNOWN] when there is no counterpart. Configs up to 26.2 stored GLFW
     * codes; `Binds.load` converts them.
     */
    fun fromGlfw(code: Int): Int {
        if (code <= 0) return UNKNOWN
        GLFW_TO_SDL[code]?.let { return it }
        return when (code) {
            in GLFW_KEY_A..GLFW_KEY_Z -> InputConstants.KEY_A + (code - GLFW_KEY_A)
            in GLFW_KEY_1..GLFW_KEY_9 -> InputConstants.KEY_1 + (code - GLFW_KEY_1)
            in GLFW_KEY_F1..GLFW_KEY_F12 -> InputConstants.KEY_F1 + (code - GLFW_KEY_F1)
            in GLFW_KEY_F13..GLFW_KEY_F24 -> InputConstants.KEY_F13 + (code - GLFW_KEY_F13)
            in GLFW_KEY_KP_1..GLFW_KEY_KP_9 -> InputConstants.KEY_NUMPAD1 + (code - GLFW_KEY_KP_1)
            else -> UNKNOWN
        }
    }

    private const val GLFW_KEY_A = 65
    private const val GLFW_KEY_Z = 90
    private const val GLFW_KEY_1 = 49
    private const val GLFW_KEY_9 = 57
    private const val GLFW_KEY_F1 = 290
    private const val GLFW_KEY_F12 = 301
    private const val GLFW_KEY_F13 = 302
    private const val GLFW_KEY_F24 = 313
    private const val GLFW_KEY_KP_1 = 321
    private const val GLFW_KEY_KP_9 = 329

    private val GLFW_TO_SDL: Map<Int, Int> =
        mapOf(
            32 to InputConstants.KEY_SPACE,
            39 to InputConstants.KEY_APOSTROPHE,
            44 to InputConstants.KEY_COMMA,
            45 to InputConstants.KEY_MINUS,
            46 to InputConstants.KEY_PERIOD,
            47 to InputConstants.KEY_SLASH,
            48 to InputConstants.KEY_0,
            59 to InputConstants.KEY_SEMICOLON,
            61 to InputConstants.KEY_EQUALS,
            91 to InputConstants.KEY_LBRACKET,
            92 to InputConstants.KEY_BACKSLASH,
            93 to InputConstants.KEY_RBRACKET,
            96 to InputConstants.KEY_GRAVE,
            256 to InputConstants.KEY_ESCAPE,
            257 to InputConstants.KEY_RETURN,
            258 to InputConstants.KEY_TAB,
            259 to InputConstants.KEY_BACKSPACE,
            260 to InputConstants.KEY_INSERT,
            261 to InputConstants.KEY_DELETE,
            262 to InputConstants.KEY_RIGHT,
            263 to InputConstants.KEY_LEFT,
            264 to InputConstants.KEY_DOWN,
            265 to InputConstants.KEY_UP,
            266 to InputConstants.KEY_PAGEUP,
            267 to InputConstants.KEY_PAGEDOWN,
            268 to InputConstants.KEY_HOME,
            269 to InputConstants.KEY_END,
            280 to InputConstants.KEY_CAPSLOCK,
            281 to InputConstants.KEY_SCROLLLOCK,
            282 to InputConstants.KEY_NUMLOCK,
            283 to InputConstants.KEY_PRINTSCREEN,
            284 to InputConstants.KEY_PAUSE,
            320 to InputConstants.KEY_NUMPAD0,
            330 to NUMPAD_DECIMAL,
            331 to NUMPAD_DIVIDE,
            332 to InputConstants.KEY_MULTIPLY,
            333 to NUMPAD_SUBTRACT,
            334 to InputConstants.KEY_ADD,
            335 to InputConstants.KEY_NUMPADENTER,
            336 to InputConstants.KEY_NUMPADEQUALS,
            340 to InputConstants.KEY_LSHIFT,
            341 to InputConstants.KEY_LCONTROL,
            342 to InputConstants.KEY_LALT,
            343 to InputConstants.KEY_LGUI,
            344 to InputConstants.KEY_RSHIFT,
            345 to InputConstants.KEY_RCONTROL,
            346 to InputConstants.KEY_RALT,
            347 to InputConstants.KEY_RGUI,
        )
}
