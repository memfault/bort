package com.memfault.bort.metrics

import assertk.assertThat
import assertk.assertions.containsExactly
import com.memfault.bort.reporting.MetricType
import com.memfault.bort.time.CombinedTime
import com.memfault.bort.time.boxed
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class UptimeAndBootIdCollectorTest {
    private val collector = UptimeAndBootIdCollector()

    @Test
    fun `records uptime from elapsedRealtime and the boot id`() = runTest {
        val collectionTime = CombinedTime(
            uptime = 1.minutes.boxed(),
            elapsedRealtime = (2.hours + 1500.milliseconds).boxed(),
            linuxBootId = "230295cb-04d4-40b8-8624-ec37089b9b75",
            bootCount = 3,
            timestamp = Instant.ofEpochSecond(123456),
        )

        assertThat(collector.collect(collectionTime)).containsExactly(
            InMemoryMetric(
                metricName = "uptime_s",
                metricValue = JsonPrimitive(7201L),
                metricType = MetricType.GAUGE,
                internal = false,
            ),
            InMemoryMetric(
                metricName = "boot_id",
                metricValue = JsonPrimitive("230295cb-04d4-40b8-8624-ec37089b9b75"),
                metricType = MetricType.PROPERTY,
                internal = false,
            ),
        )
    }
}
