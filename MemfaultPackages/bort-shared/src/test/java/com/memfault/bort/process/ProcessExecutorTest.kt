package com.memfault.bort.process

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ProcessExecutorTest {
    private val executor = ProcessExecutor(ioDispatcher = Dispatchers.IO, basicCommandTimeout = 5_000)

    @Test
    fun returnsOutput() = runBlocking {
        val output = executor.execute(listOf("echo", "hello"), timeout = 5.seconds) {
            it.bufferedReader().readText()
        }
        assertThat(output).isEqualTo("hello\n")
    }

    @Test
    fun killsProcessBlockingReadAfterTimeout() = runBlocking {
        val output = executor.execute(listOf("sleep", "30"), timeout = 100.milliseconds) {
            it.bufferedReader().readText()
        }
        assertThat(output).isNull()
    }
}
