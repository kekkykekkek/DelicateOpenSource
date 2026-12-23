package dev.delicate.util

import com.mojang.blaze3d.platform.NativeImage
import dev.delicate.DelicateMod
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.core.ClientAsset
import net.minecraft.resources.Identifier
import java.io.File

/**
 * Loads cape PNGs the user drops in `config/delicate/capes` and hands them to the renderer as
 * [ClientAsset.Texture]s.
 */
object CapeTextures {
    /** Placeholder option so the picker is never empty, which an `EnumSetting` cannot be. */
    const val NONE = "None"

    private const val EXTENSION = ".png"

    /** The cape model is UV'd against a 64x32 sheet, so anything else is stretched onto it. */
    private const val ASPECT_W = 2
    private const val ASPECT_H = 1

    private val dir: File =
        FabricLoader
            .getInstance()
            .configDir
            .resolve("delicate")
            .resolve("capes")
            .toFile()

    /**
     * File name to the asset it was registered as, with `null` recording a file that failed to load
     * so a broken PNG is not re-read on every frame.
     */
    private val cache = HashMap<String, ClientAsset.Texture?>()

    fun folder(): File = dir

    /** Every cape in the folder, by file name without the extension. */
    fun names(): List<String> {
        if (!dir.isDirectory) dir.mkdirs()
        val files = dir.listFiles { f: File -> f.isFile && f.name.endsWith(EXTENSION, ignoreCase = true) }
        val names = files?.map { it.name.dropLast(EXTENSION.length) }?.sorted().orEmpty()
        return if (names.isEmpty()) listOf(NONE) else names
    }

    /** The texture for [name], read from disk and uploaded on first use. */
    fun asset(name: String): ClientAsset.Texture? {
        if (name == NONE) return null
        if (cache.containsKey(name)) return cache[name]

        val asset = load(name)
        cache[name] = asset
        return asset
    }

    /** Releases every uploaded cape, so the next lookup re-reads the folder from disk. */
    fun invalidate() {
        if (cache.isEmpty()) return

        val textures = Minecraft.getInstance().textureManager
        for (name in cache.keys) textures.release(identifierOf(name))
        cache.clear()
    }

    private fun load(name: String): ClientAsset.Texture? {
        val file = File(dir, "$name$EXTENSION")
        if (!file.isFile) return null

        val image =
            runCatching { file.inputStream().use { NativeImage.read(it) } }
                .onFailure { DelicateMod.logger.warn("[Cape] Could not read ${file.name}", it) }
                .getOrNull() ?: return null

        if (image.width * ASPECT_H != image.height * ASPECT_W) {
            DelicateMod.logger.warn(
                "[Cape] ${file.name} is ${image.width}x${image.height}; capes are 2:1 (64x32) and this will be stretched",
            )
        }

        val id = identifierOf(name)
        // The texture takes ownership of the image and frees it when released.
        Minecraft.getInstance().textureManager.register(id, DynamicTexture({ "delicate cape $name" }, image))
        return ClientAsset.ResourceTexture(id, id)
    }

    /** Identifier paths accept only `[a-z0-9_.-/]`, and a cape is named by whatever the user called the file. */
    private fun identifierOf(name: String): Identifier {
        val path =
            buildString(name.length) {
                for (c in name.lowercase()) {
                    append(if (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.' || c == '-') c else '_')
                }
            }
        return Identifier.fromNamespaceAndPath("delicate", "capes/$path")
    }
}
