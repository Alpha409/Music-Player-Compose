package com.example.musicplayercompose.smart.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

val SmartJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

/** Identifies the app to APIs that ask for it (MusicBrainz requires a descriptive User-Agent). */
const val SMART_USER_AGENT = "MusicPlayerCompose/1.0 (Android; smart-music)"

/** Spaces out calls to APIs with published rate limits (MusicBrainz: 1/s, Deezer: 50 per 5 s). */
class RateLimiter(private val minIntervalMs: Long, private val clock: () -> Long = System::currentTimeMillis) {
    private val mutex = Mutex()
    private var last = 0L

    suspend fun <T> run(block: suspend () -> T): T {
        mutex.withLock {
            val wait = last + minIntervalMs - clock()
            if (wait > 0) delay(wait)
            last = clock()
        }
        return block()
    }
}

/** Internet Archive fields may be a string, a number or an array of strings depending on the item. */
fun JsonElement?.asStringList(): List<String> = when (this) {
    null, JsonNull -> emptyList()
    is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
    is JsonPrimitive -> listOfNotNull(contentOrNull?.trim()?.takeIf(String::isNotEmpty))
    else -> emptyList()
}

fun JsonElement?.asFirstString(): String? = asStringList().firstOrNull()

fun JsonElement?.asYear(): Int? = when (this) {
    is JsonPrimitive -> intOrNull ?: contentOrNull?.let(::parseYear)
    is JsonArray -> firstOrNull().asYear()
    else -> null
}

/** "2016", "2016-03-30", "2016-03-30T00:00:00Z" → 2016. */
fun parseYear(value: String?): Int? = value?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }

/** Durations come as "216.08" (seconds) or "3:36" / "1:02:03". */
fun parseDurationMs(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    value.toDoubleOrNull()?.let { return (it * 1000).toLong().takeIf { ms -> ms > 0 } }
    val parts = value.split(':').map { it.trim().toDoubleOrNull() ?: return null }
    val seconds = parts.fold(0.0) { acc, p -> acc * 60 + p }
    return (seconds * 1000).toLong().takeIf { it > 0 }
}

/** Deezer ranks are unbounded (top hits ~1,000,000). Log-scale them to the 0..100 popularity used elsewhere. */
fun rankToPopularity(rank: Int?): Int? {
    if (rank == null || rank <= 0) return null
    return (kotlin.math.log10(rank.toDouble() + 1) / 6.0 * 100).toInt().coerceIn(0, 100)
}
