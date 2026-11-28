package com.example

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.example.network.ExchangeSource
import com.example.network.GlobalOhlcvRepository
import com.example.network.MetaApiBridgeClient
import com.example.network.MetaTraderBridgeConfig
import com.example.network.MetaTraderExecutionMode
import com.example.network.NobitexRepository
import com.example.network.QuickExecutionStatus
import com.example.quant.QuantScannerEngine
import com.example.ui.components.MetaTraderBridgeCard
import com.example.ui.screens.ChartView
import com.example.ui.screens.ScannerView
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScalpingAndMetaTraderBridgeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `aggregate1mTo3m builds exact closed 3m buckets and drops trailing unclosed bar`() {
        // Align start to exact 3-minute UTC boundary
        val bucket0 = 1_700_000_100_000L - (1_700_000_100_000L % 180_000L)
        val oneMin = listOf(
            // Bucket 0 (3 complete 1m bars)
            Candle(bucket0 + 0L, 2600.0, 2602.0, 2599.0, 2601.0, 10.0),
            Candle(bucket0 + 60_000L, 2601.0, 2605.0, 2600.5, 2604.0, 15.0),
            Candle(bucket0 + 120_000L, 2604.0, 2604.5, 2598.0, 2603.0, 20.0),
            // Bucket 1 (3 complete 1m bars)
            Candle(bucket0 + 180_000L, 2603.0, 2607.0, 2602.0, 2606.0, 12.0),
            Candle(bucket0 + 240_000L, 2606.0, 2609.0, 2605.0, 2608.0, 18.0),
            Candle(bucket0 + 300_000L, 2608.0, 2610.0, 2607.0, 2609.5, 25.0),
            // Bucket 2 (incomplete active trailing bucket: only 2 bars)
            Candle(bucket0 + 360_000L, 2609.5, 2611.0, 2609.0, 2610.5, 9.0),
            Candle(bucket0 + 420_000L, 2610.5, 2612.0, 2610.0, 2611.0, 8.0)
        )

        val agg = GlobalOhlcvRepository.aggregate1mTo3m(
            oneMinCandles = oneMin,
            nowMs = bucket0 + 460_000L
        )
        assertEquals(2, agg.size)
        assertEquals(bucket0, agg[0].timestamp)
        assertEquals(2600.0, agg[0].open, 1e-6)
        assertEquals(2605.0, agg[0].high, 1e-6)
        assertEquals(2598.0, agg[0].low, 1e-6)
        assertEquals(2603.0, agg[0].close, 1e-6)
        assertEquals(45.0, agg[0].volume, 1e-6)

        assertEquals(bucket0 + 180_000L, agg[1].timestamp)
        assertEquals(2603.0, agg[1].open, 1e-6)
        assertEquals(2610.0, agg[1].high, 1e-6)
        assertEquals(2602.0, agg[1].low, 1e-6)
        assertEquals(2609.5, agg[1].close, 1e-6)
        assertEquals(55.0, agg[1].volume, 1e-6)
    }

    @Test
    fun `scalping htf alignment and 3m gold backtest succeed cleanly`() {
        assertEquals("15m", QuantScannerEngine.htfFor("1m"))
        assertEquals("15m", QuantScannerEngine.htfFor("3m"))
        assertEquals("1h", QuantScannerEngine.htfFor("5m"))

        val baseTs = 1_700_000_040_000L
        var price = 2620.0
        val bars3m = (0 until 320).map { i ->
            val wave = if (i % 10 in 7..9) -1.8 else 2.2
            val open = price
            val close = (price + wave).coerceAtLeast(100.0)
            price = close
            Candle(
                timestamp = baseTs + i * 180_000L,
                open = open,
                high = maxOf(open, close) + 1.5,
                low = minOf(open, close) - 1.5,
                close = close,
                volume = 0.0
            )
        }
        val bars15m = (0 until 120).map { i ->
            val open = 2580.0 + i * 2.5
            val close = open + 2.0
            Candle(
                timestamp = baseTs + i * 900_000L,
                open = open,
                high = close + 3.0,
                low = open - 2.0,
                close = close,
                volume = 0.0
            )
        }

        val report = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "3m",
            ltfCandles = bars3m,
            htfCandles = bars15m,
            dataSource = "TwelveData (XAU/USD • 1m→3m)",
            baseParams = StrategyParams(),
            minScoreThreshold = 45,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )
        assertNotNull("3m XAU/USD backtest must produce a valid report", report)
        assertEquals("3m", report!!.timeframe)
    }

    @Test
    fun `backtest lab displays 1m 3m 5m chips and runs Gold 3m preset`() {
        var lastRunSymbol = ""
        var lastRunTf = ""

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    BacktestLabDialog(
                        initialSymbol = "XAU/USD",
                        initialTimeframe = "3m",
                        watchlistSymbols = listOf("XAU/USD", "BTC", "ETH"),
                        currentParams = StrategyParams(),
                        backtestState = BacktestLabState.Idle,
                        isFa = true,
                        onRunBacktest = { sym, tf, _, _, _, _, _, _ ->
                            lastRunSymbol = sym
                            lastRunTf = tf
                        },
                        onApplyParams = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("1M").assertIsDisplayed()
        composeRule.onNodeWithText("3M").assertIsDisplayed()
        composeRule.onNodeWithText("5M").assertIsDisplayed()

        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("backtest_preset_gold_3m"))
        composeRule.onNodeWithTag("backtest_preset_gold_3m").performClick()
        composeRule.waitForIdle()

        assertEquals("XAU/USD", lastRunSymbol)
        assertEquals("3m", lastRunTf)
    }

    @Test
    fun `scanner triggers immediate 1-tap MT5 execute and exposes SCALP filter`() {
        val opp3m = ScannerOpportunity(
            id = "XAU_3M",
            symbol = "XAU/USD",
            timeframe = "3m",
            direction = "LONG",
            confluenceScore = 78,
            grade = "A GRADE",
            entryPrice = "$2,640.00",
            stopLoss = "$2,635.00",
            tp1 = "$2,650.00",
            tp2 = "$2,655.00",
            tp3 = "$2,660.00",
            riskReward = "1:2.0",
            rsiValue = 42.0,
            adxValue = 28.0,
            atrPercent = 0.18,
            htfBias = "15M BULLISH",
            divergenceType = "Bullish Divergence",
            structureBreakType = "BOS",
            isDualConfirmed = true,
            passedConditions = listOf("EMA Aligned"),
            dataSource = "TwelveData (XAU/USD • 1m→3m)",
            scannedAt = "12:03",
            entryPriceValue = 2640.0,
            stopLossValue = 2635.0,
            tp1Value = 2650.0,
            tp2Value = 2655.0,
            tp3Value = 2660.0
        )

        var quickExecutedId = ""
        var selectedTf = ""
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    ScannerView(
                        opportunities = listOf(opp3m),
                        isScanning = false,
                        selectedTimeframe = "SCALP",
                        isFa = true,
                        quickExecutionStatus = QuickExecutionStatus.Idle,
                        onSelectTimeframe = { selectedTf = it },
                        onRescan = {},
                        onQuickExecute = { quickExecutedId = it.id },
                        onSelectOpportunity = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("scanner_tf_scalp").assertIsDisplayed().performClick()
        assertEquals("SCALP", selectedTf)

        composeRule.onNodeWithTag("scanner_quick_execute_XAU_3M")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals("XAU_3M", quickExecutedId)
    }

    @Test
    fun `metatrader bridge card triggers verification and aronmarkets market data toggle`() {
        var verifiedPair: Pair<String, String>? = null
        var lastSavedConfig: MetaTraderBridgeConfig? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier.verticalScroll(
                            androidx.compose.foundation.rememberScrollState()
                        )
                    ) {
                        MetaTraderBridgeCard(
                            config = MetaTraderBridgeConfig(
                                metaApiAccountId = "acc-123",
                                metaApiToken = "tok-xyz",
                                preferMetaApiMarketData = true
                            ),
                            isVerifying = false,
                            verificationNote = null,
                            isFa = true,
                            onSaveConfig = { lastSavedConfig = it },
                            onVerifyMetaApi = { tok, acc -> verifiedPair = tok to acc }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("mt_mode_metaapi").performScrollTo().performClick()
        assertEquals(MetaTraderExecutionMode.METAAPI, lastSavedConfig?.executionMode)

        composeRule.onNodeWithTag("toggle_metaapi_market_data").performScrollTo().performClick()
        assertFalse(lastSavedConfig?.preferMetaApiMarketData ?: true)

        composeRule.onNodeWithTag("verify_metaapi_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNotNull(verifiedPair)
        assertTrue(verifiedPair!!.first == "tok-xyz" && verifiedPair!!.second == "acc-123")
    }

    @Test
    fun `metaapi parses aronmarkets XAUUSD price and M3 candles and bypasses twelvedata`() = runBlocking {
        val snap = MetaApiBridgeClient.parseCurrentPriceJson(
            """{"symbol":"XAUUSD","bid":2650.20,"ask":2650.60,"time":"2026-11-21T12:00:00.000Z"}""",
            "AronMarkets-MT5 (XAUUSD)"
        )
        assertNotNull(snap)
        assertEquals(2650.40, snap!!.lastUsdt, 1e-4)
        assertEquals(2650.20, snap.low24h, 1e-4)
        assertEquals(2650.60, snap.high24h, 1e-4)

        val nowMs = System.currentTimeMillis()
        val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.000'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val candlesJson = buildString {
            append("[")
            for (i in 0 until 25) {
                if (i > 0) append(",")
                val ts = nowMs - (26 - i) * 180_000L
                val tsStr = isoFmt.format(java.util.Date(ts))
                val price = 2640.0 + i * 0.5
                append("""{"time":"$tsStr","open":$price,"high":${price + 1.0},"low":${price - 0.5},"close":${price + 0.3},"tickVolume":${100 + i}}""")
            }
            append("]")
        }

        var twelveDataCalled = false
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("twelvedata.com")) {
                    twelveDataCalled = true
                }
                val bodyJson = when {
                    url.contains("current-price") ->
                        """{"symbol":"XAUUSD","bid":2661.10,"ask":2661.50}"""
                    url.contains("historical-market-data") && url.contains("/symbols/XAUUSD/timeframes/3m/candles") ->
                        candlesJson
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val metaClient = MetaApiBridgeClient(mockHttp)
        val cfg = MetaTraderBridgeConfig(
            metaApiToken = "test-token",
            metaApiAccountId = "acc-aron-1",
            metaApiRegion = "london",
            mt5ServerHint = "AronMarkets-MT5",
            brokerSuffix = "",
            preferMetaApiMarketData = true
        )
        val repo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = mockHttp,
            metaApiBridgeClient = metaClient,
            metaTraderConfigProvider = { cfg }
        )

        val ohlcv = repo.fetchOhlcvCandles("XAU/USD", "3m", limit = 200, sourceFilter = ExchangeSource.AUTO)
        assertFalse(ohlcv.isOffline)
        assertEquals(25, ohlcv.candles.size)
        assertTrue(ohlcv.source.contains("AronMarkets-MT5"))

        val tick = repo.fetchGlobalSpotTicker("XAU/USD")
        assertNotNull(tick)
        assertEquals(2661.30, tick!!.lastUsdt, 1e-4)
        assertFalse("TwelveData must NOT be called when AronMarkets MetaApi succeeds", twelveDataCalled)

        assertEquals("XAUUSD", repo.resolveMetaApiBrokerSymbol("XAU/USD", ""))
        assertEquals("XAUUSDm", repo.resolveMetaApiBrokerSymbol("XAU/USD", "m"))

        val strictMeta = repo.fetchOhlcvCandles("XAU/USD", "3m", limit = 100, sourceFilter = ExchangeSource.META_API)
        assertFalse(strictMeta.isOffline)
        assertEquals(25, strictMeta.candles.size)
    }

    @Test
    fun `aws self hosted bridge verifies health, serves XAUUSD M3 candles without TwelveData, and places orders with X-Bridge-Key`() = runBlocking {
        assertEquals(
            "https://my-aws.trycloudflare.com",
            MetaApiBridgeClient.normalizeBridgeBaseUrl("https://my-aws.trycloudflare.com/order/")
        )
        assertEquals(
            "https://my-aws.trycloudflare.com",
            MetaApiBridgeClient.normalizeBridgeBaseUrl("https://my-aws.trycloudflare.com/health")
        )

        val nowMs = System.currentTimeMillis()
        val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.000'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val candlesJson = buildString {
            append("[")
            for (i in 0 until 25) {
                if (i > 0) append(",")
                val ts = nowMs - (26 - i) * 180_000L
                val tsStr = isoFmt.format(java.util.Date(ts))
                val p = 2655.0 + i * 0.4
                append("""{"time":"$tsStr","open":$p,"high":${p + 0.8},"low":${p - 0.5},"close":${p + 0.2},"tickVolume":${80 + i}}""")
            }
            append("]")
        }

        var twelveDataCalled = false
        var metaApiCloudCalled = false
        var seenHealthSecret: String? = null
        var seenOrderSecret: String? = null
        var seenOrderPath = ""

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("twelvedata.com")) twelveDataCalled = true
                if (url.contains("metaapi.cloud")) metaApiCloudCalled = true

                val bodyJson = when {
                    url.endsWith("/health") -> {
                        seenHealthSecret = req.header("X-Bridge-Key")
                        """{"ok":true,"server":"AronMarkets-MT5","login":"5019283","terminalConnected":true}"""
                    }
                    url.contains("/price?") -> {
                        """{"symbol":"XAUUSD","bid":2670.10,"ask":2670.50,"time":"${isoFmt.format(java.util.Date(nowMs))}"}"""
                    }
                    url.contains("/candles?") -> {
                        candlesJson
                    }
                    url.endsWith("/order") -> {
                        seenOrderSecret = req.header("X-Bridge-Key")
                        seenOrderPath = req.url.encodedPath
                        """{"ok":true,"orderId":"77889900","retcode":"10009","message":"Request executed"}"""
                    }
                    else -> "{}"
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = MetaApiBridgeClient(mockHttp)
        val healthRes = client.verifySelfHostedBridge("https://aws-tunnel.trycloudflare.com/order", "secret-key-42")
        assertTrue(healthRes.isSuccess)
        assertTrue(healthRes.getOrNull()!!.contains("AronMarkets-MT5"))
        assertEquals("secret-key-42", seenHealthSecret)

        val awsCfg = MetaTraderBridgeConfig(
            executionMode = MetaTraderExecutionMode.AUTO,
            webhookUrl = "https://aws-tunnel.trycloudflare.com",
            bridgeSecret = "secret-key-42",
            mt5ServerHint = "AronMarkets-MT5",
            brokerSuffix = "",
            preferMetaApiMarketData = true
        )
        val repo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = mockHttp,
            metaApiBridgeClient = client,
            metaTraderConfigProvider = { awsCfg }
        )

        val ohlcv = repo.fetchOhlcvCandles("XAU/USD", "3m", limit = 200, sourceFilter = ExchangeSource.AUTO)
        assertFalse(ohlcv.isOffline)
        assertEquals(25, ohlcv.candles.size)
        assertTrue(ohlcv.source.contains("AWS MT5"))

        val spot = repo.fetchGlobalSpotTicker("XAU/USD")
        assertNotNull(spot)
        assertEquals(2670.30, spot!!.lastUsdt, 1e-4)

        val orderRes = client.placeSelfHostedOrder(
            config = awsCfg,
            brokerSymbol = "XAUUSD",
            direction = "LONG",
            volumeLots = 0.05,
            entryPrice = 2670.30,
            stopLoss = 2665.00,
            takeProfit = 2680.90,
            isLimitOrder = false,
            timeframe = "3m",
            comment = "QS 3m XAUUSD"
        )
        assertTrue(orderRes.isSuccess)
        assertEquals("77889900", orderRes.getOrNull()?.orderId)
        assertEquals("secret-key-42", seenOrderSecret)
        assertEquals("/order", seenOrderPath)
        assertFalse("TwelveData must NOT be called when AWS MT5 bridge is active", twelveDataCalled)
        assertFalse("MetaApi Cloud must NOT be called when AWS self-hosted bridge is configured", metaApiCloudCalled)
    }

    @Test
    fun `metatrader bridge card triggers AWS bridge verification button with tunnel url and secret`() {
        var verifiedAwsPair: Pair<String, String>? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier.verticalScroll(
                            androidx.compose.foundation.rememberScrollState()
                        )
                    ) {
                        MetaTraderBridgeCard(
                            config = MetaTraderBridgeConfig(
                                webhookUrl = "https://aws-aron.trycloudflare.com",
                                bridgeSecret = "my-secret-77"
                            ),
                            isVerifying = false,
                            verificationNote = null,
                            isFa = true,
                            onSaveConfig = {},
                            onVerifyMetaApi = { _, _ -> },
                            isVerifyingAws = false,
                            awsVerificationNote = null,
                            onVerifyAwsBridge = { url, secret -> verifiedAwsPair = url to secret }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("persistent_webhook_url_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("aws_bridge_secret_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("verify_aws_bridge_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNotNull(verifiedAwsPair)
        assertEquals("https://aws-aron.trycloudflare.com", verifiedAwsPair!!.first)
        assertEquals("my-secret-77", verifiedAwsPair!!.second)
    }

    @Test
    fun `keyless gold AUTO mode uses OKX XAUT 1m-to-3m and bypasses twelvedata and metaapi`() = runBlocking {
        var twelveDataCalled = false
        var metaApiCalled = false
        val nowMs = System.currentTimeMillis()
        val alignedEndBucket = (nowMs / 180_000L) * 180_000L
        val start1mTs = alignedEndBucket - 90 * 60_000L

        val okxRowsJson = buildString {
            append("""{"code":"0","data":[""")
            for (i in 0 until 90) {
                if (i > 0) append(",")
                val ts = start1mTs + i * 60_000L
                val p = 2650.0 + i * 0.2
                append("""["$ts","$p","${p + 0.6}","${p - 0.4}","${p + 0.1}","12.5"]""")
            }
            append("""]}""")
        }

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("twelvedata.com")) twelveDataCalled = true
                if (url.contains("metaapi.cloud")) metaApiCalled = true
                val body = when {
                    url.contains("okx.com/api/v5/market/candles") && url.contains("XAUT-USDT") -> okxRowsJson
                    url.contains("okx.com/api/v5/market/ticker") && url.contains("XAUT-USDT") ->
                        """{"code":"0","data":[{"last":"2668.40","open24h":"2640.00","high24h":"2672.00","low24h":"2635.00","vol24h":"1850.5"}]}"""
                    else -> """{"code":"1","data":[]}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = GlobalOhlcvRepository(
            nobitexRepo = NobitexRepository(),
            httpClient = mockHttp
        )

        val ohlcv = repo.fetchOhlcvCandles("XAU/USD", "3m", limit = 100, sourceFilter = ExchangeSource.AUTO)
        assertFalse(ohlcv.isOffline)
        assertTrue("Expected OKX XAUT 1m->3m source, got: ${ohlcv.source}", ohlcv.source.contains("OKX") && ohlcv.source.contains("XAUT"))
        assertTrue("Expected >= 25 closed 3m candles, got ${ohlcv.candles.size}", ohlcv.candles.size >= 25)

        val tick = repo.fetchGlobalSpotTicker("XAU/USD")
        assertNotNull(tick)
        assertEquals(2668.40, tick!!.lastUsdt, 1e-4)
        assertFalse("TwelveData must NOT be called", twelveDataCalled)
        assertFalse("MetaApi must NOT be called without credentials", metaApiCalled)
    }

    @Test
    fun `strict global exchanges serve XAU USD via XAUT and PAXG`() = runBlocking {
        val nowMs = System.currentTimeMillis()
        val start1hTs = ((nowMs / 3_600_000L) * 3_600_000L) - 60 * 3_600_000L

        val okxJson = buildString {
            append("""{"code":"0","data":[""")
            for (i in 0 until 55) {
                if (i > 0) append(",")
                val ts = start1hTs + i * 3_600_000L
                val p = 2640.0 + i * 0.5
                append("""["$ts","$p","${p + 1.0}","${p - 1.0}","${p + 0.3}","50"]""")
            }
            append("""]}""")
        }
        val binanceJson = buildString {
            append("[")
            for (i in 0 until 55) {
                if (i > 0) append(",")
                val ts = start1hTs + i * 3_600_000L
                val p = 2642.0 + i * 0.5
                append("""[$ts,"$p","${p + 1.0}","${p - 1.0}","${p + 0.3}","40"]""")
            }
            append("]")
        }
        val bybitJson = buildString {
            append("""{"retCode":0,"result":{"list":[""")
            for (i in 0 until 55) {
                if (i > 0) append(",")
                val ts = start1hTs + i * 3_600_000L
                val p = 2641.0 + i * 0.5
                append("""["$ts","$p","${p + 1.0}","${p - 1.0}","${p + 0.3}","30"]""")
            }
            append("""]}}""")
        }
        val kucoinJson = buildString {
            append("""{"code":"200000","data":[""")
            for (i in 0 until 55) {
                if (i > 0) append(",")
                val tsSec = (start1hTs / 1000L) + i * 3600L
                val p = 2643.0 + i * 0.5
                append("""["$tsSec","$p","${p + 0.3}","${p + 1.0}","${p - 1.0}","25"]""")
            }
            append("""]}""")
        }

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = when {
                    url.contains("okx.com") -> okxJson
                    url.contains("binance.com") -> binanceJson
                    url.contains("bybit.com") -> bybitJson
                    url.contains("kucoin.com") -> kucoinJson
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = GlobalOhlcvRepository(nobitexRepo = NobitexRepository(), httpClient = mockHttp)
        for (src in listOf(ExchangeSource.OKX, ExchangeSource.BINANCE, ExchangeSource.BYBIT, ExchangeSource.KUCOIN)) {
            val res = repo.fetchOhlcvCandles("XAU/USD", "1h", limit = 60, sourceFilter = src)
            assertFalse("Strict $src must support XAU/USD without offline error", res.isOffline)
            assertTrue("Strict $src must return >= 40 candles, got ${res.candles.size}", res.candles.size >= 40)
        }
    }

    @Test
    fun `chart view subtabs switch between quote analysis and order book and omit twelvedata warnings`() {
        val baseTs = 1_700_000_040_000L
        val candles = (0 until 60).map { i ->
            val p = 2640.0 + i * 0.6
            Candle(baseTs + i * 3_600_000L, p, p + 1.2, p - 0.8, p + 0.4, 100.0 + i)
        }
        var orderBookModalOpened = false

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    ChartView(
                        selectedAsset = "XAU/USD",
                        price = "$2,676.00",
                        tomanPrice = "187,320,000 تومان",
                        change = "+1.25%",
                        candles = candles,
                        isLoadingCandles = false,
                        chartType = "CANDLES",
                        chartTimeframe = "1h",
                        showEma = true,
                        showOrderBlocks = true,
                        showVolume = true,
                        isFa = true,
                        chartEngineMode = "QUANT_LOCAL",
                        missingTwelveDataKey = true,
                        onSelectAsset = {},
                        onSelectTimeframe = {},
                        onToggleChartType = {},
                        onToggleEma = {},
                        onToggleOrderBlocks = {},
                        onToggleVolume = {},
                        onOpenFullscreen = {},
                        onCloseFullscreen = {},
                        onOpenRiskCalculator = {},
                        onOpenExecuteDialog = {},
                        onOpenOrderBook = { orderBookModalOpened = true },
                        onSendOrder = {}
                    )
                }
            }
        }

        // No missing TwelveData API key warning banner must exist even when missingTwelveDataKey = true
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("TWELVE_DATA_API_KEY", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("کلید TwelveData", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodes(androidx.compose.ui.test.hasText("نیازمند کلید", substring = true)).fetchSemanticsNodes().isEmpty())

        // Switch to Analysis sub-tab
        composeRule.onNodeWithTag("chart_subtab_analysis").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chart_analysis_panel").performScrollTo().assertIsDisplayed()

        // Switch to Order Book sub-tab and trigger full order book callback
        composeRule.onNodeWithTag("chart_subtab_orderbook").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chart_orderbook_panel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chart_open_full_orderbook_button").performScrollTo().performClick()
        assertTrue(orderBookModalOpened)

        // Return to Quote sub-tab
        composeRule.onNodeWithTag("chart_subtab_quote").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("engine_toggle_binance").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `tradingview cloud toggle works even when nobitex exchange is selected`() {
        var toggledMode = ""
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    TradingViewLiveChartCard(
                        asset = "XAU/USD",
                        currentPrice = "$2,670.00",
                        candles = emptyList(),
                        isLoading = false,
                        chartType = "CANDLES",
                        chartTimeframe = "1h",
                        showEma = true,
                        showOrderBlocks = true,
                        showVolume = true,
                        isFa = true,
                        chartEngineMode = "QUANT_LOCAL",
                        selectedExchangeSource = ExchangeSource.NOBITEX,
                        onToggleChartEngine = { toggledMode = it },
                        onSelectTimeframe = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("engine_toggle_binance").assertIsDisplayed().performClick()
        assertEquals("BINANCE_TV_CLOUD", toggledMode)
    }
}
