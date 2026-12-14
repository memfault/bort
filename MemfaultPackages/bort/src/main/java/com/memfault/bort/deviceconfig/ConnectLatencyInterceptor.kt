package com.memfault.bort.deviceconfig

import com.memfault.bort.reporting.NumericAgg.MEAN
import com.memfault.bort.reporting.Reporting
import okhttp3.Interceptor
import okhttp3.Response
import kotlin.time.measureTimedValue

const val SYNC_MEMFAULT_CONNECT_MS_METRIC = "sync_memfault_connect_ms"

/**
 * Records the time from starting the request until the response headers arrive, including connection setup and TLS
 * handshake, but not reading or decoding the body.
 */
class ConnectLatencyInterceptor : Interceptor {
    private val connectMetric = Reporting.report().distribution(
        name = SYNC_MEMFAULT_CONNECT_MS_METRIC,
        aggregations = listOf(MEAN),
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val (response, duration) = measureTimedValue {
            chain.proceed(chain.request())
        }
        if (response.isSuccessful) {
            connectMetric.record(duration.inWholeMilliseconds)
        }
        return response
    }
}
