package dev.delicate.plugin.verify

import com.example.hello.HelloPlugin
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.PluginHandle
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.guard.Budget
import dev.delicate.plugin.guard.GuardedPlugin
import dev.delicate.plugin.guard.PluginGuard
import org.objectweb.asm.Opcodes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame

class PluginLoadTest {
    private val helloJar: ByteArray =
        jar(
            compiledPackage(HelloPlugin::class.java, "com/example/hello").mapKeys { "${it.key}.class" } +
                (PluginManifest.FILE to manifestJson()),
        )

    @Test
    fun `hello plugin loads and runs in its own loader`() {
        val prepared = PluginPipeline.prepare(helloJar)
        val main = prepared.loader.loadClass(prepared.manifest.main)
        assertNotSame(HelloPlugin::class.java, main)

        val lines = mutableListOf<String>()
        val ctx = PluginContextImpl("hello-plugin", PluginHandle("hello-plugin"), { _, _, message -> lines += message })
        val plugin = main.getDeclaredConstructor().newInstance() as Plugin
        PluginGuard.call(GuardedPlugin("hello-plugin"), Budget.LOAD) { plugin.onLoad(ctx) }
        assertEquals(listOf("hello hello-plugin [fast, slow] [a=2, b=1] 42 Point(x=3, y=4) slow 5"), lines)
    }

    @Test
    fun `filter refuses classes outside the allowlist`() {
        val loader = PluginPipeline.prepare(helloJar).loader
        assertFailsWith<ClassNotFoundException> { loader.loadClass("java.lang.System") }
        assertFailsWith<ClassNotFoundException> { loader.loadClass("dev.delicate.DelicateMod") }
        assertFailsWith<ClassNotFoundException> { loader.loadClass("dev.delicate.plugin.verify.Verifier") }
    }

    @Test
    fun `unverified bytes still cannot link to System`() {
        val (name, bytes) =
            evilClass {
                method {
                    visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "gc", "()V", false)
                    visitInsn(Opcodes.RETURN)
                }
            }
        val loader = PluginClassLoader("evil", mapOf(name to bytes), FilteringLoader())
        val run = loader.loadClass(name.replace('/', '.')).getMethod("run")
        val e = assertFailsWith<java.lang.reflect.InvocationTargetException> { run.invoke(null) }
        assertEquals<Class<*>>(NoClassDefFoundError::class.java, e.targetException.javaClass)
    }

    @Test
    fun `rejected jar never reaches a loader`() {
        val evil = evilClass(name = "com/example/hello/HelloPlugin", superName = "java/lang/Thread")
        val jar = jar(mapOf("${evil.first}.class" to evil.second, PluginManifest.FILE to manifestJson()))
        assertFailsWith<PluginRejected> { PluginPipeline.prepare(jar) }
    }
}
