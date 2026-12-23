package dev.delicate.plugin.verify

import com.example.hello.HelloPlugin
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes.*
import org.objectweb.asm.Type
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VerifierTest {
    private val verifier = Verifier()

    private fun violations(
        vararg classes: Pair<String, ByteArray>,
        manifest: PluginManifest = manifest(),
    ): List<String> = verifier.verify(manifest, classes.toMap()).map { it.toString() }

    private fun assertRejected(
        expected: String,
        vararg classes: Pair<String, ByteArray>,
        manifest: PluginManifest = manifest(),
    ) {
        val found = violations(*classes, manifest = manifest)
        assertTrue(found.any { expected in it }, "expected \"$expected\" in:\n${found.joinToString("\n")}")
    }

    private fun code(body: org.objectweb.asm.MethodVisitor.() -> Unit) = evilClass { method(code = body) }

    private val lookup = "Ljava/lang/invoke/MethodHandles\$Lookup;"
    private val metafactory =
        Handle(
            H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "(${lookup}Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;" +
                "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
            false,
        )

    @Test
    fun `kotlin sample plugin is accepted`() {
        val classes = compiledPackage(HelloPlugin::class.java, "com/example/hello")
        val manifest = manifest(pkg = "com.example.hello", main = "com.example.hello.HelloPlugin")
        assertEquals(emptyList(), verifier.verify(manifest, classes).map { it.toString() })
    }

    @Test
    fun `reflection is rejected`() = assertRejected(
        "calls java/lang/Class#forName",
        code {
            visitLdcInsn("java.lang.Runtime")
            visitMethodInsn(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;)Ljava/lang/Class;", false)
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `getClass is rejected`() = assertRejected(
        "calls java/lang/Object#getClass",
        code {
            visitLdcInsn("x")
            visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false)
            visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;", false)
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `System is rejected`() = assertRejected(
        "uses java/lang/System",
        code {
            visitInsn(ICONST_0)
            visitMethodInsn(INVOKESTATIC, "java/lang/System", "exit", "(I)V", false)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `files are rejected`() = assertRejected(
        "uses java/io/File",
        code {
            visitTypeInsn(NEW, "java/io/File")
            visitInsn(DUP)
            visitLdcInsn("/etc/passwd")
            visitMethodInsn(INVOKESPECIAL, "java/io/File", "<init>", "(Ljava/lang/String;)V", false)
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `method handle constants are rejected`() = assertRejected(
        "method handle constants",
        code {
            visitLdcInsn(Handle(H_INVOKESTATIC, "java/lang/System", "gc", "()V", false))
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `method type constants are rejected`() = assertRejected(
        "method type constants",
        code {
            visitLdcInsn(Type.getMethodType("()V"))
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `dynamic constants are rejected`() = assertRejected(
        "dynamic constants",
        code {
            visitLdcInsn(
                ConstantDynamic(
                    "x",
                    "Ljava/lang/Object;",
                    Handle(H_INVOKESTATIC, EVIL, "bsm", "(${lookup}Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;", false),
                ),
            )
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `own bootstrap methods are rejected`() = assertRejected(
        "invokedynamic with bootstrap",
        code {
            visitInvokeDynamicInsn(
                "x",
                "()V",
                Handle(
                    H_INVOKESTATIC,
                    EVIL,
                    "bsm",
                    "(${lookup}Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
                    false,
                ),
            )
            visitInsn(RETURN)
        },
    )

    @Test
    fun `serializable lambdas are rejected`() = assertRejected(
        "serializable lambdas",
        code {
            visitInvokeDynamicInsn(
                "run",
                "()Ljava/lang/Runnable;",
                Handle(
                    H_INVOKESTATIC,
                    "java/lang/invoke/LambdaMetafactory",
                    "altMetafactory",
                    "(${lookup}Ljava/lang/String;Ljava/lang/invoke/MethodType;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
                    false,
                ),
                Type.getMethodType("()V"),
                Handle(H_INVOKESTATIC, EVIL, "run", "()V", false),
                Type.getMethodType("()V"),
                1,
            )
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `lambda targeting a forbidden method is rejected`() = assertRejected(
        "calls java/lang/System#gc",
        code {
            visitInvokeDynamicInsn(
                "run",
                "()Ljava/lang/Runnable;",
                metafactory,
                Type.getMethodType("()V"),
                Handle(H_INVOKESTATIC, "java/lang/System", "gc", "()V", false),
                Type.getMethodType("()V"),
            )
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `lambda implementing an API interface is rejected`() = assertRejected(
        "lambda implements dev/delicate/plugin/api/PluginLog",
        evilClass {
            method(name = "fake", desc = "(Ljava/lang/String;)V") { visitInsn(RETURN) }
            method {
                visitInvokeDynamicInsn(
                    "info",
                    "()Ldev/delicate/plugin/api/PluginLog;",
                    metafactory,
                    Type.getMethodType("(Ljava/lang/String;)V"),
                    Handle(H_INVOKESTATIC, EVIL, "fake", "(Ljava/lang/String;)V", false),
                    Type.getMethodType("(Ljava/lang/String;)V"),
                )
                visitInsn(POP)
                visitInsn(RETURN)
            }
        },
    )

    @Test
    fun `extending Thread is rejected`() = assertRejected("extends java/lang/Thread", evilClass(superName = "java/lang/Thread"))

    @Test
    fun `extending ClassLoader is rejected`() = assertRejected("extends java/lang/ClassLoader", evilClass(superName = "java/lang/ClassLoader"))

    @Test
    fun `implementing an API interface is rejected`() = assertRejected(
        "implements dev/delicate/plugin/api/PluginContext",
        evilClass(interfaces = arrayOf("dev/delicate/plugin/api/PluginContext")),
    )

    @Test
    fun `native methods are rejected`() = assertRejected(
        "native methods",
        evilClass { visitMethod(ACC_PUBLIC or ACC_STATIC or ACC_NATIVE, "boom", "()V", null, null).visitEnd() },
    )

    @Test
    fun `finalize is rejected`() = assertRejected("finalize()", evilClass { method(name = "finalize", access = ACC_PROTECTED) { visitInsn(RETURN) } })

    @Test
    fun `synchronized is rejected`() = assertRejected(
        "synchronized blocks",
        code {
            visitLdcInsn("lock")
            visitInsn(MONITORENTER)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `classes outside the package are rejected`() = assertRejected("outside package", evilClass(name = "dev/delicate/Evil"))

    @Test
    fun `host class literals are rejected`() = assertRejected(
        "class literal java/lang/Runtime",
        code {
            visitLdcInsn(Type.getObjectType("java/lang/Runtime"))
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `writing allowed fields is rejected`() = assertRejected(
        "writes kotlin/Unit#INSTANCE",
        code {
            visitInsn(ACONST_NULL)
            visitFieldInsn(PUTSTATIC, "kotlin/Unit", "INSTANCE", "Lkotlin/Unit;")
            visitInsn(RETURN)
        },
    )

    @Test
    fun `forbidden field types are rejected`() = assertRejected(
        "uses java/lang/reflect/Method",
        evilClass { visitField(ACC_PUBLIC, "m", "Ljava/lang/reflect/Method;", null, null).visitEnd() },
    )

    @Test
    fun `forbidden catch types are rejected`() = assertRejected(
        "uses java/lang/reflect/InvocationTargetException",
        code {
            val start = org.objectweb.asm.Label()
            val end = org.objectweb.asm.Label()
            visitTryCatchBlock(start, end, end, "java/lang/reflect/InvocationTargetException")
            visitLabel(start)
            visitInsn(NOP)
            visitLabel(end)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `inherited forbidden methods are rejected`() = assertRejected(
        "calls $EVIL#getDeclaringClass",
        evilClass(superName = "java/lang/Enum") {
            method(desc = "(L$EVIL;)V") {
                visitVarInsn(ALOAD, 0)
                visitMethodInsn(INVOKEVIRTUAL, EVIL, "getDeclaringClass", "()Ljava/lang/Class;", false)
                visitInsn(POP)
                visitInsn(RETURN)
            }
        },
    )

    @Test
    fun `static calls through an own class are rejected`() = assertRejected(
        "calls $EVIL#forName",
        evilClass(superName = "dev/delicate/plugin/api/Plugin") {
            method {
                visitLdcInsn("x")
                visitMethodInsn(INVOKESTATIC, EVIL, "forName", "(Ljava/lang/String;)Ljava/lang/Class;", false)
                visitInsn(POP)
                visitInsn(RETURN)
            }
        },
    )

    @Test
    fun `forbidden Throwable methods are rejected`() = assertRejected(
        "calls java/lang/RuntimeException#getStackTrace",
        code {
            visitTypeInsn(NEW, "java/lang/RuntimeException")
            visitInsn(DUP)
            visitMethodInsn(INVOKESPECIAL, "java/lang/RuntimeException", "<init>", "()V", false)
            visitMethodInsn(INVOKEVIRTUAL, "java/lang/RuntimeException", "getStackTrace", "()[Ljava/lang/StackTraceElement;", false)
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `foreign nest hosts are rejected`() = assertRejected("nest host", evilClass { visitNestHost("dev/delicate/DelicateMod") })

    @Test
    fun `constructing API classes is rejected`() = assertRejected(
        "may not construct dev/delicate/plugin/api/Plugin",
        code {
            visitTypeInsn(NEW, "dev/delicate/plugin/api/Plugin")
            visitInsn(POP)
            visitInsn(RETURN)
        },
    )

    @Test
    fun `preview class files are rejected`() = assertRejected("preview", evilClass(version = V25 or (0xFFFF shl 16)))

    @Test
    fun `main must extend Plugin`() = assertRejected("does not extend", evilClass(name = "com/example/evil/Main"))

    @Test
    fun `gated API needs its permission`() {
        val ping =
            code {
                visitMethodInsn(INVOKESTATIC, "dev/delicate/plugin/api/TestGatedApi", "ping", "()I", false)
                visitInsn(POP)
                visitInsn(RETURN)
            }
        val main = evilClass(name = "com/example/evil/Main", superName = "dev/delicate/plugin/api/Plugin")
        assertRejected("needs permission \"net\"", ping, main)
        assertEquals(emptyList(), violations(ping, main.withPluginCtor(), manifest = manifest(permissions = listOf("net"))))
    }

    private fun Pair<String, ByteArray>.withPluginCtor(): Pair<String, ByteArray> = evilClass(name = first, superName = "dev/delicate/plugin/api/Plugin") {
        method(name = "<init>", access = ACC_PUBLIC) {
            visitVarInsn(ALOAD, 0)
            visitMethodInsn(INVOKESPECIAL, "dev/delicate/plugin/api/Plugin", "<init>", "()V", false)
            visitInsn(RETURN)
        }
        method(name = "onLoad", desc = "(Ldev/delicate/plugin/api/PluginContext;)V", access = ACC_PUBLIC) { visitInsn(RETURN) }
    }
}
