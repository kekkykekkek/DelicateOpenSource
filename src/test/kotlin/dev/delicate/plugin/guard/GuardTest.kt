package dev.delicate.plugin.guard

import com.example.looper.LoopPlugin
import dev.delicate.plugin.PluginContextImpl
import dev.delicate.plugin.PluginHandle
import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.verify.PluginManifest
import dev.delicate.plugin.verify.PluginPipeline
import dev.delicate.plugin.verify.compiledPackage
import dev.delicate.plugin.verify.evilClass
import dev.delicate.plugin.verify.jar
import dev.delicate.plugin.verify.manifestJson
import dev.delicate.plugin.verify.method
import org.junit.jupiter.api.Timeout
import org.objectweb.asm.Opcodes.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GuardTest {
    private val budget = 50_000_000L

    private fun multi(
        name: String,
        a: Int,
        b: Int,
    ) = evilClass(name = "com/example/looper/$name", interfaces = arrayOf("java/lang/Runnable")) {
        method(name = "<init>", access = ACC_PUBLIC) {
            visitVarInsn(ALOAD, 0)
            visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(RETURN)
        }
        method(access = ACC_PUBLIC) {
            visitLdcInsn(a)
            visitLdcInsn(b)
            visitMultiANewArrayInsn("[[I", 2)
            visitInsn(POP)
            visitInsn(RETURN)
        }
    }

    private val loader =
        PluginPipeline
            .prepare(
                jar(
                    compiledPackage(LoopPlugin::class.java, "com/example/looper").mapKeys { "${it.key}.class" } +
                        listOf(multi("MultiBig", 10_000, 10_000), multi("MultiSmall", 100, 100)).associate { "${it.first}.class" to it.second } +
                        (PluginManifest.FILE to manifestJson(id = "looper", pkg = "com.example.looper", main = "com.example.looper.LoopPlugin")),
                ),
            ).loader

    private fun runnable(name: String) = loader.loadClass("com.example.looper.$name").getDeclaredConstructor().newInstance() as Runnable

    private fun killedWithin(
        name: String,
        expected: String,
    ): GuardedPlugin {
        val plugin = GuardedPlugin("looper")
        val task = runnable(name)
        val start = System.nanoTime()
        assertNull(PluginGuard.call(plugin, budget) { task.run() })
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "$name took too long to kill")
        assertTrue(plugin.log.single().contains(expected), "expected \"$expected\" in ${plugin.log}")
        return plugin
    }

    @Test
    fun `infinite loop is killed`() {
        killedWithin("Spin", "ms budget")
    }

    @Test
    fun `catching Throwable does not stop the kill`() {
        killedWithin("CatchAndSpin", "ms budget")
    }

    @Test
    fun `finally does not run after the kill`() {
        killedWithin("SpinInFinally", "ms budget")
    }

    @Test
    fun `huge arrays are killed`() {
        killedWithin("HugeArray", "100000000 elements")
    }

    @Test
    fun `huge multi-dimensional arrays are killed`() {
        killedWithin("MultiBig", "100000000 elements")
    }

    @Test
    fun `small arrays work`() {
        val plugin = GuardedPlugin("looper")
        PluginGuard.call(plugin, budget) { runnable("MultiSmall").run() }
        val small = runnable("SmallArray")
        PluginGuard.call(plugin, budget) { small.run() }
        assertEquals(1010, small.javaClass.getMethod("getSize").invoke(small))
        assertEquals(emptyList(), plugin.log)
    }

    @Test
    fun `stack overflow is a strike, not a crash`() {
        killedWithin("Recurse", "overflowed the stack")
    }

    @Test
    fun `catching stack overflows still hits the deadline`() {
        killedWithin("RecurseAndCatch", "ms budget")
    }

    @Test
    fun `exceptions are strikes`() {
        killedWithin("Throws", "boom")
    }

    @Test
    fun `normal code runs and returns`() {
        val plugin = GuardedPlugin("looper")
        val busy = runnable("Busy")
        assertEquals(42, PluginGuard.call(plugin, 2_000_000_000L) { busy.run().let { 42 } })
        assertEquals(emptyList(), plugin.log)
    }

    @Test
    fun `three strikes disable the plugin`() {
        val plugin = GuardedPlugin("looper")
        val task = runnable("Throws")
        repeat(3) { PluginGuard.call(plugin, budget) { task.run() } }
        assertTrue(plugin.disabled)
        var ran = false
        assertNull(PluginGuard.call(plugin, budget) { ran = true })
        assertTrue(!ran)
    }

    @Test
    fun `strikes expire after the window`() {
        var now = 0L
        val plugin = GuardedPlugin("looper", clock = { now })
        repeat(2) { plugin.strike("x") }
        now += GuardedPlugin.STRIKE_WINDOW_NANOS + 1
        plugin.strike("x")
        assertTrue(!plugin.disabled)
    }

    @Test
    fun `hanging onLoad disables at once`() {
        var reason: String? = null
        val plugin = GuardedPlugin("looper", onDisable = { reason = it })
        val main = loader.loadClass("com.example.looper.LoopPlugin").getDeclaredConstructor().newInstance() as Plugin
        val ctx = PluginContextImpl("looper", PluginHandle("looper"), { _, _, _ -> })
        PluginGuard.call(plugin, Budget.LOAD.nanos / 5, fatal = true) { main.onLoad(ctx) }
        assertTrue(plugin.disabled)
        assertTrue(reason!!.contains("ms budget"))
    }

    @Test
    fun `plugin code outside a guard is stopped`() {
        val task = runnable("Spin")
        assertFailsWith<PluginKilled> { task.run() }
    }

    @Test
    fun `calls into another plugin while inside one are refused`() {
        val a = GuardedPlugin("a")
        val b = GuardedPlugin("b")
        PluginGuard.call(a, budget) {
            assertFailsWith<IllegalStateException> { PluginGuard.call(b, budget) {} }
        }
    }
}
