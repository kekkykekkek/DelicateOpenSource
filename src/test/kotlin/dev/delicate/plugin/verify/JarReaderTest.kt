package dev.delicate.plugin.verify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JarReaderTest {
    private val someClass = evilClass(name = "com/example/hello/A").second

    private fun rejected(
        expected: String,
        jar: ByteArray,
    ) {
        val e = assertFailsWith<PluginRejected> { JarReader.read(jar) }
        assertTrue(e.reasons.any { expected in it }, "expected \"$expected\" in ${e.reasons}")
    }

    private fun withManifest(
        vararg extra: Pair<String, ByteArray>,
        manifest: ByteArray = manifestJson(),
    ) = jar(mapOf(PluginManifest.FILE to manifest, "com/example/hello/A.class" to someClass) + extra)

    @Test
    fun `valid jar is read`() {
        val read = JarReader.read(withManifest())
        assertEquals("hello-plugin", read.manifest.id)
        assertEquals(setOf("com/example/hello/A"), read.classes.keys)
        assertEquals(64, read.sha256.length)
    }

    @Test
    fun `missing manifest`() = rejected("missing", jar(mapOf("com/example/hello/A.class" to someClass)))

    @Test
    fun `path traversal`() = rejected("bad entry name", withManifest("../evil.class" to someClass))

    @Test
    fun `nested jars`() = rejected("not allowed", withManifest("lib/inner.jar" to ByteArray(4)))

    @Test
    fun `native libraries`() = rejected("not allowed", withManifest("libevil.so" to ByteArray(4)))

    @Test
    fun `service files`() = rejected("not allowed", withManifest("META-INF/services/java.lang.Runnable" to ByteArray(4)))

    @Test
    fun `fabric mods`() = rejected("not allowed", withManifest("fabric.mod.json" to ByteArray(4)))

    @Test
    fun `duplicate entries`() {
        val jar = withManifest("dupA.txt" to ByteArray(1), "dupB.txt" to ByteArray(1))
        val marker = "dupB".toByteArray()
        var i = 0
        while (i <= jar.size - marker.size) {
            if (marker.indices.all { jar[i + it] == marker[it] }) jar[i + 3] = 'A'.code.toByte()
            i++
        }
        rejected("duplicate", jar)
    }

    @Test
    fun `oversized entries`() = rejected("is over", withManifest("big.bin" to ByteArray(JarReader.MAX_ENTRY_BYTES + 1)))

    @Test
    fun `zip bombs`() {
        val bombs = (0 until 12).map { "bomb$it.bin" to ByteArray(JarReader.MAX_ENTRY_BYTES) }
        rejected("compression ratio", withManifest(*bombs.toTypedArray()))
    }

    @Test
    fun `bad id`() = rejected("id", withManifest(manifest = manifestJson(id = "Bad Id")))

    @Test
    fun `reserved package`() = rejected("reserved", withManifest(manifest = manifestJson(pkg = "dev.delicate.evil", main = "dev.delicate.evil.Main")))

    @Test
    fun `unknown permission`() = rejected("unknown permission", withManifest(manifest = manifestJson(extra = ""","permissions":["root"]""")))

    @Test
    fun `net hosts need net`() = rejected("need the \"net\"", withManifest(manifest = manifestJson(extra = ""","net":["api.example.com"]""")))

    @Test
    fun `ip hosts are rejected`() = rejected("not a public host", withManifest(manifest = manifestJson(extra = ""","permissions":["net"],"net":["127.0.0.1"]""")))

    @Test
    fun `unknown manifest keys`() = rejected("invalid", withManifest(manifest = manifestJson(extra = ""","mixins":["x.json"]""")))
}
