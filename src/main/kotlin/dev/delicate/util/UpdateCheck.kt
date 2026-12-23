package dev.delicate.util

import com.google.gson.JsonParser
import dev.delicate.DelicateMod
import dev.delicate.config.GlobalSettings
import net.fabricmc.loader.api.SemanticVersion
import net.fabricmc.loader.api.Version
import net.minecraft.SharedConstants
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Asks the download server, once a launch, whether a newer release is out. The main menu shows a notice
 * while [newer] is set.
 */
object UpdateCheck {
    /** Written by `.github/workflows/deploy.yml` on every release: the version, and one jar per Minecraft version. */
    private const val LATEST_URL = "https://download.delicateclient.dev/latest.json"

    /** Where the notice leads: the Install page, whose installer swaps the old jar for the new one. */
    const val INSTALL_URL = "https://delicateclient.dev/install/"

    private const val HTTP_OK = 200
    private val TIMEOUT: Duration = Duration.ofSeconds(10)

    /** The newer version, once the server names one that has a build for this Minecraft version. */
    var newer: String? = null
        private set

    private var started = false

    /** Runs the check in the background, unless Update Notice is off or it has already run. */
    fun start() {
        if (started || !GlobalSettings.updateNotice) return
        started = true
        val http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build()
        val request =
            HttpRequest
                .newBuilder(URI(LATEST_URL))
                .header("User-Agent", "${DelicateMod.NAME}/${DelicateMod.VERSION}")
                .timeout(TIMEOUT)
                .GET()
                .build()
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete { response, error ->
            if (error != null || response.statusCode() != HTTP_OK) {
                DelicateMod.logger.info("Could not check for updates: ${error?.message ?: "the server answered ${response.statusCode()}"}")
                return@whenComplete
            }
            val found =
                runCatching { newerIn(response.body()) }
                    .onFailure { DelicateMod.logger.warn("Could not read latest.json", it) }
                    .getOrNull() ?: return@whenComplete
            DelicateMod.logger.info("${DelicateMod.NAME} $found is out")
            DelicateMod.mc.execute { newer = found }
        }
    }

    /** The release's version if it is newer than this jar and was built for this Minecraft version, else null. */
    private fun newerIn(json: String): String? {
        val root = JsonParser.parseString(json).asJsonObject
        val version = root["version"].asString
        // A release that skipped this Minecraft version is nothing this player can install.
        val minecraft = SharedConstants.getCurrentVersion().name()
        if (root.getAsJsonArray("builds")?.none { it.asJsonObject["minecraft"]?.asString == minecraft } != false) return null
        // Strict parsing: a loose one would compare non-versions as text. A jar that doesn't know its own version says
        // nothing.
        val current: Version = runCatching { SemanticVersion.parse(DelicateMod.VERSION) }.getOrNull() ?: return null
        return version.takeIf { SemanticVersion.parse(it) > current }
    }
}
