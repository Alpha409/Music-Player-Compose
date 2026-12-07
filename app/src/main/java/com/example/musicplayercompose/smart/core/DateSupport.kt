package com.example.musicplayercompose.smart.core

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Date helpers that work on API 24 (java.time needs API 26 without desugaring). */
object DateSupport {
    private const val DAY_MS = 86_400_000L

    fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)

    /** Days since 1970-01-01 in the device's time zone; changes at local midnight. */
    fun epochDay(nowMs: Long = System.currentTimeMillis()): Long =
        (nowMs + TimeZone.getDefault().getOffset(nowMs)) / DAY_MS

    /** ISO date (yyyy-MM-dd) [days] ago; ISO dates compare correctly as strings. */
    fun isoDateDaysAgo(days: Long, nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(nowMs - days * DAY_MS)
}
