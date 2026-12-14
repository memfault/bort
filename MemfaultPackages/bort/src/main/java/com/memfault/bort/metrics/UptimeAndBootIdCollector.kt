package com.memfault.bort.metrics

import com.memfault.bort.reporting.MetricType
import com.memfault.bort.time.CombinedTime
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject

const val UPTIME_METRIC_KEY = "uptime_s"
const val BOOT_ID_METRIC_KEY = "boot_id"

/**
 * Records the device uptime (time since boot, including deep sleep) and the current Linux boot ID, as of the
 * heartbeat collection time.
 */
class UptimeAndBootIdCollector @Inject constructor() : InMemoryMetricCollector {
    override suspend fun collect(
        collectionTime: CombinedTime,
    ): List<InMemoryMetric> = listOf(
        InMemoryMetric(
            metricName = UPTIME_METRIC_KEY,
            metricValue = JsonPrimitive(collectionTime.elapsedRealtime.duration.inWholeSeconds),
            metricType = MetricType.GAUGE,
            internal = false,
        ),
        InMemoryMetric(
            metricName = BOOT_ID_METRIC_KEY,
            metricValue = JsonPrimitive(collectionTime.linuxBootId),
            metricType = MetricType.PROPERTY,
            internal = false,
        ),
    )
}
