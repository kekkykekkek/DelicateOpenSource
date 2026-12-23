package dev.delicate.command.commands

import dev.delicate.command.Command
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.WebhookAlerts

class WebhookCommand :
    Command(
        "webhook",
        "Check WebhookAlerts' setup and send a test alert",
        ".webhook [test|status]",
        "webhooks",
    ) {
    override val subcommands = listOf("test", "status")

    override fun execute(args: List<String>) {
        val module = ModuleManager.get<WebhookAlerts>() ?: return error("WebhookAlerts module not found")

        when (args.firstOrNull()?.lowercase()) {
            "test" -> if (module.sendTest()) chat("§7Test alert sent; the answer shows here.")
            null, "status" -> chat("§7WebhookAlerts: ${module.status()}")
            else -> chat("§7Usage: §f$usage")
        }
    }
}
