package com.example.network

import com.example.Candle
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Independent OANDA v20 REST client for XAU_USD Spot Gold.
 * Strictly queries GET /v3/accounts/{accountID}/instruments first to verify XAU_USD availability
 * before issuing pricing or candle requests. Never hardcodes practice/live availability.
 */
class OandaMarketDataClient(
    private val httpClient: OkHttpClient,
    private val apiKeyProvider: () -> String,
    private val accountIdProvider: () -> String,
    private val useLiveEndpointProvider: () -> Boolean = { false }
) {
    private val allowedInstrumentsCache = ConcurrentHashMap<String, Set<String>>()
    private val candleCache = ConcurrentHashMap<String, Pair<Long, OhlcvFetchResult>>()
    private val tickerCache = ConcurrentHashMap<String, Pair<Long, GlobalTickerSnapshot>>()

    fun hasCredentials(): Boolean {
        val token = apiKeyProvider().trim()
        val acct = accountIdProvider().trim()
        return token.isNotEmpty() && token != "OANDA_API_KEY_DEFAULT_VALUE" &&
            acct.isNotEmpty() && acct != "OANDA_ACCOUNT_ID_DEFAULT_VALUE"
    }

    private fun baseUrl(): String {
        return if (useLiveEndpointProvider()) {
            "https://api-fxtrade.oanda.com/v3"
        } else {
            "https://api-fxpractice.oanda.com/v3"
        }
    }

    private fun toOandaGranularity(interval: String): String = when (interval.lowercase(Locale.US).trim()) {
        "1m" -> "M1"
        "3m" -> "M1" // aggregated strictly via CandleValidator.aggregate1mTo3mStrict
        "5m" -> "M5"
        "15m" -> "M15"
        "30m" -> "M30"
        "1h" -> "H1"
        "4h" -> "H4"
        "1d" -> "D"
        else -> "H1"
    }

    private fun parseRfc3339UtcMs(raw: String): Long {
        val clean = raw.trim().replace(Regex("\\.\\d{6,}Z$"), "Z")
        val utc = TimeZone.getTimeZone("UTC")
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = utc
                    isLenient = false
                }
                val ts = sdf.parse(clean)?.time
                if (ts != null && ts > 0L) return ts
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    /**
     * Checks permitted account instruments at /v3/accounts/{accountID}/instruments
     * and returns true if XAU_USD is explicitly permitted.
     */
    fun verifyInstrumentPermission(instrument: String = "XAU_USD"): Result<Boolean> {
        if (!hasCredentials()) {
            return Result.failure(IllegalStateException("کلید یا شناسه حساب OANDA v20 تنظیم نشده است."))
        }
        val acct = accountIdProvider().trim()
        val token = apiKeyProvider().trim()
        allowedInstrumentsCache[acct]?.let { cached ->
            return Result.success(cached.contains(instrument))
        }
        return try {
            val req = Request.Builder()
                .url("${baseUrl()}/accounts/$acct/instruments")
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Accept-Datetime-Format", "RFC3339")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = parseOandaError(body, resp.code)
                    return Result.failure(RuntimeException(err))
                }
                val arr = JSONObject(body).optJSONArray("instruments")
                    ?: return Result.failure(RuntimeException("فهرست ابزارهای OANDA در پاسخ وجود ندارد."))
                val allowed = HashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name").orEmpty()
                    if (name.isNotBlank()) allowed.add(name)
                }
                allowedInstrumentsCache[acct] = allowed
                Result.success(allowed.contains(instrument))
            }
        } catch (e: Exception) {
            Result.failure(RuntimeException("خطا در بررسی دسترسی ابزارهای OANDA: ${e.message ?: "خطای شبکه"}"))
        }
    }

    fun fetchXauUsdCandles(
        interval: String,
        limit: Int = 500,
        nowMs: Long = System.currentTimeMillis()
    ): OhlcvFetchResult {
        if (!hasCredentials()) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "OANDA v20",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "توکن یا Account ID سرویس OANDA v20 در Secrets تنظیم نشده است.",
                isMissingApiKey = true,
                apiKeyStatus = ApiKeyStatus.MISSING_OR_DEFAULT
            )
        }

        val is3mAgg = interval.equals("3m", ignoreCase = true)
        val granularity = toOandaGranularity(interval)
        val reqCount = if (is3mAgg) (limit * 3).coerceIn(180, 1000) else limit.coerceIn(40, 1000)
        val cacheKey = "${accountIdProvider().trim()}|$interval|$limit"
        candleCache[cacheKey]?.let { (cachedAt, res) ->
            if (nowMs - cachedAt <= 20_000L && res.candles.isNotEmpty()) {
                return res.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
            }
        }

        val permission = verifyInstrumentPermission("XAU_USD")
        val isPermitted = permission.getOrElse { err ->
            val isAuth = err.message?.contains("401") == true || err.message?.contains("403") == true
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "OANDA v20",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = err.message ?: "خطا در اعتبارسنجی حساب OANDA",
                isAuthError = isAuth,
                apiKeyStatus = if (isAuth) ApiKeyStatus.INVALID_401_403 else ApiKeyStatus.UNVERIFIED
            )
        }
        if (!isPermitted) {
            return OhlcvFetchResult(
                candles = emptyList(),
                source = "OANDA v20",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "نماد XAU_USD برای حساب فعلی OANDA v20 مجاز نیست (محدودیت رگولاتوری یا نوع حساب).",
                isPlanRestricted = true,
                apiKeyStatus = ApiKeyStatus.PLAN_RESTRICTED
            )
        }

        return try {
            val token = apiKeyProvider().trim()
            val url = "${baseUrl()}/instruments/XAU_USD/candles?granularity=$granularity&price=MBA&count=$reqCount"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Accept-Datetime-Format", "RFC3339")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = parseOandaError(body, resp.code)
                    val stale = candleCache[cacheKey]?.second?.takeIf { it.candles.isNotEmpty() }
                    if (stale != null) {
                        return stale.copy(
                            isStale = true,
                            isOffline = true,
                            source = "OANDA v20 (Cache)",
                            cacheStatus = CacheStateStatus.STALE_ON_ERROR,
                            errorMessage = err
                        )
                    }
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "OANDA v20",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = err,
                        isRateLimited = resp.code == 429,
                        isAuthError = resp.code == 401 || resp.code == 403
                    )
                }

                val json = JSONObject(body)
                val arr = json.optJSONArray("candles")
                if (arr == null || arr.length() == 0) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "OANDA v20",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "پاسخ کندل‌های XAU_USD از OANDA خالی بود."
                    )
                }

                val parsed = ArrayList<Candle>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val complete = item.optBoolean("complete", true)
                    if (!complete) continue
                    val ts = parseRfc3339UtcMs(item.optString("time"))
                    val midObj = item.optJSONObject("mid") ?: item.optJSONObject("bid") ?: continue
                    val o = midObj.optString("o").toDoubleOrNull() ?: Double.NaN
                    val h = midObj.optString("h").toDoubleOrNull() ?: Double.NaN
                    val l = midObj.optString("l").toDoubleOrNull() ?: Double.NaN
                    val c = midObj.optString("c").toDoubleOrNull() ?: Double.NaN
                    val v = item.optDouble("volume", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                    parsed.add(Candle(ts, o, h, l, c, v))
                }

                val (finalBars, report) = if (is3mAgg) {
                    val agg = CandleValidator.aggregate1mTo3mStrict(parsed, nowMs)
                    agg.candles.takeLast(limit) to agg.report
                } else {
                    val v = CandleValidator.validateSeries(
                        rawCandles = parsed,
                        interval = interval,
                        nowMs = nowMs,
                        dropIncompleteTrailingBar = true,
                        marketType = GoldMarketType.SPOT_FX
                    )
                    v.candles.takeLast(limit) to v.report
                }

                if (finalBars.size < 20) {
                    return OhlcvFetchResult(
                        candles = emptyList(),
                        source = "OANDA v20",
                        fetchedAtMs = nowMs,
                        isOffline = true,
                        errorMessage = "تعداد کندل معتبر XAU_USD از OANDA ناکافی است (${finalBars.size} کندل).",
                        validationReport = report
                    )
                }

                val meta = MarketDataMetadata(
                    requestedSymbol = "XAU/USD",
                    actualSourceSymbol = "XAU_USD",
                    sourceProvider = "OANDA v20",
                    exchangeOrBroker = if (useLiveEndpointProvider()) "OANDA Live v20" else "OANDA Practice v20",
                    marketType = GoldMarketType.SPOT_FX,
                    priceBasis = PriceBasis.MID,
                    quoteCurrency = "USD",
                    volumeType = VolumeType.TICK_VOLUME,
                    volumeQuality = VolumeDataQuality.TICK_ONLY,
                    candleTimestampUtcMs = finalBars.last().timestamp,
                    fetchedAtUtcMs = nowMs,
                    isLive = !report.isStale,
                    isStale = report.isStale,
                    isProxy = false,
                    dataQuality = if (report.isStale) DataQualityLevel.STALE_CACHE else DataQualityLevel.VERIFIED_SPOT,
                    priceBasisWarningFa = "کندل‌های تاریخی OANDA بر مبنای Mid محاسبه شده‌اند و اجرای سفارش بر اساس Bid/Ask است.",
                    priceBasisWarningEn = "OANDA candles use MID basis; live execution uses Bid/Ask spread."
                )

                val res = OhlcvFetchResult(
                    candles = finalBars,
                    source = "OANDA v20 (XAU_USD)",
                    fetchedAtMs = nowMs,
                    isOffline = false,
                    isStale = report.isStale,
                    metadata = meta,
                    validationReport = report,
                    apiKeyStatus = ApiKeyStatus.VALID,
                    cacheStatus = CacheStateStatus.FRESH_LIVE
                )
                candleCache[cacheKey] = nowMs to res
                res
            }
        } catch (e: Exception) {
            OhlcvFetchResult(
                candles = emptyList(),
                source = "OANDA v20",
                fetchedAtMs = nowMs,
                isOffline = true,
                errorMessage = "خطا در دریافت کندل OANDA v20: ${e.message ?: "خطای شبکه"}"
            )
        }
    }

    fun fetchXauUsdTicker(nowMs: Long = System.currentTimeMillis()): GlobalTickerSnapshot? {
        if (!hasCredentials()) return null
        val acct = accountIdProvider().trim()
        tickerCache[acct]?.let { (ts, snap) ->
            if (nowMs - ts <= 8_000L && snap.lastUsdt > 0.0) {
                return snap.copy(cacheStatus = CacheStateStatus.CACHE_HIT)
            }
        }
        val perm = verifyInstrumentPermission("XAU_USD")
        val allowed = perm.getOrElse { err ->
            return GlobalTickerSnapshot(
                0.0, 0.0, 0.0, 0.0, 0.0,
                source = "OANDA v20",
                errorMessage = err.message
            )
        }
        if (!allowed) {
            return GlobalTickerSnapshot(
                0.0, 0.0, 0.0, 0.0, 0.0,
                source = "OANDA v20",
                errorMessage = "نماد XAU_USD در حساب OANDA مجاز نیست."
            )
        }
        return try {
            val token = apiKeyProvider().trim()
            val url = "${baseUrl()}/accounts/$acct/pricing?instruments=XAU_USD"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .header("Accept-Datetime-Format", "RFC3339")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return GlobalTickerSnapshot(
                        0.0, 0.0, 0.0, 0.0, 0.0,
                        source = "OANDA v20",
                        errorMessage = parseOandaError(body, resp.code)
                    )
                }
                val pricesArr = JSONObject(body).optJSONArray("prices")
                val priceObj = pricesArr?.optJSONObject(0) ?: return null
                val bid = priceObj.optJSONArray("bids")?.optJSONObject(0)?.optString("price")?.toDoubleOrNull() ?: 0.0
                val ask = priceObj.optJSONArray("asks")?.optJSONObject(0)?.optString("price")?.toDoubleOrNull() ?: 0.0
                val mid = if (bid > 0.0 && ask > 0.0) (bid + ask) / 2.0 else maxOf(bid, ask)
                if (mid <= 0.0) return null
                val quoteTs = parseRfc3339UtcMs(priceObj.optString("time")).takeIf { it > 0L } ?: nowMs
                val meta = MarketDataMetadata(
                    requestedSymbol = "XAU/USD",
                    actualSourceSymbol = "XAU_USD",
                    sourceProvider = "OANDA v20",
                    exchangeOrBroker = if (useLiveEndpointProvider()) "OANDA Live v20" else "OANDA Practice v20",
                    marketType = GoldMarketType.SPOT_FX,
                    priceBasis = PriceBasis.BID_ASK,
                    quoteCurrency = "USD",
                    volumeType = VolumeType.TICK_VOLUME,
                    volumeQuality = VolumeDataQuality.TICK_ONLY,
                    candleTimestampUtcMs = quoteTs,
                    fetchedAtUtcMs = nowMs,
                    isLive = true,
                    isStale = false,
                    isProxy = false,
                    dataQuality = DataQualityLevel.VERIFIED_SPOT,
                    bidPrice = bid,
                    askPrice = ask,
                    spreadPrice = if (bid > 0.0 && ask > 0.0) (ask - bid).coerceAtLeast(0.0) else 0.0
                )
                val snap = GlobalTickerSnapshot(
                    lastUsdt = mid,
                    change24hPct = 0.0,
                    volume24h = 0.0,
                    high24h = ask,
                    low24h = bid,
                    source = "OANDA v20 (XAU_USD)",
                    metadata = meta,
                    apiKeyStatus = ApiKeyStatus.VALID,
                    cacheStatus = CacheStateStatus.FRESH_LIVE
                )
                tickerCache[acct] = nowMs to snap
                snap
            }
        } catch (e: Exception) {
            GlobalTickerSnapshot(0.0, 0.0, 0.0, 0.0, 0.0, "OANDA v20", errorMessage = e.message)
        }
    }

    private fun parseOandaError(body: String, code: Int): String {
        val serverMsg = try {
            JSONObject(body).optString("errorMessage")
        } catch (_: Exception) {
            ""
        }
        return when (code) {
            401, 403 -> "توکن یا دسترسی OANDA v20 نامعتبر است (HTTP $code). ${serverMsg}".trim()
            429 -> "محدودیت نرخ OANDA v20 (HTTP 429)."
            else -> if (serverMsg.isNotBlank()) "خطای OANDA ($code): $serverMsg" else "خطای OANDA: HTTP $code"
        }
    }
}
