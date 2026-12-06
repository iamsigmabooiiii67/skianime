package com.skianime.app.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadCheckpointTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun restoresCompletedResourcesAndSurvivesATruncatedFinalRecord() {
        val file = File(temporary.root, "checkpoint")
        val value = SavedResource("file:/episode/part-1", 120, 120, "\"v1\"", complete = true)
        DownloadCheckpoint(file, "file:/episode").put("https://media/part-1", value, force = true)
        file.appendText("{\"incomplete")
        assertEquals(value, DownloadCheckpoint(file, "file:/episode").get("https://media/part-1"))
        assertNull(DownloadCheckpoint(file, "file:/different").get("https://media/part-1"))
    }

    @Test fun weakEtagsCannotAuthorizeByteContinuation() {
        assertNull(SavedResource("file:test", etag = "W/\"one\"").validator)
        assertEquals("yesterday", SavedResource("file:test", etag = "W/\"one\"", modified = "yesterday").validator)
    }
}
