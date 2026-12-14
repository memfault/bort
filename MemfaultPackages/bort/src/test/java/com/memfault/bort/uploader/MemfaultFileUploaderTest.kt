package com.memfault.bort.uploader

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import com.memfault.bort.FileUploadToken
import com.memfault.bort.MarFileUploadPayload
import com.memfault.bort.Payload
import com.memfault.bort.TaskResult
import com.memfault.bort.metrics.MetricsDbTestEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class MemfaultFileUploaderTest {
    @get:Rule
    val metricsDbTestEnvironment = MetricsDbTestEnvironment()

    @get:Rule
    val server = MockWebServer()

    lateinit var file: File

    @Before
    fun loadFile() {
        file = File.createTempFile(UUID.randomUUID().toString(), "").apply {
            deleteOnExit()
        }.also {
            Files.copy(
                loadTestFileFromResources().toPath(),
                it.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    fun fileUploadPayload() = Payload.MarPayload(
        MarFileUploadPayload(
            file = FileUploadToken("", "", ""),
            hardwareVersion = "",
            deviceSerial = "",
            softwareVersion = "",
            softwareType = "",
        ),
    )

    private suspend fun heartbeatMetrics(): Map<String, JsonPrimitive> =
        metricsDbTestEnvironment.dao.collectHeartbeat(endTimestampMs = Long.MAX_VALUE, endUptimeMs = Long.MAX_VALUE)
            .hourlyHeartbeatReport.metrics

    private fun enqueuePrepareResponse() = server.enqueue(
        MockResponse().setBody(
            """{"data": {"upload_url": "${server.url("/s3")}", "token": "$AUTH_TOKEN"}}""",
        ),
    )

    private suspend fun upload() = MemfaultFileUploader(
        preparedUploader = createUploader(server),
    ).upload(file, fileUploadPayload(), shouldCompress = true)

    @Test
    fun successfulUploadRecordsOneSync() = runTest {
        enqueuePrepareResponse()
        server.enqueue(MockResponse())
        server.enqueue(MockResponse())

        assertThat(upload()).isEqualTo(TaskResult.SUCCESS)

        assertThat(server.requestCount).isEqualTo(3)
        assertThat(heartbeatMetrics()).containsOnly(SYNC_MEMFAULT_SUCCESSFUL_METRIC to JsonPrimitive(1.0))
    }

    @Test
    fun failedCommitRecordsOneFailure() = runTest {
        enqueuePrepareResponse()
        server.enqueue(MockResponse())
        server.enqueue(MockResponse().setResponseCode(500))

        assertThat(upload()).isEqualTo(TaskResult.RETRY)

        assertThat(heartbeatMetrics()).containsOnly(SYNC_MEMFAULT_FAILURE_METRIC to JsonPrimitive(1.0))
    }

    @Test
    fun networkErrorRecordsOneFailure() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        assertThat(upload()).isEqualTo(TaskResult.RETRY)

        assertThat(heartbeatMetrics()).containsOnly(SYNC_MEMFAULT_FAILURE_METRIC to JsonPrimitive(1.0))
    }

    @Test
    fun cancelledUploadDoesNotRecord() = runTest {
        enqueuePrepareResponse()
        server.enqueue(MockResponse().setHeadersDelay(5, TimeUnit.SECONDS))

        val job = launch(Dispatchers.IO) { upload() }
        server.takeRequest()
        server.takeRequest()
        job.cancelAndJoin()

        assertThat(heartbeatMetrics()).isEmpty()
    }

    @Test
    fun prepareFailsOnBadCode() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        val result = MemfaultFileUploader(
            preparedUploader = createUploader(server),
        ).upload(file, fileUploadPayload(), shouldCompress = true)
        assert(result == TaskResult.FAILURE)
    }

    @Test
    fun prepareRetriesOn500() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        val result = MemfaultFileUploader(
            preparedUploader = createUploader(server),
        ).upload(file, fileUploadPayload(), shouldCompress = true)

        assert(result == TaskResult.RETRY)
    }

    @Test
    fun prepareWithNoResponseBodyRetries() = runTest {
        server.enqueue(MockResponse())
        val result = MemfaultFileUploader(
            preparedUploader = createUploader(server),
        ).upload(file, fileUploadPayload(), shouldCompress = true)

        assert(result == TaskResult.RETRY)
    }
}
