package com.memfault.bort.android

import assertk.assertThat
import assertk.assertions.each
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.startsWith
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class CpuDispatcherTest {
    @Test
    fun threadCountIsHalfOfCoresBetweenOneAndTwo() {
        assertThat(cpuThreadCount(cores = 1)).isEqualTo(1)
        assertThat(cpuThreadCount(cores = 2)).isEqualTo(1)
        assertThat(cpuThreadCount(cores = 3)).isEqualTo(1)
        assertThat(cpuThreadCount(cores = 4)).isEqualTo(2)
        assertThat(cpuThreadCount(cores = 8)).isEqualTo(2)
    }

    @Test
    fun neverRunsMoreTasksThanThreads() {
        val prioritySetCount = AtomicInteger()
        val threadFactory = BackgroundPriorityThreadFactory("bort-cpu") { prioritySetCount.incrementAndGet() }
        val running = AtomicInteger()
        val maxRunning = AtomicInteger()
        val threadNames = Collections.synchronizedSet(mutableSetOf<String>())

        createCpuDispatcher(threads = 2, threadFactory = threadFactory).use { dispatcher ->
            runBlocking {
                repeat(8) {
                    launch(dispatcher) {
                        val now = running.incrementAndGet()
                        maxRunning.accumulateAndGet(now, ::maxOf)
                        // Coroutine debug mode appends " @coroutine#N" to the thread name.
                        threadNames.add(Thread.currentThread().name.substringBefore(" @"))
                        Thread.sleep(50)
                        running.decrementAndGet()
                    }
                }
            }
        }

        assertThat(maxRunning.get()).isLessThanOrEqualTo(2)
        assertThat(threadNames.size).isLessThanOrEqualTo(2)
        assertThat(threadNames.toList()).each { it.startsWith("bort-cpu-") }
        assertThat(prioritySetCount.get()).isEqualTo(threadNames.size)
    }
}
