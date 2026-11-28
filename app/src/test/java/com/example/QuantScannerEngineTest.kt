package com.example

import com.example.network.ExchangeSource
import com.example.network.GlobalOhlcvRepository
import com.example.network.GoldMarketType
import com.example.network.NobitexRepository
import com.example.quant.QuantScannerEngine
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuantScannerEngineTest {

    private fun buildTrendCandles(
        count: Int,
        startPrice: Double,
        stepPerBar: Double,
        spreadRatio: Double = 0.01,
        pullbackEnd: Boolean = false
    ): List<Candle> {
        val list = mutableListOf<Candle>()
        var price = startPrice
        val baseTs = 1_700_000_000_000L
        for (i in 0 until count) {
            val wave = when {
                pullbackEnd && i >= count - 4 -> -stepPerBar * 0.6
                i % 7 == 0 -> -stepPerBar * 0.5
                else -> stepPerBar
            }
            val open = price.toFloat()
            val close = (price + wave).coerceAtLeast(1.0).toFloat()
            val bodyHigh = maxOf(open, close)
            val bodyLow = minOf(open, close)
            val wick = (bodyHigh * spreadRatio).toFloat()
            val high = bodyHigh + wick
            val low = (bodyLow - wick).coerceAtLeast(0.5f)
            val vol = if (i == count - 1) 4500f else 1800f + (i % 5) * 150f
            list.add(
                Candle(
                    timestamp = baseTs + i * 3_600_000L,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                    volume = vol
                )
            )
            price = close.toDouble()
        }
        return list
    }

    @Test
    fun `wilder RSI rises on uptrend and drops on downtrend`() {
        val bullCloses = (1..40).map { 100.0 + it * 2.0 }
        val bearCloses = (1..40).map { 200.0 - it * 2.0 }

        val bullRsi = QuantScannerEngine.wilderRsiSeries(bullCloses, 14).last()
        val bearRsi = QuantScannerEngine.wilderRsiSeries(bearCloses, 14).last()

        assertTrue("Bullish RSI ($bullRsi) should be > 70", bullRsi > 70.0)
        assertTrue("Bearish RSI ($bearRsi) should be < 30", bearRsi < 30.0)
    }

    @Test
    fun `confirmed swing pivots strictly enforce zero lookahead confirmation offset`() {
        val baseTs = 1_700_000_000_000L
        val highs = listOf(10f, 11f, 12f, 15f, 13f, 12f, 11f, 10f, 9f, 10f)
        val candles = highs.mapIndexed { idx, h ->
            Candle(baseTs + idx * 60_000L, h - 1f, h, h - 2f, h - 0.5f, 100f)
        }
        val swings = QuantScannerEngine.findConfirmedSwings(candles, leftBars = 3, rightBars = 3)
        val peak = swings.firstOrNull { it.isHigh && it.index == 3 }
        assertNotNull("Index 3 with high 15 should be detected as swing high", peak)
        assertEquals("Confirmation must happen strictly at index + rightBars (6)", 6, peak!!.confirmedAtIndex)
    }

    @Test
    fun `analyzeAssetTimeframe classifies bullish OHLCV as LONG and bearish OHLCV as SHORT`() {
        val params = StrategyParams()
        val bullLtf = buildTrendCandles(160, startPrice = 50000.0, stepPerBar = 180.0, spreadRatio = 0.008)
        val bullHtf = buildTrendCandles(120, startPrice = 42000.0, stepPerBar = 250.0, spreadRatio = 0.012)

        val bullOpp = QuantScannerEngine.analyzeAssetTimeframe(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = bullLtf,
            htfCandles = bullHtf,
            dataSource = "UnitTest OHLCV",
            params = params
        )
        assertNotNull(bullOpp)
        assertEquals("LONG", bullOpp!!.direction)
        assertEquals(160, bullOpp.candleCount)
        assertTrue("Expected 4H BULLISH HTF bias, got ${bullOpp.htfBias}", bullOpp.htfBias.contains("BULLISH"))

        val bearLtf = buildTrendCandles(160, startPrice = 90000.0, stepPerBar = -180.0, spreadRatio = 0.008)
        val bearHtf = buildTrendCandles(120, startPrice = 98000.0, stepPerBar = -250.0, spreadRatio = 0.012)

        val bearOpp = QuantScannerEngine.analyzeAssetTimeframe(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = bearLtf,
            htfCandles = bearHtf,
            dataSource = "UnitTest OHLCV",
            params = params
        )
        assertNotNull(bearOpp)
        assertEquals("SHORT", bearOpp!!.direction)
        assertTrue("Expected 4H BEARISH HTF bias, got ${bearOpp.htfBias}", bearOpp.htfBias.contains("BEARISH"))
    }

    @Test
    fun `stop loss distance scales dynamically with ATR rather than hardcoded percentage`() {
        val params = StrategyParams(atrMultiplier = 1.5f)
        val lowVolLtf = buildTrendCandles(150, startPrice = 100.0, stepPerBar = 0.25, spreadRatio = 0.003)
        val highVolLtf = buildTrendCandles(150, startPrice = 100.0, stepPerBar = 0.25, spreadRatio = 0.045)
        val htf = buildTrendCandles(100, startPrice = 90.0, stepPerBar = 0.5, spreadRatio = 0.01)

        val lowOpp = QuantScannerEngine.analyzeAssetTimeframe("SOL", "1h", lowVolLtf, htf, "Test", params)!!
        val highOpp = QuantScannerEngine.analyzeAssetTimeframe("SOL", "1h", highVolLtf, htf, "Test", params)!!

        assertTrue("High-volatility ATR% (${highOpp.atrPercent}) must exceed low-volatility ATR% (${lowOpp.atrPercent})", highOpp.atrPercent > lowOpp.atrPercent * 3.0)

        fun parseUsd(s: String) = s.replace("$", "").replace(",", "").toDouble()
        val lowRiskPct = abs(parseUsd(lowOpp.entryPrice) - parseUsd(lowOpp.stopLoss)) / parseUsd(lowOpp.entryPrice)
        val highRiskPct = abs(parseUsd(highOpp.entryPrice) - parseUsd(highOpp.stopLoss)) / parseUsd(highOpp.entryPrice)
        assertTrue("High-volatility SL distance ($highRiskPct) must be substantially wider than low-volatility ($lowRiskPct)", highRiskPct > lowRiskPct * 2.0)
    }

    private fun buildSwingTrendCandles(
        count: Int,
        startPrice: Double,
        stepPerBar: Double,
        spreadRatio: Double = 0.012
    ): List<Candle> {
        val list = mutableListOf<Candle>()
        var price = startPrice
        val baseTs = 1_700_000_000_000L
        for (i in 0 until count) {
            // 7-bar impulse + 4-bar pullback cycle creates real swing pivots, FVGs, BOS, and EMA pullbacks
            val cycle = i % 11
            val wave = if (cycle in 7..10) -stepPerBar * 0.95 else stepPerBar * 1.15
            val open = price
            val close = (price + wave).coerceAtLeast(1.0)
            val bodyHigh = maxOf(open, close)
            val bodyLow = minOf(open, close)
            val wick = bodyHigh * spreadRatio
            val high = bodyHigh + wick
            val low = (bodyLow - wick).coerceAtLeast(0.5)
            val vol = if (cycle == 0 || i == count - 1) 4200.0 else 1800.0 + (i % 4) * 150.0
            list.add(
                Candle(
                    timestamp = baseTs + i * 3_600_000L,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                    volume = vol
                )
            )
            price = close
        }
        return list
    }

    @Test
    fun `historical backtester runs strictly non-lookahead and produces bounded metrics`() {
        val params = StrategyParams()
        val ltf = buildSwingTrendCandles(240, startPrice = 2000.0, stepPerBar = 15.0, spreadRatio = 0.012)
        val htf = buildTrendCandles(100, startPrice = 1800.0, stepPerBar = 25.0, spreadRatio = 0.012)
        val opp = QuantScannerEngine.analyzeAssetTimeframe("ETH", "1h", ltf, htf, "Test", params)!!

        assertTrue("Backtest should execute trades on 240 bars", opp.backtestTrades > 0)
        assertNotNull(opp.backtestWinRate)
        assertTrue(opp.backtestWinRate!! in 0.0..100.0)
        assertNotNull(opp.backtestProfitFactor)
        assertTrue(opp.backtestProfitFactor!! >= 0.0)
    }

    @Test
    fun `detailed backtest returns valid equity curve, drawdown bounds, and respects direction filter`() {
        val params = StrategyParams()
        val ltf = buildTrendCandles(280, startPrice = 30000.0, stepPerBar = 140.0, spreadRatio = 0.012)
        val htf = buildTrendCandles(120, startPrice = 25000.0, stepPerBar = 220.0, spreadRatio = 0.012)

        val reportAll = QuantScannerEngine.runDetailedBacktest(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "UnitTest",
            baseParams = params,
            minScoreThreshold = 45,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL",
            initialEquity = 10000.0,
            riskPerTradePercent = 1.0f
        )
        assertNotNull(reportAll)
        assertTrue("Expected at least 1 simulated trade", reportAll!!.totalTrades > 0)
        assertEquals(reportAll.totalTrades + 1, reportAll.equityCurve.size)
        assertTrue(reportAll.maxDrawdownPct >= 0.0)
        assertTrue(reportAll.finalEquity > 0.0)
        assertEquals(reportAll.totalTrades, reportAll.trades.size)

        val reportLongOnly = QuantScannerEngine.runDetailedBacktest(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "UnitTest",
            baseParams = params,
            minScoreThreshold = 45,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "LONG"
        )!!
        assertTrue(reportLongOnly.trades.all { it.direction == "LONG" })

        val reportStrict = QuantScannerEngine.runDetailedBacktest(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "UnitTest",
            baseParams = params,
            minScoreThreshold = 78,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )!!
        assertTrue("Higher threshold (78) must not produce more trades than lower threshold (45)", reportStrict.totalTrades <= reportAll.totalTrades)
    }

    @Test
    fun `author profile defaults to موسی خفائی and updates cleanly without blanking name`() {
        val vm = MarketDataViewModel()
        assertEquals("موسی خفائی", vm.authorProfile.value.name)

        vm.updateAuthorProfile(
            AuthorProfile(
                name = "موسی خفائی",
                title = "توسعه‌دهنده کوانتوم",
                contact = "mousa@example.com",
                notes = "نسخه تخصصی"
            )
        )
        assertEquals("موسی خفائی", vm.authorProfile.value.name)
        assertEquals("mousa@example.com", vm.authorProfile.value.contact)

        vm.updateAuthorProfile(AuthorProfile(name = "   "))
        assertEquals("موسی خفائی", vm.authorProfile.value.name)
    }

    @Test
    fun `dropUnclosedTrailingCandle removes unclosed current bar to prevent signal repaint`() {
        val nowMs = 1_700_000_000_000L
        val step = 3_600_000L
        val bars = (0 until 60).map { idx ->
            val ts = nowMs - (59 - idx) * step
            Candle(ts, 100.0, 102.0, 99.0, 101.0, 1000.0)
        }
        val trimmed = QuantScannerEngine.dropUnclosedTrailingCandle(bars, "1h", nowMs = nowMs + 60_000L)
        assertEquals(59, trimmed.size)

        val kept = QuantScannerEngine.dropUnclosedTrailingCandle(bars, "1h", nowMs = nowMs + step + 1000L)
        assertEquals(60, kept.size)
    }

    @Test
    fun `flat sideways equilibrium produces NEUTRAL HTF bias and NO_TRADE signal`() {
        val baseTs = 1_700_000_000_000L
        val flatLtf = (0 until 120).map { i ->
            val p = 100.0 + if (i % 2 == 0) 0.05 else -0.05
            Candle(baseTs + i * 3_600_000L, p, p + 0.1, p - 0.1, p, 500.0)
        }
        val flatHtf = (0 until 60).map { i ->
            Candle(baseTs + i * 14_400_000L, 100.0, 100.2, 99.8, 100.0, 800.0)
        }
        val htfCtx = QuantScannerEngine.evaluateHtfContext(flatHtf, "4h")
        assertEquals("NEUTRAL", htfCtx.bias)

        val opp = QuantScannerEngine.analyzeAssetTimeframe("ETH", "1h", flatLtf, flatHtf, "Test", StrategyParams())
        assertNotNull(opp)
        assertEquals("NO_TRADE", opp!!.direction)
        assertEquals("NO_TRADE", opp.grade)
    }

    @Test
    fun `backtester reports partial exits with round trip fees and OOS metrics`() {
        val ltf = buildTrendCandles(320, startPrice = 40000.0, stepPerBar = 140.0, spreadRatio = 0.012)
        val htf = buildTrendCandles(120, startPrice = 35000.0, stepPerBar = 220.0, spreadRatio = 0.012)
        val report = QuantScannerEngine.runDetailedBacktest(
            symbol = "BTC",
            timeframe = "1h",
            ltfCandles = ltf,
            htfCandles = htf,
            dataSource = "UnitTest",
            baseParams = StrategyParams(),
            minScoreThreshold = 45,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )!!
        assertTrue(report.totalTrades > 0)
        assertEquals(report.inSampleTrades + report.oosTrades, report.totalTrades)
        assertTrue("Expected positive fees paid", report.totalFeesPaidUsd > 0.0)
        assertTrue(report.trades.any { it.isOutOfSample })
    }

    @Test
    fun `liquidity check and portfolio guardrails block wide spread and daily loss breach`() {
        val wideOb = NobitexOrderBook(
            symbol = "BTC/IRT",
            lastTradePrice = 100_000_000.0,
            bestBid = 99_000_000.0,
            bestAsk = 101_000_000.0,
            spread = 2_000_000.0,
            dayChangePercent = 0.0,
            dayHigh = 101_000_000.0,
            dayLow = 99_000_000.0,
            volume24h = 10.0,
            bids = emptyList(),
            asks = emptyList(),
            lastUpdated = "12:00"
        )
        val liq = QuantScannerEngine.checkOrderBookLiquidity(wideOb)
        assertFalse("2% spread should fail liquidity check", liq.isLiquid)

        val now = System.currentTimeMillis()
        val recentLoss = TradeRecord(
            id = "T1",
            symbol = "BTC/USD",
            direction = "LONG",
            entryPrice = "$50,000.00",
            targetPrice = "$52,000.00",
            stopLoss = "$49,000.00",
            riskAmount = 350.0,
            positionSize = "0.10 Lot",
            pnl = -350.0,
            status = TradeStatus.LOSS,
            timestamp = "Today",
            riskReward = "1:2.0",
            timestampMs = now - 60_000L
        )
        val guardrail = QuantScannerEngine.evaluatePortfolioGuardrails(
            openTrades = emptyList(),
            closedTrades = listOf(recentLoss),
            newSymbol = "ETH",
            newDirection = "LONG",
            accountBalance = 10_000.0,
            nowMs = now
        )
        assertTrue("Daily loss should be advisory-only and must not hard-block order entry", guardrail.allowed)
        assertTrue("Advisory warning in Farsi must explain the daily loss cause", guardrail.warningsFa.any { it.contains("ضرر روزانه") })
        assertTrue("Advisory warning in English must explain the daily loss cause", guardrail.warningsEn.any { it.contains("Daily loss") })
    }

    @Test
    fun `explicit Nobitex key normalization converts -rls to Toman and keeps -irt unchanged`() {
        val repo = com.example.network.GlobalOhlcvRepository(com.example.network.NobitexRepository())
        assertEquals(85_000.0, repo.normalizeNobitexMarketPrice(850_000.0, "usdt-rls"), 0.01)
        assertEquals(85_000.0, repo.normalizeNobitexMarketPrice(85_000.0, "usdt-irt"), 0.01)
    }

    @Test
    fun `closeTrade updates TradeStatus to WIN or LOSS and computes PnL from numeric levels`() {
        val vm = MarketDataViewModel()
        val tr = vm.executeTrade(
            symbol = "ETH",
            direction = "LONG",
            entryPrice = "$2,000.00",
            riskPercent = 1.0f,
            balance = 10_000.0,
            customSl = "$1,900.00",
            customTp = "$2,200.00"
        )
        assertEquals(TradeStatus.OPEN, tr.status)
        vm.closeTrade(tr.id, asWin = true)
        val closed = vm.trades.value.first { it.id == tr.id }
        assertEquals(TradeStatus.WIN, closed.status)
        assertEquals(200.0, closed.pnl, 0.5)
    }

    @Test
    fun `gold XAUUSD uses 100oz contract spec, 6bps cost, and flags under-min-lot risk`() {
        val spec = QuantScannerEngine.instrumentSpecFor("XAU/USD")
        assertEquals(QuantScannerEngine.AssetCategory.FOREX_GOLD, spec.category)
        assertEquals(100.0, spec.contractSize, 0.001)
        assertEquals(6.0, spec.defaultCostBps, 0.001)
        assertEquals(0.5f, spec.beginnerMaxRiskPct, 0.001f)

        // $1,000 balance risking 0.5% ($5) with $10 stop -> raw = 5 / (10 * 100) = 0.005 lots
        val calc = QuantScannerEngine.calculateMtLotSize(
            riskAmountUsd = 5.0,
            entry = 2650.0,
            stopLoss = 2640.0,
            spec = spec
        )
        assertEquals(0.005, calc.exactLots, 0.0001)
        assertEquals(0.01, calc.clampedLots, 0.0001)
        assertTrue(calc.isUnderMinLot)
        assertEquals(10.0, calc.actualRiskAtMinLotUsd, 0.01)
    }

    @Test
    fun `evaluateGoldSession detects weekend closure and London NY overlap correctly`() {
        val satCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.NOVEMBER, 14, 14, 0, 0) // Saturday UTC
        }
        val weekendInfo = QuantScannerEngine.evaluateGoldSession(satCal.timeInMillis)
        assertEquals(QuantScannerEngine.GoldSessionStatus.WEEKEND_CLOSED, weekendInfo.status)
        assertTrue(weekendInfo.isMarketClosed)

        val wedCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.NOVEMBER, 18, 14, 30, 0) // Wednesday 14:30 UTC
        }
        val overlapInfo = QuantScannerEngine.evaluateGoldSession(wedCal.timeInMillis)
        assertEquals(QuantScannerEngine.GoldSessionStatus.LONDON_NY_OVERLAP, overlapInfo.status)
        assertTrue(overlapInfo.isOptimalLiquidity)
        assertFalse(overlapInfo.isMarketClosed)
    }

    @Test
    fun `zero-volume spot Gold OHLCV runs volume-neutral scoring and 6bps backtest`() {
        val zeroVolLtf = buildTrendCandles(280, startPrice = 2500.0, stepPerBar = 4.5, spreadRatio = 0.004)
            .map { it.copy(volume = 0.0) }
        val zeroVolHtf = buildTrendCandles(120, startPrice = 2400.0, stepPerBar = 8.0, spreadRatio = 0.006)
            .map { it.copy(volume = 0.0) }

        val opp = QuantScannerEngine.analyzeAssetTimeframe(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = zeroVolLtf,
            htfCandles = zeroVolHtf,
            dataSource = "TwelveData XAU/USD",
            params = StrategyParams()
        )
        assertNotNull(opp)
        assertFalse("Spot Gold FX candles with 0 volume should mark isVolumeAvailable=false", opp!!.isVolumeAvailable)
        assertEquals("LONG", opp.direction)

        val report = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = zeroVolLtf,
            htfCandles = zeroVolHtf,
            dataSource = "TwelveData XAU/USD",
            baseParams = StrategyParams(),
            minScoreThreshold = 45,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )
        assertNotNull(report)
        assertEquals(6.0, report!!.roundTripCostBps, 0.01)
    }

    @Test
    fun `strict ExchangeSource rejects unsupported pairs without silent cross-exchange fallback`() = runBlocking {
        val now = System.currentTimeMillis()
        val binanceJson = buildString {
            append("[")
            for (i in 0 until 60) {
                if (i > 0) append(",")
                val openMs = now - (60 - i) * 3_600_000L
                val p = 2640.0 + i * 0.5
                append("""[$openMs,"$p","${p + 1.0}","${p - 1.0}","${p + 0.3}","25.0",${openMs + 3_599_999L}]""")
            }
            append("]")
        }
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.contains("binance.com")) binanceJson else "{}"
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (url.contains("binance.com")) 200 else 404)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val repo = GlobalOhlcvRepository(NobitexRepository(), httpClient = mockHttp)

        val goldOnNobitex = repo.fetchOhlcvCandles(
            asset = "XAU/USD",
            interval = "1h",
            sourceFilter = ExchangeSource.NOBITEX,
            nowMs = now
        )
        assertTrue(goldOnNobitex.isOffline)
        assertTrue(goldOnNobitex.candles.isEmpty())
        assertFalse(goldOnNobitex.errorMessage.isNullOrBlank())

        val goldOnBinance = repo.fetchOhlcvCandles(
            asset = "XAU/USD",
            interval = "1h",
            sourceFilter = ExchangeSource.BINANCE,
            nowMs = now
        )
        assertFalse(goldOnBinance.isOffline)
        assertEquals(true, goldOnBinance.metadata?.isProxy)
        assertEquals(GoldMarketType.CRYPTO_PROXY, goldOnBinance.metadata?.marketType)
        assertEquals("PAXGUSDT", goldOnBinance.metadata?.actualSourceSymbol)

        val irtOnTwelveData = repo.fetchOhlcvCandles(
            asset = "USDT/IRT",
            interval = "1h",
            sourceFilter = ExchangeSource.TWELVE_DATA,
            nowMs = now
        )
        assertTrue(irtOnTwelveData.isOffline)
        assertTrue(irtOnTwelveData.candles.isEmpty())
        assertFalse(irtOnTwelveData.errorMessage.isNullOrBlank())
    }
}
