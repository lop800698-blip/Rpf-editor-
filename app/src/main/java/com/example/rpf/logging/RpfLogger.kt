package com.example.rpf.logging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val label: String) {
    DEBUG("DBG"),
    INFO("INF"),
    WARNING("WRN"),
    ERROR("ERR")
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val detail: String? = null
) {
    fun formattedLine(): String {
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val ts = formatter.format(Date(timestampMs))
        val suffix = if (detail.isNullOrBlank()) "" else " | $detail"
        return "[$ts] [${level.label}] [$tag] $message$suffix"
    }
}

/**
 * Thread-safe bounded ring-buffer logger for all RPF parsing, extraction, editing, and rebuild ops.
 */
object RpfLogger {
    private const val MAX_ENTRIES = 600
    private val lock = Any()
    private var nextId = 1L

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun debug(tag: String, message: String, detail: String? = null) =
        record(LogLevel.DEBUG, tag, message, detail)

    fun info(tag: String, message: String, detail: String? = null) =
        record(LogLevel.INFO, tag, message, detail)

    fun warn(tag: String, message: String, detail: String? = null) =
        record(LogLevel.WARNING, tag, message, detail)

    fun error(tag: String, message: String, throwable: Throwable? = null) =
        record(LogLevel.ERROR, tag, message, throwable?.message ?: throwable?.javaClass?.simpleName)

    private fun record(level: LogLevel, tag: String, message: String, detail: String?) {
        synchronized(lock) {
            val entry = LogEntry(
                id = nextId++,
                timestampMs = System.currentTimeMillis(),
                level = level,
                tag = tag,
                message = message,
                detail = detail
            )
            val updated = _entries.value + entry
            _entries.value = if (updated.size > MAX_ENTRIES) {
                updated.takeLast(MAX_ENTRIES)
            } else {
                updated
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
        }
    }

    fun exportText(): String {
        val snapshot = _entries.value
        val sb = StringBuilder()
        sb.appendLine("=== GTA V Universal RPF Editor — Diagnostic Log ===")
        sb.appendLine("Entries: ${snapshot.size}")
        sb.appendLine()
        for (entry in snapshot) {
            sb.appendLine(entry.formattedLine())
        }
        return sb.toString()
    }
}
