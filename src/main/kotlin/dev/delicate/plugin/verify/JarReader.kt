package dev.delicate.plugin.verify

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

class PluginJar(
    val manifest: PluginManifest,
    /** Internal name to class bytes. */
    val classes: Map<String, ByteArray>,
    val sha256: String,
)

object JarReader {
    const val MAX_JAR_BYTES = 16 * 1024 * 1024
    const val MAX_ENTRIES = 4000
    const val MAX_ENTRY_BYTES = 2 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 64 * 1024 * 1024
    const val MAX_RATIO = 100

    private val rejectedSuffixes = listOf(".jar", ".zip", ".so", ".dll", ".dylib", ".jnilib")
    private val rejectedPrefixes = listOf("META-INF/versions/", "META-INF/services/")
    private val rejectedNames = setOf("fabric.mod.json", "module-info.class", "META-INF/versions/module-info.class")

    fun read(jar: ByteArray): PluginJar {
        if (jar.size > MAX_JAR_BYTES) throw PluginRejected("jar is larger than ${MAX_JAR_BYTES / 1024 / 1024} MB")

        val classes = HashMap<String, ByteArray>()
        val seen = HashSet<String>()
        var manifestBytes: ByteArray? = null
        var total = 0L

        try {
            ZipInputStream(ByteArrayInputStream(jar)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (!seen.add(name)) throw PluginRejected("duplicate entry $name")
                    if (seen.size > MAX_ENTRIES) throw PluginRejected("more than $MAX_ENTRIES entries")
                    checkName(name)
                    if (entry.isDirectory) continue

                    val bytes = readEntry(zip, name)
                    total += bytes.size
                    if (total > MAX_TOTAL_BYTES) throw PluginRejected("unpacked size is over ${MAX_TOTAL_BYTES / 1024 / 1024} MB")
                    if (total > jar.size.toLong() * MAX_RATIO + MAX_ENTRY_BYTES) throw PluginRejected("compression ratio is too high")

                    when {
                        name == PluginManifest.FILE -> manifestBytes = bytes
                        name.endsWith(".class") -> classes[name.removeSuffix(".class")] = bytes
                    }
                }
            }
        } catch (e: ZipException) {
            throw PluginRejected("not a valid jar: ${e.message}")
        } catch (e: IOException) {
            throw PluginRejected("could not read jar: ${e.message}")
        }

        val manifest = PluginManifest.parse(manifestBytes ?: throw PluginRejected("missing ${PluginManifest.FILE}"))
        if (classes.isEmpty()) throw PluginRejected("jar has no classes")
        return PluginJar(manifest, classes, sha256(jar))
    }

    private fun checkName(name: String) {
        val parts = name.split('/')
        if (name.startsWith("/") || '\\' in name || '\u0000' in name || parts.any { it == ".." || it == "." }) {
            throw PluginRejected("bad entry name $name")
        }
        if (name in rejectedNames || rejectedSuffixes.any { name.endsWith(it, ignoreCase = true) } ||
            rejectedPrefixes.any { name.startsWith(it) }
        ) {
            throw PluginRejected("entry $name is not allowed in a plugin")
        }
    }

    private fun readEntry(
        zip: ZipInputStream,
        name: String,
    ): ByteArray {
        val bytes = zip.readNBytes(MAX_ENTRY_BYTES + 1)
        if (bytes.size > MAX_ENTRY_BYTES) throw PluginRejected("entry $name is over ${MAX_ENTRY_BYTES / 1024 / 1024} MB")
        return bytes
    }

    private fun sha256(bytes: ByteArray): String = java.security.MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
