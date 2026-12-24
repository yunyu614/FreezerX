package dev.freezerx.common.log

import kotlinx.serialization.Serializable
import java.util.ArrayDeque

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

/** One log line. Serialized when the system side pushes logs to the UI. */
@Serializable
data class LogRecord(
    val time: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
)

/** The engine and hook layers log through this; the sink is chosen by the host process. */
interface ModuleLogger {
    fun log(level: LogLevel, tag: String, message: String, error: Throwable? = null)

    fun debug(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun info(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun warn(tag: String, message: String, error: Throwable? = null) = log(LogLevel.WARN, tag, message, error)
    fun error(tag: String, message: String, error: Throwable? = null) = log(LogLevel.ERROR, tag, message, error)
}

/**
 * Keeps the most recent records in memory and forwards each one to a sink.
 *
 * Every method is synchronized because records arrive from the engine thread and are read by
 * the IPC thread. The sink is invoked outside the lock so a slow sink cannot block the engine.
 */
class RingLog(
    private val capacity: Int = 400,
    @Volatile var minLevel: LogLevel = LogLevel.INFO,
    private val sink: (LogRecord) -> Unit = {},
) : ModuleLogger {

    private val records = ArrayDeque<LogRecord>()
    private var sequence = 0L

    override fun log(level: LogLevel, tag: String, message: String, error: Throwable?) {
        if (level.ordinal < minLevel.ordinal) return
        val record = LogRecord(System.currentTimeMillis(), level, tag, message)
        synchronized(this) {
            if (records.size >= capacity) records.removeFirst()
            records.addLast(record)
            sequence++
        }
        sink(record)
    }

    /** The current sequence number; the UI passes it back to fetch only newer records. */
    @Synchronized
    fun sequence(): Long = sequence

    /** Records appended after [afterSequence], oldest first, up to [limit]. */
    @Synchronized
    fun since(afterSequence: Long, limit: Int = 200): List<LogRecord> {
        val start = (afterSequence - (sequence - records.size)).toInt().coerceAtLeast(0)
        if (start >= records.size) return emptyList()
        return records.drop(start).take(limit)
    }

    @Synchronized
    fun clear() = records.clear()
}
