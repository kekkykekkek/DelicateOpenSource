package dev.delicate.command

abstract class Command(
    val name: String,
    val description: String,
    usage: String,
    vararg val aliases: String,
) {
    /** Written with a leading "." and shown with whatever prefix is set now. */
    private val rawUsage = usage

    val usage: String get() = if (rawUsage.startsWith(".")) CommandManager.PREFIX + rawUsage.drop(1) else rawUsage

    /** The words this command takes first, offered while the first argument is typed. */
    open val subcommands: List<String> = emptyList()

    abstract fun execute(args: List<String>)

    /** What to offer for the last of [args], the one being typed; the manager keeps the ones that fit it. */
    open fun suggest(args: List<String>): List<String> = if (args.size == 1) subcommands else emptyList()

    protected fun chat(message: String) = CommandManager.chat(message)

    protected fun error(message: String) = chat("§cError: $message")

    fun matches(input: String) = name.equals(input, ignoreCase = true) || aliases.any { it.equals(input, ignoreCase = true) }
}
