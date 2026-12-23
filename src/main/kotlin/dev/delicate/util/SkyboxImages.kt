package dev.delicate.util

import com.mojang.blaze3d.platform.NativeImage
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import dev.delicate.DelicateMod
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.renderer.texture.DynamicTexture
import java.io.File

object SkyboxImages {
    const val NONE = "None"

    private const val EXTENSION = ".png"

    private val dir: File =
        FabricLoader
            .getInstance()
            .configDir
            .resolve("delicate")
            .resolve("skybox")
            .toFile()

    private var loadedName: String? = null
    private var loadedStamp = 0L
    private var texture: SkyTexture? = null

    var panorama = false
        private set

    fun folder(): File = dir

    fun names(): List<String> {
        if (!dir.isDirectory) dir.mkdirs()
        val files = dir.listFiles { f: File -> f.isFile && f.name.endsWith(EXTENSION, ignoreCase = true) }
        val names = files?.map { it.name.dropLast(EXTENSION.length) }?.sorted().orEmpty()
        return if (names.isEmpty()) listOf(NONE) else names
    }

    fun texture(name: String): DynamicTexture? {
        if (name == NONE) return release()
        val file = File(dir, "$name$EXTENSION")
        val stamp = file.lastModified()
        if (name == loadedName && stamp == loadedStamp) return texture

        release()
        loadedName = name
        loadedStamp = stamp
        if (!file.isFile) return null

        val image =
            runCatching { file.inputStream().use { NativeImage.read(it) } }
                .onFailure { DelicateMod.logger.warn("[Skybox] Could not read ${file.name}", it) }
                .getOrNull() ?: return null

        panorama = image.width * 10 >= image.height * 19
        // The texture takes ownership of the image and frees it when closed.
        return SkyTexture(name, image).also { texture = it }
    }

    fun release(): DynamicTexture? {
        texture?.close()
        texture = null
        loadedName = null
        panorama = false
        return null
    }

    private class SkyTexture(
        label: String,
        image: NativeImage,
    ) : DynamicTexture({ "delicate skybox $label" }, image) {
        init {
            sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR)
        }
    }
}
