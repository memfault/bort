package com.memfault.bort

import android.app.Application
import com.memfault.bort.settings.DeviceInfoSettings
import com.memfault.bort.shared.Logger
import com.squareup.anvil.annotations.ContributesBinding
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

interface DeviceInfoProvider {
    suspend fun getDeviceInfo(): DeviceInfo
}

@ContributesBinding(SingletonComponent::class)
@Singleton
class RealDeviceInfoProvider @Inject constructor(
    private val deviceInfoSettings: DeviceInfoSettings,
    private val dumpsterClient: DumpsterClient,
    private val application: Application,
    private val overrideSerial: OverrideSerial,
) : DeviceInfoProvider {
    private var deviceInfo: DeviceInfo? = null
    private var lastSettings = deviceInfoSettings.asParams(overrideSerial)
    private val mutex = Mutex()

    override suspend fun getDeviceInfo(): DeviceInfo = mutex.withLock {
        val newSettings = deviceInfoSettings.asParams(overrideSerial)
        if (lastSettings != newSettings) {
            Logger.d("Invalidating deviceInfo")
            lastSettings = newSettings
            deviceInfo = null
        }
        deviceInfo ?: run {
            val props = getpropWithRetries()
            DeviceInfo.fromSettingsAndSystemProperties(
                settings = lastSettings,
                props = props ?: emptyMap(),
                context = application,
            ).also {
                // Don't cache the fallback: the next call reads the system properties again.
                if (props != null) deviceInfo = it
            }
        }
    }

    private suspend fun getpropWithRetries(): Map<String, String>? {
        repeat(GETPROP_ATTEMPTS) { attempt ->
            dumpsterClient.getprop()?.let { return it }
            Logger.w("Failed to read system properties for device info (attempt ${attempt + 1}/$GETPROP_ATTEMPTS)")
            if (attempt < GETPROP_ATTEMPTS - 1) delay(GETPROP_RETRY_DELAY)
        }
        return null
    }

    companion object {
        private const val GETPROP_ATTEMPTS = 6
        private val GETPROP_RETRY_DELAY = 5.seconds
    }
}

private fun DeviceInfoSettings.asParams(overrideSerial: OverrideSerial) = DeviceInfoParams(
    androidBuildFormat = androidBuildFormat,
    androidBuildVersionKey = androidBuildVersionKey,
    androidHardwareVersionKey = androidHardwareVersionKey,
    androidSerialNumberKey = androidSerialNumberKey,
    overriddenSerialNumber = overrideSerial.overriddenSerial,
)
