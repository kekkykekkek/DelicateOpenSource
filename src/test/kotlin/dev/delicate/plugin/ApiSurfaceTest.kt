package dev.delicate.plugin

import dev.delicate.plugin.api.Plugin
import java.io.File
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every type a plugin can receive or pass through the API stays inside the API. */
class ApiSurfaceTest {
    private val allowedOutside =
        setOf(
            "java.lang.Object", "java.lang.String", "java.lang.Integer", "java.lang.Boolean", "java.lang.Float", "java.lang.Double",
            "java.lang.Long", "java.util.List", "kotlin.Unit", "kotlin.jvm.functions.Function0", "kotlin.jvm.functions.Function1",
            "kotlin.jvm.functions.Function2", "java.lang.Enum", "kotlin.enums.EnumEntries",
        )

    private fun apiClasses(): List<Class<*>> {
        val root = File(Plugin::class.java.protectionDomain.codeSource.location.toURI())
        return File(root, "dev/delicate/plugin/api")
            .listFiles { f -> f.name.endsWith(".class") }!!
            .map { Class.forName("dev.delicate.plugin.api." + it.name.removeSuffix(".class"), false, javaClass.classLoader) }
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.isAnnotation }
    }

    private fun bad(type: Type): List<String> = when (type) {
        is Class<*> ->
            when {
                type.isPrimitive -> emptyList()
                type.isArray -> bad(type.componentType)
                type.name.startsWith("dev.delicate.plugin.api.") || type.name in allowedOutside -> emptyList()
                else -> listOf(type.name)
            }

        is ParameterizedType -> bad(type.rawType) + type.actualTypeArguments.flatMap { bad(it) }

        is WildcardType -> (type.upperBounds + type.lowerBounds).flatMap { bad(it) }

        is GenericArrayType -> bad(type.genericComponentType)

        else -> emptyList()
    }

    @Test
    fun `no host or Minecraft type crosses the API`() {
        val problems = mutableListOf<String>()
        val classes = apiClasses()
        assertTrue(classes.size > 30, "found only ${classes.size} API classes")
        for (cls in classes) {
            for (m in cls.declaredMethods) {
                if (m.isSynthetic || '$' in m.name || !(Modifier.isPublic(m.modifiers) || Modifier.isProtected(m.modifiers))) continue
                (m.genericParameterTypes.toList() + m.genericReturnType).flatMap { bad(it) }.forEach { problems += "${cls.simpleName}.${m.name}: $it" }
            }
            for (f in cls.declaredFields) {
                if (f.isSynthetic || '$' in f.name || !Modifier.isPublic(f.modifiers)) continue
                bad(f.genericType).forEach { problems += "${cls.simpleName}.${f.name}: $it" }
            }
        }
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `only the extension points can be subclassed`() {
        val open =
            apiClasses()
                .filter { !it.isInterface && !it.isEnum && !Modifier.isFinal(it.modifiers) }
                .filter { c -> c.declaredConstructors.any { Modifier.isPublic(it.modifiers) || Modifier.isProtected(it.modifiers) } }
                .filter { !it.isAnnotationPresent(dev.delicate.plugin.api.PluginExtensible::class.java) }
                // - Sealed: the JVM refuses subclasses outside the permitted list
                .filter { !it.isSealed }
                .map { it.simpleName }
        assertEquals(emptyList(), open)
    }
}
