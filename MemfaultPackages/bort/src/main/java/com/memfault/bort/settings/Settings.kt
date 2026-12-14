package com.memfault.bort.settings

import androidx.work.Constraints
import androidx.work.NetworkType
import com.memfault.bort.DataScrubbingRule
import com.memfault.bort.shared.BugReportOptions
import com.memfault.bort.shared.LogLevel
import com.memfault.bort.shared.LogcatFilterSpec
import com.memfault.bort.shared.LoggerSettings
import com.memfault.bort.shared.SdkVersionInfo
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration

enum class NetworkConstraint(
    val networkType: NetworkType,
) {
    CONNECTED(NetworkType.CONNECTED),
    UNMETERED(NetworkType.UNMETERED),
}

interface BugReportSettings {
    val dataSourceEnabled: Boolean
    val requestInterval: Duration
    val defaultOptions: BugReportOptions
    val maxStorageBytes: Int
    val maxStoredAge: Duration
    val maxUploadAttempts: Int
    val firstBugReportDelayAfterBoot: Duration
    val rateLimitingSettings: RateLimitingSettings
    val periodicRateLimitingPercentOfPeriod: Int
    val unbatchUploads: Boolean
}

interface DropBoxSettings {
    val dataSourceEnabled: Boolean
    val anrRateLimitingSettings: RateLimitingSettings
    val javaExceptionsRateLimitingSettings: RateLimitingSettings
    val wtfsRateLimitingSettings: RateLimitingSettings
    val wtfsTotalRateLimitingSettings: RateLimitingSettings
    val kmsgsRateLimitingSettings: RateLimitingSettings
    val structuredLogRateLimitingSettings: RateLimitingSettings
    val tombstonesRateLimitingSettings: RateLimitingSettings
    val metricReportRateLimitingSettings: RateLimitingSettings
    val marFileRateLimitingSettings: RateLimitingSettings
    val continuousLogFileRateLimitingSettings: RateLimitingSettings
    val otherDropBoxEntryRateLimitingSettings: RateLimitingSettings
    val excludedTags: Set<String>
    val forceEnableWtfTags: Boolean
    val scrubTombstones: Boolean
    val useNativeCrashTombstones: Boolean
    val processImmediately: Boolean
    val pollingInterval: Duration
    val otherTags: Set<String>
    val ignoreCommonWtfs: Boolean
    val ignoredWtfs: Set<String>
}

interface BatteryStatsSettings {
    val dataSourceEnabled: Boolean
    val commandTimeout: Duration
    val useHighResTelemetry: Boolean
    val collectSummary: Boolean
    val componentMetrics: List<String>
}

interface LocationSettings {
    val dataSourceEnabled: Boolean
    val commandTimeout: Duration
}

interface MetricsSettings {
    val dataSourceEnabled: Boolean
    val dailyHeartbeatEnabled: Boolean
    val sessionsRateLimitingSettings: RateLimitingSettings
    val collectionInterval: Duration
    val systemProperties: List<String>
    val appVersions: List<String>
    val maxNumAppVersions: Int
    val reporterCollectionInterval: Duration
    val cachePackageManagerReport: Boolean
    val recordImei: Boolean
    val operationalCrashesExclusions: List<String>
    val operationalCrashesComponentGroups: JsonObject
    val pollingInterval: Duration
    val collectMemory: Boolean
    val collectCellular: Boolean
    val thermalMetricsEnabled: Boolean
    val thermalCollectLegacyMetrics: Boolean
    val thermalCollectStatus: Boolean
    val sysfsThermalEnabled: Boolean
    val sysfsThermalAllowlist: List<String>
    val cpuInterestingProcesses: Set<String>
    val cpuProcessReportingThreshold: Int
    val cpuProcessLimitTopN: Int
    val alwaysCreateCpuProcessMetrics: Boolean
    val enableStatsdCollection: Boolean
    val extraStatsDAtoms: List<Int>
}

interface LogcatSettings {
    val dataSourceEnabled: Boolean
    val collectionInterval: Duration
    val commandTimeout: Duration
    val filterSpecs: List<LogcatFilterSpec>
    val kernelOopsDataSourceEnabled: Boolean
    val kernelOopsRateLimitingSettings: RateLimitingSettings
    val storeUnsampled: Boolean
    val collectionMode: LogcatCollectionMode
    val continuousLogDumpThresholdBytes: Int
    val continuousLogDumpThresholdTime: Duration
    val continuousLogDumpWrappingTimeout: Duration
    val logs2metricsConfig: JsonObject
}

