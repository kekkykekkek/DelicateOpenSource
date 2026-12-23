package dev.delicate.util.player

import com.google.gson.JsonObject
import dev.delicate.config.SettingCodec
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.EnumSetting
import dev.delicate.module.setting.FloatSetting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeedMineSettingsTest {
    private class Sample : Module("SpeedMine", "", Category.WORLD) {
        val cfg = SpeedMineSettings(this)
    }

    @Test
    fun `new settings mine by packet and finish early`() {
        val cfg = Sample().cfg
        assertTrue(cfg.packetMode)
        assertFalse(cfg.damageMode)
        assertEquals(DEFAULT_PROGRESS, cfg.progressTarget.value)
    }

    @Test
    fun `a saved config keeps its Damage mode and full progress`() {
        val saved = Sample()
        val mode = saved.settings.first { it.name == "Mode" } as EnumSetting
        mode.value = mode.values.indexOf("Damage")
        saved.cfg.progressTarget.value = 1f
        val obj = JsonObject()
        saved.settings.forEach { SettingCodec.write(obj, it) }

        val loaded = Sample()
        loaded.settings.forEach { setting -> SettingCodec.find(obj, setting)?.let { SettingCodec.read(setting, it, keyFormat = null) } }
        assertTrue(loaded.cfg.damageMode)
        assertEquals(1f, (loaded.settings.first { it.name == "Progress" } as FloatSetting).value)
    }

    private companion object {
        const val DEFAULT_PROGRESS = 0.8f
    }
}
