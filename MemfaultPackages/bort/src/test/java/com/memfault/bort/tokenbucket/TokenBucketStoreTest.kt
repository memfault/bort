package com.memfault.bort.tokenbucket

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import com.memfault.bort.DevMode
import com.memfault.bort.DevModeDisabled
import com.memfault.bort.time.BoxedDuration
import io.mockk.Called
import io.mockk.spyk
import io.mockk.verify
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

data class MockTokenBucketStorage(
    var map: StoredTokenBucketMap,
) : TokenBucketStorage {
    override fun readMap(): StoredTokenBucketMap = map

    override fun writeMap(map: StoredTokenBucketMap) {
        this.map = map
    }
}

class TokenBucketStoreTest {
    val key = "x"
    val capacity = 4
    val period = 1.milliseconds

    lateinit var tokenBucketFactory: TokenBucketFactory
    lateinit var mockElapsedRealtime: MockElapsedRealtime

    @Before
    fun setUp() {
        mockElapsedRealtime = MockElapsedRealtime()
        tokenBucketFactory = MockTokenBucketFactory(
            defaultCapacity = capacity,
            defaultPeriod = period,
            mockElapsedRealtime = mockElapsedRealtime,
        )
    }

    @Test
    fun editNoChange() {
        val storageProvider = spyk(MockTokenBucketStorage(map = StoredTokenBucketMap()))
        val blockResult = 1234
        assertThat(blockResult).isEqualTo(
            RealTokenBucketStore(
                storage = storageProvider,
                getMaxBuckets = { 1 },
                getTokenBucketFactory = { tokenBucketFactory },
                devMode = DevModeDisabled,
            ).edit {
                // not making any changes to the map here
                blockResult
            },
        )
        verify(exactly = 0) { storageProvider.writeMap(any()) }
    }

    @Test
    fun edit() {
        val storage = spyk(
            MockTokenBucketStorage(
                map = StoredTokenBucketMap(
                    mapOf(
                        key to StoredTokenBucket(
                            count = 3,
                            capacity = capacity,
                            period = BoxedDuration(period),
                            periodStartElapsedRealtime = BoxedDuration(mockElapsedRealtime.now),
                        ),
                    ),
                ),
            ),
        )

        val blockResult = 1234
        assertThat(blockResult).isEqualTo(
            RealTokenBucketStore(
                storage = storage,
                getMaxBuckets = { 1 },
                getTokenBucketFactory = { tokenBucketFactory },
                devMode = DevModeDisabled,
            ).edit { map ->
                val bucket = map.upsertBucket(key = key, capacity = capacity, period = period)
                assertThat(bucket).isNotNull()
                bucket?.take(tag = "test") // decrements count
                blockResult
            },
        )

        verify(exactly = 1) {
            storage.writeMap(
                StoredTokenBucketMap(
                    mapOf(
                        key to StoredTokenBucket(
                            count = 2,
                            capacity = capacity,
                            period = BoxedDuration(period),
                            periodStartElapsedRealtime = BoxedDuration(mockElapsedRealtime.now),
                        ),
                    ),
                ),
            )
        }
    }

    @Test
    fun handleBoot() {
        val initialBucket = StoredTokenBucket(
            count = 3,
            capacity = capacity,
            period = BoxedDuration(period),
            periodStartElapsedRealtime = BoxedDuration(12345.milliseconds),
        )
        val storage = spyk(
            MockTokenBucketStorage(
                map = StoredTokenBucketMap(
                    mapOf(
                        key to initialBucket,
                    ),
                ),
            ),
        )

        RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = DevModeDisabled,
        ).handleLinuxReboot(previousUptime = 38842.milliseconds)

