package com.example.network

import com.example.BuildConfig
import com.example.Candle
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class ExchangeSource(
    val id: String,
    val labelFa: String,
    val labelEn: String
) {
    AUTO("AUTO", "خودکار", "Auto"),
    META_API("META_API", "AronMarkets MT5 (طلا)", "AronMarkets MT5 (Gold)"),
    TWELVE_DATA("TWELVE_DATA", "TwelveData (طلا)", "TwelveData (Gold)"),
    NOBITEX("NOBITEX", "نوبیتکس", "Nobitex"),
    BYBIT("BYBIT", "بای‌بیت", "Bybit"),
    OKX("OKX", "اوکی‌اکس", "OKX"),
    KUCOIN("KUCOIN", "کوکوین", "KuCoin"),
    BINANCE("BINANCE", "بایننس", "Binance")
}

enum class FreshnessStatus {
    LIVE,
    STALE,
    OFFLINE
}

data class DataFreshnessState(
    val status: FreshnessStatus = FreshnessStatus.OFFLINE,
    val lastUpdatedMs: Long = 0L,
    val lastUpdatedLabel: String = "",
    val source: String = "",
    val errorDetail: String = ""
) {
    fun minutesOld(nowMs: Long = System.currentTimeMillis()): Long {
        if (lastUpdatedMs <= 0L) return -1L
        return ((nowMs - lastUpdatedMs) / 60_000L).coerceAtLeast(0L)
    }
}

data class OhlcvFetchResult(
    val candles: List<Candle>,
    val source: String,
    val fetchedAtMs: Long,
    val isOffline: Boolean,
    val errorMessage: String? = null,
    val isMissingApiKey: Boolean = false
)

data class GlobalTickerSnapshot(
    val lastUsdt: Double,
    val change24hPct: Double,
    val volume24h: Double,
    val high24h: Double,
    val low24h: Double,
    val source: String,
    val errorMessage: String? = null,
    val isMissingApiKey: Boolean = false
)

/**
 * Unified OHLCV & Ticker repository with AronMarkets MT5 (MetaApi) live market data,
 * strict per-exchange routing, and TwelveData XAU/USD rate-limit protection + caching.
 * Never fabricates synthetic prices or synthetic candles when feeds are unreachable or unsupported.
 */
