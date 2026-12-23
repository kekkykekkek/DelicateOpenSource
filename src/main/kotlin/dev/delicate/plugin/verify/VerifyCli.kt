package dev.delicate.plugin.verify

import dev.delicate.plugin.PluginPermission
import java.io.File
import kotlin.system.exitProcess

/** `verifyPlugin` from the SDK: the client's own checks, run at build time. */
object VerifyCli {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println("usage: VerifyCli <plugin.jar>...")
            exitProcess(2)
        }
        var failed = false
        for (path in args) {
            val file = File(path)
            try {
                val prepared = PluginPipeline.prepare(file.readBytes())
                val m = prepared.manifest
                println("${file.name}: OK, ${m.name} ${m.version} (${m.id})")
                println("  permissions: ${m.permissions.ifEmpty { listOf("none") }.joinToString(", ")}")
                PluginPermission.warnings(m).forEach { println("  warning shown to users: $it") }
            } catch (e: PluginRejected) {
                failed = true
                System.err.println("${file.name}: REJECTED")
                e.reasons.forEach { System.err.println("  $it") }
                if (e.reasons.any { "calls " in it || "uses " in it }) {
                    System.err.println("  What plugins may call is listed in build/delicate/allowlist.txt")
                }
            }
        }
        if (failed) exitProcess(1)
    }
}
