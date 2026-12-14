package com.memfault.bort.reporting

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.util.Log
import com.memfault.bort.reporting.NumericAgg.COUNT
import com.memfault.bort.reporting.NumericAgg.LATEST_VALUE
import com.memfault.bort.reporting.NumericAgg.MAX
import com.memfault.bort.reporting.NumericAgg.MEAN
import com.memfault.bort.reporting.NumericAgg.MIN
import com.memfault.bort.reporting.NumericAgg.SUM
import com.memfault.bort.reporting.StateAgg.TIME_PER_HOUR
import com.memfault.bort.reporting.StateAgg.TIME_TOTALS
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

class TestReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            "com.memfault.intent.action.LOG_METRIC" -> {
                val numericAggs = listOf(COUNT, NumericAgg.LATEST_VALUE, MAX, MEAN, MIN, SUM)
                val stateAggs = listOf(TIME_TOTALS, TIME_PER_HOUR, StateAgg.LATEST_VALUE)

                Reporting.report()
                    .counter("reporting-maven-kotlin-counter")
                    .increment()
                Reporting.report()
                    .sync()
                    .record(true)
                Reporting.report()
                    .successOrFailure("reporting-maven-kotlin-sf")
                    .record(false)

                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist", numericAggs)
                    .record(100)

                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist1.min", listOf(LATEST_VALUE))
                    .record(1500)
                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist1.mean", listOf(LATEST_VALUE))
                    .record(2024)
                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist1.max", listOf(LATEST_VALUE))
                    .record(5000)

                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist2.min", listOf(MIN))
                    .record(19)
                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist2.mean", listOf(MEAN))
                    .record(24)
                Reporting.report()
                    .distribution("reporting-maven-kotlin-dist2.max", listOf(MAX))
                    .record(30)

                Reporting.report()
                    .stringStateTracker("reporting-maven-kotlin-sst", stateAggs)
                    .state("stated")
                Reporting.report()
                    .boolStateTracker("reporting-maven-kotlin-bst", stateAggs)
                    .state(false)
                Reporting.report()
                    .stringProperty("reporting-maven-kotlin-sp")
                    .update("record")
                Reporting.report()
                    .numberProperty("reporting-maven-kotlin-np")
                    .update(200L)
                Reporting.report()
                    .event("reporting-maven-kotlin-event", countInReport = true)
                    .add("evented")

                @Suppress("DEPRECATION")
                Reporting.startSession("reporting-maven-kotlin-session")
                val sessionDistribution = Reporting.session("reporting-maven-kotlin-session")
                    .distribution("reporting-maven-kotlin-session-dist", aggregations = listOf(MIN))
                sessionDistribution.record(10)
                sessionDistribution.record(20)
                @Suppress("DEPRECATION")
                Reporting.finishSession("reporting-maven-kotlin-session")
            }
            "com.memfault.intent.action.ADD_CDR" -> addCustomDataRecording(context, intent)
        }
    }

    private fun addCustomDataRecording(
        context: Context,
        intent: Intent,
    ) {
        val sizeBytes = intent.getIntExtra("size_bytes", 1024)
        val reason = intent.getStringExtra("reason") ?: "reporting-maven-kotlin-cdr"
        val usePipe = intent.getBooleanExtra("use_pipe", false)
        val content = cdrContent(sizeBytes)
        val mimeTypes = listOf("text/plain")

        val pendingResult = goAsync()
        val result: CompletableFuture<CustomDataRecordingResult>
        var pipe: Array<ParcelFileDescriptor>? = null
        var file: File? = null
        if (usePipe) {
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe().also { pipe = it }
            thread {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(content) }
                } catch (e: IOException) {
                    // Bort stops reading when the recording is rejected.
                    Log.w(TAG, "CDR pipe closed early", e)
                }
            }
            result = Reporting.addCustomDataRecording(readEnd, "$reason.txt", reason, mimeTypes)
        } else {
            file = File(context.filesDir, "$reason.txt").apply { writeBytes(content) }
            result = Reporting.addCustomDataRecording(file, reason, mimeTypes, durationMs = 1000)
        }
        result.whenComplete { value, error ->
            Log.i(TAG, "CDR result=${value ?: error} reason=$reason")
            pipe?.get(0)?.close()
            file?.delete()
            pendingResult.finish()
        }
    }

    private companion object {
        private const val TAG = "ReportingMavenKotlin"

        fun cdrContent(sizeBytes: Int): ByteArray = ByteArray(sizeBytes) { ('a' + it % 26).code.toByte() }
    }
}
