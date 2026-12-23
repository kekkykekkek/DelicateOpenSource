package dev.delicate.command

import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import dev.delicate.module.Faults
import dev.delicate.module.ModuleManager
import dev.delicate.util.ClassScanner
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

object CommandManager {
    /** What a chat line starts with to be read as a Delicate command. Set with the prefix command. */
    val PREFIX: String get() = GlobalSettings.prefix
    val commands = mutableListOf<Command>()

    /** Options shown at once at most; the chat list scrolls through them. */
    private const val MAX_OPTIONS = 60

    /** The word being typed, where it starts after the prefix, what fits it, and whether it is the command's own name. */
    class Completion(
        val typed: String,
        val start: Int,
        val options: List<String>,
        val naming: Boolean,
    )

    fun init() {
        commands.addAll(
            ClassScanner
                .scan("dev.delicate.command.commands", Command::class.java)
                .sortedBy { it.name },
        )

        ClientSendMessageEvents.ALLOW_CHAT.register { message ->
            if (message.startsWith(PREFIX)) {
                run(message.removePrefix(PREFIX).trim())
                false
            } else {
                true
            }
        }
    }

    /** Commands plugins added; on a shared alias the client's own, or the one added first, answers. */
    private val added = ArrayList<Command>()

    /**
     * Adds a plugin's command, keeping the list sorted. Returns why it was refused (name already taken), or null. An
     * alias already in use is skipped with a warning.
     */
    fun register(command: Command): String? {
        if (commands.contains(command)) return null
        commands.firstOrNull { it.matches(command.name) }?.let { return "the name ${command.name} is taken by ${it.name}" }
        command.aliases.forEach { alias ->
            commands.firstOrNull { it.matches(alias) }?.let {
                DelicateMod.logger.warn("[CommandManager] ${command.name}: alias $alias already runs ${it.name}, which keeps it")
            }
        }
        val index = commands.indexOfFirst { it.name.compareTo(command.name, ignoreCase = true) > 0 }
        if (index < 0) commands.add(command) else commands.add(index, command)
        added.add(command)
        return null
    }

    fun unregister(command: Command) {
        commands.remove(command)
        added.remove(command)
    }

    /** The command [label] runs: a name before an alias, and on an alias the client's own, then plugins' in order. */
    fun find(label: String): Command? = commands.firstOrNull { it.name.equals(label, ignoreCase = true) }
        ?: commands.firstOrNull { it !in added && it.matches(label) }
        ?: added.firstOrNull { it.matches(label) }

    /** Runs [input] as a command line without its prefix, as typed after it. A module's name works as a command too. */
    fun run(input: String) {
        val words = CommandLine.split(input)
        val label = words.firstOrNull() ?: return
        val args = words.drop(1)

        val cmd = find(label)
        if (cmd == null) {
            val module = ModuleManager.getByName(label) ?: return chat("§cUnknown command §f$label§c — try ${PREFIX}help")
            return ModuleSettings.run(module, args)
        }
        try {
            cmd.execute(args)
        } catch (t: Throwable) {
            Faults.report("Command ${cmd.name}", t)
            chat("§c${PREFIX}${cmd.name} failed: ${t.javaClass.simpleName}. The log has the full error.")
        }
    }

    /** What fits the word being typed in [line], the text after the prefix. */
    fun complete(line: String): Completion {
        val words = CommandLine.words(line)
        val last = words.last()
        val options =
            if (words.size == 1) {
                commands.flatMap { listOf(it.name) + it.aliases }.sorted() + Suggest.modules().sorted()
            } else {
                val label = words[0].text
                val args = words.drop(1).map { it.text }
                val cmd = find(label)
                val module = if (cmd == null) ModuleManager.getByName(label) else null
                runCatching {
                    cmd?.suggest(args) ?: module?.let { ModuleSettings.suggest(it, args) } ?: emptyList()
                }.getOrDefault(emptyList())
            }
        val typed = last.text.lowercase()
        val fitting = options.filter { it.lowercase().startsWith(typed) }.distinct().take(MAX_OPTIONS)
        return Completion(last.text, last.start, fitting, words.size == 1)
    }

    @JvmStatic
    fun chat(message: String) = chat(message, null)

    /** [message] in chat, with [action] as a link after it when given. */
    fun chat(
        message: String,
        action: ChatAction?,
    ) {
        DelicateMod.mc.player?.displayClientMessage(line(message, action), false)
    }

    /**
     * "`[Delicate]` message", then " `[label]`" in green when there is an [action]. Clicking the label fills the chat box:
     * a run-command click would go to the server as a slash command.
     */
    fun line(
        message: String,
        action: ChatAction? = null,
    ): Component {
        val text = Component.literal("§8[§5${DelicateMod.NAME}§8] §r$message")
        if (action != null) {
            text.append(
                Component.literal(" [${action.label}]").withStyle { style ->
                    style
                        .withColor(ChatFormatting.GREEN)
                        .withClickEvent(ClickEvent.SuggestCommand(action.suggest))
                        .withHoverEvent(HoverEvent.ShowText(Component.literal(action.hover)))
                },
            )
        }
        return text
    }
}

/** A link at the end of a chat line: [label] to click, the command it fills in, and the text shown on hover. */
class ChatAction(
    val label: String,
    val suggest: String,
    val hover: String,
)
