package com.skianime.app.data

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchBackupInputTest {
    @Test
    fun acceptsAStreamAtTheExactByteLimit() {
        val input = RepeatingInput(MAX_WATCH_BACKUP_BYTES)

        assertEquals(MAX_WATCH_BACKUP_BYTES, readWatchBackup(input).length)
        assertEquals(MAX_WATCH_BACKUP_BYTES, input.bytesRead)
    }

    @Test
    fun rejectsALargerStreamAfterOnlyOneExtraByte() {
        val input = RepeatingInput(Int.MAX_VALUE)

        val err = assertThrows(WatchBackupException::class.java) { readWatchBackup(input) }

        assertEquals("Backup is too large (maximum 2 MiB).", err.message)
        assertEquals(MAX_WATCH_BACKUP_BYTES + 1, input.bytesRead)
    }

    @Test
    fun acceptsShortReadsWithoutTrustingAvailable() {
        val input = RepeatingInput(45, chunkSize = 3)

        assertEquals(" ".repeat(45), readWatchBackup(input))
        assertEquals(45, input.bytesRead)
    }

    @Test
    fun handlesAZeroLengthReadWithoutLooping() {
        val input = object : ByteArrayInputStream("backup".toByteArray()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
        }

        assertEquals("backup", readWatchBackup(input))
    }

    @Test
    fun appliesTheLimitToBytesInsteadOfDecodedCharacters() {
        val exact = "é".repeat(MAX_WATCH_BACKUP_BYTES / 2).toByteArray(Charsets.UTF_8)
        assertEquals(MAX_WATCH_BACKUP_BYTES / 2, readWatchBackup(exact.inputStream()).length)

        assertThrows(WatchBackupException::class.java) {
            readWatchBackup((exact + byteArrayOf(0x20)).inputStream())
        }
    }

    @Test
    fun rejectsMalformedUtf8InsteadOfReplacingBytes() {
        val err = assertThrows(WatchBackupException::class.java) {
            readWatchBackup(byteArrayOf(0xc3.toByte(), 0x28).inputStream())
        }

        assertEquals("Backup must be UTF-8 JSON.", err.message)
    }

    @Test
    fun boundsDirectStringInputAsWellAsStreams() {
        checkWatchBackupSize(" ".repeat(MAX_WATCH_BACKUP_BYTES))

        assertThrows(WatchBackupException::class.java) {
            checkWatchBackupSize(" ".repeat(MAX_WATCH_BACKUP_BYTES + 1))
        }
        assertThrows(WatchBackupException::class.java) {
            checkWatchBackupSize("é".repeat(MAX_WATCH_BACKUP_BYTES / 2 + 1))
        }
    }

    @Test
    fun propagatesCancellationBeforeReadingTheWholeStream() {
        val input = RepeatingInput(MAX_WATCH_BACKUP_BYTES)
        val cancelled = CancellationException("left settings")
        var checks = 0

        val thrown = assertThrows(CancellationException::class.java) {
            readWatchBackup(input) {
                if (++checks == 3) throw cancelled
            }
        }

        assertSame(cancelled, thrown)
        assertTrue(input.bytesRead < MAX_WATCH_BACKUP_BYTES)
    }

    @Test
    fun propagatesReadErrorsAndLeavesStreamOwnershipToTheCaller() {
        val failure = IOException("document provider failed")
        var closed = false
        val input = object : InputStream() {
            override fun read(): Int = throw failure
            override fun close() {
                closed = true
            }
        }

        assertSame(failure, assertThrows(IOException::class.java) { readWatchBackup(input) })
        assertEquals(false, closed)
    }

    private class RepeatingInput(size: Int, private val chunkSize: Int = Int.MAX_VALUE) : InputStream() {
        private var remaining = size
        var bytesRead = 0
            private set

        override fun available(): Int = Int.MAX_VALUE

        override fun read(): Int {
            if (remaining == 0) return -1
            remaining--
            bytesRead++
            return 0x20
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0) return -1
            val count = minOf(length, chunkSize, remaining)
            buffer.fill(0x20.toByte(), offset, offset + count)
            remaining -= count
            bytesRead += count
            return count
        }
    }
}
