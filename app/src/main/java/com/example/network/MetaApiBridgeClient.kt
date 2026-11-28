package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

enum class MetaTraderExecutionMode(
    val id: String,
    val labelFa: String,
    val labelEn: String
) {
    AUTO("AUTO", "هوشمند (سرور AWS ← MetaApi ← MT5)", "Auto (AWS VPS -> MetaApi -> MT5)"),
    METAAPI("METAAPI", "MetaApi Cloud (خارج از ایران)", "MetaApi Cloud Direct"),
    WEBHOOK("WEBHOOK", "سرور شخصی AWS / وب‌هوک MT5", "AWS VPS / EA Bridge"),
    LAUNCH_ONLY("LAUNCH_ONLY", "کپی و باز کردن MT5", "Copy & Launch MT5")
}

data class MetaTraderBridgeConfig(
    val executionMode: MetaTraderExecutionMode = MetaTraderExecutionMode.AUTO,
    val metaApiToken: String = "",
    val metaApiAccountId: String = "",
    val metaApiRegion: String = "",
    val metaApiAccountName: String = "",
    val metaApiConnectionState: String = "",
    val webhookUrl: String = "",
    val preferMt5: Boolean = true,
    val brokerSuffix: String = "",
    val useMarketOrderForQuickEntry: Boolean = true,
    val brokerPreset: String = "AronMarkets",
    val mt5ServerHint: String = "AronMarkets-MT5",
    val preferMetaApiMarketData: Boolean = true,
    val bridgeSecret: String = "",
    val awsBridgeStatusNote: String = ""
) {
    val hasMetaApiCredentials: Boolean
        get() = metaApiToken.isNotBlank() && metaApiAccountId.isNotBlank()

    val hasWebhookUrl: Boolean
        get() = webhookUrl.trim().startsWith("http://") || webhookUrl.trim().startsWith("https://")

    val hasSelfHostedBridge: Boolean
        get() = hasWebhookUrl
}

sealed class QuickExecutionStatus {
    data object Idle : QuickExecutionStatus()
    data class Sending(val symbol: String, val direction: String, val channelLabel: String) : QuickExecutionStatus()
    data class Success(val method: String, val message: String, val brokerOrderId: String? = null) : QuickExecutionStatus()
    data class Error(val message: String, val needsBridgeSetup: Boolean = false) : QuickExecutionStatus()
}

data class MetaApiAccountVerification(
    val accountId: String,
    val name: String,
    val region: String,
    val platform: String,
    val state: String,
    val connectionStatus: String,
    val server: String = "",
    val login: String = ""
)

data class MetaApiTradeResult(
    val orderId: String?,
    val positionId: String?,
    val stringCode: String,
    val message: String
)

/**
 * Direct Kotlin REST client for MetaApi Cloud (mirroring metaapi-python-sdk REST endpoints).
 * Uses user-provided free-tier Auth Token & Account ID stored privately on-device.
 * Supports both instant order execution and live broker market-data / OHLCV candle streaming.
 */
