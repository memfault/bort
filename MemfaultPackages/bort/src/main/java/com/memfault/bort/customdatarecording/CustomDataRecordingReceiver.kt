package com.memfault.bort.customdatarecording

import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.memfault.bort.IO
import com.memfault.bort.TemporaryFileFactory
import com.memfault.bort.clientserver.MarFileWriter
import com.memfault.bort.clientserver.MarMetadata.CustomDataRecordingMarMetadata
import com.memfault.bort.reporting.CustomDataRecordingResult
import com.memfault.bort.reporting.CustomDataRecordingResult.BORT_DISABLED
import com.memfault.bort.reporting.CustomDataRecordingResult.ERROR
import com.memfault.bort.reporting.CustomDataRecordingResult.INVALID_ARGUMENTS
import com.memfault.bort.reporting.CustomDataRecordingResult.RATE_LIMITED
import com.memfault.bort.reporting.CustomDataRecordingResult.SUCCESS
import com.memfault.bort.reporting.CustomDataRecordingResult.TOO_LARGE
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_DURATION_MS
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_FILE_DESCRIPTOR
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_FILE_NAME
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_MIME_TYPES
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_REASON
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_START_TIME_MS
import com.memfault.bort.settings.BortEnabledProvider
import com.memfault.bort.settings.SettingsProvider
import com.memfault.bort.shared.Logger
import com.memfault.bort.time.AbsoluteTime
import com.memfault.bort.time.CombinedTimeProvider
import com.memfault.bort.tokenbucket.CustomDataRecordings
import com.memfault.bort.tokenbucket.TokenBucketStore
import com.memfault.bort.uploader.EnqueueUpload
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Semaphore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.minutes

/**
 * Receives Custom Data Recordings sent by apps through the reporting library, copies them into Bort's storage and
 * enqueues them for upload.
 */
