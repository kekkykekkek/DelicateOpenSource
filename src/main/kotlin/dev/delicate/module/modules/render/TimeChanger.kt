package dev.delicate.module.modules.render

import dev.delicate.event.events.ClientTickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.visibleWhen
import net.minecraft.client.multiplayer.ClientLevel

/** Sets the time of day and the weather you see. */
class TimeChanger :
    Module(
        name = "TimeChanger",
        description = "Choose the time of day and the weather your client shows",
        category = Category.RENDER,
    ) {
    private val time =
        int("Time", "Time of day in ticks: 0 sunrise, 6000 noon, 12000 sunset, 18000 midnight", 6000, 0, 23999)
    private val cycle = bool("Cycle", "Let the time run on from Time instead of holding it", false)
    private val speed =
        float("Speed", "How fast the cycled time runs, as a multiple of normal", 1f, 0.1f, 50f).visibleWhen { cycle.value }
    private val keepMoon = bool("Keep Moon", "Keep the real day count, so the moon phase stays the server's", true)
    private val weather =
        enum("Weather", listOf("Server", "Clear", "Rain", "Thunder"), 0, "The weather your client shows; the server's carries on underneath")

    private var startedAt = 0L
    private var startedFrom = -1

    /** The server's own weather, kept while ours is shown so it can be put back. */
    private var serverRain = 0f
    private var serverThunder = 0f

    /** What we set last tick, or NaN while the server's weather is showing. */
    private var shownRain = Float.NaN
    private var shownThunder = Float.NaN

    override fun onEnable() {
        startedAt = System.currentTimeMillis()
        startedFrom = time.value
        onEvent<ClientTickEvent> { event -> event.mc.level?.let { applyWeather(it) } }
    }

    override fun onDisable() {
        mc.level?.let { restoreWeather(it) }
    }

    private fun applyWeather(level: ClientLevel) {
        // Anything but what we set last tick was the server changing its weather.
        val rain = level.getRainLevel(1f)
        val thunder = level.getThunderLevel(1f)
        if (rain != shownRain) serverRain = rain
        if (thunder != shownThunder) serverThunder = thunder

        val (wantRain, wantThunder) =
            when (weather.value) {
                1 -> 0f to 0f
                2 -> 1f to 0f
                3 -> 1f to 1f
                else -> return restoreWeather(level)
            }
        level.setRainLevel(wantRain)
        level.setThunderLevel(wantThunder)
        shownRain = wantRain
        shownThunder = wantThunder
    }

    private fun restoreWeather(level: ClientLevel) {
        if (shownRain.isNaN()) return
        level.setRainLevel(serverRain)
        level.setThunderLevel(serverThunder)
        shownRain = Float.NaN
        shownThunder = Float.NaN
    }

    /** The overworld clock reading to show, given the real one. */
    fun override(real: Long): Long {
        if (!enabled) return real
        if (startedFrom != time.value) {
            startedFrom = time.value
            startedAt = System.currentTimeMillis()
        }
        var dayTime = time.value.toLong()
        if (cycle.value) {
            val elapsed = (System.currentTimeMillis() - startedAt) * speed.value / MS_PER_TICK
            dayTime = (dayTime + elapsed.toLong()) % TICKS_PER_DAY
        }
        val day = if (keepMoon.value) Math.floorDiv(real, TICKS_PER_DAY) else 0L
        return day * TICKS_PER_DAY + dayTime
    }

    companion object {
        /** The overworld clock's instance, noted as the clock manager hands it out. */
        @JvmStatic
        @Volatile
        var overworldClock: Any? = null

        private const val TICKS_PER_DAY = 24000L
        private const val MS_PER_TICK = 50f
    }
}