        verify(exactly = 1) {
            storage.writeMap(
                StoredTokenBucketMap(
                    mapOf(
                        key to initialBucket.copy(
                            periodStartElapsedRealtime = BoxedDuration((-206497).milliseconds),
                        ),
                    ),
                ),
            )
        }
    }

    @Test
    fun handleBoot_uptimeLessThanPreviousElapsedTimed() {
        val initialBucket = StoredTokenBucket(
            count = 3,
            capacity = capacity,
            period = BoxedDuration(period),
            periodStartElapsedRealtime = BoxedDuration(38842.milliseconds),
        )
        val storage = spyk(
            MockTokenBucketStorage(
                map = StoredTokenBucketMap(
                    mapOf(
                        key to initialBucket,
                    ),
                ),
            ),
        )

        RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = DevModeDisabled,
        ).handleLinuxReboot(previousUptime = 12345.milliseconds)

        verify(exactly = 1) {
            storage.writeMap(
                StoredTokenBucketMap(
                    mapOf(
                        key to initialBucket.copy(
                            periodStartElapsedRealtime = BoxedDuration((-3).minutes),
                        ),
                    ),
                ),
            )
        }
    }

    @Test
    fun readCache() {
        val storageProvider = spyk(MockTokenBucketStorage(map = StoredTokenBucketMap()))
        val store = RealTokenBucketStore(
            storage = storageProvider,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = DevModeDisabled,
        )
        store.edit { }
        store.edit { }
        // Only read once from store:
        verify(exactly = 1) { storageProvider.readMap() }
    }

    @Test
    fun reset() {
        val storage = MockTokenBucketStorage(
            map = StoredTokenBucketMap(
                mapOf(
                    key to StoredTokenBucket(
                        count = 0,
                        capacity = capacity,
                        period = BoxedDuration(period),
                        periodStartElapsedRealtime = BoxedDuration(mockElapsedRealtime.now),
                    ),
                ),
            ),
        )
        val store = RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = DevModeDisabled,
        )
        assertThat(store.edit { it.isFull }).isTrue()
        assertThat(store.edit { it.upsertBucket(key)?.take(tag = "test") }).isNotNull().isFalse()
        store.reset()
        assertThat(storage.map).isEqualTo(StoredTokenBucketMap())
        assertThat(store.edit { it.isFull }).isFalse()
        assertThat(store.edit { it.upsertBucket(key)?.take(tag = "test") }).isNotNull().isTrue()
    }

    private fun storeWithToken(storage: TokenBucketStorage, maxBuckets: Int = 1): TokenBucketStore =
        RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { maxBuckets },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = DevModeDisabled,
        )

    private fun storedToken(count: Int) = StoredTokenBucketMap(
        mapOf(
            key to StoredTokenBucket(
                count = count,
                capacity = capacity,
                period = BoxedDuration(period),
                periodStartElapsedRealtime = BoxedDuration(mockElapsedRealtime.now),
            ),
        ),
    )

    @Test
    fun canTakeSimpleDoesNotChangeTheStore() {
        val stored = storedToken(count = 1)
        val storage = spyk(MockTokenBucketStorage(map = stored))
        val store = storeWithToken(storage)

        assertThat(store.canTakeSimple(key = key)).isTrue()
        assertThat(store.canTakeSimple(key = key, n = 2)).isFalse()

        mockElapsedRealtime.now += period
        assertThat(store.canTakeSimple(key = key, n = 2)).isTrue()

        verify(exactly = 0) { storage.writeMap(any()) }
        assertThat(storage.map).isEqualTo(stored)
        assertThat(store.takeSimple(key = key, n = 2, tag = "test")).isTrue()
    }

    @Test
    fun canTakeSimpleMatchesTakeSimple() {
        val store = storeWithToken(MockTokenBucketStorage(map = storedToken(count = 1)))

        assertThat(store.canTakeSimple(key = key)).isTrue()
        assertThat(store.takeSimple(key = key, tag = "test")).isTrue()
        assertThat(store.canTakeSimple(key = key)).isFalse()
        assertThat(store.takeSimple(key = key, tag = "test")).isFalse()
    }

    @Test
    fun canTakeSimpleForNewBucket() {
        val storage = spyk(MockTokenBucketStorage(map = StoredTokenBucketMap()))

        assertThat(storeWithToken(storage).canTakeSimple(key = key, n = capacity)).isTrue()
        assertThat(storeWithToken(storage).canTakeSimple(key = key, n = capacity + 1)).isFalse()
        assertThat(storeWithToken(storage, maxBuckets = 0).canTakeSimple(key = key)).isFalse()
        verify(exactly = 0) { storage.writeMap(any()) }
    }

    @Test
    fun canTakeSimpleInDevMode() {
        val storage = spyk(MockTokenBucketStorage(map = storedToken(count = 0)))
        val store: TokenBucketStore = RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = object : DevMode {
                override fun isEnabled(): Boolean = true
                override fun updateMetric() = Unit
            },
        )

        assertThat(store.canTakeSimple(key = key)).isTrue()
        verify { storage wasNot Called }
    }

    @Test
    fun devModeBypassesRateLimiting() {
        val map = spyk(
            StoredTokenBucketMap(
                mapOf(
                    key to StoredTokenBucket(
                        count = 1,
                        capacity = 0,
                        period = BoxedDuration(period),
                        periodStartElapsedRealtime = BoxedDuration(mockElapsedRealtime.now),
                    ),
                ),
            ),
        )
        val storage = spyk(MockTokenBucketStorage(map = map))
        val devMode = object : DevMode {
            override fun isEnabled(): Boolean = true
            override fun updateMetric() = Unit
        }
        val store: TokenBucketStore = RealTokenBucketStore(
            storage = storage,
            getMaxBuckets = { 1 },
            getTokenBucketFactory = { tokenBucketFactory },
            devMode = devMode,
        )
        assertThat(store.takeSimple(key = key, tag = "tag")).isTrue()
        verify { map wasNot Called }
        verify { storage wasNot Called }
    }
}
