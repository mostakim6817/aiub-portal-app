package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class OfflineHomePageArchiveCodecTest {

    @Test
    fun storedArchivePayloadRoundTripsMhtmlAndMetadata() {
        val bytes = "From: <Saved by WebKit>\r\nContent-Type: multipart/related\r\n\r\npage".toByteArray()
        val archive = CachedHomePageArchive(" 24-12345-1 ", 123_456L, bytes)

        val decoded = OfflineHomePageArchiveCodec.decode(OfflineHomePageArchiveCodec.encode(archive))

        assertEquals("24-12345-1", decoded.studentId)
        assertEquals(123_456L, decoded.savedAtMillis)
        assertArrayEquals(bytes, decoded.archiveBytes)
    }

    @Test
    fun streamingPayloadHeaderUsesTheSameStoredFormat() {
        val archiveBytes = byteArrayOf(9, 8, 7, 6)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            OfflineHomePageArchiveCodec.writePayloadHeader(data, "24-12345-1", 456L, archiveBytes.size)
            data.write(archiveBytes)
        }

        val decoded = OfflineHomePageArchiveCodec.decode(output.toByteArray(), "24-12345-1")

        assertEquals(456L, decoded.savedAtMillis)
        assertArrayEquals(archiveBytes, decoded.archiveBytes)
    }

    @Test
    fun archiveLoadAcceptsMatchingAccountIgnoringCaseAndWhitespace() {
        val encoded = OfflineHomePageArchiveCodec.encode(
            CachedHomePageArchive("24-12345-1", 123L, byteArrayOf(1, 2, 3))
        )

        val decoded = OfflineHomePageArchiveCodec.decode(encoded, " 24-12345-1 ")

        assertEquals("24-12345-1", decoded.studentId)
        assertArrayEquals(byteArrayOf(1, 2, 3), decoded.archiveBytes)
    }

    @Test
    fun archiveLoadRejectsAnotherStudentsAccount() {
        val encoded = OfflineHomePageArchiveCodec.encode(
            CachedHomePageArchive("24-12345-1", 123L, byteArrayOf(4, 5, 6))
        )

        assertThrows(IllegalArgumentException::class.java) {
            OfflineHomePageArchiveCodec.decode(encoded, "24-99999-1")
        }
    }

    @Test
    fun archivePayloadRejectsTrailingBytes() {
        val encoded = OfflineHomePageArchiveCodec.encode(
            CachedHomePageArchive("24-12345-1", 123L, byteArrayOf(7))
        ) + byteArrayOf(0)

        assertThrows(IllegalArgumentException::class.java) {
            OfflineHomePageArchiveCodec.decode(encoded, "24-12345-1")
        }
    }
}
