package dev.delicate.plugin.api

@RequiresPermission("net")
object TestGatedApi {
    @JvmStatic
    fun ping(): Int = 1
}
