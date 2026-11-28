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
    TWELVE_DATA("TWELVE_DATA", "TwelveData (XAU/USD)", "TwelveData (XAU/USD)"),
    OANDA("OANDA", "OANDA v20 (XAU_USD)", "OANDA v20 (XAU_USD)"),
    DUKASCOPY("DUKASCOPY", "Dukascopy (آرشیو)", "Dukascopy (Archive)"),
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
    val isMissingApiKey: Boolean = false,
    val isStale: Boolean = false,
    val isRateLimited: Boolean = false,
    val isAuthError: Boolean = false,
    val isPlanRestricted: Boolean = false,
    val apiKeyStatus: ApiKeyStatus = ApiKeyStatus.UNVERIFIED,
    val cacheStatus: CacheStateStatus = CacheStateStatus.NONE,
    val metadata: MarketDataMetadata? = null,
    val validationReport: CandleValidationReport? = null
)

data class GlobalTickerSnapshot(
    val lastUsdt: Double,
    val change24hPct: Double,
    val volume24h: Double,
    val high24h: Double,
    val low24h: Double,
    val source: String,
    val errorMessage: String? = null,
    val isMissingApiKey: Boolean = false,
    val isStale: Boolean = false,
    val isRateLimited: Boolean = false,
    val isAuthError: Boolean = false,
    val apiKeyStatus: ApiKeyStatus = ApiKeyStatus.UNVERIFIED,
    val cacheStatus: CacheStateStatus = CacheStateStatus.NONE,
    val metadata: MarketDataMetadata? = null
)

/**
 * Unified OHLCV & Ticker repository with strict Gold source priority:
 * 1) Active Live Broker (AWS MT5 / MetaApi)
 * 2) TwelveData Spot XAU/USD (when valid API key exists & not rate-limited)
 * 3) OANDA v20 XAU_USD (when configured & instrument permitted)
 * 4) Dukascopy Local Historical CSV/JSON Archive (backtest/archive only — never treated as Live)
 * 5) XAUT / PAXG Exchange Proxy (OKX / Binance / Bybit / KuCoin) explicitly labeled as Proxy
 * Never fabricates synthetic prices or candles, and never marks expired cache as Live.
 */