interface FileUploadHoldingAreaSettings {
    val trailingMargin: Duration
    val maxStoredEventsOfInterest: Int
}

interface HttpApiSettings {
    val projectKey: String
    val filesBaseUrl: String
    val deviceBaseUrl: String
    val uploadNetworkConstraint: NetworkConstraint
    val uploadRequiresBatteryNotLow: Boolean
    val uploadRequiresCharging: Boolean
    val uploadCompressionEnabled: Boolean

    val uploadConstraints: Constraints
        get() = Constraints.Builder()
            .setRequiredNetworkType(uploadNetworkConstraint.networkType)
            .setRequiresBatteryNotLow(uploadRequiresBatteryNotLow)
            .setRequiresCharging(uploadRequiresCharging)
            .build()

    val connectTimeout: Duration
    val writeTimeout: Duration
    val readTimeout: Duration
    val callTimeout: Duration
    val zipCompressionLevel: Int
    val batchMarUploads: Boolean
    val batchedMarUploadPeriod: Duration
    val deviceConfigInterval: Duration
    val maxMarFileSizeBytes: Int
    val maxMarStorageBytes: Long
    val maxMarSampledStoredAge: Duration
    val maxMarUnsampledStoredAge: Duration
    val maxMarUnsampledStoredBytes: Long
}

interface NetworkUsageSettings {
    val dataSourceEnabled: Boolean
    val collectionReceiveThresholdKb: Long
    val collectionTransmitThresholdKb: Long
    val collectLegacyMetrics: Boolean
}

interface RebootEventsSettings {
    val dataSourceEnabled: Boolean
    val rateLimitingSettings: RateLimitingSettings
}

interface SignificantAppsSettings {
    val collectionEnabled: Boolean
    val packages: List<String>
}

interface SelinuxViolationSettings {
    val dataSourceEnabled: Boolean
    val rateLimitingSettings: RateLimitingSettings
}

interface CustomDataRecordingSettings {
    val maxSizeBytes: Long
    val rateLimitingSettings: RateLimitingSettings
}

interface DataScrubbingSettings {
    val rules: List<DataScrubbingRule>
}

interface PackageManagerSettings {
    val commandTimeout: Duration
}

interface StructuredLogSettings {
    val dataSourceEnabled: Boolean
    val rateLimitingSettings: RateLimitingSettings
    val dumpPeriod: Duration
    val numEventsBeforeDump: Long
    val maxMessageSizeBytes: Long
    val minStorageThresholdBytes: Long
    val metricsReportEnabled: Boolean
    val highResMetricsEnabled: Boolean
}

interface OtaSettings {
    val updateCheckInterval: Duration
    val downloadNetworkConstraint: NetworkType
}

interface StorageSettings {
    val appsSizeDataSourceEnabled: Boolean
    val maxClientServerFileTransferStorageBytes: Long
    val maxClientServerFileTransferStorageAge: Duration
    val usageReporterTempMaxStorageBytes: Long
    val usageReporterTempMaxStorageAge: Duration
    val bortTempMaxStorageBytes: Long
    val bortTempMaxStorageAge: Duration
}

interface FleetSamplingSettings {
    /** Is this aspect enabled for the project? (does not determine what the resolution should be) */
    val loggingActive: Boolean

    /** Is this aspect enabled for the project? (does not determine what the resolution should be) */
    val debuggingActive: Boolean

    /** Is this aspect enabled for the project? (does not determine what the resolution should be) */
    val monitoringActive: Boolean
}

interface ChroniclerSettings {
    val marEnabled: Boolean
}

interface SettingsProvider {
    val minLogcatLevel: LogLevel
    val minStructuredLogLevel: LogLevel
    val isRuntimeEnableRequired: Boolean

