package dev.delicate.plugin.verify

import org.objectweb.asm.Type
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class AllowlistTest {
    private val allowlist = Allowlist.default
    private val loader = javaClass.classLoader

    private val forbiddenPackages =
        listOf(
            "java/lang/reflect/", "java/lang/invoke/", "java/io/", "java/nio/", "java/net/", "java/util/concurrent/", "sun/",
            "jdk/", "kotlin/reflect/", "kotlin/io/", "kotlin/concurrent/", "kotlin/coroutines/", "net/minecraft/",
            "net/fabricmc/", "dev/delicate/",
        )

    private val forbiddenClasses =
        setOf(
            "java/lang/ClassLoader", "java/lang/Thread", "java/lang/ThreadGroup", "java/lang/System", "java/lang/Runtime",
            "java/lang/ProcessBuilder", "java/lang/Process", "java/lang/Module", "java/lang/StackWalker",
            "java/lang/ScopedValue", "java/lang/InheritableThreadLocal", "java/lang/ThreadLocal",
        )

    private fun forbidden(internal: String): Boolean = forbiddenPackages.any { internal.startsWith(it) } || internal.substringBefore('$') in forbiddenClasses

    /** - Each audited in the allowlist file */
    private val audited = setOf("java/lang/Class", "java/lang/Enum#valueOf(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;")

    /** - Super constructors, and array clone */
    private val protectedOk =
        setOf("java/lang/Enum#<init>(Ljava/lang/String;I)V", "java/lang/Record#<init>()V", "java/lang/Object#clone()Ljava/lang/Object;")

    private fun cls(internal: String): Class<*> = try {
        Class.forName(internal.replace('/', '.'), false, loader)
    } catch (e: ClassNotFoundException) {
        fail("allowlisted $internal does not exist")
    }

    @Test
    fun `no forbidden types`() {
        val bad = (allowlist.types + allowlist.extendable + allowlist.implementable).filter { forbidden(it) }
        assertEquals(emptyList(), bad)
    }

    @Test
    fun `every member exists, is public and avoids dangerous types`() {
        val problems = mutableListOf<String>()
        for (entry in allowlist.methods) {
            val owner = entry.substringBefore('#')
            val name = entry.substringAfter('#').substringBefore('(')
            val desc = "(" + entry.substringAfter('(')
            val cls = cls(owner)
            // - Kotlin facades inherit their public statics from parts
            val member =
                if (name == "<init>") {
                    cls.declaredConstructors.firstOrNull { Type.getConstructorDescriptor(it) == desc }?.modifiers
                } else {
                    (cls.methods.asSequence() + cls.declaredMethods.asSequence())
                        .firstOrNull { it.name == name && Type.getMethodDescriptor(it) == desc }
                        ?.modifiers
                }
            if (member == null) problems += "$entry does not exist"
            if (member != null && !Modifier.isPublic(member) && entry !in protectedOk) problems += "$entry is not public"
            if (!Modifier.isPublic(cls.modifiers)) problems += "$owner is not public"
            if (entry in audited) continue
            val types = Type.getMethodType(desc).let { it.argumentTypes.toList() + it.returnType }
            types.forEach { t -> if (dangerous(t)) problems += "$entry touches ${t.descriptor}" }
        }
        for (entry in allowlist.fields) {
            val owner = entry.substringBefore('#')
            val name = entry.substringAfter('#').substringBefore(':')
            val field = cls(owner).declaredFields.firstOrNull { it.name == name }
            if (field == null || !Modifier.isPublic(field.modifiers)) problems += "$entry is missing or not public"
            if (dangerous(Type.getType(entry.substringAfter(':')))) problems += "$entry touches a dangerous type"
        }
        for (type in allowlist.types + allowlist.linkOnly) cls(type)
        assertEquals(emptyList(), problems)
    }

    private fun dangerous(type: Type): Boolean {
        val t = if (type.sort == Type.ARRAY) type.elementType else type
        if (t.sort != Type.OBJECT) return false
        return t.internalName == "java/lang/Class" || forbidden(t.internalName)
    }
}
