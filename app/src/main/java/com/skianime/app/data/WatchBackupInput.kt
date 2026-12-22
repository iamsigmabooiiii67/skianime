package com.skianime.app.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal const val MAX_WATCH_BACKUP_BYTES = 2 * 1024 * 1024

internal class WatchBackupException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

internal fun readWatchBackup(input: InputStream, checkCancelled: () -> Unit = {}): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        checkCancelled()
        val remaining = MAX_WATCH_BACKUP_BYTES - bytes.size()
        val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count < 0) break
        if (count == 0) {
            val next = input.read()
            if (next < 0) break
            if (remaining == 0) throw backupTooLarge()
            bytes.write(next)
            continue
        }
        if (count > remaining) throw backupTooLarge()
        bytes.write(buffer, 0, count)
    }
    checkCancelled()
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString()
    } catch (err: CharacterCodingException) {
        throw WatchBackupException("Backup must be UTF-8 JSON.", err)
    }
}

internal fun checkWatchBackupSize(raw: String) {
    if (raw.length > MAX_WATCH_BACKUP_BYTES ||
        raw.toByteArray(Charsets.UTF_8).size > MAX_WATCH_BACKUP_BYTES
    ) {
        throw backupTooLarge()
    }
}

private fun backupTooLarge() = WatchBackupException("Backup is too large (maximum 2 MiB).")
