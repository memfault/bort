package com.memfault.bort.android

import android.os.Process
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_CPU_THREADS = 2
private const val CORES_PER_CPU_THREAD = 2
private const val IDLE_THREAD_TIMEOUT_SECONDS = 60L

/**
 * Half of the cores, between 1 and [MAX_CPU_THREADS], so Bort never occupies all of a small device.
 */
internal fun cpuThreadCount(cores: Int = Runtime.getRuntime().availableProcessors()): Int =
    (cores / CORES_PER_CPU_THREAD).coerceIn(1, MAX_CPU_THREADS)

/**
 * Creates threads that run at [Process.THREAD_PRIORITY_BACKGROUND], so that Bort's CPU-bound work yields to Bort's
 * other threads. The priority only applies within Bort's cgroup, it does not make Bort yield CPU to foreground apps.
 */
internal class BackgroundPriorityThreadFactory(
    private val namePrefix: String,
    private val setPriority: () -> Unit = { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) },
) : ThreadFactory {
    private val count = AtomicInteger()

    override fun newThread(runnable: Runnable): Thread =
        Thread(
            {
                setPriority()
                runnable.run()
            },
            "$namePrefix-${count.incrementAndGet()}",
        ).apply { isDaemon = true }
}

internal fun createCpuDispatcher(
    threads: Int = cpuThreadCount(),
    threadFactory: ThreadFactory = BackgroundPriorityThreadFactory("bort-cpu"),
): ExecutorCoroutineDispatcher =
    ThreadPoolExecutor(
        threads,
        threads,
        IDLE_THREAD_TIMEOUT_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        threadFactory,
    ).apply { allowCoreThreadTimeOut(true) }
        .asCoroutineDispatcher()
