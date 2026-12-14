package com.memfault.bort

import java.util.regex.Pattern

// [persist.sys.timezone]: [GMT]
// See https://cs.android.com/android/platform/superproject/+/master:system/core/toolbox/getprop.cpp;l=69;drc=76858a06d094dde07f1588a5e74d12f4c5c54de8
private val SYSTEM_PROPERTY_REGEX = Pattern.compile("""^\[(\S+)]: \[(.*)]$""")

/**
 * Reuses a single Matcher for all lines: on Android each new Matcher allocates native (ICU) memory that is only freed
 * when it is garbage collected, so [Regex.matchEntire] per line churns through a lot of native heap.
 */
fun parseGetpropOutput(o: String): Map<String, String> {
    val matcher = SYSTEM_PROPERTY_REGEX.matcher("")
    return o.split("\n")
        .mapNotNull { line ->
            if (!matcher.reset(line).matches()) return@mapNotNull null
            val key = matcher.group(1) ?: return@mapNotNull null
            val value = matcher.group(2) ?: return@mapNotNull null
            key to value
        }
        .toMap()
}
