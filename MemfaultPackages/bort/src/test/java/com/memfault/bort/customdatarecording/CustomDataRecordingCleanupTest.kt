package com.memfault.bort.customdatarecording

import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class CustomDataRecordingCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val now = 10.hours.inWholeMilliseconds

    private fun directory(name: String, ageMs: Long): File = tempFolder.newFolder(name).apply {
        resolve("recording.bin").writeBytes(ByteArray(10))
        setLastModified(now - ageMs)
    }

    @Test
    fun deletesOnlyOrphanedDirectories() {
        directory("cdr-orphaned", 2.hours.inWholeMilliseconds)
        directory("cdr-active", 1.minutes.inWholeMilliseconds)
        directory("other", 2.hours.inWholeMilliseconds)
        tempFolder.newFile("cdr-file").setLastModified(now - 2.hours.inWholeMilliseconds)

        val deleted = cleanupCustomDataRecordingDirectories(tempFolder.root, timeNowMs = now)

        assertThat(deleted).isEqualTo(1)
        assertThat(tempFolder.root.list()!!.toList()).containsExactlyInAnyOrder("cdr-active", "other", "cdr-file")
    }

    @Test
    fun countsOnlyRecordingDirectories() {
        directory("cdr-a", 0)
        directory("cdr-b", 0)
        directory("other", 0)
        tempFolder.newFile("cdr-file").writeBytes(ByteArray(100))

        assertThat(tempFolder.root.customDataRecordingDirectoriesSize()).isEqualTo(20)
    }
}