    val httpApiSettings: HttpApiSettings
    val sdkVersionInfo: SdkVersionInfo
    val deviceInfoSettings: DeviceInfoSettings
    val bugReportSettings: BugReportSettings
    val dropBoxSettings: DropBoxSettings // gitleaks:allow
    val metricsSettings: MetricsSettings
    val batteryStatsSettings: BatteryStatsSettings
    val locationSettings: LocationSettings
    val logcatSettings: LogcatSettings
    val fileUploadHoldingAreaSettings: FileUploadHoldingAreaSettings
    val networkUsageSettings: NetworkUsageSettings
    val rebootEventsSettings: RebootEventsSettings
    val significantAppsSettings: SignificantAppsSettings
    val selinuxViolationSettings: SelinuxViolationSettings
    val customDataRecordingSettings: CustomDataRecordingSettings
    val dataScrubbingSettings: DataScrubbingSettings
    val packageManagerSettings: PackageManagerSettings
    val structuredLogSettings: StructuredLogSettings
    val otaSettings: OtaSettings
    val storageSettings: StorageSettings
    val fleetSamplingSettings: FleetSamplingSettings
    val chroniclerSettings: ChroniclerSettings
    val dbSynchronousMode: DbSynchronousMode

    fun invalidate()
}

fun SettingsProvider.selectSettingsToMap(): Map<String, Any> = mapOf(
    "Settings" to mapOf(
        "minLogcatLevel" to minLogcatLevel,
        "minStructuredLogLevel" to minStructuredLogLevel,
        "isRuntimeEnableRequired" to isRuntimeEnableRequired,
        "dbSynchronousMode" to dbSynchronousMode,
    ),
    "Http Api Settings" to mapOf(
        "deviceBaseUrl" to httpApiSettings.deviceBaseUrl,
        "filesBaseUrl" to httpApiSettings.filesBaseUrl,
        "uploadNetworkConstraint" to httpApiSettings.uploadNetworkConstraint,
        "uploadRequiresBatteryNotLow" to httpApiSettings.uploadRequiresBatteryNotLow,
        "uploadRequiresCharging" to httpApiSettings.uploadRequiresCharging,
        "connectTimeout" to httpApiSettings.connectTimeout,
        "writeTimeout" to httpApiSettings.writeTimeout,
        "readTimeout" to httpApiSettings.readTimeout,
        "callTimeout" to httpApiSettings.callTimeout,
    ),
    "Device Info Settings" to mapOf(
        "androidBuildVersionKey" to deviceInfoSettings.androidBuildVersionKey,
        "androidHardwareVersionKey" to deviceInfoSettings.androidHardwareVersionKey,
        "androidSerialNumberKey" to deviceInfoSettings.androidSerialNumberKey,
    ),
    "Bug Report Settings" to mapOf(
        "dataSourceEnabled" to bugReportSettings.dataSourceEnabled,
        "requestInterval" to bugReportSettings.requestInterval,
        "defaultOptions" to bugReportSettings.defaultOptions,
        "maxStorageBytes" to bugReportSettings.maxStorageBytes,
        "maxStoredAge" to bugReportSettings.maxStoredAge,
        "maxUploadAttempts" to bugReportSettings.maxUploadAttempts,
        "firstBugReportDelayAfterBoot" to bugReportSettings.firstBugReportDelayAfterBoot,
    ),
    "DropBox Settings" to mapOf(
        "dataSourceEnabled" to dropBoxSettings.dataSourceEnabled,
    ),
    "Metrics Settings" to mapOf(
        "dataSourceEnabled" to metricsSettings.dataSourceEnabled,
        "collectionInterval" to metricsSettings.collectionInterval,
        "thermalMetricsEnabled" to metricsSettings.thermalMetricsEnabled,
        "thermalCollectStatus" to metricsSettings.thermalCollectStatus,
        "sysfsThermalEnabled" to metricsSettings.sysfsThermalEnabled,
        "sysfsThermalAllowlist" to metricsSettings.sysfsThermalAllowlist,
    ),
    "BatteryStats Settings" to mapOf(
        "dataSourceEnabled" to batteryStatsSettings.dataSourceEnabled,
    ),
    "Selinux Violation Settings" to mapOf(
        "dataSourceEnabled" to selinuxViolationSettings.dataSourceEnabled,
    ),
    "Custom Data Recording Settings" to mapOf(
        "maxSizeBytes" to customDataRecordingSettings.maxSizeBytes,
    ),
    "Chronicler Settings" to mapOf(
        "marEnabled" to chroniclerSettings.marEnabled,
    ),
)

fun SettingsProvider.asLoggerSettings(): LoggerSettings = LoggerSettings(
    minLogcatLevel = minLogcatLevel,
    minStructuredLevel = minStructuredLogLevel,
)

typealias ConfigValue<T> = () -> T