class GlobalOhlcvRepository(
    private val nobitexRepo: NobitexRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build(),
    private val metaApiBridgeClient: MetaApiBridgeClient? = null,
    private val metaTraderConfigProvider: () -> MetaTraderBridgeConfig = { MetaTraderBridgeConfig() },
    private val twelveDataApiKeyProvider: () -> String = { BuildConfig.TWELVE_DATA_API_KEY },
    private val oandaApiKeyProvider: () -> String = { BuildConfig.OANDA_API_KEY },
    private val oandaAccountIdProvider: () -> String = { BuildConfig.OANDA_ACCOUNT_ID },
    private val oandaUseLiveProvider: () -> Boolean = { false },
    val dukascopyStore: DukascopyHistoricalStore = DukascopyHistoricalStore()
) {
    private val oandaClient = OandaMarketDataClient(
        httpClient = httpClient,
        apiKeyProvider = oandaApiKeyProvider,
        accountIdProvider = oandaAccountIdProvider,
        useLiveEndpointProvider = oandaUseLiveProvider
    )

    companion object {
        /**
         * Strictly aggregates closed 1-minute OHLCV candles into 3-minute UTC buckets.
         * Requires exactly 3 consecutive 1m bars per bucket and drops incomplete/open buckets.
         */
        fun aggregate1mTo3m(
            oneMinCandles: List<Candle>,
            nowMs: Long = System.currentTimeMillis()
        ): List<Candle> {
            return CandleValidator.aggregate1mTo3mStrict(oneMinCandles, nowMs).candles
        }

        fun maskSecretForLog(raw: String): String {
            val clean = raw.trim()
            if (clean.isEmpty()) return "<empty>"
            if (clean.length <= 6) return "***"
            return "${clean.take(2)}***${clean.takeLast(2)}"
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
    private val tickerCacheTtlMs = 45_000L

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

    private fun isCreditLimitError(statusCode: Int, jsonCode: Int, errMsg: String): Boolean {
        val lower = errMsg.lowercase(Locale.US)
        return statusCode == 429 ||
            jsonCode == 429 ||
            lower.contains("api credits") ||
            lower.contains("run out of api") ||
            lower.contains("rate limit") ||
            lower.contains("credits were used")
    }

    private fun isAuthError(statusCode: Int, jsonCode: Int, errMsg: String): Boolean {
        val lower = errMsg.lowercase(Locale.US)
        return statusCode == 401 ||
            jsonCode == 401 ||
            (lower.contains("apikey") && (lower.contains("invalid") || lower.contains("incorrect") || lower.contains("specified"))) ||
            lower.contains("not authorized")
    }

    private fun isPlanRestrictedError(statusCode: Int, jsonCode: Int, errMsg: String): Boolean {
        val lower = errMsg.lowercase(Locale.US)
        return statusCode == 403 ||
            statusCode == 402 ||
            jsonCode == 403 ||
            lower.contains("grow plan") ||
            lower.contains("pro plan") ||
            lower.contains("ultra plan") ||
            lower.contains("upgrade") ||
            lower.contains("not available with your") ||
            lower.contains("plan") && lower.contains("limit")
    }

    private fun formatTwelveDataCreditMessage(rawErr: String): String {
        return "سقف رایگان TwelveData پر شد ($rawErr). برای دریافت مستقیم بروکر می‌توانید پل AWS MT5 / MetaApi یا OANDA v20 را متصل کنید."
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
        val k = twelveDataApiKeyProvider().trim()
        return k.isNotEmpty() && k != "TWELVE_DATA_API_KEY_DEFAULT_VALUE"
    }

    fun hasValidOandaConfig(): Boolean = oandaClient.hasCredentials()

    fun isGoldSymbol(asset: String): Boolean {
        val c = asset.uppercase(Locale.US).replace("/", "").replace("-", "").trim()
        return c == "XAUUSD" || c == "XAU" || c == "GOLD"
    }

    fun normalizeGoldOrCryptoBase(asset: String): String {
        val upper = asset.uppercase(Locale.US).trim()
        return when {
            isGoldSymbol(upper) -> "XAU/USD"
            upper == "USDT/IRT" -> "USDT/IRT"
            else -> upper.replace("/USDT", "").replace("/USD", "").replace("/", "")
        }
    }

    fun stepSecondsFor(interval: String): Long = when (interval.lowercase(Locale.US)) {
        "1m" -> 60L
        "3m" -> 180L
        "5m" -> 300L
        "15m" -> 900L
        "1h" -> 3600L
        "4h" -> 14400L
        "1d" -> 86400L
        else -> 14400L
    }

    fun normalizeNobitexMarketPrice(rawPrice: Double, marketKey: String): Double {
        if (rawPrice <= 0.0) return 0.0
        val k = marketKey.lowercase(Locale.US)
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
        sourceFilter: ExchangeSource = ExchangeSource.AUTO,
        allowHistoricalArchive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): OhlcvFetchResult {
        val toSec = nowMs / 1000L
        val stepSec = stepSecondsFor(interval)
        val safeLimit = limit.coerceIn(40, 2000)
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
            val attemptNotes = mutableListOf<String>()
            val mtConfig = metaTraderConfigProvider()
            // Priority 1: Active Live Broker (AWS MT5 or MetaApi Cloud)
            if (metaApiBridgeClient != null && mtConfig.preferMetaApiMarketData) {
                val brokerSym = resolveMetaApiBrokerSymbol(cleanAsset, mtConfig.brokerSuffix) ?: "XAUUSD"
                if (mtConfig.hasSelfHostedBridge) {
                    val awsRes = validateAndEnrichBrokerResult(
                        raw = metaApiBridgeClient.fetchSelfHostedCandles(
                            config = mtConfig,
                            brokerSymbol = brokerSym,
                            interval = interval,
                            limit = safeLimit,
                            nowMs = nowMs
                        ),
                        interval = interval,
                        nowMs = nowMs,
                        brokerName = mtConfig.mt5ServerHint.ifBlank { "AWS MT5" },
                        brokerSym = brokerSym
                    )
                    if (!awsRes.isOffline && !awsRes.isStale && awsRes.candles.size >= 20) {
                        return awsRes
                    }
                    awsRes.errorMessage?.let { attemptNotes.add("AWS MT5: $it") }
                }
                if (mtConfig.hasMetaApiCredentials) {
                    val metaRes = validateAndEnrichBrokerResult(
                        raw = metaApiBridgeClient.fetchHistoricalCandles(
                            config = mtConfig,
                            brokerSymbol = brokerSym,
                            interval = interval,
                            limit = safeLimit,
                            nowMs = nowMs
                        ),
                        interval = interval,
                        nowMs = nowMs,
                        brokerName = "MetaApi Cloud (${mtConfig.mt5ServerHint.ifBlank { "MT5" }})",
                        brokerSym = brokerSym
                    )
                    if (!metaRes.isOffline && !metaRes.isStale && metaRes.candles.size >= 20) {
                        return metaRes
                    }
                    metaRes.errorMessage?.let { attemptNotes.add("MetaApi: $it") }
                }
            }

            // Priority 2: TwelveData Real Spot XAU/USD BEFORE Proxy
            if (hasValidTwelveDataKey() && !isTwelveDataRateLimited(nowMs)) {
                val tdRes = fetchTwelveDataCandles(
                    tdSymbol = "XAU/USD",
                    interval = interval,
                    limit = safeLimit,
                    nowMs = nowMs
                )
                if (!tdRes.isOffline && !tdRes.isStale && tdRes.candles.size >= 20) {
                    return tdRes
                }
                tdRes.errorMessage?.let { attemptNotes.add("TwelveData: $it") }
            }

            // Priority 3: OANDA v20 XAU_USD if configured
            if (oandaClient.hasCredentials()) {
                val oandaRes = oandaClient.fetchXauUsdCandles(interval, safeLimit, nowMs)
                if (!oandaRes.isOffline && !oandaRes.isStale && oandaRes.candles.size >= 20) {
                    return oandaRes
                }
                oandaRes.errorMessage?.let { attemptNotes.add("OANDA: $it") }
            }

            // Priority 4 (Historical / Backtest mode only): Dukascopy Local CSV/JSON Archive
            if (allowHistoricalArchive) {
                val dukasRes = dukascopyStore.fetchHistoricalResult(interval, safeLimit, nowMs)
                if (!dukasRes.isOffline && dukasRes.candles.size >= 20) {
                    return dukasRes
                }
            }

            // Priority 5: XAUT / PAXG Exchange Proxy (strictly marked Proxy, never disguised as Spot XAU/USD)
            val goldProxyRes = fetchGoldExchangeCandles(
                preferredExchange = null,
                interval = interval,
                limit = safeLimit,
                nowMs = nowMs
            )
            if (!goldProxyRes.isOffline && goldProxyRes.candles.size >= 20) {
                val combinedNote = if (attemptNotes.isNotEmpty()) {
                    "فید اصلی Spot XAU/USD در دسترس نبود (${attemptNotes.joinToString(" | ")})؛ جایگزین Proxy فعال شد."
                } else {
                    goldProxyRes.errorMessage
                }
                return goldProxyRes.copy(errorMessage = combinedNote)
            }

            return OhlcvFetchResult(
                candles = emptyList(),
                source = "XAU/USD Unavailable",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = if (attemptNotes.isNotEmpty()) {
                    "داده XAU/USD از منابع اولویت‌دار دریافت نشد: ${attemptNotes.joinToString(" | ")}"
                } else {
                    goldProxyRes.errorMessage ?: "داده XAU/USD در دسترس نیست (Data Unavailable)."
                },
                metadata = unavailableMetadata("XAU/USD", nowMs)
            )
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

        fetchBybitPaginated(cleanAsset, interval, safeLimit, nowMs)?.let { validated ->
            return buildCryptoOhlcvResult(cleanAsset, validated, "Bybit Spot OHLCV", "Bybit", nowMs)
        }
        fetchOkxPaginated(cleanAsset, interval, safeLimit, nowMs)?.let { validated ->
            return buildCryptoOhlcvResult(cleanAsset, validated, "OKX Spot OHLCV", "OKX", nowMs)
        }
        fetchKucoin(cleanAsset, interval, fromSec, toSec, safeLimit, nowMs)?.let { validated ->
            return buildCryptoOhlcvResult(cleanAsset, validated, "KuCoin OHLCV", "KuCoin", nowMs)
        }
        fetchBinance(cleanAsset, interval, safeLimit, nowMs)?.let { validated ->
            return buildCryptoOhlcvResult(cleanAsset, validated, "Binance OHLCV", "Binance", nowMs)
        }

        return OhlcvFetchResult(
            candles = emptyList(),
            source = "Offline",
            fetchedAtMs = nowMs,
            isOffline = true,
            errorMessage = "دریافت کندل برای $cleanAsset از صرافی‌های جهانی ممکن نشد.",
            metadata = unavailableMetadata(cleanAsset, nowMs)
        )
    }

    private fun validateAndEnrichBrokerResult(
        raw: OhlcvFetchResult,
        interval: String,
        nowMs: Long,
        brokerName: String,
        brokerSym: String
    ): OhlcvFetchResult {
        if (raw.candles.isEmpty()) return raw
        val validated = CandleValidator.validateSeries(
            rawCandles = raw.candles,
            interval = interval,
            nowMs = nowMs,
            dropIncompleteTrailingBar = true,
            marketType = GoldMarketType.CFD_BROKER
        )
        val hasVol = validated.candles.any { it.volume > 0.0 }
        val staleFlag = raw.isStale || raw.isOffline || validated.report.isStale
        val meta = MarketDataMetadata(
            requestedSymbol = "XAU/USD",
            actualSourceSymbol = brokerSym,
            sourceProvider = brokerName,
            exchangeOrBroker = brokerName,
            marketType = GoldMarketType.CFD_BROKER,
            priceBasis = PriceBasis.BID_ASK,
            quoteCurrency = "USD",
            volumeType = if (hasVol) VolumeType.TICK_VOLUME else VolumeType.UNAVAILABLE,
            volumeQuality = if (hasVol) VolumeDataQuality.TICK_ONLY else VolumeDataQuality.MISSING_OR_ZERO,
            candleTimestampUtcMs = validated.candles.lastOrNull()?.timestamp ?: 0L,
            fetchedAtUtcMs = raw.fetchedAtMs,
            isLive = !staleFlag,
            isStale = staleFlag,
            isProxy = false,
            dataQuality = when {
                staleFlag -> DataQualityLevel.STALE_CACHE
                validated.report.gapCount > 0 -> DataQualityLevel.INCOMPLETE
                else -> DataQualityLevel.BROKER_LIVE
            }
        )
        return raw.copy(
            candles = validated.candles,
            isStale = staleFlag,
            isOffline = raw.isOffline || validated.candles.size < 20,
            metadata = meta,
            validationReport = validated.report
        )
    }

    private fun buildCryptoOhlcvResult(
        cleanAsset: String,
        validated: ValidatedCandleSeries,
        sourceLabel: String,
        exchangeName: String,
        nowMs: Long
    ): OhlcvFetchResult {
        val hasVol = validated.candles.any { it.volume > 0.0 }
        val meta = MarketDataMetadata(
            requestedSymbol = cleanAsset,
            actualSourceSymbol = "${cleanAsset}USDT",
            sourceProvider = exchangeName,
            exchangeOrBroker = exchangeName,
            marketType = GoldMarketType.CRYPTO_PROXY,
            priceBasis = PriceBasis.LAST,
            quoteCurrency = "USDT",
            volumeType = if (hasVol) VolumeType.REAL_EXCHANGE else VolumeType.UNAVAILABLE,
            volumeQuality = if (hasVol) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
            candleTimestampUtcMs = validated.candles.lastOrNull()?.timestamp ?: 0L,
            fetchedAtUtcMs = nowMs,
            isLive = !validated.report.isStale,
            isStale = validated.report.isStale,
            isProxy = false,
            dataQuality = if (validated.report.isStale) DataQualityLevel.STALE_CACHE else DataQualityLevel.VERIFIED_SPOT
        )
        return OhlcvFetchResult(
            candles = validated.candles,
            source = sourceLabel,
            fetchedAtMs = nowMs,
            isOffline = false,
            isStale = validated.report.isStale,
            apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
            cacheStatus = CacheStateStatus.FRESH_LIVE,
            metadata = meta,
            validationReport = validated.report
        )
    }

    private fun unavailableMetadata(sym: String, nowMs: Long) = MarketDataMetadata(
        requestedSymbol = sym,
        actualSourceSymbol = "--",
        sourceProvider = "Offline",
        exchangeOrBroker = "--",
        marketType = GoldMarketType.UNAVAILABLE,
        priceBasis = PriceBasis.UNKNOWN,
        quoteCurrency = "USD",
        volumeType = VolumeType.UNAVAILABLE,
        volumeQuality = VolumeDataQuality.MISSING_OR_ZERO,
        candleTimestampUtcMs = 0L,
        fetchedAtUtcMs = nowMs,
        isLive = false,
        isStale = false,
        isProxy = false,
        dataQuality = DataQualityLevel.UNAVAILABLE
    )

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
                        errorMessage = "نماد اونس جهانی طلا (XAU/USD) در صرافی نوبیتکس پشتیبانی نمی‌شود.",
                        metadata = unavailableMetadata(cleanAsset, nowMs)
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
                if (cleanAsset == "USDT/IRT") return unsupportedResult(cleanAsset, "Bybit", nowMs)
                if (cleanAsset == "XAU/USD") return fetchGoldExchangeCandles(ExchangeSource.BYBIT, interval, safeLimit, nowMs)
                val validated = fetchBybitPaginated(cleanAsset, interval, safeLimit, nowMs)
                if (validated != null) buildCryptoOhlcvResult(cleanAsset, validated, "Bybit Spot OHLCV", "Bybit", nowMs)
                else unreachableResult(cleanAsset, "Bybit", nowMs)
            }
            ExchangeSource.OKX -> {
                if (cleanAsset == "USDT/IRT") return unsupportedResult(cleanAsset, "OKX", nowMs)
                if (cleanAsset == "XAU/USD") return fetchGoldExchangeCandles(ExchangeSource.OKX, interval, safeLimit, nowMs)
                val validated = fetchOkxPaginated(cleanAsset, interval, safeLimit, nowMs)
                if (validated != null) buildCryptoOhlcvResult(cleanAsset, validated, "OKX Spot OHLCV", "OKX", nowMs)
                else unreachableResult(cleanAsset, "OKX", nowMs)
            }
            ExchangeSource.KUCOIN -> {
                if (cleanAsset == "USDT/IRT") return unsupportedResult(cleanAsset, "KuCoin", nowMs)
                if (cleanAsset == "XAU/USD") return fetchGoldExchangeCandles(ExchangeSource.KUCOIN, interval, safeLimit, nowMs)
                val validated = fetchKucoin(cleanAsset, interval, fromSec, toSec, safeLimit, nowMs)
                if (validated != null) buildCryptoOhlcvResult(cleanAsset, validated, "KuCoin OHLCV", "KuCoin", nowMs)
                else unreachableResult(cleanAsset, "KuCoin", nowMs)
            }
            ExchangeSource.BINANCE -> {
                if (cleanAsset == "USDT/IRT") return unsupportedResult(cleanAsset, "Binance", nowMs)
                if (cleanAsset == "XAU/USD") return fetchGoldExchangeCandles(ExchangeSource.BINANCE, interval, safeLimit, nowMs)
                val validated = fetchBinance(cleanAsset, interval, safeLimit, nowMs)
                if (validated != null) buildCryptoOhlcvResult(cleanAsset, validated, "Binance OHLCV", "Binance", nowMs)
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
                        errorMessage = "برای دریافت کندل از بروکر AronMarkets، آدرس سرور AWS MT5 (یا MetaApi) را در تب پارامترها وارد کنید.",
                        metadata = unavailableMetadata(cleanAsset, nowMs)
                    )
                }
                val raw = if (mtConfig.hasSelfHostedBridge) {
                    metaApiBridgeClient.fetchSelfHostedCandles(mtConfig, brokerSym, interval, safeLimit, nowMs)
                } else {
                    metaApiBridgeClient.fetchHistoricalCandles(mtConfig, brokerSym, interval, safeLimit, nowMs)
                }
                validateAndEnrichBrokerResult(raw, interval, nowMs, mtConfig.mt5ServerHint.ifBlank { "MetaApi MT5" }, brokerSym)
            }
            ExchangeSource.TWELVE_DATA -> {
                if (cleanAsset == "USDT/IRT") return unsupportedResult(cleanAsset, "TwelveData", nowMs)
                val tdSym = if (cleanAsset == "XAU/USD") "XAU/USD" else "$cleanAsset/USD"
                fetchTwelveDataCandles(tdSym, interval, safeLimit, nowMs)
            }
            ExchangeSource.OANDA -> {
                if (cleanAsset != "XAU/USD") return unsupportedResult(cleanAsset, "OANDA v20", nowMs)
                oandaClient.fetchXauUsdCandles(interval, safeLimit, nowMs)
            }
            ExchangeSource.DUKASCOPY -> {
                if (cleanAsset != "XAU/USD") return unsupportedResult(cleanAsset, "Dukascopy Archive", nowMs)
                dukascopyStore.fetchHistoricalResult(interval, safeLimit, nowMs)
            }
            ExchangeSource.AUTO -> unreachableResult(cleanAsset, "Auto", nowMs)
        }
    }

    private fun unsupportedResult(asset: String, sourceLabel: String, nowMs: Long) = OhlcvFetchResult(
        candles = emptyList(),
        source = sourceLabel,
        fetchedAtMs = nowMs,
        isOffline = true,
        errorMessage = "نماد $asset در منبع انتخابی ($sourceLabel) پشتیبانی نمی‌شود.",
        metadata = unavailableMetadata(asset, nowMs)
    )

    private fun unreachableResult(asset: String, sourceLabel: String, nowMs: Long) = OhlcvFetchResult(
        candles = emptyList(),
        source = sourceLabel,
        fetchedAtMs = nowMs,
        isOffline = true,
        errorMessage = "داده کندلی $asset از $sourceLabel قابل دریافت نیست (مسدودی یا عدم پشتیبانی).",
        metadata = unavailableMetadata(asset, nowMs)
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
        val nobitexRes = when (interval.lowercase(Locale.US)) {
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
                    parsed.add(Candle(ts, o, h, l, c, v))
                }
                val validated = CandleValidator.validateSeries(
                    rawCandles = parsed,
                    interval = interval,
                    nowMs = nowMs,
                    dropIncompleteTrailingBar = true,
                    marketType = GoldMarketType.CRYPTO_PROXY
                )
                if (validated.candles.size >= 20) {
                    return OhlcvFetchResult(
                        candles = validated.candles.takeLast(safeLimit),
                        source = if (connState.isLive) "Nobitex UDF" else "Nobitex UDF (Stale Cache)",
                        fetchedAtMs = nowMs,
                        isOffline = !connState.isLive,
                        isStale = !connState.isLive || validated.report.isStale,
                        validationReport = validated.report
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
        val clean = raw.trim()
        if (clean.isEmpty()) return 0L
        val utc = TimeZone.getTimeZone("UTC")
        return try {
            val pattern = when {
                clean.length <= 10 -> "yyyy-MM-dd"
                clean.contains("T") && clean.endsWith("Z") -> "yyyy-MM-dd'T'HH:mm:ss'Z'"
                clean.contains("T") -> "yyyy-MM-dd'T'HH:mm:ss"
                else -> "yyyy-MM-dd HH:mm:ss"
            }
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = utc
                isLenient = false
            }.parse(clean)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun fetchTwelveDataCandles(
        tdSymbol: String,
        interval: String,
        limit: Int,
        nowMs: Long = System.currentTimeMillis()
    ): OhlcvFetchResult {
        if (!hasValidTwelveDataKey()) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "TwelveData",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "کلید API سایت TwelveData در پنل Secrets تنظیم نشده است.",
                isMissingApiKey = true,
                apiKeyStatus = ApiKeyStatus.MISSING_OR_DEFAULT,
                metadata = unavailableMetadata(tdSymbol, nowMs)
            )
        }

        val isAggregated3m = interval.equals("3m", ignoreCase = true)
        val tdInterval = when (interval.lowercase(Locale.US)) {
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
                return cached.result.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
            }
            if (nowMs < twelveDataRateLimitUntilMs) {
                val msg = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                val stale = cached?.result?.takeIf { it.candles.isNotEmpty() }
                if (stale != null) {
                    return stale.copy(
                        source = "TwelveData (Stale Cache)",
                        isOffline = true,
                        isStale = true,
                        isRateLimited = true,
                        apiKeyStatus = ApiKeyStatus.RATE_LIMITED_429,
                        cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                        metadata = stale.metadata?.copy(
                            isLive = false,
                            isStale = true,
                            dataQuality = DataQualityLevel.STALE_CACHE
                        ),
                        errorMessage = msg
                    )
                }
                return OhlcvFetchResult(
                    candles = emptyList(),
                    source = "TwelveData (محدودیت نرخ 429)",
                    fetchedAtMs = nowMs,
                    isOffline = true,
                    isRateLimited = true,
                    apiKeyStatus = ApiKeyStatus.RATE_LIMITED_429,
                    errorMessage = msg,
                    metadata = unavailableMetadata(tdSymbol, nowMs)
                )
            }
        }

        return try {
            val apiKey = twelveDataApiKeyProvider().trim()
            val encodedSym = tdSymbol.replace("/", "%2F")
            val url = "https://api.twelvedata.com/time_series?symbol=$encodedSym&interval=$tdInterval&outputsize=$requestOutputSize&timezone=UTC&apikey=$apiKey"
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android; Mobile)").build()
            httpClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string() ?: "{}"
                val json = JSONObject(bodyStr)
                val jsonStatus = json.optString("status")
                val jsonCode = json.optInt("code", resp.code)

                if (!resp.isSuccessful || jsonStatus == "error") {
                    val errMsg = json.optString("message").ifBlank { "HTTP ${resp.code}" }
                    val authErr = isAuthError(resp.code, jsonCode, errMsg)
                    val creditErr = isCreditLimitError(resp.code, jsonCode, errMsg)
                    val planErr = isPlanRestrictedError(resp.code, jsonCode, errMsg)

                    val keyStatus = when {
                        authErr -> ApiKeyStatus.INVALID_401_403
                        creditErr -> ApiKeyStatus.RATE_LIMITED_429
                        planErr -> ApiKeyStatus.PLAN_RESTRICTED
                        else -> ApiKeyStatus.UNVERIFIED
                    }
                    val displayErr = when {
                        authErr -> "کلید API سایت TwelveData نامعتبر است (401/403): $errMsg"
                        creditErr -> {
                            twelveDataRateLimitUntilMs = nowMs + 65_000L
                            lastTwelveDataRateLimitMsg = errMsg
                            formatTwelveDataCreditMessage(errMsg)
                        }
                        planErr -> "محدودیت پلن اشتراک TwelveData ($jsonCode): $errMsg"
                        else -> "خطای TwelveData ($jsonCode): $errMsg"
                    }

                    val stale = twelveDataOhlcvCache[cacheKey]?.result?.takeIf { it.candles.isNotEmpty() }
                    if (stale != null) {
                        return stale.copy(
                            source = "TwelveData (Stale Cache)",
                            isOffline = true,
                            isStale = true,
                            isRateLimited = creditErr,
                            isAuthError = authErr,
                            isPlanRestricted = planErr,
                            apiKeyStatus = keyStatus,
                            cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                            metadata = stale.metadata?.copy(
                                isLive = false,
                                isStale = true,
                                dataQuality = DataQualityLevel.STALE_CACHE
                            ),
                            errorMessage = displayErr
                        )
                    }
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "TwelveData",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        isRateLimited = creditErr,
                        isAuthError = authErr,
                        isPlanRestricted = planErr,
                        apiKeyStatus = keyStatus,
                        errorMessage = displayErr,
                        metadata = unavailableMetadata(tdSymbol, nowMs)
                    )
                }

                val metaObj = json.optJSONObject("meta")
                val metaSymbol = metaObj?.optString("symbol").orEmpty().ifBlank { tdSymbol }
                val metaQuote = metaObj?.optString("currency_quote").orEmpty().ifBlank { "USD" }
                val metaExchange = metaObj?.optString("exchange").orEmpty().ifBlank { "TwelveData Spot FX" }
                val values = json.optJSONArray("values")

                if (values == null || values.length() == 0) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "TwelveData",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        apiKeyStatus = ApiKeyStatus.VALID,
                        errorMessage = "پاسخ کندلی برای $tdSymbol از TwelveData خالی بود.",
                        metadata = unavailableMetadata(tdSymbol, nowMs)
                    )
                }

                val parsed = ArrayList<Candle>(values.length())
                for (i in 0 until values.length()) {
                    val row = values.optJSONObject(i) ?: continue
                    val ts = parseTwelveDataDatetime(row.optString("datetime"))
                    val o = row.optString("open").toDoubleOrNull() ?: Double.NaN
                    val h = row.optString("high").toDoubleOrNull() ?: Double.NaN
                    val l = row.optString("low").toDoubleOrNull() ?: Double.NaN
                    val c = row.optString("close").toDoubleOrNull() ?: Double.NaN
                    val v = row.optString("volume").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                    parsed.add(Candle(ts, o, h, l, c, v))
                }

                val isGold = isGoldSymbol(tdSymbol)
                val marketType = if (isGold) GoldMarketType.SPOT_FX else GoldMarketType.CRYPTO_PROXY

                val (finalCandles, validationReport) = if (isAggregated3m) {
                    val agg = CandleValidator.aggregate1mTo3mStrict(parsed, nowMs)
                    agg.candles.takeLast(limit) to agg.report
                } else {
                    val v = CandleValidator.validateSeries(
                        rawCandles = parsed,
                        interval = interval,
                        nowMs = nowMs,
                        dropIncompleteTrailingBar = true,
                        marketType = marketType
                    )
                    v.candles.takeLast(limit) to v.report
                }

                if (finalCandles.size < 20) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "TwelveData",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        apiKeyStatus = ApiKeyStatus.VALID,
                        errorMessage = "تعداد کندل معتبر برای $tdSymbol در TwelveData کافی نیست (${finalCandles.size} از حداقل ۲۰).",
                        validationReport = validationReport,
                        metadata = unavailableMetadata(tdSymbol, nowMs)
                    )
                }

                val hasFinitePositiveVolume = !isGold && finalCandles.any { it.volume > 0.0 }
                val meta = MarketDataMetadata(
                    requestedSymbol = tdSymbol,
                    actualSourceSymbol = metaSymbol,
                    sourceProvider = "TwelveData",
                    exchangeOrBroker = metaExchange,
                    marketType = marketType,
                    priceBasis = PriceBasis.MID,
                    quoteCurrency = metaQuote,
                    volumeType = if (hasFinitePositiveVolume) VolumeType.REAL_EXCHANGE else VolumeType.UNAVAILABLE,
                    volumeQuality = if (hasFinitePositiveVolume) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
                    candleTimestampUtcMs = finalCandles.last().timestamp,
                    fetchedAtUtcMs = nowMs,
                    isLive = !validationReport.isStale,
                    isStale = validationReport.isStale,
                    isProxy = false,
                    dataQuality = when {
                        validationReport.isStale -> DataQualityLevel.STALE_CACHE
                        validationReport.gapCount > 0 -> DataQualityLevel.INCOMPLETE
                        else -> DataQualityLevel.VERIFIED_SPOT
                    },
                    priceBasisWarningFa = "قیمت دریافتی TwelveData بر مبنای Mid است؛ برای اجرای واقعی سفارش، قیمت Ask/Bid و اسپرد بروکر اعمال می‌شود.",
                    priceBasisWarningEn = "TwelveData prices reflect MID basis, not executable broker Bid/Ask."
                )

                val res = OhlcvFetchResult(
                    candles = finalCandles,
                    source = if (isAggregated3m) "TwelveData ($metaSymbol • 1m→3m)" else "TwelveData ($metaSymbol)",
                    fetchedAtMs = nowMs,
                    isOffline = validationReport.isStale,
                    isStale = validationReport.isStale,
                    apiKeyStatus = ApiKeyStatus.VALID,
                    cacheStatus = CacheStateStatus.FRESH_LIVE,
                    metadata = meta,
                    validationReport = validationReport,
                    errorMessage = if (validationReport.isStale) validationReport.errors.firstOrNull() else null
                )
                synchronized(twelveDataLock) {
                    twelveDataOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                }
                res
            }
        } catch (e: Exception) {
            val stale = twelveDataOhlcvCache[cacheKey]?.result?.takeIf { it.candles.isNotEmpty() }
            if (stale != null) {
                return stale.copy(
                    source = "TwelveData (Stale Cache)",
                    isOffline = true,
                    isStale = true,
                    cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                    metadata = stale.metadata?.copy(isLive = false, isStale = true, dataQuality = DataQualityLevel.STALE_CACHE),
                    errorMessage = "خطای شبکه TwelveData: ${e.message ?: "نامشخص"}"
                )
            }
            OhlcvFetchResult(
                candles = emptyList(),
                source = "TwelveData",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "عدم دسترسی به TwelveData: ${e.message ?: "خطای شبکه"}",
                metadata = unavailableMetadata(tdSymbol, nowMs)
            )
        }
    }

    private fun fetchBybitPaginated(asset: String, interval: String, limit: Int, nowMs: Long): ValidatedCandleSeries? {
        return try {
            val bybitInterval = when (interval.lowercase(Locale.US)) {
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
                        val o = row.optString(1).toDoubleOrNull() ?: Double.NaN
                        val h = row.optString(2).toDoubleOrNull() ?: Double.NaN
                        val l = row.optString(3).toDoubleOrNull() ?: Double.NaN
                        val c = row.optString(4).toDoubleOrNull() ?: Double.NaN
                        val v = row.optString(5).toDoubleOrNull() ?: 0.0
                        collected.add(Candle(ts, o, h, l, c, v))
                        if (ts > 0L && ts < minTs) minTs = ts
                    }
                    endCursorMs = if (minTs == Long.MAX_VALUE) null else minTs
                }
                if (endCursorMs == null || collected.size >= limit) break
            }
            val validated = CandleValidator.validateSeries(
                rawCandles = collected,
                interval = interval,
                nowMs = nowMs,
                dropIncompleteTrailingBar = true,
                marketType = GoldMarketType.CRYPTO_PROXY
            )
            if (validated.candles.size >= 40) {
                validated.copy(candles = validated.candles.takeLast(limit))
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchOkxPaginated(asset: String, interval: String, limit: Int, nowMs: Long): ValidatedCandleSeries? {
        return try {
            val okxBar = when (interval.lowercase(Locale.US)) {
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
                        val o = row.optString(1).toDoubleOrNull() ?: Double.NaN
                        val h = row.optString(2).toDoubleOrNull() ?: Double.NaN
                        val l = row.optString(3).toDoubleOrNull() ?: Double.NaN
                        val c = row.optString(4).toDoubleOrNull() ?: Double.NaN
                        val v = row.optString(5).toDoubleOrNull() ?: 0.0
                        allOkx.add(Candle(ts, o, h, l, c, v))
                        if (ts > 0L && ts < oldestTs) oldestTs = ts
                    }
                }
                if (!ok || oldestTs == Long.MAX_VALUE || allOkx.size >= limit) break
                afterCursor = oldestTs
            }
            val validated = CandleValidator.validateSeries(
                rawCandles = allOkx,
                interval = interval,
                nowMs = nowMs,
                dropIncompleteTrailingBar = true,
                marketType = GoldMarketType.CRYPTO_PROXY
            )
            if (validated.candles.size >= 40) {
                validated.copy(candles = validated.candles.takeLast(limit))
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchKucoin(
        asset: String,
        interval: String,
        fromSec: Long,
        toSec: Long,
        limit: Int,
        nowMs: Long
    ): ValidatedCandleSeries? {
        return try {
            val kcType = when (interval.lowercase(Locale.US)) {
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
                    val o = item.optString(1).toDoubleOrNull() ?: Double.NaN
                    val c = item.optString(2).toDoubleOrNull() ?: Double.NaN
                    val h = item.optString(3).toDoubleOrNull() ?: Double.NaN
                    val l = item.optString(4).toDoubleOrNull() ?: Double.NaN
                    val v = item.optString(5).toDoubleOrNull() ?: 0.0
                    parsed.add(Candle(tSec * 1000L, o, h, l, c, v))
                }
                val validated = CandleValidator.validateSeries(
                    rawCandles = parsed,
                    interval = interval,
                    nowMs = nowMs,
                    dropIncompleteTrailingBar = true,
                    marketType = GoldMarketType.CRYPTO_PROXY
                )
                if (validated.candles.size >= 40) {
                    validated.copy(candles = validated.candles.takeLast(limit))
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchBinance(asset: String, interval: String, limit: Int, nowMs: Long): ValidatedCandleSeries? {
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
                    val o = k.optString(1).toDoubleOrNull() ?: Double.NaN
                    val h = k.optString(2).toDoubleOrNull() ?: Double.NaN
                    val l = k.optString(3).toDoubleOrNull() ?: Double.NaN
                    val c = k.optString(4).toDoubleOrNull() ?: Double.NaN
                    val v = k.optString(5).toDoubleOrNull() ?: 0.0
                    parsed.add(Candle(t, o, h, l, c, v))
                }
                val validated = CandleValidator.validateSeries(
                    rawCandles = parsed,
                    interval = interval,
                    nowMs = nowMs,
                    dropIncompleteTrailingBar = true,
                    marketType = GoldMarketType.CRYPTO_PROXY
                )
                if (validated.candles.size >= 40) {
                    validated.copy(candles = validated.candles.takeLast(limit))
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun fetchTwelveDataTicker(symbol: String, nowMs: Long = System.currentTimeMillis()): GlobalTickerSnapshot? {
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
                isMissingApiKey = true,
                apiKeyStatus = ApiKeyStatus.MISSING_OR_DEFAULT,
                metadata = unavailableMetadata(tdSymbol, nowMs)
            )
        }
        synchronized(twelveDataLock) {
            val cached = twelveDataTickerCache[tdSymbol]
            if (cached != null && (nowMs - cached.fetchedAtMs) <= tickerCacheTtlMs && cached.snapshot.lastUsdt > 0.0) {
                return cached.snapshot.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
            }
            if (nowMs < twelveDataRateLimitUntilMs) {
                val msg = formatTwelveDataCreditMessage(lastTwelveDataRateLimitMsg)
                val stale = cached?.snapshot?.takeIf { it.lastUsdt > 0.0 }
                if (stale != null) {
                    return stale.copy(
                        source = "TwelveData (Stale Cache)",
                        isStale = true,
                        isRateLimited = true,
                        apiKeyStatus = ApiKeyStatus.RATE_LIMITED_429,
                        cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                        metadata = stale.metadata?.copy(isLive = false, isStale = true, dataQuality = DataQualityLevel.STALE_CACHE),
                        errorMessage = msg
                    )
                }
                return GlobalTickerSnapshot(
                    0.0, 0.0, 0.0, 0.0, 0.0,
                    "TwelveData (محدودیت نرخ 429)",
                    errorMessage = msg,
                    isRateLimited = true,
                    apiKeyStatus = ApiKeyStatus.RATE_LIMITED_429
                )
            }
        }
        return try {
            val apiKey = twelveDataApiKeyProvider().trim()
            val encodedSym = tdSymbol.replace("/", "%2F")
            val req = Request.Builder()
                .url("https://api.twelvedata.com/quote?symbol=$encodedSym&apikey=$apiKey")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val jsonCode = obj.optInt("code", resp.code)
                if (!resp.isSuccessful || obj.optString("status") == "error") {
                    val errMsg = obj.optString("message").ifBlank { "HTTP ${resp.code}" }
                    val authErr = isAuthError(resp.code, jsonCode, errMsg)
                    val creditErr = isCreditLimitError(resp.code, jsonCode, errMsg)
                    val planErr = isPlanRestrictedError(resp.code, jsonCode, errMsg)
                    val keyStatus = when {
                        authErr -> ApiKeyStatus.INVALID_401_403
                        creditErr -> ApiKeyStatus.RATE_LIMITED_429
                        planErr -> ApiKeyStatus.PLAN_RESTRICTED
                        else -> ApiKeyStatus.UNVERIFIED
                    }
                    val displayErr = when {
                        authErr -> "کلید API سایت TwelveData نامعتبر است (401/403): $errMsg"
                        creditErr -> {
                            twelveDataRateLimitUntilMs = nowMs + 65_000L
                            lastTwelveDataRateLimitMsg = errMsg
                            formatTwelveDataCreditMessage(errMsg)
                        }
                        else -> errMsg
                    }
                    val stale = twelveDataTickerCache[tdSymbol]?.snapshot
                    if (stale != null && stale.lastUsdt > 0.0) {
                        return stale.copy(
                            source = "TwelveData (Stale Cache)",
                            isStale = true,
                            isRateLimited = creditErr,
                            isAuthError = authErr,
                            apiKeyStatus = keyStatus,
                            cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                            metadata = stale.metadata?.copy(isLive = false, isStale = true, dataQuality = DataQualityLevel.STALE_CACHE),
                            errorMessage = displayErr
                        )
                    }
                    return GlobalTickerSnapshot(
                        0.0, 0.0, 0.0, 0.0, 0.0,
                        "TwelveData",
                        errorMessage = displayErr,
                        isRateLimited = creditErr,
                        isAuthError = authErr,
                        apiKeyStatus = keyStatus
                    )
                }
                val close = obj.optString("close").toDoubleOrNull() ?: 0.0
                val chPct = obj.optString("percent_change").toDoubleOrNull() ?: 0.0
                val high = obj.optString("high").toDoubleOrNull() ?: close
                val low = obj.optString("low").toDoubleOrNull() ?: close
                val vol = obj.optString("volume").toDoubleOrNull() ?: 0.0
                val quoteTs = obj.optLong("timestamp", 0L).let { if (it > 0L) it * 1000L else parseTwelveDataDatetime(obj.optString("datetime")).takeIf { t -> t > 0L } ?: nowMs }
                val actualSym = obj.optString("symbol").ifBlank { tdSymbol }
                if (close > 0.0) {
                    val isGold = isGoldSymbol(tdSymbol)
                    val meta = MarketDataMetadata(
                        requestedSymbol = tdSymbol,
                        actualSourceSymbol = actualSym,
                        sourceProvider = "TwelveData",
                        exchangeOrBroker = obj.optString("exchange").ifBlank { "TwelveData Spot FX" },
                        marketType = if (isGold) GoldMarketType.SPOT_FX else GoldMarketType.CRYPTO_PROXY,
                        priceBasis = PriceBasis.MID,
                        quoteCurrency = obj.optString("currency").ifBlank { "USD" },
                        volumeType = if (!isGold && vol > 0.0) VolumeType.REAL_EXCHANGE else VolumeType.UNAVAILABLE,
                        volumeQuality = if (!isGold && vol > 0.0) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
                        candleTimestampUtcMs = quoteTs,
                        fetchedAtUtcMs = nowMs,
                        isLive = true,
                        isStale = false,
                        isProxy = false,
                        dataQuality = DataQualityLevel.VERIFIED_SPOT,
                        priceBasisWarningFa = "قیمت TwelveData بر مبنای Mid است؛ قیمت اجرایی Buy/Sell بروکر دارای اسپرد است.",
                        priceBasisWarningEn = "TwelveData quote uses MID basis (non-executable)."
                    )
                    val snap = GlobalTickerSnapshot(
                        lastUsdt = close,
                        change24hPct = chPct,
                        volume24h = vol,
                        high24h = high,
                        low24h = low,
                        source = "TwelveData ($actualSym)",
                        apiKeyStatus = ApiKeyStatus.VALID,
                        cacheStatus = CacheStateStatus.FRESH_LIVE,
                        metadata = meta
                    )
                    synchronized(twelveDataLock) {
                        twelveDataTickerCache[tdSymbol] = CachedTickerEntry(nowMs, snap)
                    }
                    snap
                } else {
                    GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "TwelveData", errorMessage = "پاسخ خالی از TwelveData", apiKeyStatus = ApiKeyStatus.VALID)
                }
            }
        } catch (e: Exception) {
            GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "TwelveData", errorMessage = e.message)
        }
    }

    /**
     * Independent real REST probe for XAUUSD DATA DIAGNOSTICS `Test Data Connection`.
     * Never exposes raw API keys in UI or logs.
     */
    suspend fun testGoldDataConnection(
        selectedSource: ExchangeSource,
        interval: String = "15m",
        nowMs: Long = System.currentTimeMillis()
    ): GoldDiagnosticsState {
        return when (selectedSource) {
            ExchangeSource.TWELVE_DATA -> probeTwelveDataDiagnostics(interval, nowMs)
            ExchangeSource.OANDA -> {
                val res = oandaClient.fetchXauUsdCandles(interval, 60, nowMs)
                buildDiagnosticsFromFetchResult("XAU/USD", res, nowMs)
            }
            ExchangeSource.DUKASCOPY -> {
                val res = dukascopyStore.fetchHistoricalResult(interval, 500, nowMs)
                buildDiagnosticsFromFetchResult("XAU/USD", res, nowMs)
            }
            else -> {
                val res = fetchOhlcvCandles("XAU/USD", interval, 100, sourceFilter = selectedSource)
                buildDiagnosticsFromFetchResult("XAU/USD", res, nowMs)
            }
        }
    }

    private fun probeTwelveDataDiagnostics(interval: String, nowMs: Long): GoldDiagnosticsState {
        if (!hasValidTwelveDataKey()) {
            return GoldDiagnosticsState(
                requestedSymbol = "XAU/USD",
                sourceProvider = "TwelveData",
                apiKeyStatus = ApiKeyStatus.MISSING_OR_DEFAULT,
                connectionStatus = "تنظیم نشده",
                freshnessStatus = FreshnessStatus.OFFLINE,
                lastErrorMessage = "کلید TWELVE_DATA_API_KEY در AI Studio Secrets تنظیم نشده است.",
                lastTestResultMessage = "کلید TwelveData تنظیم نشده است.",
                lastTestSucceeded = false
            )
        }
        val apiKey = twelveDataApiKeyProvider().trim()
        var symbolFound = false
        try {
            val searchReq = Request.Builder()
                .url("https://api.twelvedata.com/symbol_search?symbol=XAU%2FUSD&apikey=$apiKey")
                .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                .build()
            httpClient.newCall(searchReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val data = JSONObject(resp.body?.string() ?: "{}").optJSONArray("data")
                    if (data != null && data.length() > 0) symbolFound = true
                }
            }
        } catch (_: Exception) {
        }

        // Bypass short cache for explicit test probe by querying quote + fresh candles
        synchronized(twelveDataLock) {
            twelveDataOhlcvCache.clear()
            twelveDataTickerCache.clear()
        }
        val quote = fetchTwelveDataTicker("XAU/USD", nowMs)
        val candlesRes = fetchTwelveDataCandles("XAU/USD", interval, 60, nowMs)
        val baseDiag = buildDiagnosticsFromFetchResult("XAU/USD", candlesRes, nowMs)
        val testOk = !candlesRes.isOffline && candlesRes.candles.isNotEmpty() && (quote?.lastUsdt ?: 0.0) > 0.0
        val testSummary = if (testOk) {
            "اتصال واقعی TwelveData موفق • ${baseDiag.actualSourceSymbol} • قیمت Mid=${quote?.lastUsdt} • ${candlesRes.candles.size} کندل معتبر${if (symbolFound) " (Symbol Verified)" else ""}"
        } else {
            candlesRes.errorMessage ?: quote?.errorMessage ?: "تست اتصال TwelveData ناموفق بود."
        }
        return baseDiag.copy(
            lastTestResultMessage = testSummary,
            lastTestSucceeded = testOk,
            connectionStatus = if (testOk) "متصل (تأییدشده)" else "خطای اتصال"
        )
    }

    fun buildDiagnosticsFromFetchResult(
        requestedSymbol: String,
        res: OhlcvFetchResult,
        nowMs: Long = System.currentTimeMillis(),
        ltfHtfMismatch: String = ""
    ): GoldDiagnosticsState {
        val meta = res.metadata
        val rep = res.validationReport
        val lastCandleTs = res.candles.lastOrNull()?.timestamp ?: meta?.candleTimestampUtcMs ?: 0L
        val latencyMs = if (lastCandleTs > 0L) (nowMs - lastCandleTs).coerceAtLeast(0L) else 0L
        val freshness = when {
            res.isOffline && res.candles.isEmpty() -> FreshnessStatus.OFFLINE
            res.isStale || res.isOffline -> FreshnessStatus.STALE
            res.candles.isNotEmpty() -> FreshnessStatus.LIVE
            else -> FreshnessStatus.OFFLINE
        }
        return GoldDiagnosticsState(
            requestedSymbol = meta?.requestedSymbol ?: requestedSymbol,
            actualSourceSymbol = meta?.actualSourceSymbol ?: if (res.isOffline) "--" else requestedSymbol,
            sourceProvider = meta?.sourceProvider ?: res.source,
            marketType = meta?.marketType ?: GoldMarketType.UNAVAILABLE,
            priceBasis = meta?.priceBasis ?: PriceBasis.UNKNOWN,
            lastCandleTimestampUtcMs = lastCandleTs,
            lastFetchedUtcMs = res.fetchedAtMs,
            dataLatencyMs = latencyMs,
            receivedCandleCount = rep?.receivedCount ?: res.candles.size,
            validCandleCount = rep?.validCount ?: res.candles.size,
            gapCount = rep?.gapCount ?: 0,
            apiKeyStatus = res.apiKeyStatus,
            connectionStatus = when (freshness) {
                FreshnessStatus.LIVE -> "متصل (Live)"
                FreshnessStatus.STALE -> "کش / غیرزنده"
                FreshnessStatus.OFFLINE -> "قطع / ناموجود"
            },
            cacheStatus = res.cacheStatus,
            freshnessStatus = freshness,
            lastErrorMessage = res.errorMessage ?: "",
            isProxy = meta?.isProxy == true,
            proxyNoticeFa = meta?.proxyNoticeFa ?: "",
            proxyNoticeEn = meta?.proxyNoticeEn ?: "",
            ltfHtfMismatchNotice = ltfHtfMismatch,
            dukascopyLoadedCount = dukascopyStore.getCandleCount("1h")
                .takeIf { it > 0 } ?: dukascopyStore.supportedTimeframes().firstOrNull()?.let { dukascopyStore.getCandleCount(it) } ?: 0,
            dukascopyTimeframe = dukascopyStore.supportedTimeframes().firstOrNull() ?: ""
        )
    }

    suspend fun fetchSpotTickerForSource(symbol: String, sourceFilter: ExchangeSource): GlobalTickerSnapshot? {
        val clean = normalizeGoldOrCryptoBase(symbol)
        val nowMs = System.currentTimeMillis()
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
            ExchangeSource.TWELVE_DATA -> fetchTwelveDataTicker(clean, nowMs)
            ExchangeSource.OANDA -> if (clean == "XAU/USD") oandaClient.fetchXauUsdTicker(nowMs) else null
            ExchangeSource.DUKASCOPY -> {
                val latest = dukascopyStore.getCandles("1h", 1).lastOrNull()
                    ?: dukascopyStore.supportedTimeframes().firstOrNull()?.let { dukascopyStore.getCandles(it, 1).lastOrNull() }
                if (latest != null) {
                    GlobalTickerSnapshot(
                        lastUsdt = latest.close,
                        change24hPct = 0.0,
                        volume24h = latest.volume,
                        high24h = latest.high,
                        low24h = latest.low,
                        source = "Dukascopy Historical CSV/JSON",
                        isStale = true,
                        errorMessage = "قیمت آرشیوی Dukascopy فقط برای بک‌تست است و قیمت زنده بازار محسوب نمی‌شود."
                    )
                } else {
                    GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "Dukascopy Archive", errorMessage = "آرشیو تاریخی Dukascopy وارد نشده است.")
                }
            }
            ExchangeSource.BYBIT -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.BYBIT, nowMs)
                else -> fetchBybitTicker(clean)
            }
            ExchangeSource.OKX -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.OKX, nowMs)
                else -> fetchOkxTicker(clean)
            }
            ExchangeSource.KUCOIN -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.KUCOIN, nowMs)
                else -> fetchKucoinTicker(clean)
            }
            ExchangeSource.BINANCE -> when (clean) {
                "USDT/IRT" -> null
                "XAU/USD" -> fetchGoldExchangeTicker(ExchangeSource.BINANCE, nowMs)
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
            // Priority 1: Live MT5 Broker
            if (metaApiBridgeClient != null && mtConfig.preferMetaApiMarketData) {
                val brokerSym = resolveMetaApiBrokerSymbol(clean, mtConfig.brokerSuffix) ?: "XAUUSD"
                if (mtConfig.hasSelfHostedBridge) {
                    val awsTick = metaApiBridgeClient.fetchSelfHostedCurrentPrice(mtConfig, brokerSym)
                    if (awsTick != null && awsTick.lastUsdt > 0.0 && !awsTick.isStale) return awsTick
                }
                if (mtConfig.hasMetaApiCredentials) {
                    val metaTick = metaApiBridgeClient.fetchCurrentPrice(mtConfig, brokerSym)
                    if (metaTick != null && metaTick.lastUsdt > 0.0 && !metaTick.isStale) return metaTick
                }
            }
            // Priority 2: TwelveData Spot XAU/USD (BEFORE Proxy!)
            if (hasValidTwelveDataKey() && !isTwelveDataRateLimited(nowMs)) {
                val tdTick = fetchTwelveDataTicker("XAU/USD", nowMs)
                if (tdTick != null && tdTick.lastUsdt > 0.0 && !tdTick.isStale) {
                    return tdTick
                }
            }
            // Priority 3: OANDA v20 XAU_USD
            if (oandaClient.hasCredentials()) {
                val oandaTick = oandaClient.fetchXauUsdTicker(nowMs)
                if (oandaTick != null && oandaTick.lastUsdt > 0.0 && !oandaTick.isStale) {
                    return oandaTick
                }
            }
            // Priority 4/5: Proxy XAUT / PAXG (distinctly labeled as proxy!)
            val exchangeGold = fetchGoldExchangeTicker(null, nowMs)
            if (exchangeGold != null && exchangeGold.lastUsdt > 0.0) {
                return exchangeGold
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
     * Fetches Gold proxy OHLCV candles from XAUT & PAXG across OKX, Binance, Bybit, and KuCoin.
     * Strictly marks metadata as CRYPTO_PROXY (isProxy = true) and never labels candles as Spot XAU/USD.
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
                return cached.result.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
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
            val rawSeries = when (exch) {
                ExchangeSource.OKX -> fetchOkxPaginated(baseToken, fetchInterval, fetchLimit, nowMs)
                ExchangeSource.BYBIT -> fetchBybitPaginated(baseToken, fetchInterval, fetchLimit, nowMs)
                ExchangeSource.KUCOIN -> fetchKucoin(baseToken, fetchInterval, fromSec, toSec, fetchLimit, nowMs)
                ExchangeSource.BINANCE -> fetchBinance(baseToken, fetchInterval, fetchLimit, nowMs)
                else -> null
            } ?: continue

            val (finalBars, finalReport) = if (isThreeMin) {
                val agg = CandleValidator.aggregate1mTo3mStrict(rawSeries.candles, nowMs)
                agg.candles.takeLast(limit) to agg.report
            } else {
                rawSeries.candles.takeLast(limit) to rawSeries.report
            }

            if (finalBars.size >= 20) {
                val pairLabel = when (exch) {
                    ExchangeSource.OKX, ExchangeSource.KUCOIN -> "$baseToken-USDT"
                    else -> "${baseToken}USDT"
                }
                val tfTag = if (isThreeMin) " • 1m→3m" else ""
                val srcName = "${exch.labelEn} Gold Proxy ($pairLabel$tfTag)"
                val hasVol = finalBars.any { it.volume > 0.0 }
                val meta = MarketDataMetadata(
                    requestedSymbol = "XAU/USD",
                    actualSourceSymbol = pairLabel,
                    sourceProvider = exch.labelEn,
                    exchangeOrBroker = exch.labelEn,
                    marketType = GoldMarketType.CRYPTO_PROXY,
                    priceBasis = PriceBasis.LAST,
                    quoteCurrency = "USDT",
                    volumeType = if (hasVol) VolumeType.REAL_EXCHANGE else VolumeType.UNAVAILABLE,
                    volumeQuality = if (hasVol) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
                    candleTimestampUtcMs = finalBars.last().timestamp,
                    fetchedAtUtcMs = nowMs,
                    isLive = !finalReport.isStale,
                    isStale = finalReport.isStale,
                    isProxy = true,
                    dataQuality = DataQualityLevel.PROXY_TOKEN,
                    proxyNoticeFa = "تحلیل طلای جانشین‌شده با $baseToken ($pairLabel در ${exch.labelEn})",
                    proxyNoticeEn = "Gold Proxy Analysis via $baseToken ($pairLabel on ${exch.labelEn})",
                    priceBasisWarningFa = "قیمت توکن کریپتو $pairLabel با اسپات XAU/USD بروکر (Bid/Ask) تفاوت دارد."
                )
                val res = OhlcvFetchResult(
                    candles = finalBars,
                    source = srcName,
                    fetchedAtMs = nowMs,
                    isOffline = false,
                    isStale = finalReport.isStale,
                    apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
                    cacheStatus = CacheStateStatus.FRESH_LIVE,
                    metadata = meta,
                    validationReport = finalReport
                )
                goldProxyOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                return res
            }
        }

        if (isThreeMin) {
            val nativeToSec = nowMs / 1000L
            val nativeFromSec = nativeToSec - (limit * 180L)
            for ((exch, baseToken) in candidates) {
                val nativeSeries = when (exch) {
                    ExchangeSource.OKX -> fetchOkxPaginated(baseToken, "3m", limit, nowMs)
                    ExchangeSource.BYBIT -> fetchBybitPaginated(baseToken, "3m", limit, nowMs)
                    ExchangeSource.KUCOIN -> fetchKucoin(baseToken, "3m", nativeFromSec, nativeToSec, limit, nowMs)
                    ExchangeSource.BINANCE -> fetchBinance(baseToken, "3m", limit, nowMs)
                    else -> null
                } ?: continue
                if (nativeSeries.candles.size >= 20) {
                    val pairLabel = if (exch == ExchangeSource.OKX || exch == ExchangeSource.KUCOIN) "$baseToken-USDT" else "${baseToken}USDT"
                    val hasVol = nativeSeries.candles.any { it.volume > 0.0 }
                    val meta = MarketDataMetadata(
                        requestedSymbol = "XAU/USD",
                        actualSourceSymbol = pairLabel,
                        sourceProvider = exch.labelEn,
                        exchangeOrBroker = exch.labelEn,
                        marketType = GoldMarketType.CRYPTO_PROXY,
                        priceBasis = PriceBasis.LAST,
                        quoteCurrency = "USDT",
                        volumeType = if (hasVol) VolumeType.REAL_EXCHANGE else VolumeType.UNAVAILABLE,
                        volumeQuality = if (hasVol) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
                        candleTimestampUtcMs = nativeSeries.candles.last().timestamp,
                        fetchedAtUtcMs = nowMs,
                        isLive = true,
                        isStale = false,
                        isProxy = true,
                        dataQuality = DataQualityLevel.PROXY_TOKEN,
                        proxyNoticeFa = "تحلیل طلای جانشین‌شده با $baseToken ($pairLabel در ${exch.labelEn})",
                        proxyNoticeEn = "Gold Proxy Analysis via $baseToken ($pairLabel on ${exch.labelEn})"
                    )
                    val res = OhlcvFetchResult(
                        candles = nativeSeries.candles.takeLast(limit),
                        source = "${exch.labelEn} Gold Proxy ($pairLabel)",
                        fetchedAtMs = nowMs,
                        isOffline = false,
                        apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
                        cacheStatus = CacheStateStatus.FRESH_LIVE,
                        metadata = meta,
                        validationReport = nativeSeries.report
                    )
                    goldProxyOhlcvCache[cacheKey] = CachedCandlesEntry(nowMs, res)
                    return res
                }
            }
        }

        val stale = goldProxyOhlcvCache[cacheKey]?.result?.takeIf { it.candles.isNotEmpty() }
        if (stale != null) {
            return stale.copy(
                source = "${stale.source} (Stale Cache)",
                isOffline = true,
                isStale = true,
                cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                metadata = stale.metadata?.copy(isLive = false, isStale = true, dataQuality = DataQualityLevel.STALE_CACHE),
                errorMessage = "ارتباط با صرافی‌های Proxy قطع است؛ داده نمایشی از Cache منقضی شده."
            )
        }

        return OhlcvFetchResult(
            candles = emptyList(),
            source = preferredExchange?.labelFa ?: "XAUT / PAXG (Proxy)",
            fetchedAtMs = nowMs,
            isOffline = true,
            errorMessage = "دریافت کندل طلا (XAUT / PAXG) از صرافی‌های جهانی برقرار نشد؛ اتصال اینترنت را بررسی کنید.",
            metadata = unavailableMetadata("XAU/USD", nowMs)
        )
    }

    private fun fetchGoldExchangeTicker(
        preferredExchange: ExchangeSource?,
        nowMs: Long
    ): GlobalTickerSnapshot? {
        val cacheKey = preferredExchange?.id ?: "AUTO_GOLD_TICKER"
        goldProxyTickerCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= 10_000L && cached.snapshot.lastUsdt > 0.0) {
                return cached.snapshot.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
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
                val meta = MarketDataMetadata(
                    requestedSymbol = "XAU/USD",
                    actualSourceSymbol = pairLabel,
                    sourceProvider = exch.labelEn,
                    exchangeOrBroker = exch.labelEn,
                    marketType = GoldMarketType.CRYPTO_PROXY,
                    priceBasis = PriceBasis.LAST,
                    quoteCurrency = "USDT",
                    volumeType = VolumeType.REAL_EXCHANGE,
                    volumeQuality = if (rawSnap.volume24h > 0.0) VolumeDataQuality.VALID_REAL else VolumeDataQuality.MISSING_OR_ZERO,
                    candleTimestampUtcMs = nowMs,
                    fetchedAtUtcMs = nowMs,
                    isLive = true,
                    isStale = false,
                    isProxy = true,
                    dataQuality = DataQualityLevel.PROXY_TOKEN,
                    proxyNoticeFa = "تحلیل طلای جانشین‌شده با $baseToken ($pairLabel در ${exch.labelEn})",
                    proxyNoticeEn = "Gold Proxy via $baseToken ($pairLabel)"
                )
                val tagged = rawSnap.copy(
                    source = "${exch.labelEn} Gold Proxy ($pairLabel)",
                    metadata = meta,
                    apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
                    cacheStatus = CacheStateStatus.FRESH_LIVE
                )
                goldProxyTickerCache[cacheKey] = CachedTickerEntry(nowMs, tagged)
                return tagged
            }
        }

        val stale = goldProxyTickerCache[cacheKey]?.snapshot?.takeIf { it.lastUsdt > 0.0 }
        if (stale != null) {
            return stale.copy(
                source = "${stale.source} (Stale Cache)",
                isStale = true,
                cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                metadata = stale.metadata?.copy(isLive = false, isStale = true, dataQuality = DataQualityLevel.STALE_CACHE)
            )
        }
        return GlobalTickerSnapshot(
            lastUsdt = 0.0,
            change24hPct = 0.0,
            volume24h = 0.0,
            high24h = 0.0,
            low24h = 0.0,
            source = preferredExchange?.labelFa ?: "XAUT / PAXG",
            errorMessage = "قیمت لحظه‌ای طلا (XAUT / PAXG) از صرافی‌ها دریافت نشد.",
            metadata = unavailableMetadata("XAU/USD", nowMs)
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