class GlobalOhlcvRepository(
    private val nobitexRepo: NobitexRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build(),
    private val metaApiBridgeClient: MetaApiBridgeClient? = null,
    private val metaTraderConfigProvider: () -> MetaTraderBridgeConfig = { MetaTraderBridgeConfig() }
) {

    companion object {
        /**
         * Deterministically aggregates real closed 1-minute OHLCV candles into 3-minute UTC buckets.
         * Never synthesizes fake prices and drops any active unclosed trailing 3m bucket.
         */
        fun aggregate1mTo3m(
            oneMinCandles: List<Candle>,
            nowMs: Long = System.currentTimeMillis()
        ): List<Candle> {
            val valid = oneMinCandles
                .filter {
                    it.timestamp > 0L &&
                        it.open.isFinite() && it.high.isFinite() && it.low.isFinite() && it.close.isFinite() &&
                        it.open > 0.0 && it.high > 0.0 && it.low > 0.0 && it.close > 0.0
                }
                .sortedBy { it.timestamp }
                .distinctBy { it.timestamp }
            if (valid.isEmpty()) return emptyList()

            val stepMs = 180_000L
            val grouped = valid.groupBy { (it.timestamp / stepMs) * stepMs }
            val sortedBuckets = grouped.keys.sorted()

            val out = mutableListOf<Candle>()
            for ((idx, bucketTs) in sortedBuckets.withIndex()) {
                val bars = grouped[bucketTs] ?: continue
                if (bars.isEmpty()) continue
                val isLastBucket = idx == sortedBuckets.lastIndex
                val isStillOpen = nowMs < (bucketTs + stepMs)
                // Drop active incomplete trailing 3m bar so signals/backtests never repaint
                if (isLastBucket && (isStillOpen || bars.size < 3)) {
                    continue
                }
                out.add(
                    Candle(
                        timestamp = bucketTs,
                        open = bars.first().open,
                        high = bars.maxOf { it.high },
                        low = bars.minOf { it.low },
                        close = bars.last().close,
                        volume = bars.sumOf { it.volume.takeIf { v -> v.isFinite() && v >= 0.0 } ?: 0.0 }
                    )
                )
            }
            return out
        }
    }

    private data class CachedCandlesEntry(
        val fetchedAtMs: Long,
        val result: OhlcvFetchResult
    )

    private data class CachedTickerEntry(
        val fetchedAtMs: Long,
        val snapshot: GlobalTickerSnapshot
    )

    private val twelveDataOhlcvCache = ConcurrentHashMap<String, CachedCandlesEntry>()
    private val twelveDataTickerCache = ConcurrentHashMap<String, CachedTickerEntry>()
    private val goldProxyOhlcvCache = ConcurrentHashMap<String, CachedCandlesEntry>()
    private val goldProxyTickerCache = ConcurrentHashMap<String, CachedTickerEntry>()
    private val twelveDataLock = Any()
    private val tickerCacheTtlMs = 60_000L

    @Volatile
    private var twelveDataRateLimitUntilMs: Long = 0L

    @Volatile
    private var lastTwelveDataRateLimitMsg: String = ""

    private fun twelveDataCandleCacheTtlMs(interval: String): Long = when (interval.lowercase(Locale.US)) {
        "1m", "3m" -> 45_000L
        "5m", "15m" -> 120_000L
        else -> 240_000L
    }

    private fun goldProxyCandleCacheTtlMs(interval: String): Long = when (interval.lowercase(Locale.US)) {
        "1m", "3m" -> 12_000L
        "5m", "15m" -> 25_000L
        else -> 45_000L
    }

    fun isTwelveDataRateLimited(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < twelveDataRateLimitUntilMs
    }

    private fun isCreditLimitError(statusCode: Int, errMsg: String): Boolean {
        val lower = errMsg.lowercase(Locale.US)
        return statusCode == 429 ||
            lower.contains("api credits") ||
            lower.contains("run out of api") ||
            lower.contains("rate limit") ||
            lower.contains("credits were used")
    }

    private fun formatTwelveDataCreditMessage(rawErr: String): String {
        return "سقف رایگان TwelveData پر شد ($rawErr). برای دریافت رایگان و نامحدود طلا (XAUUSD)، سرور AWS MT5 (یا MetaApi) خود را در تب پارامترها ← پل MT5 متصل کنید."
    }

    fun hasMetaApiMarketDataActive(): Boolean {
        val cfg = metaTraderConfigProvider()
        return metaApiBridgeClient != null &&
            (cfg.hasSelfHostedBridge || cfg.hasMetaApiCredentials) &&
            cfg.preferMetaApiMarketData
    }

    fun resolveMetaApiBrokerSymbol(cleanAsset: String, suffix: String): String? {
        val cleanSuffix = suffix.trim()
        return when (cleanAsset) {
            "XAU/USD" -> "XAUUSD$cleanSuffix"
            "USDT/IRT" -> null
            else -> "${cleanAsset}USD$cleanSuffix"
        }
    }

    fun hasValidTwelveDataKey(): Boolean {
        val k = BuildConfig.TWELVE_DATA_API_KEY.trim()
        return k.isNotEmpty() && k != "TWELVE_DATA_API_KEY_DEFAULT_VALUE"
    }

    fun isGoldSymbol(asset: String): Boolean {
        val c = asset.uppercase().replace("/", "").replace("-", "").trim()
        return c == "XAUUSD" || c == "XAU" || c == "GOLD"
    }

    fun normalizeGoldOrCryptoBase(asset: String): String {
        val upper = asset.uppercase().trim()
        return when {
            isGoldSymbol(upper) -> "XAU/USD"
            upper == "USDT/IRT" -> "USDT/IRT"
            else -> upper.replace("/USDT", "").replace("/USD", "").replace("/", "")
        }
    }

    fun stepSecondsFor(interval: String): Long = when (interval.lowercase()) {
        "1m" -> 60L
        "3m" -> 180L
        "5m" -> 300L
        "15m" -> 900L
        "1h" -> 3600L
        "4h" -> 14400L
        "1d" -> 86400L
        else -> 14400L
    }

    /**
     * Explicit Nobitex Rial-to-Toman normalization without magic hardcoded threshold failures.
     */
    fun normalizeNobitexMarketPrice(rawPrice: Double, marketKey: String): Double {
        if (rawPrice <= 0.0) return 0.0
        val k = marketKey.lowercase()
        return when {
            k.endsWith("-rls") -> rawPrice / 10.0
            k.endsWith("-irt") -> rawPrice
            else -> rawPrice
        }
    }

    private fun normalizeUdfTomanValue(raw: Double, referenceUsdtToman: Double): Double {
        if (raw <= 0.0) return 0.0
        if (referenceUsdtToman > 0.0) {
            val ratio = raw / referenceUsdtToman
            if (ratio in 5.0..15.0) return raw / 10.0
            if (ratio in 0.2..5.0) return raw
        }
        return if (raw > 1_200_000.0) raw / 10.0 else raw
    }

    suspend fun fetchOhlcvCandles(
        asset: String,
        interval: String,
        limit: Int = 500,
        usdtTomanReference: Double = 0.0,
        sourceFilter: ExchangeSource = ExchangeSource.AUTO
    ): OhlcvFetchResult {
        val nowMs = System.currentTimeMillis()
        val toSec = nowMs / 1000L
        val stepSec = stepSecondsFor(interval)
        val safeLimit = limit.coerceIn(40, 1000)
        val fromSec = toSec - (safeLimit * stepSec)
        val cleanAsset = normalizeGoldOrCryptoBase(asset)

        if (sourceFilter != ExchangeSource.AUTO) {
            return fetchStrictSourceCandles(
                cleanAsset = cleanAsset,
                interval = interval,
                fromSec = fromSec,
                toSec = toSec,
                safeLimit = safeLimit,
                usdtTomanReference = usdtTomanReference,
                sourceFilter = sourceFilter,
                nowMs = nowMs
            )
        }

        // AUTO routing mode (strictly per asset class, zero fake candles)
        if (cleanAsset == "XAU/USD") {
            val mtConfig = metaTraderConfigProvider()
            if (metaApiBridgeClient != null && mtConfig.preferMetaApiMarketData) {
                val brokerSym = resolveMetaApiBrokerSymbol(cleanAsset, mtConfig.brokerSuffix) ?: "XAUUSD"
                if (mtConfig.hasSelfHostedBridge) {
                    val awsRes = metaApiBridgeClient.fetchSelfHostedCandles(
                        config = mtConfig,
                        brokerSymbol = brokerSym,
                        interval = interval,
                        limit = safeLimit,
                        nowMs = nowMs
                    )
                    if (!awsRes.isOffline && awsRes.candles.size >= 20) {
                        return awsRes
                    }
                    if (!mtConfig.hasMetaApiCredentials) {
                        val exchangeGold = fetchGoldExchangeCandles(null, interval, safeLimit, nowMs)
                        if (!exchangeGold.isOffline && exchangeGold.candles.size >= 20) return exchangeGold
                        return awsRes
                    }
                }
                if (mtConfig.hasMetaApiCredentials) {
                    val metaRes = metaApiBridgeClient.fetchHistoricalCandles(
                        config = mtConfig,
                        brokerSymbol = brokerSym,
                        interval = interval,
                        limit = safeLimit,
                        nowMs = nowMs
                    )
                    if (!metaRes.isOffline && metaRes.candles.size >= 20) {
                        return metaRes
                    }
                    val exchangeGold = fetchGoldExchangeCandles(null, interval, safeLimit, nowMs)
                    if (!exchangeGold.isOffline && exchangeGold.candles.size >= 20) return exchangeGold
                    return metaRes
                }
            }
            // Keyless 24/7 Gold Proxy Feeds (XAUT & PAXG across OKX / Binance / Bybit / KuCoin)
            val goldProxyRes = fetchGoldExchangeCandles(
                preferredExchange = null,
                interval = interval,
                limit = safeLimit,
                nowMs = nowMs
            )
            if (!goldProxyRes.isOffline && goldProxyRes.candles.size >= 20) {
                return goldProxyRes
            }
            if (hasValidTwelveDataKey() && !isTwelveDataRateLimited(nowMs)) {
                return fetchTwelveDataCandles(
                    tdSymbol = "XAU/USD",
                    interval = interval,
                    limit = safeLimit,
                    nowMs = nowMs
                )
            }
            return goldProxyRes
        }

        if (cleanAsset == "USDT/IRT") {
            return fetchNobitexUdfCandles(
                udfSymbol = "USDTIRT",
                isTomanMarket = true,
                interval = interval,
                fromSec = fromSec,
                toSec = toSec,
                safeLimit = safeLimit,
                usdtTomanReference = usdtTomanReference,
                nowMs = nowMs
            )
        }

        fetchBybitPaginated(cleanAsset, interval, safeLimit)?.let { candles ->
            return OhlcvFetchResult(candles, "Bybit Spot OHLCV", nowMs, isOffline = false)
        }
        fetchOkxPaginated(cleanAsset, interval, safeLimit)?.let { candles ->
            return OhlcvFetchResult(candles, "OKX Spot OHLCV", nowMs, isOffline = false)
        }
        fetchKucoin(cleanAsset, interval, fromSec, toSec, safeLimit)?.let { candles ->
            return OhlcvFetchResult(candles, "KuCoin OHLCV", nowMs, isOffline = false)
        }
        fetchBinance(cleanAsset, interval, safeLimit)?.let { candles ->
            return OhlcvFetchResult(candles, "Binance OHLCV", nowMs, isOffline = false)
        }

        return OhlcvFetchResult(
            candles = emptyList(),
            source = "Offline",
            fetchedAtMs = nowMs,
            isOffline = true,
            errorMessage = "دریافت کندل برای $cleanAsset از صرافی‌های جهانی ممکن نشد."
        )
    }

    private suspend fun fetchStrictSourceCandles(
        cleanAsset: String,
        interval: String,
        fromSec: Long,
        toSec: Long,
        safeLimit: Int,
        usdtTomanReference: Double,
        sourceFilter: ExchangeSource,
        nowMs: Long
    ): OhlcvFetchResult {
        return when (sourceFilter) {
            ExchangeSource.NOBITEX -> {
                if (cleanAsset == "XAU/USD") {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "نوبیتکس",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "نماد اونس جهانی طلا (XAU/USD) در صرافی نوبیتکس پشتیبانی نمی‌شود."
                    )
                }
                val udfSym = if (cleanAsset == "USDT/IRT") "USDTIRT" else "${cleanAsset}USDT"
                fetchNobitexUdfCandles(
                    udfSymbol = udfSym,
                    isTomanMarket = cleanAsset == "USDT/IRT",
                    interval = interval,
                    fromSec = fromSec,
                    toSec = toSec,
                    safeLimit = safeLimit,
                    usdtTomanReference = usdtTomanReference,
                    nowMs = nowMs
                )
            }
            ExchangeSource.BYBIT -> {
                if (cleanAsset == "USDT/IRT") {
                    return unsupportedResult(cleanAsset, "Bybit", nowMs)
                }
                if (cleanAsset == "XAU/USD") {
                    return fetchGoldExchangeCandles(ExchangeSource.BYBIT, interval, safeLimit, nowMs)
                }
                val candles = fetchBybitPaginated(cleanAsset, interval, safeLimit)
                if (candles != null) OhlcvFetchResult(candles, "Bybit Spot OHLCV", nowMs, isOffline = false)
                else unreachableResult(cleanAsset, "Bybit", nowMs)
            }
            ExchangeSource.OKX -> {
                if (cleanAsset == "USDT/IRT") {
                    return unsupportedResult(cleanAsset, "OKX", nowMs)
                }
                if (cleanAsset == "XAU/USD") {
                    return fetchGoldExchangeCandles(ExchangeSource.OKX, interval, safeLimit, nowMs)
                }
                val candles = fetchOkxPaginated(cleanAsset, interval, safeLimit)
                if (candles != null) OhlcvFetchResult(candles, "OKX Spot OHLCV", nowMs, isOffline = false)
                else unreachableResult(cleanAsset, "OKX", nowMs)
            }
            ExchangeSource.KUCOIN -> {
                if (cleanAsset == "USDT/IRT") {
                    return unsupportedResult(cleanAsset, "KuCoin", nowMs)
                }
                if (cleanAsset == "XAU/USD") {
                    return fetchGoldExchangeCandles(ExchangeSource.KUCOIN, interval, safeLimit, nowMs)
                }
                val candles = fetchKucoin(cleanAsset, interval, fromSec, toSec, safeLimit)
                if (candles != null) OhlcvFetchResult(candles, "KuCoin OHLCV", nowMs, isOffline = false)
                else unreachableResult(cleanAsset, "KuCoin", nowMs)
            }
            ExchangeSource.BINANCE -> {
                if (cleanAsset == "USDT/IRT") {
                    return unsupportedResult(cleanAsset, "Binance", nowMs)
                }
                if (cleanAsset == "XAU/USD") {
                    return fetchGoldExchangeCandles(ExchangeSource.BINANCE, interval, safeLimit, nowMs)
                }
                val candles = fetchBinance(cleanAsset, interval, safeLimit)
                if (candles != null) OhlcvFetchResult(candles, "Binance OHLCV", nowMs, isOffline = false)
                else unreachableResult(cleanAsset, "Binance", nowMs)
            }
            ExchangeSource.META_API -> {
                val mtConfig = metaTraderConfigProvider()
                val brokerSym = resolveMetaApiBrokerSymbol(cleanAsset, mtConfig.brokerSuffix)
                    ?: return unsupportedResult(cleanAsset, "AronMarkets MT5", nowMs)
                if (metaApiBridgeClient == null || (!mtConfig.hasSelfHostedBridge && !mtConfig.hasMetaApiCredentials)) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "AronMarkets MT5",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "برای دریافت کندل از بروکر AronMarkets، آدرس سرور AWS MT5 (یا MetaApi) را در تب پارامترها وارد کنید."
                    )
                }
                if (mtConfig.hasSelfHostedBridge) {
                    metaApiBridgeClient.fetchSelfHostedCandles(
                        config = mtConfig,
                        brokerSymbol = brokerSym,
                        interval = interval,
                        limit = safeLimit,
                        nowMs = nowMs
                    )
                } else {
                    metaApiBridgeClient.fetchHistoricalCandles(
                        config = mtConfig,
                        brokerSymbol = brokerSym,
                        interval = interval,
                        limit = safeLimit,
                        nowMs = nowMs
                    )
                }
            }
            ExchangeSource.TWELVE_DATA -> {
                if (cleanAsset == "USDT/IRT") {
                    return unsupportedResult(cleanAsset, "TwelveData", nowMs)
                }
                val tdSym = if (cleanAsset == "XAU/USD") "XAU/USD" else "$cleanAsset/USD"
                fetchTwelveDataCandles(tdSym, interval, safeLimit, nowMs)
            }
            ExchangeSource.AUTO -> unreachableResult(cleanAsset, "Auto", nowMs)
        }
    }

    private fun unsupportedResult(asset: String, sourceLabel: String, nowMs: Long) = OhlcvFetchResult(
        candles = emptyList(),
        source = sourceLabel,
        fetchedAtMs = nowMs,
        isOffline = true,
        errorMessage = "نماد $asset در منبع انتخابی ($sourceLabel) پشتیبانی نمی‌شود."
    )

    private fun unreachableResult(asset: String, sourceLabel: String, nowMs: Long) = OhlcvFetchResult(
        candles = emptyList(),
        source = sourceLabel,
        fetchedAtMs = nowMs,
        isOffline = true,
        errorMessage = "داده کندلی $asset از $sourceLabel قابل دریافت نیست (مسدودی یا عدم پشتیبانی)."
    )

    private suspend fun fetchNobitexUdfCandles(
        udfSymbol: String,
        isTomanMarket: Boolean,
        interval: String,
        fromSec: Long,
        toSec: Long,
        safeLimit: Int,
        usdtTomanReference: Double,
        nowMs: Long
    ): OhlcvFetchResult {
        val nobitexRes = when (interval.lowercase()) {
            "1m" -> "1"
            "3m" -> "3"
            "5m" -> "5"
            "15m" -> "15"
            "1h" -> "60"
            "4h" -> "240"
            "1d" -> "D"
            else -> "240"
        }
        try {
            val (udf, connState) = nobitexRepo.getUdfHistory(
                symbol = udfSymbol,
                resolution = nobitexRes,
                toSec = toSec,
                fromSec = fromSec,
                countback = safeLimit
            )
            if (udf != null && udf.status == "ok" && !udf.timestamps.isNullOrEmpty()) {
                val tList = udf.timestamps
                val oList = udf.opens ?: emptyList()
                val hList = udf.highs ?: emptyList()
                val lList = udf.lows ?: emptyList()
                val cList = udf.closes ?: emptyList()
                val vList = udf.volumes ?: emptyList()
                val parsed = mutableListOf<Candle>()
                for (i in tList.indices) {
                    val ts = tList[i] * 1000L
                    val rawO = oList.getOrNull(i) ?: cList.getOrNull(i) ?: continue
                    val rawH = hList.getOrNull(i) ?: rawO
                    val rawL = lList.getOrNull(i) ?: rawO
                    val rawC = cList.getOrNull(i) ?: rawO
                    val v = (vList.getOrNull(i) ?: 0.0).coerceAtLeast(0.0)
                    val o = if (isTomanMarket) normalizeUdfTomanValue(rawO, usdtTomanReference) else rawO
                    val h = if (isTomanMarket) normalizeUdfTomanValue(rawH, usdtTomanReference) else rawH
                    val l = if (isTomanMarket) normalizeUdfTomanValue(rawL, usdtTomanReference) else rawL
                    val c = if (isTomanMarket) normalizeUdfTomanValue(rawC, usdtTomanReference) else rawC
                    if (ts > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                        parsed.add(Candle(ts, o, h, l, c, v))
                    }
                }
                val sorted = parsed.sortedBy { it.timestamp }.distinctBy { it.timestamp }
                if (sorted.size >= 20) {
                    return OhlcvFetchResult(
                        candles = sorted.takeLast(safeLimit),
                        source = if (connState.isLive) "Nobitex UDF" else "Nobitex UDF (Cache)",
                        fetchedAtMs = nowMs,
                        isOffline = !connState.isLive
                    )
                }
            }
        } catch (e: Exception) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "نوبیتکس",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "خطای نوبیتکس برای $udfSymbol: ${e.message ?: "نامشخص"}"
            )
        }
        return OhlcvFetchResult(
            candles = emptyList(),
            source = "نوبیتکس",
            fetchedAtMs = nowMs,
            isOffline = true,
            errorMessage = "تاریخچه کندلی $udfSymbol در نوبیتکس در دسترس نیست."
        )
    }

    private fun parseTwelveDataDatetime(raw: String): Long {
        val utc = TimeZone.getTimeZone("UTC")
        return try {
            val pattern = if (raw.length <= 10) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm:ss"
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = utc }.parse(raw)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun fetchTwelveDataCandles(
        tdSymbol: String,
        interval: String,
        limit: Int,
        nowMs: Long
    ): OhlcvFetchResult {
        if (!hasValidTwelveDataKey()) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "TwelveData",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "کلید API سایت TwelveData در پنل Secrets تنظیم نشده است.",
                isMissingApiKey = true
            )
        }

        val isAggregated3m = interval.equals("3m", ignoreCase = true)
        val tdInterval = when (interval.lowercase()) {
            "1m", "3m" -> "1min"
            "5m" -> "5min"
            "15m" -> "15min"
            "1h" -> "1h"
            "4h" -> "4h"
            "1d" -> "1day"
            else -> "1h"
        }
        val requestOutputSize = if (isAggregated3m) {
            (limit * 3).coerceIn(180, 1000)
        } else {
            limit.coerceIn(40, 1000)
        }
        val cacheKey = if (isAggregated3m) "$tdSymbol|3m_agg|$limit" else "$tdSymbol|$tdInterval|$limit"

        val candleTtl = twelveDataCandleCacheTtlMs(interval)
        synchronized(twelveDataLock) {
            val cached = twelveDataOhlcvCache[cacheKey]
            if (cached != null && (nowMs - cached.fetchedAtMs) <= candleTtl && cached.result.candles.isNotEmpty()) {
                return cached.result
            }
            if (nowMs < twelveDataRateLimitUntilMs) {
                val stale = cached?.result?.takeIf { it.candles.isNotEmpty() }
                if (stale != null) {
                    return stale.copy(
                        source = "TwelveData (Cache)",
                        errorMessage = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                    )
                }
                return OhlcvFetchResult(
                    candles = emptyList(),
                    source = "TwelveData (محدودیت موقت)",
                    fetchedAtMs = nowMs,
                    isOffline = true,
                    errorMessage = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                )
            }
        }

        return try {
            val apiKey = BuildConfig.TWELVE_DATA_API_KEY.trim()
            val encodedSym = tdSymbol.replace("/", "%2F")
            val url = "https://api.twelvedata.com/time_series?symbol=$encodedSym&interval=$tdInterval&outputsize=$requestOutputSize&timezone=UTC&apikey=$apiKey"
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android; Mobile)").build()
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string() ?: "{}"
                val json = JSONObject(bodyStr)
                if (!resp.isSuccessful || json.optString("status") == "error") {
                    val errMsg = json.optString("message").ifBlank { "HTTP ${resp.code}" }
                    val isCreditErr = isCreditLimitError(resp.code, errMsg)
                    val displayErr = if (isCreditErr) {
                        twelveDataRateLimitUntilMs = nowMs + 65_000L
                        lastTwelveDataRateLimitMsg = errMsg
                        formatTwelveDataCreditMessage(errMsg)
                    } else {
                        "خطای TwelveData: $errMsg"
                    }
                    val stale = twelveDataOhlcvCache[cacheKey]?.result
                    if (stale != null && stale.candles.isNotEmpty()) {
                        return stale.copy(source = "TwelveData (Cache)", errorMessage = displayErr)
                    }
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "TwelveData",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = displayErr
                    )
                }

                val values = json.optJSONArray("values")
                if (values == null || values.length() < 20) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "TwelveData",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "داده کندلی برای $tdSymbol در TwelveData یافت نشد."
                    )
                }

                val parsed = mutableListOf<Candle>()
                for (i in 0 until values.length()) {
                    val row = values.getJSONObject(i)
                    val ts = parseTwelveDataDatetime(row.optString("datetime"))
                    val o = row.optString("open").toDoubleOrNull() ?: 0.0
                    val h = row.optString("high").toDoubleOrNull() ?: 0.0
                    val l = row.optString("low").toDoubleOrNull() ?: 0.0
                    val c = row.optString("close").toDoubleOrNull() ?: 0.0
                    val v = row.optString("volume").toDoubleOrNull() ?: 0.0
                    if (ts > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                        parsed.add(Candle(ts, o, h, l, c, v))
                    }
                }
                val sortedRaw = parsed.sortedBy { it.timestamp }.distinctBy { it.timestamp }
                val finalCandles = if (isAggregated3m) {
                    aggregate1mTo3m(sortedRaw, nowMs).takeLast(limit)
                } else {
                    sortedRaw.takeLast(limit)
                }
                val res = OhlcvFetchResult(
                    candles = finalCandles,
                    source = if (isAggregated3m) "TwelveData ($tdSymbol • 1m→3m)" else "TwelveData ($tdSymbol)",
                    fetchedAtMs = nowMs,
                    isOffline = false
                )
                synchronized(twelveDataLock) {
                    twelveDataOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                }
                res
            }
        } catch (e: Exception) {
            OhlcvFetchResult(
                candles = emptyList(),
                source = "TwelveData",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "عدم دسترسی به TwelveData: ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    private fun fetchBybitPaginated(asset: String, interval: String, limit: Int): List<Candle>? {
        return try {
            val bybitInterval = when (interval.lowercase()) {
                "1m" -> "1"
                "3m" -> "3"
                "5m" -> "5"
                "15m" -> "15"
                "1h" -> "60"
                "4h" -> "240"
                "1d" -> "D"
                else -> "240"
            }
            val collected = mutableListOf<Candle>()
            var endCursorMs: Long? = null
            val pages = ((limit + 199) / 200).coerceIn(1, 5)
            for (page in 0 until pages) {
                val pageLimit = minOf(200, limit - collected.size).coerceAtLeast(50)
                val endParam = if (endCursorMs != null) "&end=${endCursorMs - 1}" else ""
                val url = "https://api.bybit.com/v5/market/kline?category=spot&symbol=${asset}USDT&interval=$bybitInterval&limit=$pageLimit$endParam"
                val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val arr = JSONObject(resp.body?.string() ?: "{}")
                        .optJSONObject("result")?.optJSONArray("list") ?: return@use
                    if (arr.length() == 0) return@use
                    var minTs = Long.MAX_VALUE
                    for (i in 0 until arr.length()) {
                        val row = arr.getJSONArray(i)
                        val ts = row.optString(0).toLongOrNull() ?: 0L
                        val o = row.optString(1).toDoubleOrNull() ?: 0.0
                        val h = row.optString(2).toDoubleOrNull() ?: 0.0
                        val l = row.optString(3).toDoubleOrNull() ?: 0.0
                        val c = row.optString(4).toDoubleOrNull() ?: 0.0
                        val v = row.optString(5).toDoubleOrNull() ?: 0.0
                        if (ts > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                            collected.add(Candle(ts, o, h, l, c, v))
                            if (ts < minTs) minTs = ts
                        }
                    }
                    endCursorMs = if (minTs == Long.MAX_VALUE) null else minTs
                }
                if (endCursorMs == null || collected.size >= limit) break
            }
            val sorted = collected.sortedBy { it.timestamp }.distinctBy { it.timestamp }
            if (sorted.size >= 40) sorted.takeLast(limit) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchOkxPaginated(asset: String, interval: String, limit: Int): List<Candle>? {
        return try {
            val okxBar = when (interval.lowercase()) {
                "1m" -> "1m"
                "3m" -> "3m"
                "5m" -> "5m"
                "15m" -> "15m"
                "1h" -> "1H"
                "4h" -> "4H"
                "1d" -> "1Dutc"
                else -> "4H"
            }
            val allOkx = mutableListOf<Candle>()
            var afterCursor: Long? = null
            val pagesNeeded = ((limit + 299) / 300).coerceIn(1, 4)
            for (page in 0 until pagesNeeded) {
                val pageLimit = minOf(300, limit - allOkx.size).coerceAtLeast(100)
                val afterParam = if (afterCursor != null) "&after=$afterCursor" else ""
                val url = "https://www.okx.com/api/v5/market/candles?instId=${asset}-USDT&bar=$okxBar&limit=$pageLimit$afterParam"
                val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                var oldestTs = Long.MAX_VALUE
                var ok = false
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data") ?: return@use
                    if (arr.length() == 0) return@use
                    ok = true
                    for (i in 0 until arr.length()) {
                        val row = arr.getJSONArray(i)
                        val ts = row.optString(0).toLongOrNull() ?: 0L
                        val o = row.optString(1).toDoubleOrNull() ?: 0.0
                        val h = row.optString(2).toDoubleOrNull() ?: 0.0
                        val l = row.optString(3).toDoubleOrNull() ?: 0.0
                        val c = row.optString(4).toDoubleOrNull() ?: 0.0
                        val v = row.optString(5).toDoubleOrNull() ?: 0.0
                        if (ts > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                            allOkx.add(Candle(ts, o, h, l, c, v))
                            if (ts < oldestTs) oldestTs = ts
                        }
                    }
                }
                if (!ok || oldestTs == Long.MAX_VALUE || allOkx.size >= limit) break
                afterCursor = oldestTs
            }
            val sorted = allOkx.sortedBy { it.timestamp }.distinctBy { it.timestamp }
            if (sorted.size >= 40) sorted.takeLast(limit) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchKucoin(
        asset: String,
        interval: String,
        fromSec: Long,
        toSec: Long,
        limit: Int
    ): List<Candle>? {
        return try {
            val kcType = when (interval.lowercase()) {
                "1m" -> "1min"
                "3m" -> "3min"
                "5m" -> "5min"
                "15m" -> "15min"
                "1h" -> "1hour"
                "4h" -> "4hour"
                "1d" -> "1day"
                else -> "1hour"
            }
            val url = "https://api.kucoin.com/api/v1/market/candles?symbol=${asset}-USDT&type=$kcType&startAt=$fromSec&endAt=$toSec"
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data") ?: return null
                if (arr.length() < 40) return null
                val parsed = mutableListOf<Candle>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONArray(i)
                    val tSec = item.optLong(0)
                    val o = item.optString(1).toDoubleOrNull() ?: 0.0
                    val c = item.optString(2).toDoubleOrNull() ?: 0.0
                    val h = item.optString(3).toDoubleOrNull() ?: 0.0
                    val l = item.optString(4).toDoubleOrNull() ?: 0.0
                    val v = item.optString(5).toDoubleOrNull() ?: 0.0
                    if (tSec > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                        parsed.add(Candle(tSec * 1000L, o, h, l, c, v))
                    }
                }
                val sorted = parsed.sortedBy { it.timestamp }.distinctBy { it.timestamp }
                if (sorted.size >= 40) sorted.takeLast(limit) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchBinance(asset: String, interval: String, limit: Int): List<Candle>? {
        return try {
            val url = "https://api.binance.com/api/v3/klines?symbol=${asset}USDT&interval=$interval&limit=${limit.coerceAtMost(1000)}"
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONArray(resp.body?.string() ?: "[]")
                if (arr.length() < 40) return null
                val parsed = mutableListOf<Candle>()
                for (i in 0 until arr.length()) {
                    val k = arr.getJSONArray(i)
                    val t = k.optLong(0)
                    val o = k.optString(1).toDoubleOrNull() ?: 0.0
                    val h = k.optString(2).toDoubleOrNull() ?: 0.0
                    val l = k.optString(3).toDoubleOrNull() ?: 0.0
                    val c = k.optString(4).toDoubleOrNull() ?: 0.0
                    val v = k.optString(5).toDoubleOrNull() ?: 0.0
                    if (t > 0L && o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0) {
                        parsed.add(Candle(t, o, h, l, c, v))
                    }
                }
                val sorted = parsed.sortedBy { it.timestamp }.distinctBy { it.timestamp }
                if (sorted.size >= 40) sorted.takeLast(limit) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun fetchTwelveDataTicker(symbol: String): GlobalTickerSnapshot? {
        val tdSymbol = if (isGoldSymbol(symbol)) "XAU/USD" else "${normalizeGoldOrCryptoBase(symbol)}/USD"
        if (!hasValidTwelveDataKey()) {
            return GlobalTickerSnapshot(
                lastUsdt = 0.0,
                change24hPct = 0.0,
                volume24h = 0.0,
                high24h = 0.0,
                low24h = 0.0,
                source = "TwelveData",
                errorMessage = "کلید TwelveData تنظیم نشده است.",
                isMissingApiKey = true
            )
        }
        val nowMs = System.currentTimeMillis()
        synchronized(twelveDataLock) {
            val cached = twelveDataTickerCache[tdSymbol]
            if (cached != null && (nowMs - cached.fetchedAtMs) <= tickerCacheTtlMs && cached.snapshot.lastUsdt > 0.0) {
                return cached.snapshot
            }
            if (nowMs < twelveDataRateLimitUntilMs) {
                val stale = cached?.snapshot?.takeIf { it.lastUsdt > 0.0 }
                if (stale != null) {
                    return stale.copy(
                        source = "TwelveData (Cache)",
                        errorMessage = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                    )
                }
                return GlobalTickerSnapshot(
                    0.0, 0.0, 0.0, 0.0, 0.0,
                    "TwelveData (محدودیت موقت)",
                    errorMessage = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                )
            }
        }
        return try {
            val apiKey = BuildConfig.TWELVE_DATA_API_KEY.trim()
            val encodedSym = tdSymbol.replace("/", "%2F")
            val req = Request.Builder()
                .url("https://api.twelvedata.com/quote?symbol=$encodedSym&apikey=$apiKey")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                if (!resp.isSuccessful || obj.optString("status") == "error") {
                    val errMsg = obj.optString("message").ifBlank { "HTTP ${resp.code}" }
                    val isCreditErr = isCreditLimitError(resp.code, errMsg)
                    val displayErr = if (isCreditErr) {
                        twelveDataRateLimitUntilMs = nowMs + 65_000L
                        lastTwelveDataRateLimitMsg = errMsg
                        formatTwelveDataCreditMessage(errMsg)
                    } else {
                        errMsg
                    }
                    val stale = twelveDataTickerCache[tdSymbol]?.snapshot
                    if (stale != null && stale.lastUsdt > 0.0) {
                        return stale.copy(source = "TwelveData (Cache)", errorMessage = displayErr)
                    }
                    return GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "TwelveData", errorMessage = displayErr)
                }
                val close = obj.optString("close").toDoubleOrNull() ?: 0.0
                val chPct = obj.optString("percent_change").toDoubleOrNull() ?: 0.0
                val high = obj.optString("high").toDoubleOrNull() ?: close
                val low = obj.optString("low").toDoubleOrNull() ?: close
                val vol = obj.optString("volume").toDoubleOrNull() ?: 0.0
                if (close > 0.0) {
                    val snap = GlobalTickerSnapshot(close, chPct, vol, high, low, "TwelveData ($tdSymbol)")
                    synchronized(twelveDataLock) {
                        twelveDataTickerCache[tdSymbol] = CachedTickerEntry(nowMs, snap)
                    }
                    snap
                } else {
                    GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "TwelveData", errorMessage = "پاسخ خالی از TwelveData")
                }
            }
        } catch (e: Exception) {
            GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "TwelveData", errorMessage = e.message)
        }
    }

    suspend fun fetchSpotTickerForSource(symbol: String, sourceFilter: ExchangeSource): GlobalTickerSnapshot? {
        val clean = normalizeGoldOrCryptoBase(symbol)
        return when (sourceFilter) {
            ExchangeSource.AUTO -> fetchGlobalSpotTicker(clean)
            ExchangeSource.META_API -> {
                val mtConfig = metaTraderConfigProvider()
                val brokerSym = resolveMetaApiBrokerSymbol(clean, mtConfig.brokerSuffix) ?: return null
                if (metaApiBridgeClient == null || (!mtConfig.hasSelfHostedBridge && !mtConfig.hasMetaApiCredentials)) {
                    return GlobalTickerSnapshot(
                        lastUsdt = 0.0,
                        change24hPct = 0.0,
                        volume24h = 0.0,
                        high24h = 0.0,
                        low24h = 0.0,
                        source = "AronMarkets MT5",
                        errorMessage = "آدرس سرور AWS MT5 (یا MetaApi) متصل نشده است."
                    )
                }
                if (mtConfig.hasSelfHostedBridge) {
                    metaApiBridgeClient.fetchSelfHostedCurrentPrice(mtConfig, brokerSym)
                } else {
                    metaApiBridgeClient.fetchCurrentPrice(mtConfig, brokerSym)
                }
            }
            ExchangeSource.TWELVE_DATA -> fetchTwelveDataTicker(clean)
            ExchangeSource.BYBIT -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.BYBIT, System.currentTimeMillis())
                else -> fetchBybitTicker(clean)
            }
            ExchangeSource.OKX -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.OKX, System.currentTimeMillis())
                else -> fetchOkxTicker(clean)
            }
            ExchangeSource.KUCOIN -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.KUCOIN, System.currentTimeMillis())
                else -> fetchKucoinTicker(clean)
            }
            ExchangeSource.BINANCE -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.BINANCE, System.currentTimeMillis())
                else -> fetchBinanceTicker(clean)
            }
            ExchangeSource.NOBITEX -> null
        }
    }

    suspend fun fetchGlobalSpotTicker(symbol: String): GlobalTickerSnapshot? {
        val clean = normalizeGoldOrCryptoBase(symbol)
        val nowMs = System.currentTimeMillis()
        if (clean == "XAU/USD") {
            val mtConfig = metaTraderConfigProvider()
            if (metaApiBridgeClient != null && mtConfig.preferMetaApiMarketData) {
                val brokerSym = resolveMetaApiBrokerSymbol(clean, mtConfig.brokerSuffix) ?: "XAUUSD"
                if (mtConfig.hasSelfHostedBridge) {
                    val awsTick = metaApiBridgeClient.fetchSelfHostedCurrentPrice(mtConfig, brokerSym)
                    if (awsTick != null && awsTick.lastUsdt > 0.0) {
                        return awsTick
                    }
                    if (!mtConfig.hasMetaApiCredentials) {
                        val exchangeGold = fetchGoldExchangeTicker(null, nowMs)
                        if (exchangeGold != null && exchangeGold.lastUsdt > 0.0) return exchangeGold
                        return awsTick
                    }
                }
                if (mtConfig.hasMetaApiCredentials) {
                    val metaTick = metaApiBridgeClient.fetchCurrentPrice(mtConfig, brokerSym)
                    if (metaTick != null && metaTick.lastUsdt > 0.0) {
                        return metaTick
                    }
                    val exchangeGold = fetchGoldExchangeTicker(null, nowMs)
                    if (exchangeGold != null && exchangeGold.lastUsdt > 0.0) return exchangeGold
                    return metaTick
                }
            }
            val exchangeGold = fetchGoldExchangeTicker(null, nowMs)
            if (exchangeGold != null && exchangeGold.lastUsdt > 0.0) {
                return exchangeGold
            }
            if (hasValidTwelveDataKey() && !isTwelveDataRateLimited(nowMs)) {
                return fetchTwelveDataTicker("XAU/USD")
            }
            return exchangeGold
        }
        val tickerClean = clean.replace("/", "").replace("-", "")
        return fetchBybitTicker(tickerClean)
            ?: fetchOkxTicker(tickerClean)
            ?: fetchKucoinTicker(tickerClean)
            ?: fetchBinanceTicker(tickerClean)
    }

    /**
     * Fetches keyless, unlimited 24/7 Gold (XAU/USD proxy) OHLCV candles from XAUT & PAXG
     * across OKX, Binance, Bybit, and KuCoin. Builds closed 3m candles from 1m bars.
     */
    private fun fetchGoldExchangeCandles(
        preferredExchange: ExchangeSource?,
        interval: String,
        limit: Int,
        nowMs: Long
    ): OhlcvFetchResult {
        val isThreeMin = interval.equals("3m", ignoreCase = true)
        val cacheKey = "${preferredExchange?.id ?: "AUTO_GOLD"}|$interval|$limit"
        val ttl = goldProxyCandleCacheTtlMs(interval)
        goldProxyOhlcvCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= ttl && cached.result.candles.isNotEmpty()) {
                return cached.result
            }
        }

        val candidates: List<Pair<ExchangeSource, String>> = when (preferredExchange) {
            ExchangeSource.OKX -> listOf(ExchangeSource.OKX to "XAUT", ExchangeSource.OKX to "PAXG")
            ExchangeSource.BYBIT -> listOf(ExchangeSource.BYBIT to "XAUT", ExchangeSource.BYBIT to "PAXG")
            ExchangeSource.KUCOIN -> listOf(ExchangeSource.KUCOIN to "PAXG", ExchangeSource.KUCOIN to "XAUT")
            ExchangeSource.BINANCE -> listOf(ExchangeSource.BINANCE to "PAXG")
            else -> listOf(
                ExchangeSource.OKX to "XAUT",
                ExchangeSource.BINANCE to "PAXG",
                ExchangeSource.BYBIT to "XAUT",
                ExchangeSource.BYBIT to "PAXG",
                ExchangeSource.KUCOIN to "PAXG",
                ExchangeSource.OKX to "PAXG"
            )
        }

        val fetchInterval = if (isThreeMin) "1m" else interval
        val fetchLimit = if (isThreeMin) (limit * 3).coerceIn(180, 1000) else limit
        val toSec = nowMs / 1000L
        val fromSec = toSec - (fetchLimit * stepSecondsFor(fetchInterval))

        for ((exch, baseToken) in candidates) {
            val rawBars = when (exch) {
                ExchangeSource.OKX -> fetchOkxPaginated(baseToken, fetchInterval, fetchLimit)
                ExchangeSource.BYBIT -> fetchBybitPaginated(baseToken, fetchInterval, fetchLimit)
                ExchangeSource.KUCOIN -> fetchKucoin(baseToken, fetchInterval, fromSec, toSec, fetchLimit)
                ExchangeSource.BINANCE -> fetchBinance(baseToken, fetchInterval, fetchLimit)
                else -> null
            } ?: continue

            val finalBars = if (isThreeMin) {
                aggregate1mTo3m(rawBars, nowMs).takeLast(limit)
            } else {
                rawBars.takeLast(limit)
            }

            if (finalBars.size >= 20) {
                val pairLabel = when (exch) {
                    ExchangeSource.OKX, ExchangeSource.KUCOIN -> "$baseToken-USDT"
                    else -> "${baseToken}USDT"
                }
                val tfTag = if (isThreeMin) " • 1m→3m" else ""
                val srcName = "${exch.labelEn} Gold ($pairLabel$tfTag)"
                val res = OhlcvFetchResult(
                    candles = finalBars,
                    source = srcName,
                    fetchedAtMs = nowMs,
                    isOffline = false
                )
                goldProxyOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                return res
            }
        }

        // Fallback to native 3m if 1m depth was insufficient on all candidates
        if (isThreeMin) {
            val nativeToSec = nowMs / 1000L
            val nativeFromSec = nativeToSec - (limit * 180L)
            for ((exch, baseToken) in candidates) {
                val nativeBars = when (exch) {
                    ExchangeSource.OKX -> fetchOkxPaginated(baseToken, "3m", limit)
                    ExchangeSource.BYBIT -> fetchBybitPaginated(baseToken, "3m", limit)
                    ExchangeSource.KUCOIN -> fetchKucoin(baseToken, "3m", nativeFromSec, nativeToSec, limit)
                    ExchangeSource.BINANCE -> fetchBinance(baseToken, "3m", limit)
                    else -> null
                } ?: continue
                if (nativeBars.size >= 20) {
                    val pairLabel = if (exch == ExchangeSource.OKX || exch == ExchangeSource.KUCOIN) "$baseToken-USDT" else "${baseToken}USDT"
                    val res = OhlcvFetchResult(
                        candles = nativeBars.takeLast(limit),
                        source = "${exch.labelEn} Gold ($pairLabel)",
                        fetchedAtMs = nowMs,
                        isOffline = false
                    )
                    goldProxyOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                    return res
                }
            }
        }

        val stale = goldProxyOhlcvCache[cacheKey]?.result?.takeIf { it.candles.isNotEmpty() }
        if (stale != null) {
            return stale.copy(source = "${stale.source} (Cache)")
        }

        return OhlcvFetchResult(
            candles = emptyList(),
            source = preferredExchange?.labelFa ?: "XAUT / PAXG (24/7)",
            fetchedAtMs = nowMs,
            isOffline = true,
            errorMessage = "دریافت کندل طلا (XAUT / PAXG) از صرافی‌های جهانی برقرار نشد؛ اتصال اینترنت را بررسی کنید."
        )
    }

    private fun fetchGoldExchangeTicker(
        preferredExchange: ExchangeSource?,
        nowMs: Long
    ): GlobalTickerSnapshot? {
        val cacheKey = preferredExchange?.id ?: "AUTO_GOLD_TICKER"
        goldProxyTickerCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= 10_000L && cached.snapshot.lastUsdt > 0.0) {
                return cached.snapshot
            }
        }

        val candidates: List<Pair<ExchangeSource, String>> = when (preferredExchange) {
            ExchangeSource.OKX -> listOf(ExchangeSource.OKX to "XAUT", ExchangeSource.OKX to "PAXG")
            ExchangeSource.BYBIT -> listOf(ExchangeSource.BYBIT to "XAUT", ExchangeSource.BYBIT to "PAXG")
            ExchangeSource.KUCOIN -> listOf(ExchangeSource.KUCOIN to "PAXG", ExchangeSource.KUCOIN to "XAUT")
            ExchangeSource.BINANCE -> listOf(ExchangeSource.BINANCE to "PAXG")
            else -> listOf(
                ExchangeSource.OKX to "XAUT",
                ExchangeSource.BINANCE to "PAXG",
                ExchangeSource.BYBIT to "XAUT",
                ExchangeSource.BYBIT to "PAXG",
                ExchangeSource.KUCOIN to "PAXG",
                ExchangeSource.OKX to "PAXG"
            )
        }

        for ((exch, baseToken) in candidates) {
            val rawSnap = when (exch) {
                ExchangeSource.OKX -> fetchOkxTicker(baseToken)
                ExchangeSource.BYBIT -> fetchBybitTicker(baseToken)
                ExchangeSource.KUCOIN -> fetchKucoinTicker(baseToken)
                ExchangeSource.BINANCE -> fetchBinanceTicker(baseToken)
                else -> null
            }
            if (rawSnap != null && rawSnap.lastUsdt > 0.0) {
                val pairLabel = when (exch) {
                    ExchangeSource.OKX, ExchangeSource.KUCOIN -> "$baseToken-USDT"
                    else -> "${baseToken}USDT"
                }
                val tagged = rawSnap.copy(source = "${exch.labelEn} Gold ($pairLabel)")
                goldProxyTickerCache[cacheKey] = CachedTickerEntry(nowMs, tagged)
                return tagged
            }
        }

        return goldProxyTickerCache[cacheKey]?.snapshot?.takeIf { it.lastUsdt > 0.0 }
            ?: GlobalTickerSnapshot(
                lastUsdt = 0.0,
                change24hPct = 0.0,
                volume24h = 0.0,
                high24h = 0.0,
                low24h = 0.0,
                source = preferredExchange?.labelFa ?: "XAUT / PAXG",
                errorMessage = "قیمت لحظه‌ای طلا (XAUT / PAXG) از صرافی‌ها دریافت نشد."
            )
    }

    private fun fetchBybitTicker(clean: String): GlobalTickerSnapshot? {
        try {
            val req = Request.Builder()
                .url("https://api.bybit.com/v5/market/tickers?category=spot&symbol=${clean}USDT")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val list = JSONObject(resp.body?.string() ?: "{}")
                        .optJSONObject("result")?.optJSONArray("list")
                    if (list != null && list.length() > 0) {
                        val obj = list.getJSONObject(0)
                        val p = obj.optString("lastPrice").toDoubleOrNull() ?: 0.0
                        val ch = (obj.optString("price24hPcnt").toDoubleOrNull() ?: 0.0) * 100.0
                        val vol = obj.optString("volume24h").toDoubleOrNull() ?: 0.0
                        val high = obj.optString("highPrice24h").toDoubleOrNull() ?: p
                        val low = obj.optString("lowPrice24h").toDoubleOrNull() ?: p
                        if (p > 0.0) return GlobalTickerSnapshot(p, ch, vol, high, low, "Bybit Spot")
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun fetchOkxTicker(clean: String): GlobalTickerSnapshot? {
        try {
            val req = Request.Builder()
                .url("https://www.okx.com/api/v5/market/ticker?instId=${clean}-USDT")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val data = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data")
                    if (data != null && data.length() > 0) {
                        val obj = data.getJSONObject(0)
                        val last = obj.optString("last").toDoubleOrNull() ?: 0.0
                        val open24h = obj.optString("open24h").toDoubleOrNull() ?: last
                        val ch = if (open24h > 0.0) ((last - open24h) / open24h) * 100.0 else 0.0
                        val vol = obj.optString("vol24h").toDoubleOrNull() ?: 0.0
                        val high = obj.optString("high24h").toDoubleOrNull() ?: last
                        val low = obj.optString("low24h").toDoubleOrNull() ?: last
                        if (last > 0.0) return GlobalTickerSnapshot(last, ch, vol, high, low, "OKX Spot")
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun fetchKucoinTicker(clean: String): GlobalTickerSnapshot? {
        try {
            val req = Request.Builder()
                .url("https://api.kucoin.com/api/v1/market/stats?symbol=${clean}-USDT")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string() ?: "{}").optJSONObject("data")
                    if (obj != null) {
                        val p = obj.optString("last").toDoubleOrNull() ?: 0.0
                        val ch = (obj.optString("changeRate").toDoubleOrNull() ?: 0.0) * 100.0
                        val vol = obj.optString("vol").toDoubleOrNull() ?: 0.0
                        val high = obj.optString("high").toDoubleOrNull() ?: p
                        val low = obj.optString("low").toDoubleOrNull() ?: p
                        if (p > 0.0) return GlobalTickerSnapshot(p, ch, vol, high, low, "KuCoin Spot")
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun fetchBinanceTicker(clean: String): GlobalTickerSnapshot? {
        try {
            val req = Request.Builder()
                .url("https://api.binance.com/api/v3/ticker/24hr?symbol=${clean}USDT")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string() ?: "{}")
                    val p = obj.optString("lastPrice").toDoubleOrNull() ?: 0.0
                    val ch = obj.optString("priceChangePercent").toDoubleOrNull() ?: 0.0
                    val vol = obj.optString("volume").toDoubleOrNull() ?: 0.0
                    val high = obj.optString("highPrice").toDoubleOrNull() ?: p
                    val low = obj.optString("lowPrice").toDoubleOrNull() ?: p
                    if (p > 0.0) return GlobalTickerSnapshot(p, ch, vol, high, low, "Binance Spot")
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
