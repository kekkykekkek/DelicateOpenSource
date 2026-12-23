package dev.delicate.plugin.verify

import com.example.hudtext.HudTextPlugin
import com.example.marker.MarkerPlugin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExamplePluginsTest {
    private val verifier = Verifier()

    private fun violations(
        anchor: Class<*>,
        pkg: String,
        main: String,
        permissions: List<String>,
    ) = verifier
        .verify(manifest(pkg = pkg, main = main, permissions = permissions), compiledPackage(anchor, pkg.replace('.', '/')))
        .map { it.toString() }

    @Test
    fun `marker verifies with its permissions`() {
        val perms = listOf("modules", "render.world", "commands", "storage")
        assertEquals(emptyList(), violations(MarkerPlugin::class.java, "com.example.marker", "com.example.marker.MarkerPlugin", perms))
    }

    @Test
    fun `hud text verifies with its permissions`() {
        val perms = listOf("modules", "render.hud")
        assertEquals(emptyList(), violations(HudTextPlugin::class.java, "com.example.hudtext", "com.example.hudtext.HudTextPlugin", perms))
    }

    @Test
    fun `each permission is required`() {
        val all = listOf("modules", "render.world", "commands", "storage")
        for (missing in all) {
            val found = violations(MarkerPlugin::class.java, "com.example.marker", "com.example.marker.MarkerPlugin", all - missing)
            assertTrue(found.any { "needs permission \"$missing\"" in it }, "dropping $missing gave $found")
        }
        val hud = violations(HudTextPlugin::class.java, "com.example.hudtext", "com.example.hudtext.HudTextPlugin", listOf("modules"))
        assertTrue(hud.any { "needs permission \"render.hud\"" in it }, "$hud")
    }

    @Test
    fun `high-risk examples verify and need each permission`() {
        val nearby = listOf("modules", "render.hud", "world.read")
        assertEquals(emptyList(), violations(com.example.nearby.NearbyPlugin::class.java, "com.example.nearby", "com.example.nearby.NearbyPlugin", nearby))
        val noPush = listOf("modules", "world.read", "packets.read", "packets.modify")
        assertEquals(emptyList(), violations(com.example.nopush.NoPushPlugin::class.java, "com.example.nopush", "com.example.nopush.NoPushPlugin", noPush))
        for (missing in noPush) {
            val found = violations(com.example.nopush.NoPushPlugin::class.java, "com.example.nopush", "com.example.nopush.NoPushPlugin", noPush - missing)
            assertTrue(found.any { "needs permission \"$missing\"" in it }, "dropping $missing gave $found")
        }
    }

    @Test
    fun `plugins cannot close a handle the host owns`() {
        val (name, bytes) =
            evilClass {
                method(desc = "(Ldev/delicate/plugin/api/MovementInput;)V") {
                    visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0)
                    visitMethodInsn(org.objectweb.asm.Opcodes.INVOKEVIRTUAL, "dev/delicate/plugin/api/MovementInput", "close", "()V", false)
                    visitInsn(org.objectweb.asm.Opcodes.RETURN)
                }
            }
        val found = verifier.verify(manifest(permissions = listOf("player.control")), mapOf(name to bytes)).map { it.toString() }
        assertTrue(found.any { "calls dev/delicate/plugin/api/MovementInput#close" in it }, "$found")
    }

    @Test
    fun `internal API members are out of reach`() {
        val (name, bytes) =
            evilClass {
                method(desc = "(Ldev/delicate/plugin/api/PluginModule;)V") {
                    visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0)
                    visitMethodInsn(
                        org.objectweb.asm.Opcodes.INVOKEVIRTUAL,
                        "dev/delicate/plugin/api/PluginModule",
                        "getOwner\$delicate",
                        "()Ldev/delicate/plugin/PluginContextImpl;",
                        false,
                    )
                    visitInsn(org.objectweb.asm.Opcodes.POP)
                    visitInsn(org.objectweb.asm.Opcodes.RETURN)
                }
            }
        val found = verifier.verify(manifest(permissions = listOf("modules")), mapOf(name to bytes)).map { it.toString() }
        assertTrue(found.any { "uses dev/delicate/plugin/PluginContextImpl" in it }, "$found")
        assertTrue(found.any { "getOwner" in it }, "$found")
    }
}

class ExampleJarsTest {
    private fun exampleJar(
        anchor: Class<*>,
        pkg: String,
        resource: String,
    ): ByteArray {
        val manifest = ExampleJarsTest::class.java.getResourceAsStream("/$resource/delicate.plugin.json")!!.readBytes()
        return jar(compiledPackage(anchor, pkg).mapKeys { "${it.key}.class" } + (PluginManifest.FILE to manifest))
    }

    @Test
    fun `shipped example jars pass the whole pipeline`() {
        PluginPipeline.prepare(exampleJar(com.example.marker.MarkerPlugin::class.java, "com/example/marker", "example-marker"))
        PluginPipeline.prepare(exampleJar(com.example.hudtext.HudTextPlugin::class.java, "com/example/hudtext", "example-hudtext"))
        PluginPipeline.prepare(exampleJar(com.example.hello.HelloPlugin::class.java, "com/example/hello", "example-plugin"))
        PluginPipeline.prepare(exampleJar(com.example.nearby.NearbyPlugin::class.java, "com/example/nearby", "example-nearby"))
        PluginPipeline.prepare(exampleJar(com.example.nopush.NoPushPlugin::class.java, "com/example/nopush", "example-nopush"))
    }
}
