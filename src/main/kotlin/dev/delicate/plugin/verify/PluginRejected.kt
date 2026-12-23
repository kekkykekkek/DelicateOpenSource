package dev.delicate.plugin.verify

class PluginRejected(
    val reasons: List<String>,
) : Exception(reasons.joinToString("\n")) {
    constructor(reason: String) : this(listOf(reason))
}
