package com.memfault.bort.process

import com.memfault.bort.BasicCommandTimeout
import com.memfault.bort.IO
import com.memfault.bort.shared.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

class ProcessExecutor
@Inject constructor(
    @IO private val ioDispatcher: CoroutineContext,
    @BasicCommandTimeout private val basicCommandTimeout: Long,
) {
    /**
     * @param timeout if set, kill the process if it hasn't exited and closed its output by then. Without a timeout, a
     * process that never closes its output blocks [handleLines] with no limit.
     */
    suspend fun <T> execute(
        command: List<String>,
        timeout: Duration? = null,
        handleLines: suspend (InputStream) -> T,
    ): T? = withContext(ioDispatcher) {
        Logger.d("ProcessExecutor: executing $command")
        val process = runCatching {
            ProcessBuilder(command).start()
        }.getOrNull() ?: return@withContext null

        val timedOut = AtomicBoolean(false)
        val watchdog = timeout?.let {
            launch {
                delay(it)
                Logger.w("ProcessExecutor: $command timed out after $it")
                timedOut.set(true)
                process.destroy()
            }
        }

        try {
            val output = process.inputStream.use {
                handleLines(it)
            }

            withTimeoutOrNull(basicCommandTimeout) {
                runInterruptible {
                    val exitCode = process.waitFor()
                    Logger.d("ProcessExecutor: $command exit code $exitCode")
                    if (exitCode != 0) return@runInterruptible null
                    output
                }
            }
        } catch (e: CancellationException) {
            Logger.d("ProcessExecutor", e)
            process.destroy()
            null
        } catch (e: IOException) {
            // Reading fails if the watchdog killed the process.
            if (!timedOut.get()) throw e
            null
        } finally {
            watchdog?.cancel()
        }
    }
}
