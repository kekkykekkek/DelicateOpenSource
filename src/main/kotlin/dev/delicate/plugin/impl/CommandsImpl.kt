package dev.delicate.plugin.impl

import dev.delicate.command.Command
import dev.delicate.command.CommandManager
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.api.CommandOutput
import dev.delicate.plugin.api.PluginCommands
import dev.delicate.plugin.guard.Budget

class CommandsImpl(
    private val ctx: PluginContextImpl,
) : PluginCommands {
    private class Sub(
        val description: String,
        val handler: (List<String>, CommandOutput) -> Unit,
    )

    private val subs = LinkedHashMap<String, Sub>()
    private var command: Command? = null

    override fun register(
        name: String,
        description: String,
        handler: (args: List<String>, out: CommandOutput) -> Unit,
    ) {
        require(Regex("[a-z0-9-]{1,24}").matches(name)) { "command name must be 1-24 of a-z, 0-9, -" }
        require(name !in subs && name != "help") { "command \"$name\" exists" }
        check(subs.size < MAX_COMMANDS) { "at most $MAX_COMMANDS commands" }
        Names.checkText("description", description, 200)
        if (command == null) install()
        subs[name] = Sub(Names.clean(description), handler)
    }

    private fun install() {
        check(CommandManager.commands.none { it.matches(ctx.id) }) { "a command named \"${ctx.id}\" already exists" }
        val cmd =
            object : Command(ctx.id, "Commands of the ${ctx.id} plugin", ".${ctx.id} <command> [args]") {
                override fun execute(args: List<String>) = run(args)

                override fun suggest(args: List<String>): List<String> = if (args.size == 1) subs.keys.toList() else emptyList()
            }
        val container = PluginRuntime.containerOf(ctx.id)
        if (container != null) container.addCommand(cmd) else CommandManager.commands += cmd
        command = cmd
        ctx.handle.onClose { CommandManager.unregister(cmd) }
    }

    private fun run(args: List<String>) {
        val name = args.firstOrNull()?.lowercase()
        val sub = name?.let { subs[it] }
        if (sub == null) {
            CommandManager.chat("§5${ctx.id}§7 commands:")
            subs.forEach { (n, s) -> CommandManager.chat("§d- §f.${ctx.id} $n §8${s.description}") }
            return
        }
        val out = Output(ctx.id)
        ctx.call(Budget.TICK) { sub.handler(args.drop(1), out) }
        out.close()
    }

    /** - Chat lines, cleaned, 20 per command */
    private class Output(
        private val id: String,
    ) : ScopedHandle(),
        CommandOutput {
        private var lines = 0

        override fun info(text: String) = line("§7", text)

        override fun error(text: String) = line("§c", text)

        private fun line(
            color: String,
            text: String,
        ) {
            ensureOpen()
            if (++lines > MAX_LINES) return
            CommandManager.chat("§8[$id] $color${Names.clean(text).take(256)}")
        }
    }

    private companion object {
        const val MAX_COMMANDS = 32
        const val MAX_LINES = 20
    }
}
