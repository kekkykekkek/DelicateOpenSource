package com.example.looper

import dev.delicate.plugin.api.Plugin
import dev.delicate.plugin.api.PluginContext

class LoopPlugin : Plugin() {
    override fun onLoad(ctx: PluginContext) {
        while (true) {
        }
    }
}

class Spin : Runnable {
    override fun run() {
        while (true) {
        }
    }
}

class CatchAndSpin : Runnable {
    override fun run() {
        while (true) {
            try {
                while (true) {
                }
            } catch (t: Throwable) {
            }
        }
    }
}

class SpinInFinally : Runnable {
    override fun run() {
        try {
            while (true) {
            }
        } finally {
            while (true) {
            }
        }
    }
}

class HugeArray : Runnable {
    var size = 0

    override fun run() {
        size = IntArray(100_000_000).size
    }
}

class SmallArray : Runnable {
    var size = 0

    override fun run() {
        size = IntArray(1000).size + arrayOfNulls<String>(10).size
    }
}

class Recurse : Runnable {
    override fun run(): Unit = run()
}

class RecurseAndCatch : Runnable {
    private fun deep(n: Int): Int = deep(n + 1) + 1

    override fun run() {
        while (true) {
            try {
                deep(0)
            } catch (t: Throwable) {
            }
        }
    }
}

class Busy : Runnable {
    var result = 0

    override fun run() {
        for (i in 0 until 100_000) result += i % 7
    }
}

class Throws : Runnable {
    override fun run(): Unit = error("boom")
}
