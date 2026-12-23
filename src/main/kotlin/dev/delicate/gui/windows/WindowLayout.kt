package dev.delicate.gui.windows

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Where each ClickGUI window was moved and resized to, in layout units, saved with the config. A window with no entry
 * uses the default tiling.
 */
object WindowLayout {
    class Frame(
        var x: Int,
        var y: Int,
        var w: Int,
        var h: Int,
    ) {
        fun copy() = Frame(x, y, w, h)

        fun bounds() = WindowBounds(x, y, w, h)
    }

    /** Placed windows, by window id. */
    val frames = LinkedHashMap<String, Frame>()

    /** Window ids from the back to the front: the last is drawn on top. Ids missing from it go behind, in their order. */
    val order = ArrayList<String>()

    fun raise(id: String) {
        order.remove(id)
        order.add(id)
    }

    /** Back to the default tiling, for one window or, with null, all of them. */
    fun reset(id: String? = null) {
        if (id == null) frames.clear() else frames.remove(id)
    }

    fun toJson(): JsonObject {
        val obj = JsonObject()
        frames.forEach { (id, f) ->
            obj.add(
                id,
                JsonObject().apply {
                    addProperty("x", f.x)
                    addProperty("y", f.y)
                    addProperty("w", f.w)
                    addProperty("h", f.h)
                },
            )
        }
        if (order.isNotEmpty()) obj.add("order", JsonArray().apply { order.forEach { add(it) } })
        return obj
    }

    fun load(elem: JsonElement?) {
        frames.clear()
        order.clear()
        val obj = elem as? JsonObject ?: return
        for ((id, value) in obj.entrySet()) {
            if (id == "order") continue
            val f = value as? JsonObject ?: continue
            val x = f.get("x")?.asInt ?: continue
            val y = f.get("y")?.asInt ?: continue
            val w = f.get("w")?.asInt ?: continue
            val h = f.get("h")?.asInt ?: continue
            frames[id] = Frame(x, y, w, h)
        }
        (obj.get("order") as? JsonArray)?.forEach { val _ = runCatching { order.add(it.asString) } }
    }
}
