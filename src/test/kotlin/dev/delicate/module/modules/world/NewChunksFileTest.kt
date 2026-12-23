package dev.delicate.module.modules.world

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class NewChunksFileTest {
    private val fresh = longArrayOf(-5L shl 32 or 7L, 12L shl 32 or (-3L and 0xFFFFFFFFL))
    private val old = longArrayOf(1L shl 32 or 1L)
    private val eraKeys = longArrayOf(1L shl 32 or 1L, 40L shl 32 or 2L)
    private val eraCodes = byteArrayOf(1, 3)
    private val edges = longArrayOf(3L shl 32 or 9L, -2L shl 32 or (-8L and 0xFFFFFFFFL))
    private val voted = longArrayOf(12L shl 32 or (-3L and 0xFFFFFFFFL), 6L shl 32 or 6L)

    private fun current(): ByteArray = ByteArrayOutputStream().also { NewChunksFile.write(it, fresh, old, eraKeys, eraCodes, edges, voted) }.toByteArray()

    /** A file as builds from before the edges wrote it: the kinds and the dated chunks, then [after]. */
    private fun beforeEdges(after: (DataOutputStream) -> Unit = {}): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(0x44434E4B)
            out.writeInt(1)
            out.writeInt(fresh.size)
            fresh.forEach { out.writeLong(it) }
            out.writeInt(old.size)
            old.forEach { out.writeLong(it) }
            out.writeInt(0x45524153)
            out.writeInt(eraKeys.size)
            for (i in eraKeys.indices) {
                out.writeLong(eraKeys[i])
                out.writeByte(eraCodes[i].toInt())
            }
            after(out)
        }
        return bytes.toByteArray()
    }

    /** A file as builds from before dating wrote it: the header and the two kinds, nothing after. */
    private fun beforeDating(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(0x44434E4B)
            out.writeInt(1)
            out.writeInt(fresh.size)
            fresh.forEach { out.writeLong(it) }
            out.writeInt(old.size)
            old.forEach { out.writeLong(it) }
        }
        return bytes.toByteArray()
    }

    @Test
    fun `a file round trips with its dated chunks and edges`() {
        val data = NewChunksFile.read(ByteArrayInputStream(current()))
        assertContentEquals(fresh, data.fresh)
        assertContentEquals(old, data.old)
        assertContentEquals(eraKeys, data.eraKeys)
        assertContentEquals(eraCodes, data.eraCodes)
        assertContentEquals(edges, data.edges)
        assertContentEquals(voted, data.voted)
    }

    @Test
    fun `a file from before Vote's chunks were kept keeps its edges and has none`() {
        val data =
            NewChunksFile.read(
                ByteArrayInputStream(
                    beforeEdges { out ->
                        out.writeInt(0x45444745)
                        out.writeInt(edges.size)
                        edges.forEach { out.writeLong(it) }
                    },
                ),
            )
        assertContentEquals(edges, data.edges)
        assertEquals(0, data.voted.size)
    }

    @Test
    fun `a file from before the edges keeps its dates and has no edges`() {
        val data = NewChunksFile.read(ByteArrayInputStream(beforeEdges()))
        assertContentEquals(old, data.old)
        assertContentEquals(eraKeys, data.eraKeys)
        assertEquals(0, data.edges.size)
    }

    @Test
    fun `the build before the edges still reads the new file the way it always did`() {
        // What that reader did: header, version, the two kinds, the dated chunks after their marker, then close.
        DataInputStream(GZIPInputStream(ByteArrayInputStream(current()))).use { input ->
            assertEquals(0x44434E4B, input.readInt())
            assertEquals(1, input.readInt())
            assertContentEquals(fresh, LongArray(input.readInt()) { input.readLong() })
            assertContentEquals(old, LongArray(input.readInt()) { input.readLong() })
            assertEquals(0x45524153, input.readInt())
            val count = input.readInt()
            assertContentEquals(eraKeys, LongArray(count) { input.readLong().also { input.readByte() } })
        }
    }

    @Test
    fun `whatever a later build adds after the dated chunks is skipped`() {
        val data =
            NewChunksFile.read(
                ByteArrayInputStream(
                    beforeEdges { out ->
                        out.writeInt(0x12345678)
                        out.writeLong(99)
                    },
                ),
            )
        assertContentEquals(eraKeys, data.eraKeys)
        assertEquals(0, data.edges.size)
    }

    @Test
    fun `a file from before dating reads as undated, not broken`() {
        val data = NewChunksFile.read(ByteArrayInputStream(beforeDating()))
        assertContentEquals(fresh, data.fresh)
        assertContentEquals(old, data.old)
        assertEquals(0, data.eraKeys.size)
    }

    @Test
    fun `an older build still reads the new file the way it always did`() {
        // What the reader before dating did: header, version, the two kinds, then close.
        DataInputStream(GZIPInputStream(ByteArrayInputStream(current()))).use { input ->
            assertEquals(0x44434E4B, input.readInt())
            assertEquals(1, input.readInt())
            assertContentEquals(fresh, LongArray(input.readInt()) { input.readLong() })
            assertContentEquals(old, LongArray(input.readInt()) { input.readLong() })
        }
    }

    @Test
    fun `whatever a later build adds after the old keys is skipped`() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(0x44434E4B)
            out.writeInt(1)
            out.writeInt(0)
            out.writeInt(old.size)
            old.forEach { out.writeLong(it) }
            out.writeInt(0x12345678)
            out.writeLong(99)
        }
        val data = NewChunksFile.read(ByteArrayInputStream(bytes.toByteArray()))
        assertContentEquals(old, data.old)
        assertEquals(0, data.eraKeys.size)
    }
}
