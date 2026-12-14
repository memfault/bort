package com.memfault.bort.customdatarecording

import com.memfault.bort.customdatarecording.CustomDataRecordingReceiver.Companion.TEMP_DIRECTORY_PREFIX
import com.memfault.bort.shared.Logger
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Far longer than a copy can take, so that a directory this old was left behind by Bort dying during a copy.
 */
private val ORPHANED_DIRECTORY_AGE = 1.hours

private fun File.customDataRecordingDirectories(): List<File> =
    listFiles()?.filter { it.isDirectory && it.name.startsWith(TEMP_DIRECTORY_PREFIX) }.orEmpty()

fun File.customDataRecordingDirectoriesSize(): Long = customDataRecordingDirectories()
    .flatMap { directory -> directory.walkTopDown().filter { it.isFile } }
    .sumOf { it.length() }

/**
 * Deletes directories left behind in [tempDir], returning how many were deleted.
 */
fun cleanupCustomDataRecordingDirectories(
    tempDir: File,
    maxAge: Duration = ORPHANED_DIRECTORY_AGE,
    timeNowMs: Long = System.currentTimeMillis(),
): Int = tempDir.customDataRecordingDirectories()
    .filter { timeNowMs - it.lastModified() > maxAge.inWholeMilliseconds }
    .count { directory ->
        directory.deleteRecursively().also { deleted ->
            if (!deleted) Logger.w("Failed to delete $directory")
        }
    }
