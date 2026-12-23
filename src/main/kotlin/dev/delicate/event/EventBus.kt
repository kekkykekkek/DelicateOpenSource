package dev.delicate.event

import dev.delicate.module.Faults
import dev.delicate.module.Module
import dev.delicate.plugin.PluginManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

interface Cancellable {
    var cancelled: Boolean
}

object EventBus {
    private class Listener(
        val owner: Any?,
        val priority: Int,
        val callback: (Any) -> Unit,
    ) {
        var streak = 0
    }

    /** Failures in a row after which a plugin's listener is taken off the bus. */
    const val FAULT_LIMIT = 20

    object Priority {
        const val HIGHEST = 200
        const val HIGH = 100
        const val NORMAL = 0
        const val LOW = -100
        const val LOWEST = -200
    }

    private val lock = Any()

    private val direct = HashMap<Class<*>, List<Listener>>()

    private val dispatchCache = ConcurrentHashMap<Class<*>, Array<Listener>>()

    private val hierarchyCache = ConcurrentHashMap<Class<*>, List<Class<*>>>()

    private val noListeners = emptyArray<Listener>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> subscribe(
        owner: Any?,
        eventClass: KClass<T>,
        priority: Int,
        listener: (T) -> Unit,
    ) {
        val key = eventClass.java
        synchronized(lock) {
            val existing = direct[key] ?: emptyList()
            direct[key] = existing + Listener(owner, priority, listener as (Any) -> Unit)
            dispatchCache.clear()
        }
    }

    /** Subscribe without an owner (cannot be bulk-unsubscribed). */
    inline fun <reified T : Any> on(
        priority: Int = Priority.NORMAL,
        noinline listener: (T) -> Unit,
    ) {
        subscribe(null, T::class, priority, listener)
    }

    /** Subscribe with an explicit owner for bulk unsubscription. */
    inline fun <reified T : Any> on(
        owner: Any,
        priority: Int = Priority.NORMAL,
        noinline listener: (T) -> Unit,
    ) {
        subscribe(owner, T::class, priority, listener)
    }

    /** Each listener is isolated: an exception in one goes to [Faults] and the rest still run. */
    @JvmStatic
    fun <T : Any> post(event: T): T {
        val clazz = event.javaClass
        val listeners = dispatchCache[clazz] ?: buildDispatch(clazz)
        if (listeners.isEmpty()) return event

        val cancellable = event as? Cancellable

        for (i in listeners.indices) {
            if (cancellable != null && cancellable.cancelled) break
            val listener = listeners[i]
            try {
                listener.callback(event)
                if (listener.streak != 0) listener.streak = 0
            } catch (t: Throwable) {
                failed(listener, clazz, t)
            }
        }
        return event
    }

    /**
     * [Faults] logs it without flooding and disables a module that keeps failing. A plugin listener that fails
     * [FAULT_LIMIT] times in a row is removed.
     */
    private fun failed(
        listener: Listener,
        clazz: Class<*>,
        t: Throwable,
    ) {
        listener.streak++
        // A module's persistent listeners are owned by its Persistent, but the module is what failed.
        val owner = (listener.owner as? Module.Persistent)?.module ?: listener.owner
        Faults.report(owner ?: "A ${clazz.simpleName} listener", t)
        if (listener.streak == FAULT_LIMIT && PluginManager.ownsListener(listener.owner)) {
            remove(listener)
            PluginManager.listenerRemoved(listener.owner, clazz.simpleName, t)
        }
    }

    private fun remove(listener: Listener) {
        synchronized(lock) {
            for (entry in direct.entries) {
                if (listener !in entry.value) continue
                entry.setValue(entry.value - listener)
                dispatchCache.clear()
                return
            }
        }
    }

    fun unsubscribeAll(owner: Any) {
        synchronized(lock) {
            var changed = false
            val iterator = direct.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.none { it.owner === owner }) continue
                changed = true
                val remaining = entry.value.filter { it.owner !== owner }
                if (remaining.isEmpty()) iterator.remove() else entry.setValue(remaining)
            }
            if (changed) {
                dispatchCache.clear()
                // Keyed by class too: a plugin's own event classes would hold its class loader here after unloading.
                hierarchyCache.clear()
            }
        }
    }

    private fun buildDispatch(clazz: Class<*>): Array<Listener> = synchronized(lock) {
        dispatchCache[clazz]?.let { return it }

        val collected = ArrayList<Listener>()
        for (type in hierarchyOf(clazz)) {
            direct[type]?.let { collected.addAll(it) }
        }

        val result =
            if (collected.isEmpty()) {
                noListeners
            } else {
                collected.sortedByDescending { it.priority }.toTypedArray()
            }

        dispatchCache[clazz] = result
        result
    }

    private fun hierarchyOf(clazz: Class<*>): List<Class<*>> = hierarchyCache.getOrPut(clazz) {
        buildList {
            val visited = HashSet<Class<*>>()
            val queue = ArrayDeque<Class<*>>()
            queue.add(clazz)
            while (queue.isNotEmpty()) {
                val c = queue.removeFirst()
                if (!visited.add(c) || c == Any::class.java) continue
                add(c)
                c.superclass?.let { queue.add(it) }
                for (iface in c.interfaces) queue.add(iface)
            }
        }
    }
}
