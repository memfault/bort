package com.memfault.bort.uploader

import assertk.assertThat
import assertk.assertions.doesNotContainKey
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import com.memfault.bort.metrics.MetricsDbTestEnvironment
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.double
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class PreparedUploaderMetricsTest {
    @get:Rule
    val metricsDbTestEnvironment = MetricsDbTestEnvironment()

    @get:Rule
    val server = MockWebServer()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private suspend fun upload(size: Int, responseCode: Int = 200) {
        val file = tempFolder.newFile().apply { writeBytes(ByteArray(size)) }
        server.enqueue(MockResponse().setResponseCode(responseCode))
        createUploader(server).upload(file, server.url("test").toString(), shouldCompress = false)
    }

    private suspend fun heartbeatMetrics() = metricsDbTestEnvironment.dao.collectHeartbeat(
        endTimestampMs = System.currentTimeMillis(),
        endUptimeMs = System.currentTimeMillis(),
    ).hourlyHeartbeatReport.metrics

    @Test
    fun recordsLargeUploads() = runTest {
        upload(size = 2 * 1024 * 1024)
        upload(size = 1024 * 1024)

        val metrics = heartbeatMetrics()
        assertThat(metrics[SYNC_MEMFAULT_UPLOAD_BYTES_METRIC]?.double).isEqualTo(3.0 * 1024 * 1024)
        assertThat(metrics[SYNC_MEMFAULT_UPLOAD_DURATION_MS_METRIC]).isNotNull()
    }

    @Test
    fun ignoresSmallAndFailedUploads() = runTest {
        upload(size = 1024 * 1024 - 1)
        upload(size = 2 * 1024 * 1024, responseCode = 500)

        val metrics = heartbeatMetrics()
        assertThat(metrics).doesNotContainKey(SYNC_MEMFAULT_UPLOAD_BYTES_METRIC)
        assertThat(metrics).doesNotContainKey(SYNC_MEMFAULT_UPLOAD_DURATION_MS_METRIC)
    }
}
