package com.skianime.app.ui

import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class OfflinePlaylistReadTest {
    @Test
    fun acceptsAnExactBudgetAndRejectsTheFirstExtraByte() {
        val bytes = "#EXTM3U\n".toByteArray()
        assertArrayEquals(bytes, readOfflinePlaylist(bytes.inputStream(), bytes.size) {})
        assertNull(readOfflinePlaylist(bytes.inputStream(), bytes.size - 1) {})
    }

    @Test
    fun unknownLengthStreamsCannotReadPastTheBudgetPlusOneByte() {
        var bytesRead = 0
        val infinite = object : InputStream() {
            override fun read(): Int {
                bytesRead++
                return 'a'.code
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                bytesRead += length
                buffer.fill('a'.code.toByte(), offset, offset + length)
                return length
            }
        }
        assertNull(readOfflinePlaylist(infinite, 31) {})
        assertEquals(32, bytesRead)
    }

    @Test
    fun zeroLengthBulkReadsStillMakeBoundedProgress() {
        val bytes = "#EXTM3U\n".toByteArray()
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int) = 0
        }
        assertArrayEquals(bytes, readOfflinePlaylist(stream, bytes.size) {})
        val infinite = object : InputStream() {
            override fun read() = 'a'.code
            override fun read(buffer: ByteArray, offset: Int, length: Int) = 0
        }
        assertNull(readOfflinePlaylist(infinite, 31) {})
    }

    @Test
    fun cancellationBetweenChunksIsNeverReportedAsAnUnavailableFile() {
        val job = Job()
        var reads = 0
        val stream = object : ByteArrayInputStream(ByteArray(32_768)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads++
                job.cancel()
                return super.read(buffer, offset, length)
            }
        }
        try {
            readOfflinePlaylist(stream, 65_536) { job.ensureActive() }
            fail("The bounded read must propagate cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, reads)
        }
    }
}
