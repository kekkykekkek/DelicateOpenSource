package dev.delicate.plugin.guard

/** - No stack trace: thrown often, never inspected */
class PluginKilled(
    message: String,
) : Error(message, null, false, false)
