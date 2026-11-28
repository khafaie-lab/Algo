package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import com.example.network.ApiKeyStatus
import com.example.network.CacheStateStatus
import com.example.network.CandleValidator
import com.example.network.DukascopyHistoricalStore
import com.example.network.ExchangeSource
import com.example.network.FreshnessStatus
import com.example.network.GlobalOhlcvRepository
import com.example.network.GoldDiagnosticsState
import com.example.network.GoldMarketType
import com.example.network.MetaApiBridgeClient
import com.example.network.MetaTraderBridgeConfig
import com.example.network.NobitexRepository
import com.example.network.PriceBasis
import com.example.network.VolumeDataQuality
import com.example.quant.ConfluenceGroupWeights
import com.example.quant.DataQualityAttribution
import com.example.quant.EditableContractSpec
import com.example.quant.ExecutionCostModel
import com.example.quant.GoldMacroCalendar
import com.example.quant.MacroAlertSeverity
import com.example.quant.QuantScannerEngine
import com.example.quant.SignalStatus
import com.example.ui.screens.MarketView
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoldInstitutionalUpgradeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun buildSequentialCandles(
        count: Int,
        startPrice: Double = 2600.0,
        stepPerBar: Double = 2.5,
        stepMs: Long = 3_600_000L,
        endBeforeMs: Long = System.currentTimeMillis() - 7_200_000L,
        volume: Double = 1500.0
    ): List<Candle> {
        val firstTs = endBeforeMs - count * stepMs
        var p = startPrice
        return (0 until count).map { i ->
            val wave = if (i % 9 == 0) -stepPerBar * 0.45 else stepPerBar
            val o = p
            val c = (p + wave).coerceAtLeast(10.0)
            val h = maxOf(o, c) + 2.2
            val l = minOf(o, c) - 2.0
            p = c
            Candle(
                timestamp = firstTs + i * stepMs,
                open = o,
                high = h,
                low = l,
                close = c,
                volume = volume
            )
        }
    }

    private fun buildTwelveDataJson(count: Int, nowMs: Long, stepMs: Long = 3_600_000L): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val values = StringBuilder("[")
        for (idx in 0 until count) {
            if (idx > 0) values.append(",")
            // TwelveData typically returns newest-first
            val ts = nowMs - (idx + 2) * stepMs
            val base = 2720.0 - idx * 0.4
            values.append(
                """{"datetime":"${fmt.format(Date(ts))}","open":"$base","high":"${base + 2.0}","low":"${base - 1.5}","close":"${base + 0.8}"}"""
            )
        }
        values.append("]")
        return """{"meta":{"symbol":"XAU/USD","interval":"1h","currency_quote":"USD","type":"Physical Currency"},"values":$values,"status":"ok"}"""
    }

    // =========================================================================
    // 1. MARKET DATA & PROVENANCE TESTS
    // =========================================================================

    @Test
    fun `twelveData returns real spot XAUUSD in AUTO mode without falling back to crypto proxy`() = runBlocking {
        val nowMs = 1_763_000_000_000L
        val tdJson = buildTwelveDataJson(80, nowMs)
        var okxCalled = false
        var binanceCalled = false

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.contains("twelvedata.com") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(tdJson.toResponseBody("application/json".toMediaType()))
                        .build()
                    url.contains("okx.com") -> {
                        okxCalled = true
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(500).message("ShouldNotFallback").body("{}".toResponseBody()).build()
                    }
                    url.contains("binance.com") -> {
                        binanceCalled = true
                        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(500).message("ShouldNotFallback").body("{}".toResponseBody()).build()
                    }
                    else -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(404).message("NotFound").body("{}".toResponseBody()).build()
                }
            }
            .build()

        val repo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = mockHttp,
            twelveDataApiKeyProvider = { "valid-demo-key-123456" }
        )
        val res = repo.fetchOhlcvCandles("XAU/USD", "1h", limit = 60, sourceFilter = ExchangeSource.AUTO, nowMs = nowMs)

        assertFalse(res.isOffline)
        assertEquals(ApiKeyStatus.VALID, res.apiKeyStatus)
        assertNotNull(res.metadata)
        assertEquals("XAU/USD", res.metadata?.actualSourceSymbol)
        assertEquals(GoldMarketType.SPOT_FX, res.metadata?.marketType)
        assertEquals(PriceBasis.MID, res.metadata?.priceBasis)
        assertFalse(res.metadata!!.isProxy)
        assertTrue(res.metadata!!.isLive)
        assertFalse("Must NOT call crypto proxy fallback when TwelveData succeeds", okxCalled || binanceCalled)
    }

    @Test
    fun `twelveData detects 401 invalid key and 429 rate limit cleanly without fabricating prices`() = runBlocking {
        val nowMs = 1_763_000_000_000L

        val authFailHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"code":401,"message":"Invalid API key","status":"error"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val authRepo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = authFailHttp,
            twelveDataApiKeyProvider = { "bad-key-000" }
        )
        val authRes = authRepo.fetchOhlcvCandles("XAU/USD", "1h", sourceFilter = ExchangeSource.TWELVE_DATA, nowMs = nowMs)
        assertTrue(authRes.isOffline)
        assertTrue(authRes.isAuthError)
        assertEquals(ApiKeyStatus.INVALID_401_403, authRes.apiKeyStatus)
        assertTrue(authRes.candles.isEmpty())

        val rateLimitHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body("""{"code":429,"message":"You have run out of API credits","status":"error"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val rateRepo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = rateLimitHttp,
            twelveDataApiKeyProvider = { "rate-limited-key-123" }
        )
        val rateRes = rateRepo.fetchOhlcvCandles("XAU/USD", "1h", sourceFilter = ExchangeSource.TWELVE_DATA, nowMs = nowMs)
        assertTrue(rateRes.isOffline)
        assertTrue(rateRes.isRateLimited)
        assertEquals(ApiKeyStatus.RATE_LIMITED_429, rateRes.apiKeyStatus)
        assertTrue(rateRes.candles.isEmpty())
    }

    @Test
    fun `expired cache is never misrepresented as Live data`() = runBlocking {
        var nowMs = 1_763_000_000_000L
        var failNetwork = false
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (!failNetwork) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(buildTwelveDataJson(70, nowMs).toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Service Unavailable")
                        .body("""{"status":"error","message":"upstream down"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val repo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = mockHttp,
            twelveDataApiKeyProvider = { "valid-key-999" }
        )
        val fresh = repo.fetchOhlcvCandles("XAU/USD", "1h", sourceFilter = ExchangeSource.TWELVE_DATA, nowMs = nowMs)
        assertFalse(fresh.isOffline)
        assertTrue(fresh.metadata!!.isLive)

        // Advance past TTL and break network
        nowMs += 300_000L
        failNetwork = true
        val stale = repo.fetchOhlcvCandles("XAU/USD", "1h", sourceFilter = ExchangeSource.TWELVE_DATA, nowMs = nowMs)
        assertTrue("Expired cache fallback must set isStale=true", stale.isStale)
        assertFalse("Expired cache fallback must NEVER claim isLive=true", stale.metadata?.isLive ?: false)
        assertEquals(CacheStateStatus.STALE_ON_ERROR, stale.cacheStatus)
    }

    @Test
    fun `MarketDataViewModel preserves TWELVE_DATA source selection across restarts`() {
        val ctx = RuntimeEnvironment.getApplication()
        val vm1 = MarketDataViewModel()
        vm1.attachContext(ctx)
        vm1.setExchangeSource(ExchangeSource.TWELVE_DATA)
        assertEquals(ExchangeSource.TWELVE_DATA, vm1.selectedExchangeSource.value)

        // New ViewModel instance simulates process restart reading SharedPreferences
        val vm2 = MarketDataViewModel()
        vm2.attachContext(ctx)
        assertEquals(ExchangeSource.TWELVE_DATA, vm2.selectedExchangeSource.value)
    }

    @Test
    fun `CandleValidator drops unclosed trailing bar, deduplicates timestamps, flags gaps, and enforces strict 1m to 3m`() {
        val step1m = 60_000L
        val baseBucket = 1_763_000_040_000L // divisible check not needed if we align to 180_000L:
        val alignedStart = (baseBucket / 180_000L) * 180_000L
        val nowMs = alignedStart + 7 * step1m + 20_000L // Inside bar index 7 -> bar 7 is UNCLOSED

        val raw1m = listOf(
            // Bucket 0: 0, +1m, +2m (complete)
            Candle(alignedStart, 2600.0, 2602.0, 2599.0, 2601.0, 10.0),
            Candle(alignedStart + step1m, 2601.0, 2604.0, 2600.0, 2603.0, 20.0),
            // Duplicate timestamp on +1m (later record should survive)
            Candle(alignedStart + step1m, 2601.0, 2605.0, 2600.0, 2603.5, 25.0),
            Candle(alignedStart + 2 * step1m, 2603.5, 2606.0, 2602.5, 2605.0, 30.0),
            // Bucket 1: +3m present, +4m MISSING (gap!), +5m present -> incomplete bucket MUST be dropped
            Candle(alignedStart + 3 * step1m, 2605.0, 2607.0, 2604.0, 2606.0, 12.0),
            Candle(alignedStart + 5 * step1m, 2606.0, 2608.0, 2605.0, 2607.0, 14.0),
            // Corrupted OHLC bar (high < close) should be dropped
            Candle(alignedStart + 6 * step1m, 2607.0, 2606.0, 2605.0, 2609.0, 10.0),
            // Unclosed current 1m bar (nowMs < ts + 60s)
            Candle(alignedStart + 7 * step1m, 2608.0, 2609.0, 2607.0, 2608.5, 5.0)
        )

        val validated = CandleValidator.validateSeries(raw1m, "1m", nowMs = nowMs, dropIncompleteTrailingBar = true)
        assertEquals(1, validated.report.duplicateTimestampCount)
        assertEquals(1, validated.report.invalidOhlcCount)
        assertEquals(1, validated.report.droppedIncompleteCount)
        assertTrue(validated.report.gapCount >= 1)

        val agg3m = CandleValidator.aggregate1mTo3mStrict(raw1m, nowMs = nowMs)
        assertEquals("Only complete 3-bar consecutive bucket 0 may survive", 1, agg3m.candles.size)
        val onlyBar = agg3m.candles.first()
        assertEquals(2600.0, onlyBar.open, 1e-6)
        assertEquals(2606.0, onlyBar.high, 1e-6)
        assertEquals(2599.0, onlyBar.low, 1e-6)
        assertEquals(2605.0, onlyBar.close, 1e-6)
        assertEquals(65.0, onlyBar.volume, 1e-6) // 10 + 25 + 30
    }

    @Test
    fun `DukascopyHistoricalStore parses CSV and JSON as non-live historical archive and rejects mixed LTF HTF compatibility`() {
        val csv = """
            timestamp,open,high,low,close,volume
            2026-10-01T00:00:00Z,2650.0,2654.0,2648.0,2652.0,120
            2026-10-01T01:00:00Z,2652.0,2656.0,2651.0,2655.0,140
            2026-10-01T02:00:00Z,2655.0,2659.0,2653.0,2657.0,130
        """.trimIndent()
        val store = DukascopyHistoricalStore()
        val summary = store.importFromString(csv, "1h")
        assertNull(summary.errorMessage)
        assertEquals(3, summary.validCandles)

        val fetchRes = store.fetchHistoricalResult("1h", 10)
        assertFalse(fetchRes.isOffline)
        assertTrue(fetchRes.isStale)
        assertEquals(GoldMarketType.HISTORICAL_ARCHIVE, fetchRes.metadata?.marketType)
        assertFalse(fetchRes.metadata!!.isLive)

        val jsonPayload = """[{"timestamp":1760000000000,"open":2660.0,"high":2665.0,"low":2658.0,"close":2662.0,"volume":80}]"""
        val jsonSummary = store.importFromString(jsonPayload, "4h")
        assertEquals(1, jsonSummary.validCandles)

        // Compatibility check between Spot FX MID and Crypto Proxy LAST
        val spotMeta = fetchRes.metadata!!.copy(
            sourceProvider = "TwelveData",
            marketType = GoldMarketType.SPOT_FX,
            priceBasis = PriceBasis.MID
        )
        val proxyMeta = fetchRes.metadata!!.copy(
            sourceProvider = "Binance",
            marketType = GoldMarketType.CRYPTO_PROXY,
            priceBasis = PriceBasis.LAST
        )
        val (warnFa, warnEn) = CandleValidator.checkLtfHtfCompatibility(spotMeta, proxyMeta)
        assertTrue(warnFa.isNotBlank() && warnEn.isNotBlank())
    }

    // =========================================================================
    // 2. QUANT ENGINE MATHEMATICS & ZERO LOOK-AHEAD TESTS
    // =========================================================================

    @Test
    fun `emaSeriesStrict never shortens period and returns NaN for insufficient history`() {
        val shortCloses = (1..80).map { 2600.0 + it }
        val ema200 = QuantScannerEngine.emaSeriesStrict(shortCloses, 200)
        assertTrue("EMA200 on 80 bars must remain NaN", ema200.all { it.isNaN() })

        val ema50 = QuantScannerEngine.emaSeriesStrict(shortCloses, 50)
        assertTrue("First 49 entries of EMA50 must be NaN", ema50.take(49).all { it.isNaN() })
        assertTrue("Index 49+ of EMA50 must be finite", ema50.drop(49).all { it.isFinite() })
    }

    @Test
    fun `incomplete HTF never falls back to LTF candles`() {
        val ltf = buildSequentialCandles(240, stepPerBar = 3.0)
        val shortHtf = buildSequentialCandles(25, stepMs = 14_400_000L) // < 50 bars required

        val htfCtx = QuantScannerEngine.evaluateHtfContext(shortHtf, "4h")
        assertEquals("UNAVAILABLE", htfCtx.bias)
        assertFalse(htfCtx.isAvailable)
        assertFalse(htfCtx.isEma50Valid)

        val opp = QuantScannerEngine.analyzeAssetTimeframe(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = shortHtf,
            dataSource = "TwelveData XAU/USD",
            params = StrategyParams()
        )
        assertNotNull(opp)
        assertTrue(opp!!.htfBias.contains("UNAVAILABLE"))
        assertFalse(opp.isHtfAvailable)
    }

    @Test
    fun `volumeRatioSeries excludes current candle from baseline and zero volume does not trigger spike`() {
        val baseTs = 1_760_000_000_000L
        val candles = (0 until 10).map { i ->
            Candle(baseTs + i * 3_600_000L, 2600.0, 2605.0, 2595.0, 2602.0, volume = if (i == 9) 1000.0 else 100.0)
        }
        val ratios = QuantScannerEngine.volumeRatioSeries(candles, period = 20)
        assertEquals("Current bar must compare against prior bars avg (100), not diluted avg", 10.0, ratios.last(), 1e-6)

        val zeroVolCandles = buildSequentialCandles(220, volume = 0.0)
        val (volType, volQuality) = QuantScannerEngine.classifyVolumeDataQuality(zeroVolCandles, isSpotFx = true)
        assertEquals(VolumeDataQuality.MISSING_OR_ZERO, volQuality)
        assertEquals(com.example.network.VolumeType.UNAVAILABLE, volType)
    }

    @Test
    fun `zero look-ahead bias - altering future bars cannot alter past bar signal or swing confirmation`() {
        val prefix = buildSequentialCandles(160, stepPerBar = 3.0)
        val suffixA = buildSequentialCandles(20, startPrice = prefix.last().close, stepPerBar = 10.0, endBeforeMs = prefix.last().timestamp + 20 * 3_600_000L)
        val suffixB = buildSequentialCandles(20, startPrice = prefix.last().close, stepPerBar = -15.0, endBeforeMs = prefix.last().timestamp + 20 * 3_600_000L)

        val seriesA = prefix + suffixA
        val seriesB = prefix + suffixB
        val evalIdx = prefix.lastIndex

        val htf = buildSequentialCandles(100, stepPerBar = 6.0, stepMs = 14_400_000L)
        val htfCtx = QuantScannerEngine.evaluateHtfContext(htf, "4h")

        fun evalAtIndex(series: List<Candle>, idx: Int): QuantScannerEngine.BarSignalEvaluation {
            val closes = series.map { it.close }
            val onlyHistoricalPrefix = series.subList(0, idx + 1)
            return QuantScannerEngine.evaluateBarConfluence(
                candles = series,
                index = idx,
                htfContext = htfCtx,
                ema20 = QuantScannerEngine.emaSeriesStrict(closes, 20),
                ema50 = QuantScannerEngine.emaSeriesStrict(closes, 50),
                ema200 = QuantScannerEngine.emaSeriesStrict(closes, 200),
                rsi = QuantScannerEngine.wilderRsiSeries(closes, 14),
                atr = QuantScannerEngine.wilderAtrSeries(series, 14),
                adx = QuantScannerEngine.wilderAdxSeries(series, 14),
                volRatio = QuantScannerEngine.volumeRatioSeries(series, 20),
                allSwings = QuantScannerEngine.findConfirmedSwings(onlyHistoricalPrefix, leftBars = 3, rightBars = 3),
                params = StrategyParams()
            )
        }

        val resA = evalAtIndex(seriesA, evalIdx)
        val resB = evalAtIndex(seriesB, evalIdx)
        assertEquals(resA.direction, resB.direction)
        assertEquals(resA.score, resB.score)
        assertEquals(resA.stopLossPrice, resB.stopLossPrice, 1e-6)
        assertEquals(resA.tp1Price, resB.tp1Price, 1e-6)

        // Swings require rightBars=3 future confirmation, so no swing has confirmedAtIndex > series.lastIndex
        val swings = QuantScannerEngine.findConfirmedSwings(prefix, leftBars = 3, rightBars = 3)
        assertTrue(swings.all { it.confirmedAtIndex == it.index + 3 && it.confirmedAtIndex <= prefix.lastIndex })
    }

    // =========================================================================
    // 3. BACKTESTING, OOS PURGE, COST MODEL & A+ SAMPLE GATE TESTS
    // =========================================================================

    @Test
    fun `backtester enforces next-bar entry, OOS separation, transaction costs, and denies A+ when sample is insufficient`() {
        val ltf = buildSequentialCandles(480, startPrice = 2500.0, stepPerBar = 3.2)
        val htf = buildSequentialCandles(160, startPrice = 2400.0, stepPerBar = 6.0, stepMs = 14_400_000L)

        val zeroCostReport = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "TwelveData (XAU/USD)",
            baseParams = StrategyParams(),
            minScoreThreshold = 45,
            costModel = ExecutionCostModel(
                spreadPriceUnits = 0.0,
                commissionUsdPerLotRoundTrip = 0.0,
                slippageBps = 0.0,
                swapLongUsdPerLotNight = 0.0,
                swapShortUsdPerLotNight = 0.0
            )
        )!!

        val realisticCostReport = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "TwelveData (XAU/USD)",
            baseParams = StrategyParams(),
            minScoreThreshold = 45,
            costModel = ExecutionCostModel(
                spreadPriceUnits = 0.60,
                commissionUsdPerLotRoundTrip = 14.0,
                slippageBps = 6.0,
                swapLongUsdPerLotNight = -8.0,
                swapShortUsdPerLotNight = -2.0
            )
        )!!

        if (zeroCostReport.totalTrades > 0 && realisticCostReport.totalTrades > 0) {
            assertTrue(
                "Realistic costs must generate positive totalFeesPaidUsd",
                realisticCostReport.totalFeesPaidUsd > zeroCostReport.totalFeesPaidUsd
            )
            assertTrue(
                "Realistic spread/commission/slippage must reduce final equity vs zero-cost baseline",
                realisticCostReport.finalEquity <= zeroCostReport.finalEquity
            )
        }

        // Verify IS/OOS boundary integrity: no IS trade exits after an OOS trade enters
        val chrono = realisticCostReport.trades.reversed()
        val firstOosEntryTs = chrono.firstOrNull { it.isOutOfSample }?.entryTimestamp
        if (firstOosEntryTs != null) {
            assertTrue(
                "In-sample trades must never cross past OOS boundary start timestamp",
                chrono.filter { !it.isOutOfSample }.all { it.exitTimestamp <= firstOosEntryTs }
            )
        }

        // Verify 1m/3m generates high-sensitivity short-timeframe warning
        val oneMinLtf = buildSequentialCandles(360, stepMs = 180_000L, stepPerBar = 1.2)
        val threeMinReport = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "3m",
            ltfCandles = oneMinLtf,
            htfCandles = buildSequentialCandles(80, stepMs = 900_000L, stepPerBar = 2.0),
            dataSource = "MT5 Broker",
            baseParams = StrategyParams(),
            minScoreThreshold = 45
        )!!
        assertTrue(threeMinReport.shortTimeframeWarning.isNotBlank())

        // High threshold -> low OOS sample -> gradeRationale must disclose INSUFFICIENT_SAMPLE
        val tinySampleReport = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = ltf.takeLast(120),
            htfCandles = htf,
            dataSource = "TwelveData",
            baseParams = StrategyParams(),
            minScoreThreshold = 90
        )!!
        assertTrue(tinySampleReport.oosTrades < 5)
        assertTrue(tinySampleReport.gradeRationale.contains("INSUFFICIENT_SAMPLE"))
    }

    // =========================================================================
    // 4. RISK SIZING (CUSTOM CONTRACT SPEC, CURRENCY CONVERSION, NON-BLOCKING)
    // =========================================================================

    @Test
    fun `calculateMtLotSize uses custom contract spec, tick value, conversion rate, and never hard-blocks`() {
        val custom = EditableContractSpec(
            contractSize = 100.0,
            tickSize = 0.01,
            tickValue = 1.0,
            minLot = 0.05,
            maxLot = 20.0,
            lotStep = 0.05,
            profitCurrency = "USD",
            accountCurrency = "EUR",
            conversionRateToAccount = 0.92,
            isCustomOverride = true
        )
        val spec = QuantScannerEngine.instrumentSpecFor("XAU/USD", custom)
        // Risk 100 EUR, entry = 2650.0, stop = 2640.0 ($10 = 1000 ticks * $1 * 0.92 = 920 EUR/lot -> 0.1087 lots -> clamped step 0.10 lots)
        val calc = QuantScannerEngine.calculateMtLotSize(
            riskAmountUsd = 100.0,
            entry = 2650.0,
            stopLoss = 2640.0,
            spec = spec
        )
        assertTrue(calc.hasValidSpec)
        assertEquals(100.0 / 920.0, calc.exactLots, 0.001)
        assertEquals(0.10, calc.clampedLots, 0.0001)
        assertEquals(92.0, calc.postRoundingRiskAccountCcy, 0.5)
        assertEquals(0.92, calc.conversionRateUsed, 0.0001)

        // Under-min-lot scenario discloses both theoretical & broker min-lot risk without blocking
        val smallCalc = QuantScannerEngine.calculateMtLotSize(
            riskAmountUsd = 10.0,
            entry = 2650.0,
            stopLoss = 2640.0,
            spec = spec
        )
        assertTrue(smallCalc.isUnderMinLot)
        assertEquals(0.05, smallCalc.clampedLots, 0.0001)
        assertTrue(smallCalc.postRoundingRiskAccountCcy > smallCalc.theoreticalRiskAccountCcy)

        // Even with heavy daily loss, guardrails MUST keep allowed = true (Rule 4)
        val nowMs = System.currentTimeMillis()
        val bigLoss = TradeRecord(
            id = "L1",
            symbol = "XAU/USD",
            direction = "LONG",
            entryPrice = "2600",
            targetPrice = "2640",
            stopLoss = "2580",
            riskAmount = 500.0,
            positionSize = "0.25 Lot",
            pnl = -500.0,
            status = TradeStatus.LOSS,
            timestamp = "Now",
            riskReward = "1:2",
            timestampMs = nowMs - 60_000L
        )
        val guardrail = QuantScannerEngine.evaluatePortfolioGuardrails(emptyList(), listOf(bigLoss), "XAU/USD", "LONG", 5000.0, nowMs)
        assertTrue(guardrail.allowed)
        assertTrue(guardrail.warningsFa.isNotEmpty())
    }

    // =========================================================================
    // 5. DST-AWARE GOLD SESSION & US MACRO CALENDAR TESTS
    // =========================================================================

    @Test
    fun `evaluateGoldSession adjusts accurately for Winter EST vs Summer EDT and MacroCalendar detects proximity`() {
        // 13:30 UTC in July (Summer EDT = 09:30 NY, BST = 14:30 London -> OVERLAP!)
        val julySummerUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.JULY, 15, 13, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val summerSession = QuantScannerEngine.evaluateGoldSession(julySummerUtc)
        assertEquals(QuantScannerEngine.GoldSessionStatus.LONDON_NY_OVERLAP, summerSession.status)

        // 14:30 UTC in January (Winter EST = 09:30 NY, GMT = 14:30 London -> OVERLAP!)
        val janWinterUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.JANUARY, 14, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val winterSession = QuantScannerEngine.evaluateGoldSession(janWinterUtc)
        assertEquals(QuantScannerEngine.GoldSessionStatus.LONDON_NY_OVERLAP, winterSession.status)

        // Daily rollover 17:15 NY (Mon-Thu) -> DAILY_ROLLOVER_BREAK
        val nyRolloverCal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            set(2026, Calendar.OCTOBER, 14, 17, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val rolloverSession = QuantScannerEngine.evaluateGoldSession(nyRolloverCal.timeInMillis)
        assertEquals(QuantScannerEngine.GoldSessionStatus.DAILY_ROLLOVER_BREAK, rolloverSession.status)

        // Macro Calendar proximity within 15 minutes of a FOMC event
        val fomcEvent = GoldMacroCalendar.scheduledFixedMacroEvents.first { it.id.startsWith("FOMC-") }
        val alerts = GoldMacroCalendar.evaluateProximityAlerts(nowMs = fomcEvent.timestampUtcMs - 15 * 60_000L)
        assertTrue(alerts.any { it.event.id == fomcEvent.id && it.severity == MacroAlertSeverity.CRITICAL_WINDOW })
    }

    // =========================================================================
    // 6. ROBOLECTRIC COMPOSE UI DIAGNOSTICS & PROXY ATTRIBUTION TEST
    // =========================================================================

    @Test
    fun `MarketView displays XAUUSD DATA DIAGNOSTICS, Proxy notice, Test Connection and Dukascopy import buttons`() {
        var testClicked = false
        var importClicked = false
        val diag = GoldDiagnosticsState(
            requestedSymbol = "XAU/USD",
            actualSourceSymbol = "PAXGUSDT",
            sourceProvider = "Binance (Crypto Proxy)",
            marketType = GoldMarketType.CRYPTO_PROXY,
            priceBasis = PriceBasis.LAST,
            lastCandleTimestampUtcMs = 1_763_000_000_000L,
            lastFetchedUtcMs = 1_763_000_005_000L,
            dataLatencyMs = 420L,
            receivedCandleCount = 120,
            validCandleCount = 119,
            gapCount = 0,
            apiKeyStatus = ApiKeyStatus.NOT_REQUIRED,
            connectionStatus = "Proxy Fallback",
            cacheStatus = CacheStateStatus.FRESH_LIVE,
            freshnessStatus = FreshnessStatus.LIVE,
            isProxy = true,
            proxyNoticeFa = "داده فعلی طلا از توکن جانشین PAXGUSDT تامین شده است، نه اسپات مستقیم XAU/USD."
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    MarketView(
                        markets = listOf(
                            NobitexMarketItem(
                                symbol = "XAU/USD",
                                nameFa = "طلای جهانی",
                                nameEn = "Gold Spot",
                                priceUsdt = 2680.0,
                                priceToman = 0.0,
                                dayChange = 0.85,
                                dayHighToman = 2690.0,
                                dayLowToman = 2665.0,
                                volume24h = 0.0
                            )
                        ),
                        selectedAsset = "XAU/USD",
                        serverPriority = "AUTO",
                        isFa = true,
                        goldDiagnostics = diag,
                        onSelectAsset = {},
                        onNavigateToChart = {},
                        onOpenOrderBook = {},
                        onQuickOrder = {},
                        onTestGoldConnection = { testClicked = true },
                        onImportDukascopyFile = { importClicked = true }
                    )
                }
            }
        }

        // Verify diagnostics card & proxy warning are rendered
        composeRule.onNodeWithTag("xauusd_diagnostics_card").performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodes(hasText("PAXGUSDT", substring = true)).fetchSemanticsNodes().isNotEmpty())

        // Expand diagnostics card
        composeRule.onNodeWithTag("xauusd_diagnostics_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("test_gold_connection_button").performScrollTo().performClick()
        assertTrue(testClicked)

        composeRule.onNodeWithTag("import_dukascopy_button").performScrollTo().performClick()
        assertTrue(importClicked)
    }
}
