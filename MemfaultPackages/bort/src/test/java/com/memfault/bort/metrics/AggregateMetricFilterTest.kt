package com.memfault.bort.metrics

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.memfault.bort.metrics.AggregateMetricFilter.filterAndRenameMetrics
import com.memfault.bort.metrics.custom.ReportType.Hourly
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

internal class AggregateMetricFilterTest {
    @Test
    fun processMetrics() {
        val input = mapOf(
            "random_metric" to JsonPrimitive(4.32),
            "sysprop.ro.build.type.latest" to JsonPrimitive("user"),
            "version.com.x.y.z.latest" to JsonPrimitive("v1"),
            "disk_wear.vda.bytes_written.mean" to JsonPrimitive(12345L),
            "storage_com.x.y_write_bytes.sum" to JsonPrimitive(2048L),
            "storage_com.x.y_logical_write_bytes.sum" to JsonPrimitive(4096L),
            "sync_memfault_connect_ms.mean" to JsonPrimitive(350.0),
            "sync_memfault_upload_bytes.sum" to JsonPrimitive(2097152L),
            "sync_memfault_upload_duration_ms.sum" to JsonPrimitive(1500L),
        )
        val output = mapOf(
            "random_metric" to JsonPrimitive(4.32),
            "sysprop.ro.build.type" to JsonPrimitive("user"),
            "version.com.x.y.z" to JsonPrimitive("v1"),
            "operational_crashes" to JsonPrimitive(0.0),
            "disk_wear.vda.bytes_written" to JsonPrimitive(12345L),
            "storage_com.x.y_write_bytes" to JsonPrimitive(2048L),
            "storage_com.x.y_logical_write_bytes" to JsonPrimitive(4096L),
            "sync_memfault_connect_ms" to JsonPrimitive(350.0),
            "sync_memfault_upload_bytes" to JsonPrimitive(2097152L),
            "sync_memfault_upload_duration_ms" to JsonPrimitive(1500L),
        )
        assertThat(filterAndRenameMetrics(input, internal = false, reportType = Hourly)).isEqualTo(output)
    }

    @Test
    fun processInternalMetrics() {
        val input = mapOf(
            "random_metric" to JsonPrimitive(4.32),
            "bort_upstream_version_name.latest" to JsonPrimitive("4.4.0"),
            "sysprop.vendor.memfault.bort.version.sdk.latest" to JsonPrimitive("4.3.1"),
            "request_attempt.sum" to JsonPrimitive(10),
            "usagereporter_version_code.latest" to JsonPrimitive(10),
        )
        val output = mapOf(
            "random_metric" to JsonPrimitive(4.32),
            "bort_upstream_version_name" to JsonPrimitive("4.4.0"),
            "sysprop.vendor.memfault.bort.version.sdk" to JsonPrimitive("4.3.1"),
            "request_attempt" to JsonPrimitive(10),
            "usagereporter_version_code" to JsonPrimitive(10),
        )
        assertThat(filterAndRenameMetrics(input, internal = true, reportType = Hourly)).isEqualTo(output)
    }
}
