package dev.delicate.plugin.verify

import dev.delicate.plugin.guard.Instrumenter

class PreparedPlugin(
    val manifest: PluginManifest,
    val sha256: String,
    val loader: PluginClassLoader,
)

/** Jar bytes to a loader holding only verified, instrumented classes. */
object PluginPipeline {
    private val filter by lazy { FilteringLoader() }

    fun prepare(
        jar: ByteArray,
        verifier: Verifier = Verifier(),
    ): PreparedPlugin {
        val read = JarReader.read(jar)
        val violations = verifier.verify(read)
        if (violations.isNotEmpty()) throw PluginRejected(violations.map { it.toString() })
        val instrumented =
            read.classes.mapValues { (name, bytes) ->
                try {
                    Instrumenter.instrument(bytes)
                } catch (e: Exception) {
                    throw PluginRejected("$name could not be instrumented: ${e.message}")
                }
            }
        return PreparedPlugin(read.manifest, read.sha256, PluginClassLoader(read.manifest.id, instrumented, filter))
    }
}
