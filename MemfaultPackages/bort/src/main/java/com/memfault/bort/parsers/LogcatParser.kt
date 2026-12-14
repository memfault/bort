package com.memfault.bort.parsers

import android.annotation.SuppressLint
import android.os.SystemClock
import com.memfault.bort.shared.LogcatCommand
import com.memfault.bort.shared.LogcatFormat
import com.memfault.bort.shared.LogcatFormatModifier
import com.memfault.bort.shared.LogcatPriority
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField
import java.util.regex.Pattern

/**
 * After running logcat, Bort will need to pull out the timestamp of the last log line.
 * This timestamp + 1 nsec, will be used as the starting point for the next logcat invocation.
 */
data class LogcatLine(
    val logTime: Instant? = null,
    val uid: Int? = null,
    val lineUpToTag: String? = null,
    val message: String? = null,
    val buffer: String? = null,
    val tag: String? = null,
    val priority: LogcatPriority? = null,
    val separator: Boolean = false,
) {
    /**
     * This is not exact, it assumes that time did not change between collection and analysis
     */
    fun logTimeAsElapsedRealtime(): Long {
        val now = Instant.ofEpochMilli(System.currentTimeMillis())
        val elapsedNow = SystemClock.elapsedRealtime()

        if (logTime == null || !now.isAfter(logTime)) {
            return elapsedNow
        }

        val difference = now.toEpochMilli() - logTime.toEpochMilli()
        return elapsedNow - difference
    }
}

