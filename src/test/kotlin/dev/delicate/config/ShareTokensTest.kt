package dev.delicate.config

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ShareTokensTest {
    private val file = Files.createTempDirectory("share-tokens").resolve("share-tokens.json").toFile()
    private val token = "abcdefghijklmnopqrstuvwxyz012-_9"

    @Test
    fun `a token is kept per code and survives a restart`() {
        ShareTokens(file).put("7K2QX9MD", token)
        assertEquals(token, ShareTokens(file).get("7K2QX9MD"))
        assertNull(ShareTokens(file).get("AAAABBBB"))
        assertEquals(listOf("7K2QX9MD"), ShareTokens(file).codes())
    }

    @Test
    fun `remove forgets it`() {
        val tokens = ShareTokens(file)
        tokens.put("7K2QX9MD", token)
        tokens.remove("7K2QX9MD")
        assertNull(ShareTokens(file).get("7K2QX9MD"))
    }

    @Test
    fun `keys from the old place move over and the old file goes`() {
        val old = file.parentFile.resolve("old-share-tokens.json")
        ShareTokens(old).put("7K2QX9MD", token)
        ShareTokens(old).put("AAAABBBB", token)
        val other = "zyxwvutsrqponmlkjihgfedcba012-_9"
        ShareTokens(file).put("AAAABBBB", other)
        ShareTokens(file).adopt(old)
        assertEquals(token, ShareTokens(file).get("7K2QX9MD"))
        assertEquals(other, ShareTokens(file).get("AAAABBBB"))
        assertFalse(old.exists())
    }

    @Test
    fun `a damaged file reads as empty and the next put rewrites it`() {
        file.writeText("{not json")
        val tokens = ShareTokens(file)
        assertEquals(emptyList(), tokens.codes())
        tokens.put("AAAABBBB", token)
        assertEquals(token, ShareTokens(file).get("AAAABBBB"))
    }
}
