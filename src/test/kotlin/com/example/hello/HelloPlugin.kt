package com.example.hello

import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext

class HelloPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        val modes = Mode.entries.map { it.name.lowercase() }
        val counts = HashMap<String, Int>()
        for (word in listOf("a", "b", "a")) counts[word] = (counts[word] ?: 0) + 1
        val sorted = counts.entries.sortedWith(compareBy { it.key }).map { "${it.key}=${it.value}" }
        val double: (Int) -> Int = { it * 2 }
        val point = Point(3, 4)
        ctx.log.info("hello ${ctx.id} $modes $sorted ${double(21)} $point ${describe(Mode.SLOW)} ${point.length()}")
    }

    private fun describe(mode: Mode): String = when (mode) {
        Mode.FAST -> "fast"
        Mode.SLOW -> "slow"
    }
}

enum class Mode { FAST, SLOW }

data class Point(
    val x: Int,
    val y: Int,
) {
    fun length(): Int = kotlin.math.sqrt((x * x + y * y).toDouble()).toInt()
}
