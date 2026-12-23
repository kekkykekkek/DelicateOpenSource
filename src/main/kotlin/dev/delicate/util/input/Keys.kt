package dev.delicate.util.input

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft

/**
 * Key codes. 1.21.11 uses GLFW codes (`InputConstants.KEY_*`); this adds the unbound value, a few numpad keys vanilla
 * has no constant for, display names, and conversion of the SDL scancodes later versions save.
 */
object Keys {
    /** No key bound. Vanilla's `InputConstants.UNKNOWN` is -1; 0 is never a GLFW key, so it stays "unbound". */
    const val UNKNOWN = 0

    /** GLFW key codes vanilla names nothing for. */
    const val NUMPAD_DIVIDE = 331
    const val NUMPAD_SUBTRACT = 333
    const val NUMPAD_DECIMAL = 330

    /**
     * What a config marks itself with when its binds are in this build's native key codes.
     * On 1.21.11 these are GLFW codes; the name is kept so callers stay the same.
     */
    const val SDL_FORMAT = "glfw"

    fun isDown(key: Int): Boolean = key in GLFW_FIRST..GLFW_LAST && InputConstants.isKeyDown(Minecraft.getInstance().window, key)

    /** What the key prints as on the user's layout, or vanilla's fallback name. */
    fun name(key: Int): String = InputConstants.Type.KEYSYM.getOrCreate(key).displayName.string

    /**
     * The native key code for a GLFW key code, or [UNKNOWN] when there is none.
     * On 1.21.11 native codes are GLFW codes, so this is the identity.
     */
    fun fromGlfw(code: Int): Int = if (code <= 0) UNKNOWN else code

    /**
     * The GLFW key code for an SDL scancode, as 26.3 onwards saves binds, or [UNKNOWN] when there is none.
     */
    fun fromSdl(code: Int): Int = SDL_TO_GLFW[code] ?: UNKNOWN

    /** GLFW's lowest and highest key codes (space, menu); anything else is no key and makes GLFW report an error. */
    private const val GLFW_FIRST = 32
    private const val GLFW_LAST = 348

    private val SDL_TO_GLFW: Map<Int, Int> =
        mapOf(
            4 to 65, // KEY_A
            5 to 66, // KEY_B
            6 to 67, // KEY_C
            7 to 68, // KEY_D
            8 to 69, // KEY_E
            9 to 70, // KEY_F
            10 to 71, // KEY_G
            11 to 72, // KEY_H
            12 to 73, // KEY_I
            13 to 74, // KEY_J
            14 to 75, // KEY_K
            15 to 76, // KEY_L
            16 to 77, // KEY_M
            17 to 78, // KEY_N
            18 to 79, // KEY_O
            19 to 80, // KEY_P
            20 to 81, // KEY_Q
            21 to 82, // KEY_R
            22 to 83, // KEY_S
            23 to 84, // KEY_T
            24 to 85, // KEY_U
            25 to 86, // KEY_V
            26 to 87, // KEY_W
            27 to 88, // KEY_X
            28 to 89, // KEY_Y
            29 to 90, // KEY_Z
            30 to 49, // KEY_1
            31 to 50, // KEY_2
            32 to 51, // KEY_3
            33 to 52, // KEY_4
            34 to 53, // KEY_5
            35 to 54, // KEY_6
            36 to 55, // KEY_7
            37 to 56, // KEY_8
            38 to 57, // KEY_9
            39 to 48, // KEY_0
            40 to 257, // KEY_RETURN
            41 to 256, // KEY_ESCAPE
            42 to 259, // KEY_BACKSPACE
            43 to 258, // KEY_TAB
            44 to 32, // KEY_SPACE
            45 to 45, // KEY_MINUS
            46 to 61, // KEY_EQUALS
            47 to 91, // KEY_LBRACKET
            48 to 93, // KEY_RBRACKET
            49 to 92, // KEY_BACKSLASH
            51 to 59, // KEY_SEMICOLON
            52 to 39, // KEY_APOSTROPHE
            53 to 96, // KEY_GRAVE
            54 to 44, // KEY_COMMA
            55 to 46, // KEY_PERIOD
            56 to 47, // KEY_SLASH
            57 to 280, // KEY_CAPSLOCK
            58 to 290, // KEY_F1
            59 to 291, // KEY_F2
            60 to 292, // KEY_F3
            61 to 293, // KEY_F4
            62 to 294, // KEY_F5
            63 to 295, // KEY_F6
            64 to 296, // KEY_F7
            65 to 297, // KEY_F8
            66 to 298, // KEY_F9
            67 to 299, // KEY_F10
            68 to 300, // KEY_F11
            69 to 301, // KEY_F12
            70 to 283, // KEY_PRINTSCREEN
            71 to 281, // KEY_SCROLLLOCK
            72 to 284, // KEY_PAUSE
            73 to 260, // KEY_INSERT
            74 to 268, // KEY_HOME
            75 to 266, // KEY_PAGEUP
            76 to 261, // KEY_DELETE
            77 to 269, // KEY_END
            78 to 267, // KEY_PAGEDOWN
            79 to 262, // KEY_RIGHT
            80 to 263, // KEY_LEFT
            81 to 264, // KEY_DOWN
            82 to 265, // KEY_UP
            83 to 282, // KEY_NUMLOCK
            85 to 332, // KEY_MULTIPLY
            87 to 334, // KEY_ADD
            88 to 335, // KEY_NUMPADENTER
            89 to 321, // KEY_NUMPAD1
            90 to 322, // KEY_NUMPAD2
            91 to 323, // KEY_NUMPAD3
            92 to 324, // KEY_NUMPAD4
            93 to 325, // KEY_NUMPAD5
            94 to 326, // KEY_NUMPAD6
            95 to 327, // KEY_NUMPAD7
            96 to 328, // KEY_NUMPAD8
            97 to 329, // KEY_NUMPAD9
            98 to 320, // KEY_NUMPAD0
            103 to 336, // KEY_NUMPADEQUALS
            104 to 302, // KEY_F13
            105 to 303, // KEY_F14
            106 to 304, // KEY_F15
            107 to 305, // KEY_F16
            108 to 306, // KEY_F17
            109 to 307, // KEY_F18
            110 to 308, // KEY_F19
            111 to 309, // KEY_F20
            112 to 310, // KEY_F21
            113 to 311, // KEY_F22
            114 to 312, // KEY_F23
            115 to 313, // KEY_F24
            220 to 330, // KEY_NUMPADCOMMA
            224 to 341, // KEY_LCONTROL
            225 to 340, // KEY_LSHIFT
            226 to 342, // KEY_LALT
            228 to 345, // KEY_RCONTROL
            229 to 344, // KEY_RSHIFT
            230 to 346, // KEY_RALT
            227 to InputConstants.KEY_LSUPER, // KEY_LGUI
            231 to InputConstants.KEY_RSUPER, // KEY_RGUI
            84 to NUMPAD_DIVIDE,
            86 to NUMPAD_SUBTRACT,
            99 to NUMPAD_DECIMAL,
        )
}
