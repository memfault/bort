package com.memfault.bort.customdatarecording

import android.app.Application
import com.memfault.bort.DevMode
import com.memfault.bort.metrics.BuiltinMetricsStore
import com.memfault.bort.settings.SettingsProvider
import com.memfault.bort.tokenbucket.CustomDataRecordings
import com.memfault.bort.tokenbucket.RealTokenBucketFactory
import com.memfault.bort.tokenbucket.RealTokenBucketStorage
import com.memfault.bort.tokenbucket.RealTokenBucketStore
import com.memfault.bort.tokenbucket.TokenBucketStore
import com.squareup.anvil.annotations.ContributesBinding
import com.squareup.anvil.annotations.ContributesMultibinding
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@CustomDataRecordings
@ContributesMultibinding(
    scope = SingletonComponent::class,
    boundType = TokenBucketStore::class,
    ignoreQualifier = true,
)
@ContributesBinding(
    scope = SingletonComponent::class,
    boundType = TokenBucketStore::class,
)
class CustomDataRecordingTokenBucketStore
@Inject constructor(
    application: Application,
    settingsProvider: SettingsProvider,
    metrics: BuiltinMetricsStore,
    devMode: DevMode,
) : TokenBucketStore by RealTokenBucketStore(
    storage = RealTokenBucketStorage.createFor(application, "custom_data_recordings"),
    getMaxBuckets = {
        settingsProvider.customDataRecordingSettings.rateLimitingSettings.maxBuckets
    },
    getTokenBucketFactory = {
        RealTokenBucketFactory.from(settingsProvider.customDataRecordingSettings.rateLimitingSettings, metrics)
    },
    devMode = devMode,
)