@Singleton
class CustomDataRecordingReceiver @Inject constructor(
    private val bortEnabledProvider: BortEnabledProvider,
    private val settingsProvider: SettingsProvider,
    @CustomDataRecordings private val tokenBucketStore: TokenBucketStore,
    private val temporaryFileFactory: TemporaryFileFactory,
    private val enqueueUpload: EnqueueUpload,
    private val combinedTimeProvider: CombinedTimeProvider,
    @IO private val ioCoroutineContext: CoroutineContext,
) {
    private val copySlots = Semaphore(MAX_CONCURRENT_COPIES)

    suspend fun receive(
        callingPackage: String?,
        extras: Bundle?,
    ): CustomDataRecordingResult {
        val fileDescriptor = extras?.getFileDescriptor()
        return try {
            receive(callingPackage, extras, fileDescriptor)
        } finally {
            fileDescriptor?.closeSilently()
        }
    }

    private suspend fun receive(
        callingPackage: String?,
        extras: Bundle?,
        fileDescriptor: ParcelFileDescriptor?,
    ): CustomDataRecordingResult {
        if (!bortEnabledProvider.isEnabled()) {
            Logger.d("CustomDataRecordingReceiver: Bort is disabled")
            return BORT_DISABLED
        }

        val request = extras?.toRequest(fileDescriptor)
        if (request == null) {
            Logger.w("CustomDataRecordingReceiver: invalid request from $callingPackage")
            return INVALID_ARGUMENTS
        }

        val maxSizeBytes = settingsProvider.customDataRecordingSettings.maxSizeBytes
        val remainingBytes = request.fileDescriptor.remainingBytes()
        if (remainingBytes != null && remainingBytes > maxSizeBytes) {
            Logger.w("CustomDataRecordingReceiver: $request is $remainingBytes bytes, larger than $maxSizeBytes")
            return TOO_LARGE
        }

        // The token is taken once the copy fits, so a recording found too large does not use one. Check it first to
        // avoid copying a recording that would be rejected anyway.
        if (!tokenBucketStore.canTakeSimple()) {
            Logger.w("CustomDataRecordingReceiver: rate limited $request from $callingPackage")
            return RATE_LIMITED
        }

        if (!copySlots.tryAcquire()) {
            Logger.w("CustomDataRecordingReceiver: too many concurrent copies, rejecting $request from $callingPackage")
            return RATE_LIMITED
        }
        try {
            return withContext(ioCoroutineContext) {
                copyAndEnqueue(request, callingPackage, maxSizeBytes)
            }
        } finally {
            copySlots.release()
        }
    }

    private fun takeToken(
        request: Request,
        callingPackage: String?,
    ): Boolean {
        val allowed = tokenBucketStore.takeSimple(tag = RATE_LIMIT_TAG)
        if (!allowed) {
            Logger.w("CustomDataRecordingReceiver: rate limited $request from $callingPackage")
        }
        return allowed
    }

    private suspend fun copyAndEnqueue(
        request: Request,
        callingPackage: String?,
        maxSizeBytes: Long,
    ): CustomDataRecordingResult {
        val directory = File(temporaryFileFactory.temporaryFileDirectory, "$TEMP_DIRECTORY_PREFIX${UUID.randomUUID()}")
        try {
            if (!directory.mkdirs()) {
                Logger.w("CustomDataRecordingReceiver: failed to create $directory")
                return ERROR
            }
            val file = File(directory, request.fileName)
            val deadlineMs = SystemClock.elapsedRealtime() + COPY_TIMEOUT.inWholeMilliseconds
            val copied = request.fileDescriptor.withNonBlocking {
                DeadlineInputStream(request.fileDescriptor.fileDescriptor, deadlineMs).use { input ->
                    file.outputStream().use { output -> input.copyToLimited(output, maxSizeBytes) }
                }
            }
            if (!copied) {
                Logger.w("CustomDataRecordingReceiver: $request is larger than $maxSizeBytes")
                return TOO_LARGE
            }
            // A reliable pipe's writer can fail or die, which otherwise looks like the end of the data.
            request.fileDescriptor.checkError()
            if (!takeToken(request, callingPackage)) {
                return RATE_LIMITED
            }

            val metadata = CustomDataRecordingMarMetadata(
                recordingFileName = file.name,
                startTime = AbsoluteTime(Instant.ofEpochMilli(request.startTimeMs)),
                durationMs = request.durationMs,
                mimeTypes = request.mimeTypes,
                reason = request.reason,
            )
            return enqueueUpload.enqueue(
                file = file,
                metadata = metadata,
                collectionTime = combinedTimeProvider.now(),
            ).fold(
                onSuccess = {
                    Logger.test("Enqueued custom data recording: reason=${request.reason}")
                    SUCCESS
                },
                onFailure = { ERROR },
            )
        } catch (e: Exception) {
            Logger.w("CustomDataRecordingReceiver: error copying $request", e)
            return ERROR
        } finally {
            directory.deleteRecursively()
        }
    }

    private data class Request(
        val fileDescriptor: ParcelFileDescriptor,
        val fileName: String,
        val reason: String,
        val mimeTypes: List<String>,
        val startTimeMs: Long,
        val durationMs: Long,
    ) {
        override fun toString(): String = "CustomDataRecording(fileName=$fileName, reason=$reason)"
    }

    private fun Bundle.toRequest(fileDescriptor: ParcelFileDescriptor?): Request? {
        fileDescriptor ?: return null
        val fileName = sanitizeFileName(getString(KEY_CDR_FILE_NAME)) ?: return null
        val reason = getString(KEY_CDR_REASON)?.takeIf { it.isNotBlank() } ?: return null
        val mimeTypes = getStringArray(KEY_CDR_MIME_TYPES)?.filterNotNull() ?: emptyList()
        val durationMs = getLong(KEY_CDR_DURATION_MS, -1).takeIf { it >= 0 } ?: return null
        val startTimeMs = getLong(KEY_CDR_START_TIME_MS, -1).takeIf { it >= 0 } ?: return null
        return Request(
            fileDescriptor = fileDescriptor,
            fileName = fileName,
            reason = reason,
            mimeTypes = mimeTypes,
            startTimeMs = startTimeMs,
            durationMs = durationMs,
        )
    }

    companion object {
        private const val RATE_LIMIT_TAG = "custom_data_recording"
        internal const val TEMP_DIRECTORY_PREFIX = "cdr-"

        /**
         * Each copy holds a binder thread of the exported provider, so excess requests are rejected without waiting.
         */
        private const val MAX_CONCURRENT_COPIES = 2

        /**
         * Bounds how long a recording holds a provider binder thread, a pipe's writer may never send more data.
         */
        private val COPY_TIMEOUT = 1.minutes

        /**
         * Keeps the last path segment. The name must not point outside the directory the recording is copied into, or
         * collide with the manifest in the MAR file.
         */
        internal fun sanitizeFileName(fileName: String?): String? {
            val name = fileName?.trim()?.substringAfterLast('/') ?: return null
            return when (name) {
                "", ".", ".." -> null
                MarFileWriter.MANIFEST_NAME -> "recording-$name"
                else -> name
            }
        }

        @Suppress("DEPRECATION")
        private fun Bundle.getFileDescriptor(): ParcelFileDescriptor? =
            if (Build.VERSION.SDK_INT >= 33) {
                getParcelable(KEY_CDR_FILE_DESCRIPTOR, ParcelFileDescriptor::class.java)
            } else {
                getParcelable(KEY_CDR_FILE_DESCRIPTOR)
            }

        private fun ParcelFileDescriptor.closeSilently() {
            try {
                close()
            } catch (e: Exception) {
                Logger.w("CustomDataRecordingReceiver: error closing file descriptor", e)
            }
        }

        /**
         * The bytes left to read from the current position, or null if unknown, as with a pipe.
         */
        private fun ParcelFileDescriptor.remainingBytes(): Long? {
            val size = statSize.takeIf { it >= 0 } ?: return null
            return try {
                size - Os.lseek(fileDescriptor, 0, OsConstants.SEEK_CUR)
            } catch (e: ErrnoException) {
                Logger.w("CustomDataRecordingReceiver: error reading file position", e)
                null
            }
        }

        /**
         * Runs [block] with the descriptor non-blocking, so that a read cannot outlast the copy deadline if another
         * holder of the same pipe drains it between poll and read. The flags are shared with the sender's descriptor,
         * so they are restored afterwards. Only possible from API 30, where fcntlInt became public.
         */
        private inline fun <T> ParcelFileDescriptor.withNonBlocking(block: () -> T): T {
            if (Build.VERSION.SDK_INT < 30) return block()
            val flags = Os.fcntlInt(fileDescriptor, OsConstants.F_GETFL, 0)
            Os.fcntlInt(fileDescriptor, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
            try {
                return block()
            } finally {
                try {
                    Os.fcntlInt(fileDescriptor, OsConstants.F_SETFL, flags)
                } catch (e: ErrnoException) {
                    Logger.w("CustomDataRecordingReceiver: error restoring file descriptor flags", e)
                }
            }
        }

        /**
         * Reads [fileDescriptor] without its owner closing it, throwing if no data or end of stream arrives by
         * [deadlineMs].
         */
        private class DeadlineInputStream(
            private val fileDescriptor: FileDescriptor,
            private val deadlineMs: Long,
        ) : InputStream() {
            override fun read(): Int {
                val byte = ByteArray(1)
                return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
            }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                if (len == 0) return 0
                while (true) {
                    if (!awaitReadable()) throw IOException("Timed out waiting for data")
                    try {
                        val read = Os.read(fileDescriptor, b, off, len)
                        return if (read == 0) -1 else read
                    } catch (e: ErrnoException) {
                        // Another reader took the data after poll returned.
                        if (e.errno != OsConstants.EAGAIN) throw IOException(e)
                    }
                }
            }

            private fun awaitReadable(): Boolean {
                val pollFd = StructPollfd().also {
                    it.fd = fileDescriptor
                    it.events = OsConstants.POLLIN.toShort()
                }
                while (true) {
                    val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
                    if (remainingMs <= 0) return false
                    try {
                        return Os.poll(arrayOf(pollFd), remainingMs.toInt()) > 0
                    } catch (e: ErrnoException) {
                        if (e.errno != OsConstants.EINTR) throw e
                    }
                }
            }
        }

        /**
         * Copies the stream, returning false if it is longer than [maxBytes].
         */
        internal fun InputStream.copyToLimited(
            output: OutputStream,
            maxBytes: Long,
        ): Boolean {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = read(buffer)
                if (read < 0) return true
                total += read
                if (total > maxBytes) return false
                output.write(buffer, 0, read)
            }
        }
    }
}
