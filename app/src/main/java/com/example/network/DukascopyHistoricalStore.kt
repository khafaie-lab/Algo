package com.example.network

import android.content.Context
import com.example.Candle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class DukascopyImportSummary(
    val timeframe: String,
    val totalParsed: Int,
    val validCandles: Int,
    val sourceLabel: String,
    val report: CandleValidationReport,
    val errorMessage: String? = null
)

/**
 * Local importer & store for Dukascopy historical XAU/USD CSV / JSON data
 * (e.g. exported via dukascopy-node or Dukascopy Historical Data Feed).
 * Clearly preserves archive attribution and never presents historical bars as Live quotes.
 */
class DukascopyHistoricalStore(
    initialContext: Context? = null
) {
    @Volatile
    private var appContext: Context? = initialContext?.applicationContext
    private val inMemoryStore = ConcurrentHashMap<String, List<Candle>>()

    fun preloadFromContext(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        try {
            val files = appCtx.filesDir?.listFiles() ?: return
            for (file in files) {
                val name = file.name
                if (name.startsWith("dukascopy_xauusd_") && name.endsWith(".json")) {
                    val tf = name.removePrefix("dukascopy_xauusd_").removeSuffix(".json")
                    if (tf.isNotBlank() && !inMemoryStore.containsKey(tf)) {
                        val loaded = parseJson(file.readText())
                        if (loaded.isNotEmpty()) {
                            inMemoryStore[tf] = loaded
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun supportedTimeframes(): List<String> = inMemoryStore.keys.sorted()

    fun getCandleCount(timeframe: String): Int = getCandles(timeframe).size

    fun importFromString(
        rawContent: String,
        timeframeHint: String = "1h",
        nowMs: Long = System.currentTimeMillis()
    ): DukascopyImportSummary {
        val tf = timeframeHint.lowercase(Locale.US).trim().ifBlank { "1h" }
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) {
            return DukascopyImportSummary(
                timeframe = tf,
                totalParsed = 0,
                validCandles = 0,
                sourceLabel = "Dukascopy Historical CSV/JSON",
                report = CandleValidationReport(errors = listOf("فایل خالی است.")),
                errorMessage = "فایل انتخاب‌شده خالی است."
            )
        }

        val parsed = try {
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                parseJson(trimmed)
            } else {
                parseCsv(trimmed)
            }
        } catch (e: Exception) {
            return DukascopyImportSummary(
                timeframe = tf,
                totalParsed = 0,
                validCandles = 0,
                sourceLabel = "Dukascopy Historical CSV/JSON",
                report = CandleValidationReport(errors = listOf("خطا در خواندن فایل: ${e.message}")),
                errorMessage = "فرمت فایل CSV یا JSON Dukascopy معتبر نیست: ${e.message}"
            )
        }

        val validated = CandleValidator.validateSeries(
            rawCandles = parsed,
            interval = tf,
            nowMs = nowMs,
            dropIncompleteTrailingBar = false,
            marketType = GoldMarketType.HISTORICAL_ARCHIVE
        )

        if (validated.candles.isEmpty()) {
            return DukascopyImportSummary(
                timeframe = tf,
                totalParsed = parsed.size,
                validCandles = 0,
                sourceLabel = "Dukascopy Historical CSV/JSON",
                report = validated.report,
                errorMessage = "هیچ کندل معتبری در فایل Dukascopy یافت نشد."
            )
        }

        inMemoryStore[tf] = validated.candles
        persistToDisk(tf, validated.candles)

        return DukascopyImportSummary(
            timeframe = tf,
            totalParsed = parsed.size,
            validCandles = validated.candles.size,
            sourceLabel = "Dukascopy Historical CSV/JSON (Non-Official Export)",
            report = validated.report,
            errorMessage = null
        )
    }

    fun getCandles(timeframe: String, limit: Int = 5000): List<Candle> {
        val tf = timeframe.lowercase(Locale.US).trim()
        val cached = inMemoryStore[tf]
        if (!cached.isNullOrEmpty()) {
            return cached.takeLast(limit.coerceAtLeast(1))
        }
        val fromDisk = loadFromDisk(tf)
        if (fromDisk.isNotEmpty()) {
            inMemoryStore[tf] = fromDisk
            return fromDisk.takeLast(limit.coerceAtLeast(1))
        }
        return emptyList()
    }

    fun fetchHistoricalResult(timeframe: String, limit: Int, nowMs: Long = System.currentTimeMillis()): OhlcvFetchResult {
        val bars = getCandles(timeframe, limit)
        if (bars.isEmpty()) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "Dukascopy Archive",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "فایل داده تاریخی Dukascopy برای تایم‌فریم $timeframe وارد نشده است. فایل CSV/JSON را از بخش تشخیص داده وارد کنید."
            )
        }
        val validated = CandleValidator.validateSeries(
            rawCandles = bars,
            interval = timeframe,
            nowMs = nowMs,
            dropIncompleteTrailingBar = false,
            marketType = GoldMarketType.HISTORICAL_ARCHIVE
        )
        val hasTickVol = validated.candles.any { it.volume > 0.0 }
        val meta = MarketDataMetadata(
            requestedSymbol = "XAU/USD",
            actualSourceSymbol = "XAUUSD (Dukascopy Archive)",
            sourceProvider = "Dukascopy Historical CSV/JSON",
            exchangeOrBroker = "Dukascopy Archive (dukascopy-node / Historical Export)",
            marketType = GoldMarketType.HISTORICAL_ARCHIVE,
            priceBasis = PriceBasis.BID,
            quoteCurrency = "USD",
            volumeType = if (hasTickVol) VolumeType.TICK_VOLUME else VolumeType.UNAVAILABLE,
            volumeQuality = if (hasTickVol) VolumeDataQuality.TICK_ONLY else VolumeDataQuality.MISSING_OR_ZERO,
            candleTimestampUtcMs = validated.candles.lastOrNull()?.timestamp ?: 0L,
            fetchedAtUtcMs = nowMs,
            isLive = false,
            isStale = true,
            isProxy = false,
            dataQuality = DataQualityLevel.ARCHIVE_ONLY,
            priceBasisWarningFa = "داده آرشیوی تاریخی Dukascopy مخصوص بک‌تست است و قیمت زنده (Live) محسوب نمی‌شود.",
            priceBasisWarningEn = "Dukascopy historical archive data for backtesting only; not a live market quote."
        )
        return OhlcvFetchResult(
            candles = validated.candles,
            source = "Dukascopy Archive (XAU/USD)",
            fetchedAtMs = nowMs,
            isOffline = false,
            isStale = true,
            metadata = meta,
            validationReport = validated.report,
            apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
            cacheStatus = CacheStateStatus.CACHE_HIT
        )
    }

    private fun parseJson(raw: String): List<Candle> {
        val arr = if (raw.startsWith("[")) {
            JSONArray(raw)
        } else {
            val obj = JSONObject(raw)
            obj.optJSONArray("candles")
                ?: obj.optJSONArray("data")
                ?: obj.optJSONArray("values")
                ?: JSONArray()
        }
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val ts = parseAnyTimestamp(
                item.opt("timestamp")?.toString()
                    ?: item.opt("time")?.toString()
                    ?: item.opt("date")?.toString()
                    ?: ""
            )
            val o = item.optDouble("open", Double.NaN)
            val h = item.optDouble("high", Double.NaN)
            val l = item.optDouble("low", Double.NaN)
            val c = item.optDouble("close", Double.NaN)
            val v = item.optDouble("volume", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            if (ts > 0L && o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite()) {
                out.add(Candle(ts, o, h, l, c, v))
            }
        }
        return out
    }

    private fun parseCsv(raw: String): List<Candle> {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<Candle>(lines.size)
        val startIdx = if (lines.first().lowercase(Locale.US).let {
                it.contains("open") || it.contains("time") || it.contains("date")
            }
        ) 1 else 0

        for (idx in startIdx until lines.size) {
            val delimiter = if (lines[idx].contains(';')) ';' else ','
            val cols = lines[idx].split(delimiter).map { it.trim().trim('"') }
            if (cols.size < 5) continue
            val ts = parseAnyTimestamp(cols[0])
            val o = cols[1].toDoubleOrNull() ?: continue
            val h = cols[2].toDoubleOrNull() ?: continue
            val l = cols[3].toDoubleOrNull() ?: continue
            val c = cols[4].toDoubleOrNull() ?: continue
            val v = cols.getOrNull(5)?.toDoubleOrNull()?.takeIf { it >= 0.0 } ?: 0.0
            if (ts > 0L) {
                out.add(Candle(ts, o, h, l, c, v))
            }
        }
        return out
    }

    private fun parseAnyTimestamp(raw: String): Long {
        val clean = raw.trim()
        if (clean.isEmpty()) return 0L
        clean.toLongOrNull()?.let { n ->
            return if (n > 1_000_000_000_000L) n else n * 1000L
        }
        val utc = TimeZone.getTimeZone("UTC")
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss.SSS",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy.MM.dd HH:mm:ss.SSS",
            "yyyy.MM.dd HH:mm:ss",
            "dd.MM.yyyy HH:mm:ss.SSS",
            "dd.MM.yyyy HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = utc
                    isLenient = false
                }
                val parsed = sdf.parse(clean)?.time
                if (parsed != null && parsed > 0L) return parsed
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun persistToDisk(timeframe: String, candles: List<Candle>) {
        val ctx = appContext ?: return
        try {
            val arr = JSONArray()
            for (c in candles) {
                arr.put(JSONObject().apply {
                    put("timestamp", c.timestamp)
                    put("open", c.open)
                    put("high", c.high)
                    put("low", c.low)
                    put("close", c.close)
                    put("volume", c.volume)
                })
            }
            val file = File(ctx.filesDir, "dukascopy_xauusd_${timeframe}.json")
            file.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk(timeframe: String): List<Candle> {
        val ctx = appContext ?: return emptyList()
        val file = File(ctx.filesDir, "dukascopy_xauusd_${timeframe}.json")
        if (!file.exists()) return emptyList()
        return try {
            parseJson(file.readText())
        } catch (_: Exception) {
            emptyList()
        }
    }
}