class MetaApiBridgeClient(
    private val httpClient: OkHttpClient
) {
    companion object {
        private const val PROVISIONING_BASE = "https://mt-provisioning-api-v1.agiliumtrade.agiliumtrade.ai"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val TICKER_CACHE_TTL_MS = 8_000L

        fun normalizeBridgeBaseUrl(rawUrl: String): String {
            var clean = rawUrl.trim().trimEnd('/')
            if (clean.endsWith("/order", ignoreCase = true)) {
                clean = clean.dropLast(6).trimEnd('/')
            } else if (clean.endsWith("/health", ignoreCase = true)) {
                clean = clean.dropLast(7).trimEnd('/')
            }
            return clean
        }

        fun toMetaApiTimeframe(tf: String): String = when (tf.lowercase(Locale.US).trim()) {
            "1m" -> "1m"
            "3m" -> "3m"
            "5m" -> "5m"
            "15m" -> "15m"
            "30m" -> "30m"
            "1h" -> "1h"
            "4h" -> "4h"
            "1d", "d" -> "1d"
            else -> "1h"
        }

        fun candleCacheTtlMs(tf: String): Long = when (tf.lowercase(Locale.US).trim()) {
            "1m", "3m" -> 20_000L
            "5m", "15m" -> 45_000L
            else -> 90_000L
        }

        fun parseIsoUtcMs(raw: String): Long {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return 0L
            trimmed.toLongOrNull()?.let { numeric ->
                return if (numeric > 1_000_000_000_000L) numeric else numeric * 1000L
            }
            val utc = TimeZone.getTimeZone("UTC")
            val normalized = trimmed.replace("+00:00", "Z")
            val patterns = arrayOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ss.SSS",
                "yyyy-MM-dd HH:mm:ss.SSS",
                "yyyy-MM-dd HH:mm:ss"
            )
            for (p in patterns) {
                try {
                    val sdf = SimpleDateFormat(p, Locale.US).apply {
                        timeZone = utc
                        isLenient = false
                    }
                    val parsed = sdf.parse(normalized)?.time
                    if (parsed != null && parsed > 0L) return parsed
                } catch (_: Exception) {
                }
            }
            return 0L
        }

        fun parseCurrentPriceJson(bodyStr: String, sourceLabel: String): GlobalTickerSnapshot? {
            return try {
                val obj = JSONObject(bodyStr)
                val bid = obj.optDouble("bid", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                val ask = obj.optDouble("ask", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
                val mid = when {
                    bid > 0.0 && ask > 0.0 -> (bid + ask) / 2.0
                    bid > 0.0 -> bid
                    ask > 0.0 -> ask
                    else -> 0.0
                }
                if (mid <= 0.0) return null
                GlobalTickerSnapshot(
                    lastUsdt = mid,
                    change24hPct = 0.0,
                    volume24h = 0.0,
                    high24h = ask.takeIf { it > 0.0 } ?: mid,
                    low24h = bid.takeIf { it > 0.0 } ?: mid,
                    source = sourceLabel
                )
            } catch (_: Exception) {
                null
            }
        }

        fun parseHistoricalCandlesJson(bodyStr: String, limit: Int): List<com.example.Candle> {
            return try {
                val arr = JSONArray(bodyStr)
                val parsed = ArrayList<com.example.Candle>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val ts = parseIsoUtcMs(obj.optString("time"))
                    val o = obj.optDouble("open", Double.NaN)
                    val h = obj.optDouble("high", Double.NaN)
                    val l = obj.optDouble("low", Double.NaN)
                    val c = obj.optDouble("close", Double.NaN)
                    val rawTickVol = obj.optDouble("tickVolume", Double.NaN)
                    val rawVol = obj.optDouble("volume", Double.NaN)
                    val v = when {
                        rawVol.isFinite() && rawVol > 0.0 -> rawVol
                        rawTickVol.isFinite() && rawTickVol >= 0.0 -> rawTickVol
                        else -> 0.0
                    }
                    if (ts > 0L && o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite() &&
                        o > 0.0 && h > 0.0 && l > 0.0 && c > 0.0
                    ) {
                        parsed.add(com.example.Candle(ts, o, h, l, c, v))
                    }
                }
                parsed.sortedBy { it.timestamp }
                    .distinctBy { it.timestamp }
                    .takeLast(limit.coerceIn(1, 1000))
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    private data class CachedMetaTicker(val fetchedAtMs: Long, val snapshot: GlobalTickerSnapshot)
    private data class CachedMetaCandles(val fetchedAtMs: Long, val result: OhlcvFetchResult)

    private val tickerCache = ConcurrentHashMap<String, CachedMetaTicker>()
    private val candlesCache = ConcurrentHashMap<String, CachedMetaCandles>()

    private fun marketDataClient(): OkHttpClient {
        return httpClient.newBuilder()
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private suspend fun resolveRegion(config: MetaTraderBridgeConfig): Result<String> {
        val existing = config.metaApiRegion.trim()
        if (existing.isNotEmpty()) return Result.success(existing)
        val verified = verifyAccountConnection(config.metaApiToken, config.metaApiAccountId)
        return verified.map { it.region }
    }

    suspend fun verifyAccountConnection(
        token: String,
        accountId: String
    ): Result<MetaApiAccountVerification> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        val cleanAccountId = accountId.trim()
        if (cleanToken.isBlank() || cleanAccountId.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("توکن MetaApi و شناسه حساب (Account ID) هر دو الزامی هستند.")
            )
        }

        try {
            val req = Request.Builder()
                .url("$PROVISIONING_BASE/users/current/accounts/$cleanAccountId")
                .header("Accept", "application/json")
                .header("auth-token", cleanToken)
                .get()
                .build()

            marketDataClient().newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = parseMetaApiErrorMessage(bodyStr, resp.code)
                    return@withContext Result.failure(RuntimeException(errMsg))
                }

                val json = JSONObject(bodyStr)
                val region = json.optString("region").ifBlank { "new-york" }
                val name = json.optString("name").ifBlank { cleanAccountId.take(8) }
                val state = json.optString("state").ifBlank { "UNKNOWN" }
                val connStatus = json.optString("connectionStatus").ifBlank { state }
                val platform = json.optString("platform").ifBlank { "mt5" }.uppercase(Locale.US)
                val server = json.optString("server").orEmpty()
                val login = json.optString("login").orEmpty()

                Result.success(
                    MetaApiAccountVerification(
                        accountId = cleanAccountId,
                        name = name,
                        region = region,
                        platform = platform,
                        state = state,
                        connectionStatus = connStatus,
                        server = server,
                        login = login
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(
                RuntimeException("خطا در اتصال به MetaApi: ${e.message ?: "خطای شبکه"}")
            )
        }
    }

    suspend fun fetchCurrentPrice(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        nowMs: Long = System.currentTimeMillis()
    ): GlobalTickerSnapshot? = withContext(Dispatchers.IO) {
        val cleanToken = config.metaApiToken.trim()
        val cleanAccountId = config.metaApiAccountId.trim()
        val cleanSymbol = brokerSymbol.trim()
        if (cleanToken.isBlank() || cleanAccountId.isBlank() || cleanSymbol.isBlank()) {
            return@withContext GlobalTickerSnapshot(
                lastUsdt = 0.0,
                change24hPct = 0.0,
                volume24h = 0.0,
                high24h = 0.0,
                low24h = 0.0,
                source = "AronMarkets MT5",
                errorMessage = "شناسه یا توکن MetaApi برای دریافت قیمت بروکر وارد نشده است."
            )
        }

        val cacheKey = "$cleanAccountId|$cleanSymbol"
        tickerCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= TICKER_CACHE_TTL_MS && cached.snapshot.lastUsdt > 0.0) {
                return@withContext cached.snapshot
            }
        }

        val resolvedRegion = resolveRegion(config).getOrElse { err ->
            return@withContext GlobalTickerSnapshot(
                lastUsdt = 0.0,
                change24hPct = 0.0,
                volume24h = 0.0,
                high24h = 0.0,
                low24h = 0.0,
                source = "AronMarkets MT5",
                errorMessage = err.message ?: "منطقه حساب MetaApi مشخص نشد."
            )
        }

        val serverBadge = config.mt5ServerHint.ifBlank { config.brokerPreset.ifBlank { "MT5" } }
        val sourceLabel = "$serverBadge ($cleanSymbol)"
        val encodedSym = URLEncoder.encode(cleanSymbol, "UTF-8").replace("+", "%20")
        val url =
            "https://mt-client-api-v1.$resolvedRegion.agiliumtrade.ai/users/current/accounts/$cleanAccountId/symbols/$encodedSym/current-price?keepSubscription=true"

        return@withContext try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("auth-token", cleanToken)
                .get()
                .build()

            marketDataClient().newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val stale = tickerCache[cacheKey]?.snapshot
                    if (resp.code == 429 && stale != null && stale.lastUsdt > 0.0) {
                        return@withContext stale.copy(
                            source = "$sourceLabel (Stale Cache)",
                            isStale = true,
                            isRateLimited = true
                        )
                    }
                    return@withContext GlobalTickerSnapshot(
                        lastUsdt = 0.0,
                        change24hPct = 0.0,
                        volume24h = 0.0,
                        high24h = 0.0,
                        low24h = 0.0,
                        source = sourceLabel,
                        errorMessage = parseMetaApiErrorMessage(bodyStr, resp.code, cleanSymbol)
                    )
                }

                val snap = parseCurrentPriceJson(bodyStr, sourceLabel)
                if (snap != null && snap.lastUsdt > 0.0) {
                    tickerCache[cacheKey] = CachedMetaTicker(nowMs, snap)
                    snap
                } else {
                    GlobalTickerSnapshot(
                        lastUsdt = 0.0,
                        change24hPct = 0.0,
                        volume24h = 0.0,
                        high24h = 0.0,
                        low24h = 0.0,
                        source = sourceLabel,
                        errorMessage = "قیمت زنده برای نماد $cleanSymbol از بروکر دریافت نشد."
                    )
                }
            }
        } catch (e: Exception) {
            tickerCache[cacheKey]?.snapshot?.takeIf { it.lastUsdt > 0.0 }?.copy(
                source = "$sourceLabel (Stale Cache)",
                isStale = true,
                errorMessage = e.message
            ) ?: GlobalTickerSnapshot(
                lastUsdt = 0.0,
                change24hPct = 0.0,
                volume24h = 0.0,
                high24h = 0.0,
                low24h = 0.0,
                source = sourceLabel,
                errorMessage = "عدم دسترسی به MetaApi ($cleanSymbol): ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    suspend fun fetchHistoricalCandles(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        interval: String,
        limit: Int = 500,
        nowMs: Long = System.currentTimeMillis()
    ): OhlcvFetchResult = withContext(Dispatchers.IO) {
        val cleanToken = config.metaApiToken.trim()
        val cleanAccountId = config.metaApiAccountId.trim()
        val cleanSymbol = brokerSymbol.trim()
        val mtTf = toMetaApiTimeframe(interval)
        val safeLimit = limit.coerceIn(40, 1000)
        val serverBadge = config.mt5ServerHint.ifBlank { config.brokerPreset.ifBlank { "AronMarkets MT5" } }
        val sourceLabel = "$serverBadge ($cleanSymbol • MetaApi)"

        if (cleanToken.isBlank() || cleanAccountId.isBlank()) {
            return@withContext OhlcvFetchResult(
                candles = emptyList(),
                source = serverBadge,
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "برای دریافت کندل از بروکر AronMarkets، توکن و Account ID MetaApi را در تنظیمات ثبت کنید."
            )
        }

        val cacheKey = "$cleanAccountId|$cleanSymbol|$mtTf|$safeLimit"
        candlesCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= candleCacheTtlMs(mtTf) && cached.result.candles.isNotEmpty()) {
                return@withContext cached.result
            }
        }

        val resolvedRegion = resolveRegion(config).getOrElse { err ->
            return@withContext OhlcvFetchResult(
                candles = emptyList(),
                source = serverBadge,
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = err.message ?: "عدم تشخیص Region حساب MetaApi"
            )
        }

        val encodedSym = URLEncoder.encode(cleanSymbol, "UTF-8").replace("+", "%20")
        val url =
            "https://mt-market-data-client-api-v1.$resolvedRegion.agiliumtrade.ai/users/current/accounts/$cleanAccountId/historical-market-data/symbols/$encodedSym/timeframes/$mtTf/candles?limit=$safeLimit"

        return@withContext try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("auth-token", cleanToken)
                .get()
                .build()

            marketDataClient().newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = parseMetaApiErrorMessage(bodyStr, resp.code, cleanSymbol)
                    val stale = candlesCache[cacheKey]?.result
                    if (stale != null && stale.candles.isNotEmpty()) {
                        return@withContext stale.copy(
                            source = "$sourceLabel (Stale Cache)",
                            isOffline = true,
                            isStale = true,
                            isRateLimited = resp.code == 429,
                            errorMessage = errMsg
                        )
                    }
                    return@withContext OhlcvFetchResult(
                        candles = emptyList(),
                        source = sourceLabel,
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = errMsg
                    )
                }

                val parsed = parseHistoricalCandlesJson(bodyStr, safeLimit)
                if (parsed.size < 20) {
                    return@withContext OhlcvFetchResult(
                        candles = emptyList(),
                        source = sourceLabel,
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "تعداد کندل کافی برای $cleanSymbol ($mtTf) از متاتریدر دریافت نشد."
                    )
                }

                val res = OhlcvFetchResult(
                    candles = parsed,
                    source = sourceLabel,
                    fetchedAtMs = nowMs,
                    isOffline = false
                )
                candlesCache[cacheKey] = CachedMetaCandles(nowMs, res)
                res
            }
        } catch (e: Exception) {
            val stale = candlesCache[cacheKey]?.result
            if (stale != null && stale.candles.isNotEmpty()) {
                return@withContext stale.copy(
                    source = "$sourceLabel (Stale Cache)",
                    isOffline = true,
                    isStale = true,
                    errorMessage = e.message
                )
            }
            OhlcvFetchResult(
                candles = emptyList(),
                source = sourceLabel,
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "عدم دسترسی به تاریخچه کندل متاتریدر: ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    suspend fun verifySelfHostedBridge(
        bridgeUrl: String,
        secret: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBridgeBaseUrl(bridgeUrl)
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            return@withContext Result.failure(
                IllegalArgumentException("آدرس سرور AWS / وب‌هوک باید با https:// یا http:// شروع شود.")
            )
        }
        try {
            val reqBuilder = Request.Builder()
                .url("$baseUrl/health")
                .header("Accept", "application/json")
                .get()
            if (secret.isNotBlank()) {
                reqBuilder.header("X-Bridge-Key", secret.trim())
            }
            marketDataClient().newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        RuntimeException("پاسخ خطا از سرور شخصی MT5 (HTTP ${resp.code}): ${body.take(120)}")
                    )
                }
                val json = try {
                    JSONObject(body)
                } catch (_: Exception) {
                    JSONObject()
                }
                val server = json.optString("server").ifBlank { "AronMarkets-MT5" }
                val login = json.optString("login").ifBlank { json.optString("account") }
                val connected = json.optBoolean("terminalConnected", true)
                val statusText = if (connected) "MT5 متصل" else "MT5 در انتظار لاگین"
                val loginPart = if (login.isNotBlank()) " • حساب: $login" else ""
                Result.success("متصل شد: سرور AWS ($server$loginPart • $statusText)")
            }
        } catch (e: Exception) {
            Result.failure(
                RuntimeException("خطا در اتصال به سرور AWS MT5: ${e.message ?: "خطای شبکه"}")
            )
        }
    }

    suspend fun fetchSelfHostedCurrentPrice(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        nowMs: Long = System.currentTimeMillis()
    ): GlobalTickerSnapshot? = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBridgeBaseUrl(config.webhookUrl)
        val cleanSymbol = brokerSymbol.trim()
        if (!baseUrl.startsWith("http") || cleanSymbol.isBlank()) return@withContext null

        val cacheKey = "self|$baseUrl|$cleanSymbol"
        tickerCache[cacheKey]?.let { cached ->
            if ((nowMs - cached.fetchedAtMs) <= 5_000L && cached.snapshot.lastUsdt > 0.0) {
                return@withContext cached.snapshot
            }
        }

        val sourceLabel = "AWS MT5 (${config.mt5ServerHint.ifBlank { "AronMarkets" }} • $cleanSymbol)"
        val encodedSym = URLEncoder.encode(cleanSymbol, "UTF-8").replace("+", "%20")
        val url = "$baseUrl/price?symbol=$encodedSym"
        return@withContext try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
            if (config.bridgeSecret.isNotBlank()) {
                reqBuilder.header("X-Bridge-Key", config.bridgeSecret.trim())
            }
            marketDataClient().newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext GlobalTickerSnapshot(
                        0.0, 0.0, 0.0, 0.0, 0.0,
                        sourceLabel,
                        errorMessage = "خطای سرور AWS MT5 (HTTP ${resp.code})"
                    )
                }
                val snap = parseCurrentPriceJson(body, sourceLabel)
                if (snap != null && snap.lastUsdt > 0.0) {
                    tickerCache[cacheKey] = CachedMetaTicker(nowMs, snap)
                    snap
                } else {
                    GlobalTickerSnapshot(
                        0.0, 0.0, 0.0, 0.0, 0.0,
                        sourceLabel,
                        errorMessage = "قیمت زنده $cleanSymbol از سرور AWS دریافت نشد."
                    )
                }
            }
        } catch (e: Exception) {
            tickerCache[cacheKey]?.snapshot?.takeIf { it.lastUsdt > 0.0 }?.copy(
                source = "$sourceLabel (Stale Cache)",
                isStale = true,
                errorMessage = e.message
            ) ?: GlobalTickerSnapshot(
                0.0, 0.0, 0.0, 0.0, 0.0,
                sourceLabel,
                errorMessage = "خطای اتصال به سرور AWS MT5: ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    suspend fun fetchSelfHostedCandles(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        interval: String,
        limit: Int = 500,
        nowMs: Long = System.currentTimeMillis()
    ): OhlcvFetchResult = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBridgeBaseUrl(config.webhookUrl)
        val cleanSymbol = brokerSymbol.trim()
        val mtTf = toMetaApiTimeframe(interval)
        val safeLimit = limit.coerceIn(40, 1000)
        val sourceLabel = "AWS MT5 (${config.mt5ServerHint.ifBlank { "AronMarkets" }} • $cleanSymbol)"

        if (!baseUrl.startsWith("http")) {
            return@withContext OhlcvFetchResult(
                candles = emptyList(),
                source = sourceLabel,
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "آدرس سرور شخصی AWS MT5 ثبت نشده است."
            )
        }

        val cacheKey = "self|$baseUrl|$cleanSymbol|$mtTf|$safeLimit"
        candlesCache[cacheKey]?.let { cached ->
            val ttl = if (mtTf in listOf("1m", "3m")) 15_000L else 30_000L
            if ((nowMs - cached.fetchedAtMs) <= ttl && cached.result.candles.isNotEmpty()) {
                return@withContext cached.result
            }
        }

        val encodedSym = URLEncoder.encode(cleanSymbol, "UTF-8").replace("+", "%20")
        val url = "$baseUrl/candles?symbol=$encodedSym&timeframe=$mtTf&limit=$safeLimit"
        return@withContext try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .get()
            if (config.bridgeSecret.isNotBlank()) {
                reqBuilder.header("X-Bridge-Key", config.bridgeSecret.trim())
            }
            marketDataClient().newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val stale = candlesCache[cacheKey]?.result
                    if (stale != null && stale.candles.isNotEmpty()) {
                        return@withContext stale.copy(
                            source = "$sourceLabel (Stale Cache)",
                            isOffline = true,
                            isStale = true
                        )
                    }
                    return@withContext OhlcvFetchResult(
                        candles = emptyList(),
                        source = sourceLabel,
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "خطای دریافت کندل از سرور AWS (HTTP ${resp.code})"
                    )
                }
                val parsed = parseHistoricalCandlesJson(body, safeLimit)
                if (parsed.size < 20) {
                    return@withContext OhlcvFetchResult(
                        candles = emptyList(),
                        source = sourceLabel,
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "تعداد کندل کافی ($cleanSymbol / $mtTf) از متاتریدر AWS دریافت نشد."
                    )
                }
                val res = OhlcvFetchResult(
                    candles = parsed,
                    source = sourceLabel,
                    fetchedAtMs = nowMs,
                    isOffline = false
                )
                candlesCache[cacheKey] = CachedMetaCandles(nowMs, res)
                res
            }
        } catch (e: Exception) {
            val stale = candlesCache[cacheKey]?.result
            if (stale != null && stale.candles.isNotEmpty()) {
                return@withContext stale.copy(
                    source = "$sourceLabel (Stale Cache)",
                    isOffline = true,
                    isStale = true,
                    errorMessage = e.message
                )
            }
            OhlcvFetchResult(
                candles = emptyList(),
                source = sourceLabel,
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "عدم دسترسی به کندل‌های سرور AWS: ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    suspend fun placeSelfHostedOrder(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        direction: String,
        volumeLots: Double,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double,
        isLimitOrder: Boolean,
        timeframe: String,
        comment: String
    ): Result<MetaApiTradeResult> = withContext(Dispatchers.IO) {
        val rawUrl = config.webhookUrl.trim()
        if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
            return@withContext Result.failure(
                IllegalStateException("آدرس سرور AWS یا وب‌هوک ثبت نشده است.")
            )
        }
        val orderUrl = if (rawUrl.endsWith("/order", ignoreCase = true) || rawUrl.contains("/webhook", ignoreCase = true)) {
            rawUrl
        } else {
            "${normalizeBridgeBaseUrl(rawUrl)}/order"
        }

        val isShort = direction.equals("SHORT", ignoreCase = true) || direction.equals("SELL", ignoreCase = true)
        val orderType = when {
            isLimitOrder && isShort -> "SELL_LIMIT"
            isLimitOrder -> "BUY_LIMIT"
            isShort -> "SELL"
            else -> "BUY"
        }
        val roundedLots = ((volumeLots.coerceIn(0.01, 50.0)) * 100.0).roundToLong() / 100.0
        val payload = JSONObject().apply {
            put("symbol", brokerSymbol.trim())
            put("action", if (isShort) "SHORT" else "LONG")
            put("orderType", orderType)
            put("entry", roundPrice(entryPrice))
            put("sl", roundPrice(stopLoss))
            put("tp", roundPrice(takeProfit))
            put("lots", roundedLots)
            put("timeframe", timeframe)
            if (comment.isNotBlank()) put("comment", comment.take(28))
        }

        try {
            val reqBuilder = Request.Builder()
                .url(orderUrl)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
            if (config.bridgeSecret.isNotBlank()) {
                reqBuilder.header("X-Bridge-Key", config.bridgeSecret.trim())
            }
            marketDataClient().newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        RuntimeException("رد درخواست توسط سرور AWS (HTTP ${resp.code}): ${body.take(140)}")
                    )
                }
                val json = try {
                    JSONObject(body)
                } catch (_: Exception) {
                    JSONObject()
                }
                val ok = json.optBoolean("ok", true)
                val msg = json.optString("message").ifBlank { json.optString("comment").ifBlank { "DONE" } }
                if (!ok) {
                    return@withContext Result.failure(RuntimeException("خطای متاتریدر در سرور AWS: $msg"))
                }
                val orderId = json.optString("orderId").ifBlank { json.optString("ticket") }.takeIf { it.isNotBlank() }
                Result.success(
                    MetaApiTradeResult(
                        orderId = orderId,
                        positionId = orderId,
                        stringCode = json.optString("retcode").ifBlank { "TRADE_RETCODE_DONE" },
                        message = msg
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(
                RuntimeException("خطا در ارسال سفارش به سرور AWS: ${e.message ?: "خطای شبکه"}")
            )
        }
    }

    suspend fun placeTradeOrder(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String,
        direction: String,
        volumeLots: Double,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double,
        isLimitOrder: Boolean,
        comment: String
    ): Result<MetaApiTradeResult> = withContext(Dispatchers.IO) {
        val cleanToken = config.metaApiToken.trim()
        val cleanAccountId = config.metaApiAccountId.trim()
        if (cleanToken.isBlank() || cleanAccountId.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("تنظیمات MetaApi کامل نیست. ابتدا توکن و Account ID را در تنظیمات ثبت کنید.")
            )
        }

        val resolvedRegion = resolveRegion(config).getOrElse {
            return@withContext Result.failure(it)
        }

        val isShort = direction.equals("SHORT", ignoreCase = true) || direction.equals("SELL", ignoreCase = true)
        val actionType = when {
            isLimitOrder && isShort -> "ORDER_TYPE_SELL_LIMIT"
            isLimitOrder && !isShort -> "ORDER_TYPE_BUY_LIMIT"
            isShort -> "ORDER_TYPE_SELL"
            else -> "ORDER_TYPE_BUY"
        }

        val roundedLots = ((volumeLots.coerceIn(0.01, 50.0)) * 100.0).roundToLong() / 100.0
        val payload = JSONObject().apply {
            put("actionType", actionType)
            put("symbol", brokerSymbol.trim())
            put("volume", roundedLots)
            if (isLimitOrder && entryPrice.isFinite() && entryPrice > 0.0) {
                put("openPrice", roundPrice(entryPrice))
            }
            if (stopLoss.isFinite() && stopLoss > 0.0) {
                put("stopLoss", roundPrice(stopLoss))
            }
            if (takeProfit.isFinite() && takeProfit > 0.0) {
                put("takeProfit", roundPrice(takeProfit))
            }
            if (comment.isNotBlank()) {
                put("comment", comment.take(28))
            }
        }

        try {
            val tradeUrl = "https://mt-client-api-v1.$resolvedRegion.agiliumtrade.ai/users/current/accounts/$cleanAccountId/trade"
            val req = Request.Builder()
                .url(tradeUrl)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("auth-token", cleanToken)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()

            marketDataClient().newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = parseMetaApiErrorMessage(bodyStr, resp.code, brokerSymbol)
                    return@withContext Result.failure(RuntimeException(errMsg))
                }

                val json = try {
                    JSONObject(bodyStr)
                } catch (_: Exception) {
                    JSONObject()
                }
                val stringCode = json.optString("stringCode").ifBlank { "TRADE_RETCODE_DONE" }
                val message = json.optString("message").ifBlank { stringCode }
                val orderId = json.optString("orderId").takeIf { it.isNotBlank() }
                val positionId = json.optString("positionId").takeIf { it.isNotBlank() }

                val numericCode = json.optInt("numericCode", 10009)
                val failedBrokerCode = stringCode.startsWith("ERR_") && stringCode != "ERR_NO_ERROR"
                if (failedBrokerCode || (numericCode != 0 && numericCode !in 10008..10010 && json.has("numericCode"))) {
                    return@withContext Result.failure(
                        RuntimeException("رد سفارش توسط بروکر ($stringCode): $message")
                    )
                }

                Result.success(
                    MetaApiTradeResult(
                        orderId = orderId ?: positionId,
                        positionId = positionId,
                        stringCode = stringCode,
                        message = message
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(
                RuntimeException("خطا در ارسال سفارش به MetaApi: ${e.message ?: "خطای شبکه"}")
            )
        }
    }

    private fun roundPrice(value: Double): Double {
        return if (value < 10.0) {
            (value * 10_000.0).roundToLong() / 10_000.0
        } else {
            (value * 100.0).roundToLong() / 100.0
        }
    }

    private fun parseMetaApiErrorMessage(bodyStr: String, code: Int, symbolHint: String = ""): String {
        val serverMsg = try {
            val json = JSONObject(bodyStr)
            json.optString("message").ifBlank { json.optString("error") }
        } catch (_: Exception) {
            ""
        }
        return when (code) {
            401, 403 -> "توکن MetaApi نامعتبر است یا منقضی شده ($code)."
            404 -> if (symbolHint.isNotBlank()) {
                "نماد «$symbolHint» یا حساب MT5 در MetaApi پیدا نشد. پسوند بروکر یا وضعیت Connected را بررسی کنید."
            } else {
                "حساب متاتریدر در MetaApi پیدا نشد. Account ID و وضعیت Connected را بررسی کنید."
            }
            429 -> "محدودیت نرخ لحظه‌ای MetaApi (Rate Limit). چند ثانیه بعد دوباره تلاش کنید."
            else -> if (serverMsg.isNotBlank()) "خطای MetaApi ($code): $serverMsg" else "خطای MetaApi: HTTP $code"
        }
    }

    data class BrokerSymbolSpecification(
        val symbol: String,
        val contractSize: Double,
        val tickSize: Double,
        val tickValue: Double,
        val minVolume: Double,
        val maxVolume: Double,
        val volumeStep: Double,
        val profitCurrency: String
    )

    suspend fun fetchSymbolSpecification(
        config: MetaTraderBridgeConfig,
        brokerSymbol: String
    ): BrokerSymbolSpecification? = withContext(Dispatchers.IO) {
        val cleanSym = brokerSymbol.trim()
        if (cleanSym.isBlank()) return@withContext null
        try {
            val encodedSym = URLEncoder.encode(cleanSym, "UTF-8").replace("+", "%20")
            val reqBuilder = if (config.hasSelfHostedBridge) {
                val baseUrl = normalizeBridgeBaseUrl(config.webhookUrl)
                val b = Request.Builder().url("$baseUrl/spec?symbol=$encodedSym").header("Accept", "application/json").get()
                if (config.bridgeSecret.isNotBlank()) b.header("X-Bridge-Key", config.bridgeSecret.trim())
                b
            } else if (config.hasMetaApiCredentials) {
                val region = resolveRegion(config).getOrNull() ?: return@withContext null
                val cleanAcct = config.metaApiAccountId.trim()
                val cleanToken = config.metaApiToken.trim()
                val url = "https://mt-client-api-v1.$region.agiliumtrade.ai/users/current/accounts/$cleanAcct/symbols/$encodedSym/specification"
                Request.Builder().url(url).header("Accept", "application/json").header("auth-token", cleanToken).get()
            } else {
                return@withContext null
            }

            marketDataClient().newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                val contractSize = json.optDouble("contractSize", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: return@withContext null
                val tickSize = json.optDouble("tickSize", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
                    ?: json.optDouble("point", 0.01).takeIf { it.isFinite() && it > 0.0 } ?: 0.01
                val minVol = json.optDouble("minVolume", 0.01).takeIf { it.isFinite() && it > 0.0 } ?: 0.01
                val maxVol = json.optDouble("maxVolume", 100.0).takeIf { it.isFinite() && it > minVol } ?: 100.0
                val step = json.optDouble("volumeStep", 0.01).takeIf { it.isFinite() && it > 0.0 } ?: 0.01
                val tickVal = json.optDouble("tickValue", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
                    ?: (contractSize * tickSize)
                val profitCcy = json.optString("profitCurrency").ifBlank { "USD" }
                BrokerSymbolSpecification(
                    symbol = cleanSym,
                    contractSize = contractSize,
                    tickSize = tickSize,
                    tickValue = tickVal,
                    minVolume = minVol,
                    maxVolume = maxVol,
                    volumeStep = step,
                    profitCurrency = profitCcy
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}
