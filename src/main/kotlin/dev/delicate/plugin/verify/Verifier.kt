package dev.delicate.plugin.verify

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.FrameNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.MultiANewArrayInsnNode
import org.objectweb.asm.tree.TypeInsnNode

class Violation(
    val where: String,
    val message: String,
) {
    override fun toString(): String = "$where: $message"
}

/** Rejects any reference outside the plugin, the API and the [Allowlist]. */
class Verifier(
    private val allowlist: Allowlist = Allowlist.default,
    /** For walking JDK and Kotlin supertypes only. */
    private val host: ClassLoader = Verifier::class.java.classLoader,
    private val api: ApiIndex = ApiIndex(),
) {
    fun verify(jar: PluginJar): List<Violation> = verify(jar.manifest, jar.classes)

    fun verify(
        manifest: PluginManifest,
        classes: Map<String, ByteArray>,
    ): List<Violation> = Run(manifest, classes).run()

    private enum class Call { STATIC, VIRTUAL, CONSTRUCTOR }

    private inner class Run(
        val manifest: PluginManifest,
        val classes: Map<String, ByteArray>,
    ) {
        val nodes = HashMap<String, ClassNode>()
        val violations = LinkedHashSet<String>()
        val found = ArrayList<Violation>()
        val used = HashMap<String, String>()
        var where = ""
        var clazz: ClassNode? = null
        var method: MethodNode? = null

        fun run(): List<Violation> {
            for ((name, bytes) in classes) parse(name, bytes)
            if (found.isNotEmpty()) return found

            for (node in nodes.values) checkClass(node)
            checkMain()

            val granted = manifest.permissions.toSet()
            for ((permission, at) in used) {
                if (permission !in granted) found += Violation(at, "needs permission \"$permission\", which the manifest does not declare")
            }
            return found
        }

        fun fail(message: String) {
            if (violations.add("$where|$message")) found += Violation(where, message)
        }

        fun parse(
            name: String,
            bytes: ByteArray,
        ) {
            where = name
            val node = ClassNode()
            try {
                ClassReader(bytes).accept(node, 0)
            } catch (e: Exception) {
                fail("malformed class file")
                return
            }
            if (node.name != name) return fail("class file declares ${node.name}")
            if (!name.startsWith(manifest.internalPrefix)) return fail("class is outside package ${manifest.pkg}")
            if (node.version ushr 16 != 0) return fail("preview class files are not allowed")
            if (node.version and 0xFFFF > Opcodes.V25) return fail("class file version is newer than Java 25")
            nodes[name] = node
        }

        fun checkMain() {
            where = manifest.main
            var current = nodes[manifest.main.replace('.', '/')] ?: return fail("main class is missing")
            if (current.access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_INTERFACE) != 0) return fail("main class is abstract")
            while (true) {
                val parent = current.superName
                if (parent == PLUGIN_BASE) return
                current = nodes[parent] ?: return fail("main class does not extend ${PLUGIN_BASE.replace('/', '.')}")
            }
        }

        fun checkClass(node: ClassNode) {
            clazz = node
            method = null
            where = node.name

            if (node.access and Opcodes.ACC_MODULE != 0) fail("module descriptors are not allowed")
            node.superName?.let { checkExtends(it) } ?: fail("class has no superclass")
            node.interfaces.forEach { checkImplements(it) }
            node.nestHostClass?.let { if (it !in nodes) fail("nest host $it is not a plugin class") }
            node.nestMembers?.forEach { if (it !in nodes) fail("nest member $it is not a plugin class") }
            node.permittedSubclasses?.forEach { if (it !in nodes) fail("permitted subclass $it is not a plugin class") }
            node.recordComponents?.forEach { checkDesc(Type.getType(it.descriptor)) }

            for (field in node.fields) {
                where = "${node.name}.${field.name}"
                checkDesc(Type.getType(field.desc))
            }
            for (m in node.methods) checkMethod(node, m)
        }

        fun checkExtends(parent: String) {
            if (parent in nodes || parent in allowlist.extendable) return
            val api = apiClass(parent)
            if (api != null && !api.isInterface && api.extensible) {
                usePermission(api.permission)
                return
            }
            fail("extends $parent, which plugins may not extend")
        }

        fun checkImplements(itf: String) {
            if (itf in nodes || itf in allowlist.implementable) return
            val api = apiClass(itf)
            if (api != null && api.isInterface && api.extensible) {
                usePermission(api.permission)
                return
            }
            fail("implements $itf, which plugins may not implement")
        }

        fun checkMethod(
            node: ClassNode,
            m: MethodNode,
        ) {
            method = m
            where = "${node.name}.${m.name}${m.desc}"
            if (m.access and Opcodes.ACC_NATIVE != 0) fail("native methods are not allowed")
            if (m.access and Opcodes.ACC_SYNCHRONIZED != 0) fail("synchronized methods are not allowed")
            if (m.name == "finalize" && m.desc == "()V") fail("finalize() is not allowed")
            checkDesc(Type.getMethodType(m.desc))
            m.exceptions?.forEach { checkType(it) }
            m.tryCatchBlocks.forEach { block -> block.type?.let { checkType(it) } }

            val base = where
            for (insn in m.instructions) {
                if (insn is LineNumberNode) {
                    where = "$base:${insn.line}"
                    continue
                }
                checkInsn(insn)
            }
        }

        fun checkInsn(insn: AbstractInsnNode) {
            when (insn) {
                is MethodInsnNode -> {
                    val call =
                        when {
                            insn.opcode == Opcodes.INVOKESTATIC -> Call.STATIC
                            insn.name == "<init>" -> Call.CONSTRUCTOR
                            else -> Call.VIRTUAL
                        }
                    checkMethodRef(call, insn.owner, insn.name, insn.desc)
                }

                is FieldInsnNode -> checkFieldRef(insn.opcode, insn.owner, insn.name, insn.desc)

                is TypeInsnNode -> {
                    checkType(insn.desc)
                    if (insn.opcode == Opcodes.NEW) checkNew(insn.desc)
                }

                is MultiANewArrayInsnNode -> checkType(insn.desc)

                is LdcInsnNode -> checkConstant(insn.cst)

                is InvokeDynamicInsnNode -> checkIndy(insn)

                is FrameNode -> {
                    insn.local?.forEach { if (it is String) checkType(it) }
                    insn.stack?.forEach { if (it is String) checkType(it) }
                }

                else ->
                    if (insn.opcode == Opcodes.MONITORENTER || insn.opcode == Opcodes.MONITOREXIT) {
                        fail("synchronized blocks are not allowed")
                    }
            }
        }

        fun checkConstant(cst: Any?) {
            when (cst) {
                is Type ->
                    when (cst.sort) {
                        Type.OBJECT -> if (cst.internalName !in nodes) fail("class literal ${cst.internalName} is not a plugin class")

                        Type.ARRAY ->
                            if (cst.elementType.sort == Type.OBJECT && cst.elementType.internalName !in nodes) {
                                fail("class literal ${cst.descriptor} is not a plugin class")
                            }

                        else -> fail("method type constants are not allowed")
                    }

                is Handle -> fail("method handle constants are not allowed")

                is ConstantDynamic -> fail("dynamic constants are not allowed")
            }
        }

        fun checkType(internal: String) {
            if (internal.startsWith("[")) return checkDesc(Type.getType(internal))
            if (internal in nodes || allowlist.allowsType(internal)) return
            val api = apiClass(internal)
            if (api != null) return usePermission(api.permission)
            if (internal.startsWith(manifest.internalPrefix)) fail("references missing class $internal") else fail("uses $internal")
        }

        fun checkDesc(type: Type) {
            when (type.sort) {
                Type.ARRAY -> checkDesc(type.elementType)

                Type.OBJECT -> checkType(type.internalName)

                Type.METHOD -> {
                    type.argumentTypes.forEach { checkDesc(it) }
                    checkDesc(type.returnType)
                }
            }
        }

        fun checkNew(owner: String) {
            if (owner in nodes || owner in allowlist.types) return
            val api = apiClass(owner) ?: return
            if (!api.constructible) fail("may not construct $owner")
        }

        fun checkMethodRef(
            call: Call,
            owner: String,
            name: String,
            desc: String,
        ) {
            checkDesc(Type.getMethodType(desc))
            if (owner.startsWith("[")) {
                checkType(owner)
                if (call != Call.VIRTUAL || name != "clone" || desc != "()Ljava/lang/Object;") fail("calls $owner.$name$desc")
                return
            }
            checkType(owner)
            val ok =
                when (call) {
                    Call.CONSTRUCTOR -> constructorAllowed(owner, desc)
                    else -> methodAllowed(owner, name, desc, call == Call.STATIC)
                }
            if (!ok) fail("calls $owner#$name$desc")
        }

        fun constructorAllowed(
            owner: String,
            desc: String,
        ): Boolean {
            nodes[owner]?.let { node -> return node.methods.any { it.name == "<init>" && it.desc == desc } }
            if (allowlist.allowsMethod(owner, "<init>", desc)) return true
            val api = apiClass(owner) ?: return false
            val ctor = api.methods.firstOrNull { it.name == "<init>" && it.desc == desc && it.visible } ?: return false
            val superCall = method?.name == "<init>" && clazz?.superName == owner
            val allowed = api.constructible || (superCall && api.extensible)
            if (allowed) usePermission(ctor.permission)
            return allowed
        }

        /** - Overrides dispatch alike, so any ancestor's entry counts */
        fun methodAllowed(
            owner: String,
            name: String,
            desc: String,
            static: Boolean,
        ): Boolean {
            val queue = ArrayDeque<String>().apply { add(owner) }
            val seen = HashSet<String>()
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (!seen.add(current)) continue
                val node = nodes[current]
                if (node != null) {
                    if (node.methods.any { it.name == name && it.desc == desc }) return true
                    node.superName?.let { queue.add(it) }
                    queue.addAll(node.interfaces)
                    continue
                }
                if (externalMethodAllowed(current, name, desc, static)) return true
                if (static) continue
                val apiSuper = apiClass(current)
                if (apiSuper != null) {
                    apiSuper.superName?.let { queue.add(it) }
                    queue.addAll(apiSuper.interfaces)
                    if (apiSuper.isInterface) queue.add("java/lang/Object")
                    continue
                }
                val cls = hostClass(current) ?: continue
                cls.superclass?.let { queue.add(Type.getInternalName(it)) }
                cls.interfaces.forEach { queue.add(Type.getInternalName(it)) }
                if (cls.isInterface) queue.add("java/lang/Object")
            }
            return false
        }

        fun externalMethodAllowed(
            owner: String,
            name: String,
            desc: String,
            static: Boolean,
        ): Boolean {
            if (allowlist.allowsMethod(owner, name, desc)) return true
            if ('$' in name) return false
            val api = apiClass(owner) ?: return false
            val target =
                api.methods.firstOrNull { it.name == name && it.desc == desc && it.visible && it.isStatic == static } ?: return false
            usePermission(api.permission)
            usePermission(target.permission)
            return true
        }

        fun checkFieldRef(
            opcode: Int,
            owner: String,
            name: String,
            desc: String,
        ) {
            checkDesc(Type.getType(desc))
            checkType(owner)
            val put = opcode == Opcodes.PUTFIELD || opcode == Opcodes.PUTSTATIC
            val queue = ArrayDeque<String>().apply { add(owner) }
            val seen = HashSet<String>()
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (!seen.add(current)) continue
                val node = nodes[current]
                if (node == null) {
                    if (!put && externalFieldAllowed(current, name, desc)) return
                    continue
                }
                if (node.fields.any { it.name == name && it.desc == desc }) return
                node.superName?.let { queue.add(it) }
                queue.addAll(node.interfaces)
            }
            fail("${if (put) "writes" else "reads"} $owner#$name:$desc")
        }

        fun externalFieldAllowed(
            owner: String,
            name: String,
            desc: String,
        ): Boolean {
            if (allowlist.allowsField(owner, name, desc)) return true
            if ('$' in name) return false
            val api = apiClass(owner) ?: return false
            val field = api.fields.firstOrNull { it.name == name && it.desc == desc && it.visible } ?: return false
            usePermission(api.permission)
            usePermission(field.permission)
            return true
        }

        fun checkIndy(insn: InvokeDynamicInsnNode) {
            val bsm = insn.bsm
            val key = "${bsm.owner}#${bsm.name}${bsm.desc}"
            if (bsm.tag != Opcodes.H_INVOKESTATIC || key !in BOOTSTRAPS) return fail("invokedynamic with bootstrap $key")
            val type = Type.getMethodType(insn.desc)
            checkDesc(type)
            val args = insn.bsmArgs

            when (bsm.owner) {
                "java/lang/invoke/LambdaMetafactory" -> checkLambda(type, args, bsm.name == "altMetafactory")

                "java/lang/invoke/StringConcatFactory" ->
                    args.forEach { if (it !is String && it !is Number) fail("string concat constant $it") }

                "java/lang/runtime/ObjectMethods" -> {
                    val record = args.getOrNull(0) as? Type
                    if (record == null || record.internalName != clazz?.name) return fail("record bootstrap for another class")
                    if (args.getOrNull(1) !is String) fail("record bootstrap without names")
                    args.drop(2).forEach {
                        if (it !is Handle || it.tag != Opcodes.H_GETFIELD || it.owner != record.internalName) {
                            fail("record bootstrap with handle $it")
                        }
                    }
                }

                "java/lang/runtime/SwitchBootstraps" ->
                    args.forEach {
                        when (it) {
                            is Type -> checkDesc(it)
                            is String, is Int -> {}
                            else -> fail("switch label $it")
                        }
                    }
            }
        }

        fun checkLambda(
            site: Type,
            args: Array<Any>,
            alt: Boolean,
        ) {
            val itf = site.returnType
            if (itf.sort != Type.OBJECT) return fail("lambda without an interface")
            checkLambdaInterface(itf.internalName)

            val sam = args.getOrNull(0) as? Type
            val impl = args.getOrNull(1) as? Handle
            val instantiated = args.getOrNull(2) as? Type
            if (sam == null || impl == null || instantiated == null) return fail("malformed lambda bootstrap")
            checkDesc(sam)
            checkDesc(instantiated)
            checkHandle(impl)

            if (!alt) {
                if (args.size != 3) fail("malformed lambda bootstrap")
                return
            }
            val flags = args.getOrNull(3) as? Int ?: return fail("malformed lambda bootstrap")
            if (flags and FLAG_SERIALIZABLE != 0) fail("serializable lambdas are not allowed")
            var i = 4
            if (flags and FLAG_MARKERS != 0) {
                val count = args.getOrNull(i++) as? Int ?: return fail("malformed lambda bootstrap")
                repeat(count) {
                    val marker = args.getOrNull(i++) as? Type ?: return fail("malformed lambda bootstrap")
                    checkLambdaInterface(marker.internalName)
                }
            }
            if (flags and FLAG_BRIDGES != 0) {
                val count = args.getOrNull(i++) as? Int ?: return fail("malformed lambda bootstrap")
                repeat(count) {
                    val bridge = args.getOrNull(i++) as? Type ?: return fail("malformed lambda bootstrap")
                    checkDesc(bridge)
                }
            }
            if (i != args.size) fail("malformed lambda bootstrap")
        }

        fun checkLambdaInterface(itf: String) {
            if (itf in nodes || itf in allowlist.implementable) return
            val api = apiClass(itf)
            if (api != null && api.isInterface && api.extensible) return usePermission(api.permission)
            fail("lambda implements $itf, which plugins may not implement")
        }

        fun checkHandle(handle: Handle) {
            when (handle.tag) {
                Opcodes.H_INVOKESTATIC -> checkMethodRef(Call.STATIC, handle.owner, handle.name, handle.desc)

                Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKEINTERFACE, Opcodes.H_INVOKESPECIAL ->
                    checkMethodRef(Call.VIRTUAL, handle.owner, handle.name, handle.desc)

                Opcodes.H_NEWINVOKESPECIAL -> {
                    checkNew(handle.owner)
                    checkMethodRef(Call.CONSTRUCTOR, handle.owner, handle.name, handle.desc)
                }

                else -> fail("field handle ${handle.owner}#${handle.name}")
            }
        }

        fun usePermission(permission: String?) {
            if (permission != null) used.putIfAbsent(permission, where)
        }

        fun hostClass(internal: String): Class<*>? = try {
            Class.forName(internal.replace('/', '.'), false, host)
        } catch (e: ClassNotFoundException) {
            null
        } catch (e: LinkageError) {
            null
        }

        fun apiClass(internal: String): ApiClass? = api[internal]
    }

    companion object {
        const val API_PREFIX = "dev/delicate/plugin/api/"
        const val PLUGIN_BASE = "dev/delicate/plugin/api/Plugin"

        private const val FLAG_SERIALIZABLE = 1
        private const val FLAG_MARKERS = 2
        private const val FLAG_BRIDGES = 4

        private const val LOOKUP = "Ljava/lang/invoke/MethodHandles\$Lookup;"
        private const val MT = "Ljava/lang/invoke/MethodType;"

        val BOOTSTRAPS =
            setOf(
                "java/lang/invoke/LambdaMetafactory#metafactory(${LOOKUP}Ljava/lang/String;$MT${MT}Ljava/lang/invoke/MethodHandle;$MT)" +
                    "Ljava/lang/invoke/CallSite;",
                "java/lang/invoke/LambdaMetafactory#altMetafactory(${LOOKUP}Ljava/lang/String;$MT[Ljava/lang/Object;)" +
                    "Ljava/lang/invoke/CallSite;",
                "java/lang/invoke/StringConcatFactory#makeConcatWithConstants(${LOOKUP}Ljava/lang/String;${MT}Ljava/lang/String;" +
                    "[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
                "java/lang/invoke/StringConcatFactory#makeConcat(${LOOKUP}Ljava/lang/String;$MT)Ljava/lang/invoke/CallSite;",
                "java/lang/runtime/ObjectMethods#bootstrap(${LOOKUP}Ljava/lang/String;Ljava/lang/invoke/TypeDescriptor;" +
                    "Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;",
                "java/lang/runtime/SwitchBootstraps#typeSwitch(${LOOKUP}Ljava/lang/String;$MT[Ljava/lang/Object;)" +
                    "Ljava/lang/invoke/CallSite;",
                "java/lang/runtime/SwitchBootstraps#enumSwitch(${LOOKUP}Ljava/lang/String;$MT[Ljava/lang/Object;)" +
                    "Ljava/lang/invoke/CallSite;",
            )
    }
}
