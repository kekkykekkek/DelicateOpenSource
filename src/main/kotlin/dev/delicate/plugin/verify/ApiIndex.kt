package dev.delicate.plugin.verify

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode

class ApiMember(
    val name: String,
    val desc: String,
    val access: Int,
    val permission: String?,
) {
    val isStatic: Boolean get() = access and Opcodes.ACC_STATIC != 0

    /** - Protected too: the JVM enforces that itself */
    val visible: Boolean get() = access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_PROTECTED) != 0 && access and Opcodes.ACC_SYNTHETIC == 0
}

class ApiClass(
    val name: String,
    val access: Int,
    val superName: String?,
    val interfaces: List<String>,
    val extensible: Boolean,
    val constructible: Boolean,
    val permission: String?,
    val methods: List<ApiMember>,
    val fields: List<ApiMember>,
) {
    val isInterface: Boolean get() = access and Opcodes.ACC_INTERFACE != 0
}

/** The plugin API read from class bytes, so verifying needs no host classes loaded. */
class ApiIndex(
    private val source: (internal: String) -> ByteArray? = ::resource,
) {
    private val cache = HashMap<String, ApiClass?>()

    /** A public API class, or null. */
    operator fun get(internal: String): ApiClass? {
        if (!internal.startsWith(Verifier.API_PREFIX)) return null
        return cache.getOrPut(internal) { read(internal) }
    }

    private fun read(internal: String): ApiClass? {
        val bytes = source(internal) ?: return null
        val node = ClassNode()
        ClassReader(bytes).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        if (node.access and Opcodes.ACC_PUBLIC == 0 || node.access and Opcodes.ACC_SYNTHETIC != 0) return null
        val annotations = node.visibleAnnotations.orEmpty()
        return ApiClass(
            node.name,
            node.access,
            node.superName,
            node.interfaces,
            annotations.any { it.desc == EXTENSIBLE },
            annotations.any { it.desc == CONSTRUCTIBLE },
            permission(annotations),
            node.methods.map { ApiMember(it.name, it.desc, it.access, permission(it.visibleAnnotations.orEmpty())) },
            node.fields.map { ApiMember(it.name, it.desc, it.access, permission(it.visibleAnnotations.orEmpty())) },
        )
    }

    private fun permission(annotations: List<AnnotationNode>): String? {
        val node = annotations.firstOrNull { it.desc == PERMISSION } ?: return null
        val values = node.values ?: return null
        return values.chunked(2).firstOrNull { it[0] == "value" }?.get(1) as? String
    }

    companion object {
        private const val EXTENSIBLE = "Ldev/delicate/plugin/api/PluginExtensible;"
        private const val CONSTRUCTIBLE = "Ldev/delicate/plugin/api/PluginConstructible;"
        private const val PERMISSION = "Ldev/delicate/plugin/api/RequiresPermission;"

        private fun resource(internal: String): ByteArray? = ApiIndex::class.java.getResourceAsStream("/$internal.class")?.use { it.readBytes() }
    }
}
