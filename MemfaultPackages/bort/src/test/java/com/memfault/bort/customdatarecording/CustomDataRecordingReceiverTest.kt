package com.memfault.bort.customdatarecording

import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.memfault.bort.FakeCombinedTimeProvider
import com.memfault.bort.clientserver.MarMetadata
import com.memfault.bort.clientserver.MarMetadata.CustomDataRecordingMarMetadata
import com.memfault.bort.customdatarecording.CustomDataRecordingReceiver.Companion.copyToLimited
import com.memfault.bort.customdatarecording.CustomDataRecordingReceiver.Companion.sanitizeFileName
import com.memfault.bort.reporting.CustomDataRecordingResult
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_DURATION_MS
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_FILE_DESCRIPTOR
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_FILE_NAME
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_MIME_TYPES
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_REASON
import com.memfault.bort.reporting.RemoteMetricsService.KEY_CDR_START_TIME_MS
import com.memfault.bort.settings.BortEnabledProvider
import com.memfault.bort.settings.CustomDataRecordingSettings
import com.memfault.bort.settings.RateLimitingSettings
import com.memfault.bort.settings.SettingsProvider
import com.memfault.bort.test.util.TemporaryFolderTemporaryFileFactory
import com.memfault.bort.time.AbsoluteTime
import com.memfault.bort.time.boxed
import com.memfault.bort.tokenbucket.TokenBucketStore
import com.memfault.bort.uploader.EnqueueUpload
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CustomDataRecordingReceiverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val bortEnabled = MutableStateFlow(true)
    private val bortEnabledProvider = object : BortEnabledProvider {
        override fun setEnabled(isOptedIn: Boolean) = Unit
        override fun isEnabled(): Boolean = bortEnabled.value
        override fun isEnabledFlow(): Flow<Boolean> = bortEnabled
        override fun requiresRuntimeEnable(): Boolean = true
    }
    private var maxSizeBytes = 1_000L
    private val settingsProvider: SettingsProvider = mockk {
        every { customDataRecordingSettings } returns object : CustomDataRecordingSettings {
            override val maxSizeBytes: Long get() = this@CustomDataRecordingReceiverTest.maxSizeBytes
            override val rateLimitingSettings = RateLimitingSettings(
                defaultCapacity = 10,
                defaultPeriod = 15.minutes.boxed(),
                maxBuckets = 10,
            )
        }
    }
    private var allowedByRateLimit = true
    private val tokenBucketStore: TokenBucketStore = mockk {
        every { takeSimple(key = any(), n = any(), tag = any()) } answers { allowedByRateLimit }
        every { canTakeSimple(key = any(), n = any()) } answers { allowedByRateLimit }
    }
    private var enqueuedMetadata: MarMetadata? = null
    private var enqueuedFileName: String? = null
    private var enqueuedContent: ByteArray? = null
    private val enqueueUpload: EnqueueUpload = mockk {
        coEvery { enqueue(file = any(), metadata = any(), collectionTime = any()) } answers {
            val file = firstArg<File>()
            enqueuedFileName = file.name
            enqueuedContent = file.readBytes()
            enqueuedMetadata = secondArg()
            Result.success(mockk())
        }
    }
    private lateinit var temporaryFileFactory: TemporaryFolderTemporaryFileFactory
    private lateinit var receiver: CustomDataRecordingReceiver

    private var poll: () -> Int = { 1 }

    @Before
    fun setUp() {
        mockkStatic(Os::class)
        every { Os.poll(any(), any()) } answers { poll() }
        every { Os.lseek(any(), any(), any()) } answers {
            FileInputStream(firstArg<FileDescriptor>()).channel.position()
        }
        every { Os.read(any(), any<ByteArray>(), any(), any()) } answers {
            val read = FileInputStream(firstArg<FileDescriptor>()).read(secondArg(), thirdArg(), arg(3))
            if (read < 0) 0 else read
        }
        temporaryFileFactory = TemporaryFolderTemporaryFileFactory(tempFolder)
        receiver = CustomDataRecordingReceiver(
            bortEnabledProvider = bortEnabledProvider,
            settingsProvider = settingsProvider,
            tokenBucketStore = tokenBucketStore,
            temporaryFileFactory = temporaryFileFactory,
            enqueueUpload = enqueueUpload,
            combinedTimeProvider = FakeCombinedTimeProvider,
            ioCoroutineContext = EmptyCoroutineContext,
        )
    }

    @After
    fun tearDown() {
        unmockkStatic(Os::class)
    }

    private fun recording(content: ByteArray): File = tempFolder.newFile().apply { writeBytes(content) }

    private fun pipe(content: ByteArray): ParcelFileDescriptor {
        val descriptor = ParcelFileDescriptor.open(recording(content), ParcelFileDescriptor.MODE_READ_ONLY)
        return mockk {
            every { statSize } returns -1
            every { fileDescriptor } returns descriptor.fileDescriptor
            every { close() } answers { descriptor.close() }
            every { checkError() } just runs
        }
    }

    private fun extras(
        file: File?,
        fileName: String? = "coredump.bin",
        reason: String? = "mcu-coredump",
        mimeTypes: Array<String>? = arrayOf("application/octet-stream"),
        fileDescriptor: ParcelFileDescriptor? =
            file?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) },
    ) = Bundle().apply {
        fileDescriptor?.let { putParcelable(KEY_CDR_FILE_DESCRIPTOR, it) }
        putString(KEY_CDR_FILE_NAME, fileName)
        putString(KEY_CDR_REASON, reason)
        putStringArray(KEY_CDR_MIME_TYPES, mimeTypes)
        putLong(KEY_CDR_START_TIME_MS, START_TIME_MS)
        putLong(KEY_CDR_DURATION_MS, 1_000)
    }

    @Test
    fun enqueuesRecording() = runTest {
        val content = ByteArray(1_000) { it.toByte() }

        val result = receiver.receive("com.example", extras(recording(content)))

        assertThat(result).isEqualTo(CustomDataRecordingResult.SUCCESS)
        assertThat(enqueuedFileName).isEqualTo("coredump.bin")
        assertThat(enqueuedContent!!.toList()).isEqualTo(content.toList())
        assertThat(enqueuedMetadata).isEqualTo(
            CustomDataRecordingMarMetadata(
                recordingFileName = "coredump.bin",
                startTime = AbsoluteTime(Instant.ofEpochMilli(START_TIME_MS)),
                durationMs = 1_000,
                mimeTypes = listOf("application/octet-stream"),
                reason = "mcu-coredump",
            ),
        )
        assertThat(temporaryFileFactory.temporaryFileDirectory!!.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun acceptsMissingMimeTypes() = runTest {
        listOf<Array<String>?>(arrayOf(), null).forEach { mimeTypes ->
            val result = receiver.receive("com.example", extras(recording(ByteArray(10)), mimeTypes = mimeTypes))

            assertThat(result).isEqualTo(CustomDataRecordingResult.SUCCESS)
            assertThat((enqueuedMetadata as CustomDataRecordingMarMetadata).mimeTypes).isEmpty()
        }
    }

    @Test
    fun rejectsTooLarge() = runTest {
        val result = receiver.receive("com.example", extras(recording(ByteArray(1_001))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.TOO_LARGE)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
    }

    @Test
    fun measuresSizeFromCurrentPosition() = runTest {
        val content = ByteArray(1_200) { it.toByte() }
        val fileDescriptor = ParcelFileDescriptor.open(recording(content), ParcelFileDescriptor.MODE_READ_ONLY)
        FileInputStream(fileDescriptor.fileDescriptor).channel.position(300)

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = fileDescriptor))

        assertThat(result).isEqualTo(CustomDataRecordingResult.SUCCESS)
        assertThat(enqueuedContent!!.toList()).isEqualTo(content.drop(300))
    }

    @Test
    fun failsWhenPipeStalls() = runTest {
        poll = { 0 }

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.ERROR)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
        assertThat(temporaryFileFactory.temporaryFileDirectory!!.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun failsWhenPipeWriterFails() = runTest {
        val fileDescriptor = pipe(ByteArray(10))
        every { fileDescriptor.checkError() } throws IOException("writer died")

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = fileDescriptor))

        assertThat(result).isEqualTo(CustomDataRecordingResult.ERROR)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
        assertThat(temporaryFileFactory.temporaryFileDirectory!!.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun rejectsExcessConcurrentCopies() = runTest {
        val copying = CountDownLatch(2)
        val finishCopying = CountDownLatch(1)
        poll = {
            copying.countDown()
            finishCopying.await(10, TimeUnit.SECONDS)
            1
        }
        val results = mutableListOf<CustomDataRecordingResult>()
        val threads = List(2) {
            val extras = extras(file = null, fileDescriptor = pipe(ByteArray(10)))
            thread {
                val result = runBlocking { receiver.receive("com.example", extras) }
                synchronized(results) { results.add(result) }
            }
        }
        assertThat(copying.await(10, TimeUnit.SECONDS)).isTrue()

        val rejected = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))
        assertThat(rejected).isEqualTo(CustomDataRecordingResult.RATE_LIMITED)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }

        finishCopying.countDown()
        threads.forEach { it.join() }
        assertThat(results.toList()).containsExactly(
            CustomDataRecordingResult.SUCCESS,
            CustomDataRecordingResult.SUCCESS,
        )

        val afterCopies = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))
        assertThat(afterCopies).isEqualTo(CustomDataRecordingResult.SUCCESS)
    }

    @Test
    fun enqueuesPipe() = runTest {
        val content = ByteArray(1_000) { it.toByte() }

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(content)))

        assertThat(result).isEqualTo(CustomDataRecordingResult.SUCCESS)
        assertThat(enqueuedContent!!.toList()).isEqualTo(content.toList())
        verify(exactly = 1) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
    }

    @Test
    fun tooLargePipeDoesNotTakeToken() = runTest {
        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(1_001))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.TOO_LARGE)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
    }

    @Test
    fun rejectsPipeWithoutCopyingWhenRateLimited() = runTest {
        allowedByRateLimit = false

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.RATE_LIMITED)
        verify(exactly = 0) { Os.poll(any(), any()) }
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
    }

    @Test
    fun rejectsPipeWhenTokenIsGoneAfterCopy() = runTest {
        allowedByRateLimit = false
        every { tokenBucketStore.canTakeSimple(key = any(), n = any()) } returns true

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.RATE_LIMITED)
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
        assertThat(temporaryFileFactory.temporaryFileDirectory!!.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun fileLargerThanItsSizeDoesNotTakeToken() = runTest {
        val descriptor = ParcelFileDescriptor.open(recording(ByteArray(1_001)), ParcelFileDescriptor.MODE_READ_ONLY)
        val fileDescriptor: ParcelFileDescriptor = mockk {
            every { statSize } returns 0
            every { fileDescriptor } returns descriptor.fileDescriptor
            every { close() } answers { descriptor.close() }
            every { checkError() } just runs
        }

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = fileDescriptor))

        assertThat(result).isEqualTo(CustomDataRecordingResult.TOO_LARGE)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
    }

    @Test
    @Config(sdk = [30])
    fun timesOutWhenPipeIsDrainedByAnotherReader() = runTest {
        var flags = 0
        every { Os.fcntlInt(any(), OsConstants.F_GETFL, any()) } answers { flags }
        every { Os.fcntlInt(any(), OsConstants.F_SETFL, any()) } answers {
            flags = thirdArg()
            0
        }
        var nonBlockingDuringRead = false
        every { Os.read(any(), any<ByteArray>(), any(), any()) } answers {
            nonBlockingDuringRead = flags and OsConstants.O_NONBLOCK != 0
            throw ErrnoException("read", OsConstants.EAGAIN)
        }
        poll = {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
            1
        }

        val result = receiver.receive("com.example", extras(file = null, fileDescriptor = pipe(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.ERROR)
        assertThat(nonBlockingDuringRead).isTrue()
        assertThat(flags).isEqualTo(0)
        verify(exactly = 0) { tokenBucketStore.takeSimple(key = any(), n = any(), tag = any()) }
        assertThat(temporaryFileFactory.temporaryFileDirectory!!.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun rejectsWhenRateLimited() = runTest {
        allowedByRateLimit = false

        val result = receiver.receive("com.example", extras(recording(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.RATE_LIMITED)
        coVerify(exactly = 0) { enqueueUpload.enqueue(file = any(), metadata = any(), collectionTime = any()) }
    }

    @Test
    fun rejectsWhenBortDisabled() = runTest {
        bortEnabled.value = false

        val result = receiver.receive("com.example", extras(recording(ByteArray(10))))

        assertThat(result).isEqualTo(CustomDataRecordingResult.BORT_DISABLED)
    }

    @Test
    fun rejectsInvalidArguments() = runTest {
        val file = recording(ByteArray(10))
        listOf(
            extras(file = null),
            extras(file, fileName = ".."),
            extras(file, reason = " "),
        ).forEach { extras ->
            assertThat(receiver.receive("com.example", extras)).isEqualTo(CustomDataRecordingResult.INVALID_ARGUMENTS)
        }
        assertThat(receiver.receive("com.example", null)).isEqualTo(CustomDataRecordingResult.INVALID_ARGUMENTS)
    }

    @Test
    fun sanitizesFileName() {
        assertThat(sanitizeFileName("../../data/core dump (1).bin")).isEqualTo("core dump (1).bin")
        assertThat(sanitizeFileName(" coredump.bin ")).isEqualTo("coredump.bin")
        assertThat(sanitizeFileName("manifest.json")).isEqualTo("recording-manifest.json")
        assertThat(sanitizeFileName("data/")).isNull()
        assertThat(sanitizeFileName("data/..")).isNull()
        assertThat(sanitizeFileName("")).isNull()
        assertThat(sanitizeFileName(null)).isNull()
    }

    @Test
    fun copyToLimitedStopsAtLimit() {
        val output = ByteArrayOutputStream()
        assertThat(ByteArrayInputStream(ByteArray(100_000)).copyToLimited(output, 99_999)).isFalse()

        val exactOutput = ByteArrayOutputStream()
        assertThat(ByteArrayInputStream(byteArrayOf(1, 2, 3)).copyToLimited(exactOutput, 3)).isTrue()
        assertThat(exactOutput.toByteArray().toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte())
    }

    companion object {
        private const val START_TIME_MS = 1_700_000_000_000L
    }
}
