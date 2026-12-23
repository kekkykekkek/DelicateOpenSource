package dev.delicate.plugin.verify

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

const val EVIL = "com/example/evil/Evil"

fun manifest(
    pkg: String = "com.example.evil",
    main: String = "$pkg.Main",
    permissions: List<String> = emptyList(),
) = PluginManifest("test-plugin", "Test", "1.0", 1, main, pkg, permissions = permissions)

fun evilClass(
    name: String = EVIL,
    superName: String = "java/lang/Object",
    interfaces: Array<String>? = null,
    version: Int = Opcodes.V25,
    body: ClassWriter.() -> Unit = {},
): Pair<String, ByteArray> {
    val cw = ClassWriter(ClassWriter.COMPUTE_MAXS)
    cw.visit(version, Opcodes.ACC_PUBLIC or Opcodes.ACC_SUPER, name, null, superName, interfaces)
    cw.body()
    cw.visitEnd()
    return name to cw.toByteArray()
}

/** - Straight-line code only, no frames are computed */
fun ClassWriter.method(
    name: String = "run",
    desc: String = "()V",
    access: Int = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
    code: MethodVisitor.() -> Unit,
) {
    val mv = visitMethod(access, name, desc, null, null)
    mv.visitCode()
    mv.code()
    mv.visitMaxs(0, 0)
    mv.visitEnd()
}

/** Bytes of every compiled class under [pkg] in the test output. */
fun compiledPackage(
    anchor: Class<*>,
    pkg: String,
): Map<String, ByteArray> {
    val root = File(anchor.protectionDomain.codeSource.location.toURI())
    val dir = File(root, pkg)
    return dir
        .walkTopDown()
        .filter { it.isFile && it.name.endsWith(".class") }
        .associate { it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class") to it.readBytes() }
}

fun jar(entries: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

fun manifestJson(
    id: String = "hello-plugin",
    pkg: String = "com.example.hello",
    main: String = "$pkg.HelloPlugin",
    extra: String = "",
): ByteArray = """{"id":"$id","name":"Hello","version":"1.0","api":1,"main":"$main","package":"$pkg"$extra}""".toByteArray()

fun helloJar(extra: String = "", version: String = "1.0"): ByteArray = jar(
    compiledPackage(com.example.hello.HelloPlugin::class.java, "com/example/hello").mapKeys { "${it.key}.class" } +
        (
            PluginManifest.FILE to
                """{"id":"hello-plugin","name":"Hello","version":"$version","api":1,"main":"com.example.hello.HelloPlugin","package":"com.example.hello"$extra}"""
                    .toByteArray()
            ),
)
