package dev.delicate.command.commands

import com.mojang.blaze3d.platform.InputConstants
import dev.delicate.command.Command
import dev.delicate.command.Suggest
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.Binds
import dev.delicate.util.input.Keys

class BindCommand : Command("bind", "Bind a module to a key or mouse button", ".bind <module> <key|none> [hold]") {
    override fun execute(args: List<String>) {
        val moduleName = args.getOrNull(0) ?: return error("Usage: $usage")
        val module = ModuleManager.getByName(moduleName) ?: return error("Unknown module: §f$moduleName")
        if (!module.bindable) {
            return error("§f${module.name}§c is a control panel — its settings apply whether it is on or off, so a bind would do nothing")
        }
        val keyName = args.getOrNull(1) ?: return error("Usage: $usage")

        if (keyName.lowercase() in CLEAR_WORDS) {
            module.key = Keys.UNKNOWN
            chat("§5${module.name} §runbound")
            return
        }
        val bind =
            Binds.parse(keyName) ?: return error(
                "Unknown key: §f$keyName§c. Use a-z, 0-9, f1-f12, named keys like §finsert§c, mouse3-mouse8, or a combo like §fctrl+r§c",
            )
        val hold = args.getOrNull(2)?.lowercase() == "hold"
        module.key = Binds.withHold(bind, hold)
        val clashes = ModuleManager.bindClashes(bind, module.bind)
        chat("§5${module.name} §rbound to §f${Binds.name(bind)}" + (if (hold) " §7(hold)" else "") + if (clashes.isEmpty()) "" else " §e— also ${clashes.joinToString()}")
    }

    override fun suggest(args: List<String>) = when (args.size) {
        1 -> Suggest.bindableModules()
        2 -> Suggest.keys()
        3 -> listOf("hold")
        else -> emptyList()
    }

    companion object {
        val KEY_MAP: Map<String, Int> =
            buildMap {
                for (c in 'a'..'z') put(c.toString(), InputConstants.KEY_A + (c - 'a'))
                // SDL scancodes run 1..9 then 0, unlike GLFW's ASCII order.
                put("0", InputConstants.KEY_0)
                for (c in '1'..'9') put(c.toString(), InputConstants.KEY_1 + (c - '1'))
                for (i in 1..12) put("f$i", InputConstants.KEY_F1 + (i - 1))
                put("num0", InputConstants.KEY_NUMPAD0)
                for (i in 1..9) put("num$i", InputConstants.KEY_NUMPAD1 + (i - 1))
                put("insert", InputConstants.KEY_INSERT)
                put("delete", InputConstants.KEY_DELETE)
                put("home", InputConstants.KEY_HOME)
                put("end", InputConstants.KEY_END)
                put("pageup", InputConstants.KEY_PAGEUP)
                put("pagedown", InputConstants.KEY_PAGEDOWN)
                put("up", InputConstants.KEY_UP)
                put("down", InputConstants.KEY_DOWN)
                put("left", InputConstants.KEY_LEFT)
                put("right", InputConstants.KEY_RIGHT)
                put("space", InputConstants.KEY_SPACE)
                put("enter", InputConstants.KEY_RETURN)
                put("tab", InputConstants.KEY_TAB)
                put("backspace", InputConstants.KEY_BACKSPACE)
                put("escape", InputConstants.KEY_ESCAPE)
                put("capslock", InputConstants.KEY_CAPSLOCK)
                put("lshift", InputConstants.KEY_LSHIFT)
                put("rshift", InputConstants.KEY_RSHIFT)
                put("lctrl", InputConstants.KEY_LCONTROL)
                put("rctrl", InputConstants.KEY_RCONTROL)
                put("lalt", InputConstants.KEY_LALT)
                put("ralt", InputConstants.KEY_RALT)
                put("minus", InputConstants.KEY_MINUS)
                put("equals", InputConstants.KEY_EQUALS)
                put("lbracket", InputConstants.KEY_LBRACKET)
                put("rbracket", InputConstants.KEY_RBRACKET)
                put("backslash", InputConstants.KEY_BACKSLASH)
                put("semicolon", InputConstants.KEY_SEMICOLON)
                put("apostrophe", InputConstants.KEY_APOSTROPHE)
                put("comma", InputConstants.KEY_COMMA)
                put("period", InputConstants.KEY_PERIOD)
                put("slash", InputConstants.KEY_SLASH)
                put("grave", InputConstants.KEY_GRAVE)
                put("numenter", InputConstants.KEY_NUMPADENTER)
                put("numadd", InputConstants.KEY_ADD)
                put("numsub", Keys.NUMPAD_SUBTRACT)
                put("nummul", InputConstants.KEY_MULTIPLY)
                put("numdiv", Keys.NUMPAD_DIVIDE)
            }

        val REVERSE_MAP: Map<Int, String> = KEY_MAP.entries.associate { (k, v) -> v to k }

        private val CLEAR_WORDS = setOf("none", "remove", "clear", "unbind")

        /** Converts a key code back to a human-readable name for display. */
        fun keyName(code: Int): String = REVERSE_MAP[code] ?: Keys.name(code)
    }
}
