package dev.delicate.util

import dev.delicate.DelicateMod
import java.io.File
import java.lang.reflect.Modifier
import java.net.JarURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.jar.JarFile

object ClassScanner {
    fun <T : Any> scan(
        packageName: String,
        base: Class<T>,
    ): List<T> {
        val result = mutableListOf<T>()
        val path = packageName.replace('.', '/')
        ClassScanner::class.java.classLoader
            .getResources(path)
            .asSequence()
            .forEach { url ->
                when (url.protocol) {
                    "file" -> scanDirectory(File(url.toURI()), packageName, base, result)
                    "jar" -> scanJar(url, path, base, result)
                    else -> DelicateMod.logger.warn("[ClassScanner] Unsupported resource protocol '${url.protocol}' for $url")
                }
            }
        if (result.isEmpty()) {
            DelicateMod.logger.warn("[ClassScanner] Found no ${base.simpleName} classes under $packageName")
        }
        return result
    }

    private fun <T : Any> scanDirectory(
        dir: File,
        pkg: String,
        base: Class<T>,
        result: MutableList<T>,
    ) {
        if (!dir.exists()) return
        dir
            .walkTopDown()
            .filter { it.isFile && it.extension == "class" && '$' !in it.name }
            .forEach { file ->
                val rel =
                    file
                        .relativeTo(dir)
                        .path
                        .replace(File.separatorChar, '.')
                        .removeSuffix(".class")
                tryInstantiate("$pkg.$rel", base, result)
            }
    }

    /** The jar is opened through the URL connection rather than by string-slicing `url.path`. */
    private fun <T : Any> scanJar(
        url: URL,
        path: String,
        base: Class<T>,
        result: MutableList<T>,
    ) {
        runCatching {
            val jar = openJar(url)
            jar.use {
                it
                    .entries()
                    .asSequence()
                    .filter { entry -> entry.name.startsWith(path) && entry.name.endsWith(".class") && '$' !in entry.name }
                    .forEach { entry -> tryInstantiate(entry.name.replace('/', '.').removeSuffix(".class"), base, result) }
            }
        }.onFailure { ex ->
            DelicateMod.logger.error("[ClassScanner] Failed to scan jar at $url", ex)
        }
    }

    private fun openJar(url: URL): JarFile {
        val connection = url.openConnection()
        if (connection is JarURLConnection) {
            connection.useCaches = false
            return connection.jarFile
        }

        val decoded = URLDecoder.decode(url.path, Charsets.UTF_8)
        return JarFile(decoded.removePrefix("file:").substringBefore("!"))
    }

    private fun <T : Any> tryInstantiate(
        className: String,
        base: Class<T>,
        result: MutableList<T>,
    ) {
        runCatching {
            val clazz = Class.forName(className)
            if (base.isAssignableFrom(clazz) && !clazz.isInterface && !Modifier.isAbstract(clazz.modifiers)) {
                @Suppress("UNCHECKED_CAST")
                result.add(clazz.getDeclaredConstructor().newInstance() as T)
            }
        }.onFailure { ex ->
            DelicateMod.logger.warn("[ClassScanner] Failed to instantiate $className: ${ex.message}")
        }
    }
}
