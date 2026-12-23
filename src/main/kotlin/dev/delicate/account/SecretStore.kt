package dev.delicate.account

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import dev.delicate.DelicateMod
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Seals saved secrets (account tokens, proxy passwords) at rest. Windows uses DPAPI, bound to the Windows account;
 * elsewhere, or if DPAPI fails, AES-GCM with a key kept outside the game folder. This protects a copied file, not
 * against a program already running as you.
 */
object SecretStore {
    private const val PREFIX = "sealed:"
    private const val DPAPI = "dpapi:"
    private const val AES = "aes:"

    private const val KEY_FILE = "secret.key"
    private const val KEY_BYTES = 32
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val CIPHER = "AES/GCM/NoPadding"
    private val AAD = "delicate-secret-v1".toByteArray(StandardCharsets.UTF_8)

    private val random = SecureRandom()
    private var key: ByteArray? = null

    /** Where the AES key lives, outside the game folder; tests point it elsewhere. */
    internal var keyDir: Path = defaultKeyDir()
        set(value) {
            field = value
            key = null
        }

    /** Whether new secrets are sealed with DPAPI; tests turn it off to try the AES seal on Windows. */
    internal var useDpapi: Boolean = isWindows()

    /** Whether [stored] is written in the clear, from before secrets were sealed: worth saving again. */
    fun isPlain(stored: String): Boolean = stored.isNotEmpty() && !stored.startsWith(PREFIX)

    /** [plain] sealed for saving. Only if no seal works here at all does it stay in the clear, with an error logged. */
    fun seal(plain: String): String {
        if (plain.isEmpty()) return ""
        val bytes = plain.toByteArray(StandardCharsets.UTF_8)
        if (useDpapi) {
            runCatching { return PREFIX + DPAPI + encode(Dpapi.seal(bytes)) }
                .onFailure { DelicateMod.logger.warn("Windows data protection failed, sealing with a key file instead: {}", it.toString()) }
        }
        return runCatching { PREFIX + AES + encode(aesSeal(bytes)) }.getOrElse {
            DelicateMod.logger.error("Could not seal a saved secret; it stays in the clear until sealing works", it)
            plain
        }
    }

    /** The secret in [stored]: returned as is when it predates sealing, null when it cannot be opened here. */
    fun open(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        val body = stored.substring(PREFIX.length)
        val bytes =
            runCatching {
                when {
                    body.startsWith(DPAPI) -> if (isWindows()) Dpapi.open(decode(body.substring(DPAPI.length))) else null
                    body.startsWith(AES) -> aesOpen(decode(body.substring(AES.length)))
                    else -> null
                }
            }.getOrNull() ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun aesSeal(plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(create = true), "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(AAD)
        return iv + cipher.doFinal(plain)
    }

    private fun aesOpen(sealed: ByteArray): ByteArray? {
        val key = key(create = false) ?: return null
        if (sealed.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(AAD)
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    /** The AES key in [keyDir]; with [create], made on first use, readable by you alone where the file system allows. */
    @Synchronized
    private fun key(create: Boolean): ByteArray? {
        key?.let { return it }
        val file = keyDir.resolve(KEY_FILE)
        if (Files.exists(file)) {
            val bytes = Files.readAllBytes(file)
            if (bytes.size == KEY_BYTES) return bytes.also { key = it }
        }
        if (!create) return null
        val fresh = ByteArray(KEY_BYTES).also(random::nextBytes)
        Files.createDirectories(keyDir)
        val tmp = Files.createTempFile(keyDir, "secret", ".tmp")
        restrict(tmp)
        Files.write(tmp, fresh)
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        restrict(file)
        key = fresh
        return fresh
    }

    /** Owner read and write only, on file systems that have such permissions. */
    private fun restrict(path: Path) {
        val _ = runCatching { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------")) }
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray = Base64.getDecoder().decode(text)

    private fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** The per-user application data folder, where the key stays out of game folders and instance exports. */
    private fun defaultKeyDir(): Path {
        val home = Paths.get(System.getProperty("user.home"))
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            isWindows() -> System.getenv("APPDATA")?.let { Paths.get(it, "Delicate") } ?: home.resolve(".delicate")
            os.contains("mac") -> home.resolve("Library").resolve("Application Support").resolve("Delicate")
            else -> (System.getenv("XDG_CONFIG_HOME")?.let { Paths.get(it) } ?: home.resolve(".config")).resolve("delicate")
        }
    }
}

/** Windows' own data protection, kept apart so that a missing JNA costs only this seal. */
private object Dpapi {
    private val ENTROPY = "delicate-secret".toByteArray(StandardCharsets.UTF_8)

    fun seal(data: ByteArray): ByteArray = Crypt32Util.cryptProtectData(data, ENTROPY, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, "Delicate", null)

    fun open(data: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(data, ENTROPY, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null)
}
