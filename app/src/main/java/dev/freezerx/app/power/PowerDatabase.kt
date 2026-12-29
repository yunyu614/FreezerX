package dev.freezerx.app.power

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Single point-in-time power & battery measurement. */
data class PowerSample(
    val timestamp: Long,
    val level: Int,
    /** Positive when discharging, negative when charging (milliwatts). */
    val powerMw: Int,
    /** Milliamps (positive = discharging, negative = charging). */
    val currentMa: Int,
    val voltageMv: Int,
    /** Tenths of a degree Celsius (e.g. 325 = 32.5°C). */
    val tempDeciC: Int,
    val screenOn: Boolean,
    val charging: Boolean,
    val foregroundPackage: String?,
    val frozenCount: Int,
)

/** A contiguous time slice during which one app was in the foreground. */
data class AppUsageSlice(
    val startTs: Long,
    val endTs: Long,
    val packageName: String,
    val energyMwh: Double,
    val avgPowerMw: Int,
    val avgTempDeciC: Int,
)

/** Summary of one unplug-to-charge discharge cycle. */
data class ChargeCycleRecord(
    val id: Long,
    val startTs: Long,
    val endTs: Long,
    val startLevel: Int,
    val endLevel: Int,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val screenOnMwh: Double,
    val screenOffMwh: Double,
    val maxTempDeciC: Int,
) {
    val avgScreenOnW: Double
        get() = if (screenOnMs > 10_000) (screenOnMwh / (screenOnMs / 3_600_000.0)) / 1000.0 else 0.0
    val avgScreenOffW: Double
        get() = if (screenOffMs > 10_000) (screenOffMwh / (screenOffMs / 3_600_000.0)) / 1000.0 else 0.0
}

/** Aggregated power usage for one app over a selected window. */
data class AppPowerSummary(
    val packageName: String,
    val durationMs: Long,
    val energyMwh: Double,
    val avgPowerW: Double,
    val avgTempC: Double,
)

/**
 * Lightweight local SQLite store for real-time power curves, app foreground timelines, and
 * historical discharge cycles. Zero external dependencies.
 */
class PowerDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        runCatching { db.rawQuery("PRAGMA busy_timeout = 5000", null).close() }
    }

    fun runInTransaction(block: () -> Unit) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE samples (
                ts INTEGER PRIMARY KEY,
                level INTEGER NOT NULL,
                power_mw INTEGER NOT NULL,
                current_ma INTEGER NOT NULL,
                voltage_mv INTEGER NOT NULL,
                temp_dc INTEGER NOT NULL,
                screen_on INTEGER NOT NULL,
                charging INTEGER NOT NULL,
                fg_pkg TEXT,
                frozen_count INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE app_slices (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_ts INTEGER NOT NULL,
                end_ts INTEGER NOT NULL,
                pkg TEXT NOT NULL,
                energy_mwh REAL NOT NULL,
                avg_power_mw INTEGER NOT NULL,
                avg_temp_dc INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_slices_time ON app_slices(start_ts, end_ts)")
        db.execSQL(
            """
            CREATE TABLE cycles (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_ts INTEGER NOT NULL,
                end_ts INTEGER NOT NULL,
                start_level INTEGER NOT NULL,
                end_level INTEGER NOT NULL,
                screen_on_ms INTEGER NOT NULL,
                screen_off_ms INTEGER NOT NULL,
                screen_on_mwh REAL NOT NULL,
                screen_off_mwh REAL NOT NULL,
                max_temp_dc INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("DELETE FROM samples")
            db.execSQL("DELETE FROM cycles")
            db.execSQL("DELETE FROM app_slices")
        }
    }

    fun insertSample(s: PowerSample) {
        runCatching {
            val cv = ContentValues().apply {
                put("ts", s.timestamp)
                put("level", s.level)
                put("power_mw", s.powerMw)
                put("current_ma", s.currentMa)
                put("voltage_mv", s.voltageMv)
                put("temp_dc", s.tempDeciC)
                put("screen_on", if (s.screenOn) 1 else 0)
                put("charging", if (s.charging) 1 else 0)
                put("fg_pkg", s.foregroundPackage)
                put("frozen_count", s.frozenCount)
            }
            writableDatabase.insertWithOnConflict("samples", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun insertSlice(slice: AppUsageSlice) {
        runCatching {
            val cv = ContentValues().apply {
                put("start_ts", slice.startTs)
                put("end_ts", slice.endTs)
                put("pkg", slice.packageName)
                put("energy_mwh", slice.energyMwh)
                put("avg_power_mw", slice.avgPowerMw)
                put("avg_temp_dc", slice.avgTempDeciC)
            }
            writableDatabase.insert("app_slices", null, cv)
        }
    }

    fun saveCycle(c: ChargeCycleRecord): Long = runCatching {
        val cv = ContentValues().apply {
            put("start_ts", c.startTs)
            put("end_ts", c.endTs)
            put("start_level", c.startLevel)
            put("end_level", c.endLevel)
            put("screen_on_ms", c.screenOnMs)
            put("screen_off_ms", c.screenOffMs)
            put("screen_on_mwh", c.screenOnMwh)
            put("screen_off_mwh", c.screenOffMwh)
            put("max_temp_dc", c.maxTempDeciC)
        }
        if (c.id > 0) {
            writableDatabase.update("cycles", cv, "id = ?", arrayOf(c.id.toString()))
            c.id
        } else {
            writableDatabase.insert("cycles", null, cv)
        }
    }.getOrDefault(c.id)

    fun querySamples(fromTs: Long, toTs: Long = Long.MAX_VALUE, maxPoints: Int = 360): List<PowerSample> {
        val all = ArrayList<PowerSample>()
        readableDatabase.rawQuery(
            "SELECT ts, level, power_mw, current_ma, voltage_mv, temp_dc, screen_on, charging, fg_pkg, frozen_count " +
                "FROM samples WHERE ts >= ? AND ts <= ? ORDER BY ts ASC",
            arrayOf(fromTs.toString(), toTs.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                all += PowerSample(
                    timestamp = c.getLong(0),
                    level = c.getInt(1),
                    powerMw = c.getInt(2),
                    currentMa = c.getInt(3),
                    voltageMv = c.getInt(4),
                    tempDeciC = c.getInt(5),
                    screenOn = c.getInt(6) != 0,
                    charging = c.getInt(7) != 0,
                    foregroundPackage = c.getString(8),
                    frozenCount = c.getInt(9),
                )
            }
        }
        if (all.size <= maxPoints) return all
        val step = all.size.toDouble() / maxPoints
        return List(maxPoints) { idx -> all[(idx * step).toInt().coerceAtMost(all.lastIndex)] }
    }

    fun querySlices(fromTs: Long, toTs: Long = Long.MAX_VALUE): List<AppUsageSlice> {
        val list = ArrayList<AppUsageSlice>()
        readableDatabase.rawQuery(
            "SELECT start_ts, end_ts, pkg, energy_mwh, avg_power_mw, avg_temp_dc " +
                "FROM app_slices WHERE end_ts >= ? AND start_ts <= ? ORDER BY start_ts ASC",
            arrayOf(fromTs.toString(), toTs.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                list += AppUsageSlice(
                    startTs = c.getLong(0),
                    endTs = c.getLong(1),
                    packageName = c.getString(2),
                    energyMwh = c.getDouble(3),
                    avgPowerMw = c.getInt(4),
                    avgTempDeciC = c.getInt(5),
                )
            }
        }
        return list
    }

    fun queryCycles(limit: Int = 30): List<ChargeCycleRecord> {
        val list = ArrayList<ChargeCycleRecord>()
        readableDatabase.rawQuery(
            "SELECT id, start_ts, end_ts, start_level, end_level, screen_on_ms, screen_off_ms, screen_on_mwh, screen_off_mwh, max_temp_dc " +
                "FROM cycles ORDER BY start_ts DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                list += ChargeCycleRecord(
                    id = c.getLong(0),
                    startTs = c.getLong(1),
                    endTs = c.getLong(2),
                    startLevel = c.getInt(3),
                    endLevel = c.getInt(4),
                    screenOnMs = c.getLong(5),
                    screenOffMs = c.getLong(6),
                    screenOnMwh = c.getDouble(7),
                    screenOffMwh = c.getDouble(8),
                    maxTempDeciC = c.getInt(9),
                )
            }
        }
        return list
    }

    fun pruneOld(nowMs: Long) {
        val sampleCutoff = nowMs - 48L * 3_600_000L
        val sliceCutoff = nowMs - 30L * 86_400_000L
        writableDatabase.delete("samples", "ts < ?", arrayOf(sampleCutoff.toString()))
        writableDatabase.delete("app_slices", "end_ts < ?", arrayOf(sliceCutoff.toString()))
    }

    private companion object {
        const val DB_NAME = "freezerx_power.db"
        const val DB_VERSION = 2
    }
}
