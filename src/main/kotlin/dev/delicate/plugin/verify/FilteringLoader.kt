package dev.delicate.plugin.verify

import dev.delicate.plugin.guard.GuardHooks

/** Parent of every [PluginClassLoader]; resolves allowlisted and API classes only. */
class FilteringLoader(
    private val allowlist: Allowlist = Allowlist.default,
    private val host: ClassLoader = FilteringLoader::class.java.classLoader,
) : ClassLoader("delicate-plugin-filter", null) {
    override fun loadClass(
        name: String,
        resolve: Boolean,
    ): Class<*> {
        if (!allowed(name)) throw ClassNotFoundException(name)
        return host.loadClass(name)
    }

    override fun findClass(name: String): Class<*> = throw ClassNotFoundException(name)

    override fun getResource(name: String): java.net.URL? = null

    override fun getResources(name: String): java.util.Enumeration<java.net.URL> = java.util.Collections.emptyEnumeration()

    private fun allowed(name: String): Boolean = allowlist.loadable(name) || name == HOOKS ||
        (name.startsWith(API_PACKAGE) && host.loadClass(name).let { java.lang.reflect.Modifier.isPublic(it.modifiers) })

    private companion object {
        val API_PACKAGE = Verifier.API_PREFIX.replace('/', '.')
        val HOOKS = GuardHooks.INTERNAL.replace('/', '.')
    }
}
