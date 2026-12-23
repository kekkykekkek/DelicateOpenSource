package dev.delicate.plugin.verify

/** Defines one plugin's classes from verified bytes; serves no resources. */
class PluginClassLoader(
    private val id: String,
    /** Internal name to bytes, already verified. */
    private val classes: Map<String, ByteArray>,
    private val filter: FilteringLoader,
) : ClassLoader("plugin:$id", filter) {
    private val pending = HashMap<String, ByteArray>().apply { classes.forEach { (name, bytes) -> put(name.replace('/', '.'), bytes) } }
    private val owned = pending.keys.toHashSet()

    override fun loadClass(
        name: String,
        resolve: Boolean,
    ): Class<*> {
        if (name !in owned) return parent.loadClass(name)
        synchronized(getClassLoadingLock(name)) {
            val cls = findLoadedClass(name) ?: findClass(name)
            if (resolve) resolveClass(cls)
            return cls
        }
    }

    override fun findClass(name: String): Class<*> {
        val bytes = pending.remove(name) ?: throw ClassNotFoundException(name)
        return defineClass(name, bytes, 0, bytes.size)
    }

    /** The same classes, undefined again, in a new loader. */
    fun fresh(): PluginClassLoader = PluginClassLoader(id, classes, filter)

    override fun getResource(name: String): java.net.URL? = null

    override fun getResources(name: String): java.util.Enumeration<java.net.URL> = java.util.Collections.emptyEnumeration()

    override fun getResourceAsStream(name: String): java.io.InputStream? = null
}
