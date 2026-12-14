package com.memfault.bort.deviceconfig

import assertk.assertThat
import assertk.assertions.doesNotContainKey
import assertk.assertions.isBetween
import com.memfault.bort.metrics.MetricsDbTestEnvironment
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.double
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit.MILLISECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ConnectLatencyInterceptorTest {
    @get:Rule
    val metricsDbTestEnvironment = MetricsDbTestEnvironment()

    @get:Rule
    val server = MockWebServer()

    private val client = OkHttpClient.Builder()
        .addInterceptor(ConnectLatencyInterceptor())
        .build()

    private fun request() {
        client.newCall(Request.Builder().url(server.url("/api/v0/device-config")).build())
            .execute()
            .use { it.body?.string() }
    }

    private suspend fun heartbeatMetrics() = metricsDbTestEnvironment.dao.collectHeartbeat(
        endTimestampMs = System.currentTimeMillis(),
        endUptimeMs = System.currentTimeMillis(),
    ).hourlyHeartbeatReport.metrics

    @Test
    fun excludesBody() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("{}")
                .setHeadersDelay(200, MILLISECONDS)
                .setBodyDelay(2000, MILLISECONDS),
        )
        request()

        assertThat(heartbeatMetrics()[SYNC_MEMFAULT_CONNECT_MS_METRIC]!!.double).isBetween(200.0, 2000.0)
    }

    @Test
    fun ignoresFailures() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        request()

        assertThat(heartbeatMetrics()).doesNotContainKey(SYNC_MEMFAULT_CONNECT_MS_METRIC)
    }
}
