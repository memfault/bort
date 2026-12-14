package com.memfault.bort.metrics

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.os.Debug
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import com.memfault.bort.settings.MetricsSettings
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class SignificantAppsMemoryCollectorTest {
    @get:Rule
    val metricsDbTestEnvironment = MetricsDbTestEnvironment()

    private var collectMemoryValue = true
    private val metricsSettings: MetricsSettings = mockk {
        every { collectMemory } answers { collectMemoryValue }
    }

    private val significantApps = listOf(
        SignificantApp(packageName = "com.memfault.bort", identifier = "bort", internal = true),
        SignificantApp(packageName = "com.example.app", identifier = "com.example.app", internal = false),
        SignificantApp(packageName = "com.example.idle", identifier = "com.example.idle", internal = false),
    )
    private val significantAppsProvider = object : SignificantAppsProvider {
        override fun internalApps(): List<SignificantApp> = significantApps.filter { it.internal }
        override fun externalApps(): List<SignificantApp> = significantApps.filter { !it.internal }
    }

    private var processes: List<RunningAppProcessInfo> = emptyList()
    private var memoryInfoByPid: Map<Int, Debug.MemoryInfo> = emptyMap()
    private val activityManager: ActivityManager = mockk {
        every { runningAppProcesses } answers { processes }
        every { getProcessMemoryInfo(any()) } answers {
            firstArg<IntArray>().map { pid -> memoryInfoByPid[pid] ?: memoryInfo(0, 0, 0, 0) }.toTypedArray()
        }
    }

    private val collector = SignificantAppsMemoryCollector(activityManager, metricsSettings, significantAppsProvider)

    private fun process(name: String, pid: Int, packages: List<String> = listOf(name.substringBefore(":"))) =
        RunningAppProcessInfo(name, pid, packages.toTypedArray())

    private fun memoryInfo(pss: Int, javaHeap: Int, nativeHeap: Int, graphics: Int): Debug.MemoryInfo = mockk {
        every { totalPss } returns pss
        every { getMemoryStat("summary.java-heap") } returns javaHeap.toString()
        every { getMemoryStat("summary.native-heap") } returns nativeHeap.toString()
        every { getMemoryStat("summary.graphics") } returns graphics.toString()
    }

    private suspend fun heartbeat() = metricsDbTestEnvironment.dao.collectHeartbeat(
        endTimestampMs = System.currentTimeMillis(),
        endUptimeMs = System.currentTimeMillis(),
    )

    @Test
    fun sumsProcessesPerAppAndAggregatesAcrossSamples() = runTest {
        processes = listOf(
            process("com.example.app", 100),
            process("com.example.app:service", 101),
            process("com.example.application", 102),
            process("com.memfault.bort", 200),
        )
        memoryInfoByPid = mapOf(
            100 to memoryInfo(pss = 1000, javaHeap = 400, nativeHeap = 300, graphics = 100),
            101 to memoryInfo(pss = 500, javaHeap = 200, nativeHeap = 100, graphics = 0),
            102 to memoryInfo(pss = 9999, javaHeap = 9999, nativeHeap = 9999, graphics = 9999),
            200 to memoryInfo(pss = 300, javaHeap = 100, nativeHeap = 50, graphics = 10),
        )
        collector.collect()

        memoryInfoByPid =
            memoryInfoByPid + (100 to memoryInfo(pss = 2000, javaHeap = 800, nativeHeap = 600, graphics = 200))
        collector.collect()

        val report = heartbeat()
        assertThat(report.hourlyHeartbeatReport.metrics).containsOnly(
            "memory_com.example.app_pss_kb.mean" to JsonPrimitive(2000.0),
            "memory_com.example.app_pss_kb.max" to JsonPrimitive(2500.0),
            "memory_com.example.app_java_heap_kb.mean" to JsonPrimitive(800.0),
            "memory_com.example.app_java_heap_kb.max" to JsonPrimitive(1000.0),
            "memory_com.example.app_native_heap_kb.mean" to JsonPrimitive(550.0),
            "memory_com.example.app_native_heap_kb.max" to JsonPrimitive(700.0),
            "memory_com.example.app_graphics_kb.mean" to JsonPrimitive(150.0),
            "memory_com.example.app_graphics_kb.max" to JsonPrimitive(200.0),
        )
        assertThat(report.hourlyHeartbeatReport.internalMetrics).containsOnly(
            "memory_bort_pss_kb.mean" to JsonPrimitive(300.0),
            "memory_bort_pss_kb.max" to JsonPrimitive(300.0),
            "memory_bort_java_heap_kb.mean" to JsonPrimitive(100.0),
            "memory_bort_java_heap_kb.max" to JsonPrimitive(100.0),
            "memory_bort_native_heap_kb.mean" to JsonPrimitive(50.0),
            "memory_bort_native_heap_kb.max" to JsonPrimitive(50.0),
            "memory_bort_graphics_kb.mean" to JsonPrimitive(10.0),
            "memory_bort_graphics_kb.max" to JsonPrimitive(10.0),
        )
    }

    @Test
    fun matchesProcessesByPackageNotProcessName() = runTest {
        processes = listOf(
            // android:process can name a process after something other than its package.
            process("com.example.persistent", 100, packages = listOf("com.example.app")),
            // system_server lists the packages whose components run inside it.
            process("system", 1000, packages = listOf("android", "com.example.app")),
        )
        memoryInfoByPid = mapOf(
            100 to memoryInfo(pss = 1000, javaHeap = 400, nativeHeap = 300, graphics = 100),
            1000 to memoryInfo(pss = 99999, javaHeap = 99999, nativeHeap = 99999, graphics = 99999),
        )
        collector.collect()

        assertThat(heartbeat().hourlyHeartbeatReport.metrics).containsOnly(
            "memory_com.example.app_pss_kb.mean" to JsonPrimitive(1000.0),
            "memory_com.example.app_pss_kb.max" to JsonPrimitive(1000.0),
            "memory_com.example.app_java_heap_kb.mean" to JsonPrimitive(400.0),
            "memory_com.example.app_java_heap_kb.max" to JsonPrimitive(400.0),
            "memory_com.example.app_native_heap_kb.mean" to JsonPrimitive(300.0),
            "memory_com.example.app_native_heap_kb.max" to JsonPrimitive(300.0),
            "memory_com.example.app_graphics_kb.mean" to JsonPrimitive(100.0),
            "memory_com.example.app_graphics_kb.max" to JsonPrimitive(100.0),
        )
    }

    @Test
    fun skipsProcessesWithoutMemoryInfo() = runTest {
        // Android 10+ returns an empty MemoryInfo for processes of other apps without REAL_GET_TASKS.
        processes = listOf(process("com.example.app", 100))
        memoryInfoByPid = emptyMap()
        collector.collect()

        assertThat(heartbeat().hourlyHeartbeatReport.metrics).isEmpty()
    }

    @Test
    fun doesNotCollectWhenMemoryCollectionDisabled() = runTest {
        collectMemoryValue = false
        processes = listOf(process("com.example.app", 100))
        memoryInfoByPid = mapOf(100 to memoryInfo(pss = 1000, javaHeap = 400, nativeHeap = 300, graphics = 100))
        collector.collect()

        assertThat(heartbeat().hourlyHeartbeatReport.metrics).isEmpty()
    }
}
