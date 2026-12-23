package dev.delicate.plugin

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class Approval(
    val sha256: String,
    val permissions: List<String>,
    val net: List<String>,
    val enabled: Boolean = true,
)

/** What the user agreed to, per plugin id, in `approved.json`. */
class PluginApprovals(
    private val file: File,
) {
    private val approvals = HashMap<String, Approval>()

    init {
        if (file.isFile) {
            try {
                approvals.putAll(json.decodeFromString<Map<String, Approval>>(file.readText()))
            } catch (e: Exception) {
                logger.warn("Could not read {}, every plugin will ask again", file, e)
            }
        }
    }

    operator fun get(id: String): Approval? = approvals[id]

    operator fun set(
        id: String,
        approval: Approval,
    ) {
        approvals[id] = approval
        save()
    }

    private fun save() {
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(approvals.toSortedMap() as Map<String, Approval>))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        val json = Json { prettyPrint = true }
        val logger = LoggerFactory.getLogger("Delicate/Plugins")
    }
}
