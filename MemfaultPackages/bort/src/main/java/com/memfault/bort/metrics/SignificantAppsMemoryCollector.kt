package com.memfault.bort.metrics

import android.app.ActivityManager
import android.os.Debug
import com.memfault.bort.reporting.NumericAgg.MAX
import com.memfault.bort.reporting.NumericAgg.MEAN
import com.memfault.bort.reporting.Reporting
import com.memfault.bort.settings.MetricsSettings
import com.memfault.bort.shared.Logger
import com.squareup.anvil.annotations.ContributesMultibinding
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/**
 * Records the memory usage of each running significant app, summed over all of its processes. A process shared by
 * several significant apps counts towards each of them.
 *
 * Seeing other apps' processes requires REAL_GET_TASKS. On Android 10+, ActivityManager returns a cached sample if the
 * process was sampled less than 5 minutes ago, so a sample can be up to 5 minutes old.
 */
@ContributesMultibinding(SingletonComponent::class)
class SignificantAppsMemoryCollector @Inject constructor(
    private val activityManager: ActivityManager,
    private val metricsSettings: MetricsSettings,
    private val significantAppsProvider: SignificantAppsProvider,
) : MetricCollector {
    override suspend fun collect() {
        if (!metricsSettings.collectMemory) return

        val apps = significantAppsProvider.apps()
        if (apps.isEmpty()) return

        val processes = try {
            activityManager.runningAppProcesses.orEmpty()
        } catch (e: SecurityException) {
            Logger.w("SignificantAppsMemoryCollector: couldn't list processes", e)
            return
        }

        val pidsByApp = apps.associateWith { app ->
            processes.filter { it.belongsTo(app.packageName) }.map { it.pid }
        }.filterValues { it.isNotEmpty() }
        val pids = pidsByApp.values.flatten().distinct()
        if (pids.isEmpty()) return

        val memoryInfoByPid = try {
            pids.zip(activityManager.getProcessMemoryInfo(pids.toIntArray())).toMap()
        } catch (e: SecurityException) {
            Logger.w("SignificantAppsMemoryCollector: couldn't get process memory info", e)
            return
        }

        pidsByApp.forEach { (app, appPids) ->
            // ActivityManager returns an empty MemoryInfo for a process that exited, or that we are not allowed to see.
            val infos = appPids.mapNotNull { memoryInfoByPid[it] }.filter { it.totalPss > 0 }
            if (infos.isEmpty()) return@forEach

            record(app, "pss", infos.sumOf { it.totalPss.toLong() })
            record(app, "java_heap", infos.sumOf { it.stat(JAVA_HEAP) })
            record(app, "native_heap", infos.sumOf { it.stat(NATIVE_HEAP) })
            record(app, "graphics", infos.sumOf { it.stat(GRAPHICS) })
        }
    }

    /**
     * A process name can be unrelated to its package (android:process), so match on the packages running in it.
     * Skip system_server, which also lists the packages that run code in it.
     */
    private fun ActivityManager.RunningAppProcessInfo.belongsTo(packageName: String): Boolean =
        processName != SYSTEM_SERVER_PROCESS_NAME && pkgList.orEmpty().contains(packageName)

    private fun Debug.MemoryInfo.stat(name: String): Long = getMemoryStat(name)?.toLongOrNull() ?: 0L

    private fun record(app: SignificantApp, name: String, valueKb: Long) {
        Reporting.report()
            .distribution(metricName(app.identifier, name), aggregations = listOf(MEAN, MAX), internal = app.internal)
            .record(valueKb)
    }

    companion object {
        private const val SYSTEM_SERVER_PROCESS_NAME = "system"
        private const val JAVA_HEAP = "summary.java-heap"
        private const val NATIVE_HEAP = "summary.native-heap"
        private const val GRAPHICS = "summary.graphics"

        fun metricName(identifier: String, name: String) = "memory_${identifier}_${name}_kb"
    }
}