class LogcatParser(
    val lines: Flow<String>,
    val command: LogcatCommand,
    val uidDecoder: (String) -> Int = android.os.Process::getUidForName,
) {
    private var buffer: String? = null

    private val uidCache: MutableMap<String, Int?> = mutableMapOf()

    init {
        // The parsing assumes these formatting flags are used:
        check(
            command.format == LogcatFormat.THREADTIME &&
                command.formatModifiers.containsAll(
                    listOf(
                        LogcatFormatModifier.NSEC,
                        LogcatFormatModifier.UTC,
                        LogcatFormatModifier.YEAR,
                        LogcatFormatModifier.UID,
                    ),
                ),
        ) {
            "Unsupported logcat command: $command"
        }
    }

    private fun parseSeparator(line: String): LogcatLine {
        // logcat source code: https://cs.android.com/android/_/android/platform/system/logging/+/f45bd38d476ae2fafa34edc4445b9b6a346803f0:logcat/logcat.cpp;l=241-242;drc=f45bd38d476ae2fafa34edc4445b9b6a346803f0
        // Example separators:
        // --------- beginning of kernel
        // --------- switch to main
        return if (line.startsWith("-")) {
            buffer = line.substringAfterLast(" ", "").ifEmpty { buffer }
            LogcatLine(message = line, buffer = buffer, separator = true)
        } else {
            LogcatLine(message = line, buffer = buffer)
        }
    }

    fun parse(): Flow<LogcatLine> {
        // Android lint gets confused with desugaring, these libraries are available at runtime but we need to
        // suppress the warning.
        @SuppressLint("NewApi")
        val timeFormatter = DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
            .appendLiteral(' ')
            .appendOffset("+HHmm", "Z")
            .toFormatter()

        return flow {
            var pendingSeparator: LogcatLine? = null

            lines.collect { line ->
                val parsedLine = parseLine(line, timeFormatter)
                if (parsedLine.separator) {
                    pendingSeparator = parsedLine
                } else {
                    pendingSeparator?.let { emit(it) }
                    pendingSeparator = null
                    emit(parsedLine)
                }
            }

            pendingSeparator?.let { emit(it) }
        }
    }

    /**
     * Reused for every line: on Android each new Matcher allocates native (ICU) memory that is only freed when it is
     * garbage collected, so [Regex.matchEntire] per line churns through a lot of native heap.
     */
    private val lineMatcher = LINE_REGEX.matcher("")

    private fun parseLine(line: String, timeFormatter: DateTimeFormatter): LogcatLine =
        lineMatcher.reset(line).takeIf { it.matches() }?.let { result ->
            val time = result.group(TIME_GROUP)?.let { parseTime(it, timeFormatter) }

            val uid = result.group(UID_GROUP)?.let { parseUid(it) }
            // Note: named groups can't contain other named groups, that's why this one is not named:
            //  java.util.regex.PatternSyntaxException: named capturing group is missing trailing '>' near index 6
            val upToTag = result.group(UP_TO_TAG_GROUP)
            val msg = result.group(MSG_GROUP)
            val tag = result.group(TAG_GROUP)
            val priority = result.group(PRIORITY_GROUP)?.let { LogcatPriority.getByCliValue(it) }
            LogcatLine(
                logTime = time,
                uid = uid,
                lineUpToTag = upToTag,
                message = msg,
                buffer = buffer,
                tag = tag,
                priority = priority,
            )
        } ?: parseSeparator(line)

    /**
     * Consecutive lines almost always share the same second, so the epoch second of the last full parse is reused
     * when the "yyyy-MM-dd HH:mm:ss" prefix and the offset match it, and only the fraction is parsed.
     */
    private fun parseTime(text: String, timeFormatter: DateTimeFormatter): Instant? {
        val fractionEnd = text.indexOf(' ', startIndex = SECONDS_PREFIX_LENGTH)
        val cached = cachedTime
        if (cached != null &&
            fractionEnd > SECONDS_PREFIX_LENGTH + 1 &&
            text[SECONDS_PREFIX_LENGTH] == '.' &&
            text.regionMatches(0, cached.text, 0, SECONDS_PREFIX_LENGTH) &&
            text.length - fractionEnd == cached.text.length - cached.fractionEnd &&
            text.regionMatches(fractionEnd, cached.text, cached.fractionEnd, text.length - fractionEnd)
        ) {
            parseNanos(text, SECONDS_PREFIX_LENGTH + 1, fractionEnd)?.let { nanos ->
                return Instant.ofEpochSecond(cached.epochSecond, nanos)
            }
        }

        val instant = try {
            ZonedDateTime.parse(text, timeFormatter).toInstant()
        } catch (e: DateTimeParseException) {
            return null
        }
        if (fractionEnd > 0) {
            cachedTime = CachedTime(text = text, fractionEnd = fractionEnd, epochSecond = instant.epochSecond)
        }
        return instant
    }

    private fun parseNanos(text: String, start: Int, end: Int): Long? {
        val digits = end - start
        if (digits > NANO_DIGITS) return null
        var nanos = 0L
        for (i in start until end) {
            val digit = text[i] - '0'
            if (digit !in 0..9) return null
            nanos = nanos * 10 + digit
        }
        repeat(NANO_DIGITS - digits) { nanos *= 10 }
        return nanos
    }

    private class CachedTime(val text: String, val fractionEnd: Int, val epochSecond: Long)

    private var cachedTime: CachedTime? = null

    private fun parseUid(uid: String): Int? =
        uid.toIntOrNull() ?: uidCache.computeIfAbsent(uid) {
            uidDecoder(uid).let {
                if (it == -1) null else it
            }
        }
}

fun Flow<String>.toLogcatLines(command: LogcatCommand): Flow<LogcatLine> =
    LogcatParser(this, command).parse()

private val LINE_REGEX = Pattern.compile(
    """^(([0-9]+-[0-9]+-[0-9]+ [0-9]+:[0-9]+:[0-9]+\.[0-9]+ \+[0-9]+)""" +
        """\s+([a-zA-Z_\-0-9]+)""" +
        """\s+[^:]+\s+([EWIDVFS])\s+(.+?)?\s*:""" + // everything up to tag:
        """\s+)(.*)$""",
)

private const val SECONDS_PREFIX_LENGTH = "yyyy-MM-dd HH:mm:ss".length
private const val NANO_DIGITS = 9

private const val UP_TO_TAG_GROUP = 1
private const val TIME_GROUP = 2
private const val UID_GROUP = 3
private const val PRIORITY_GROUP = 4
private const val TAG_GROUP = 5
private const val MSG_GROUP = 6
