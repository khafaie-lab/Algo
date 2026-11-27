package com.example.quant

import com.example.Candle
import com.example.NobitexOrderBook
import com.example.ScannerOpportunity
import com.example.StrategyParams
import com.example.TradeRecord
import com.example.TradeStatus
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Quantitative Multi-Timeframe + Smart Money Concepts (SMC) + Historical Backtesting Engine.
 *
 * Key guarantees:
 * - Evaluates CLOSED candles only (unclosed trailing candle is trimmed before scoring/scanning).
 * - Separates Market Regimes into Trending vs Ranging with two orthogonal playbooks + explicit NO_TRADE.
 * - Zero-lookahead HTF point-in-time synchronization in both scanner and interactive backtester.
 * - Unified Partial-Exit simulation (50% TP1 -> SL to BE, 30% TP2, 20% TP3) with fee/slippage & OOS split.
 */
object QuantScannerEngine {

    enum class MarketRegime {
        TRENDING_BULL,
        TRENDING_BEAR,
        RANGING
    }

    enum class PlaybookType {
        TREND_PULLBACK,
        RANGE_REVERSAL,
        NO_TRADE
    }

    enum class AssetCategory {
        CRYPTO_SPOT,
        DOMESTIC_FIAT,
        FOREX_GOLD
    }

    enum class GoldSessionStatus {
        LONDON_NY_OVERLAP,
        LONDON,
        NEW_YORK,
        ASIA_LOW_LIQ,
        WEEKEND_CLOSED
    }

    data class InstrumentSpec(
        val cleanSymbol: String,
        val category: AssetCategory,
        val displayPair: String,
        val mtSymbol: String,
        val contractSize: Double,
        val minLot: Double,
        val lotStep: Double,
        val defaultCostBps: Double,
        val beginnerMaxRiskPct: Float,
        val defaultAtrMult: Float
    )

    data class GoldSessionInfo(
        val status: GoldSessionStatus,
        val labelFa: String,
        val labelEn: String,
        val isOptimalLiquidity: Boolean,
        val isMarketClosed: Boolean
    )

    data class MtLotCalculation(
        val exactLots: Double,
        val clampedLots: Double,
        val isUnderMinLot: Boolean,
        val stopDistance: Double,
        val actualRiskAtMinLotUsd: Double
    )

    data class AdxResult(
        val adx: List<Double>,
        val plusDi: List<Double>,
        val minusDi: List<Double>
    )

    data class SwingPoint(
        val index: Int,
        val confirmedAtIndex: Int,
        val price: Double,
        val isHigh: Boolean
    )

    data class HtfContext(
        val timeframe: String,
        val bias: String, // "BULLISH", "BEARISH", "NEUTRAL"
        val ema50: Double,
        val ema200: Double,
        val adx: Double,
        val lastClose: Double,
        val atr: Double = 0.0
    )

    data class SmcZoneMatch(
        val matched: Boolean,
        val label: String,
        val zoneLow: Double = 0.0,
        val zoneHigh: Double = 0.0
    )

    data class BacktestStats(
        val totalTrades: Int,
        val wins: Int,
        val losses: Int,
        val winRatePct: Double,
        val profitFactor: Double,
        val expectancyR: Double,
        val inSampleTrades: Int = 0,
        val inSampleExpectancyR: Double = 0.0,
        val oosTrades: Int = 0,
        val oosWinRatePct: Double = 0.0,
        val oosExpectancyR: Double = 0.0,
        val roundTripCostBps: Double = 28.0
    )

    data class BacktestTradeRecord(
        val tradeNumber: Int,
        val direction: String,
        val entryTimestamp: Long,
        val exitTimestamp: Long,
        val entryPrice: Double,
        val stopLoss: Double,
        val takeProfit: Double,
        val exitPrice: Double,
        val confluenceScore: Int,
        val pnlR: Double,
        val pnlUsd: Double,
        val outcome: String, // "WIN", "LOSS", "BE", "TIMEOUT"
        val durationBars: Int,
        val reasons: List<String>,
        val isOutOfSample: Boolean = false,
        val feeCostUsd: Double = 0.0,
        val playbook: String = "TREND_PULLBACK"
    )

    data class DetailedBacktestReport(
        val symbol: String,
        val timeframe: String,
        val htfTimeframe: String,
        val dataSource: String,
        val candleCount: Int,
        val startTimestamp: Long,
        val endTimestamp: Long,
        val minScoreThreshold: Int,
        val atrMultiplier: Float,
        val targetRr: Double,
        val directionFilter: String,
        val totalTrades: Int,
        val wins: Int,
        val losses: Int,
        val winRatePct: Double,
        val profitFactor: Double,
        val expectancyR: Double,
        val initialEquity: Double,
        val finalEquity: Double,
        val netReturnPct: Double,
        val maxDrawdownPct: Double,
        val equityCurve: List<Double>,
        val trades: List<BacktestTradeRecord>,
        val inSampleTrades: Int = 0,
        val inSampleWinRatePct: Double = 0.0,
        val inSampleExpectancyR: Double = 0.0,
        val oosTrades: Int = 0,
        val oosWinRatePct: Double = 0.0,
        val oosExpectancyR: Double = 0.0,
        val roundTripCostBps: Double = 28.0,
        val totalFeesPaidUsd: Double = 0.0
    )

    data class BarSignalEvaluation(
        val direction: String, // "LONG", "SHORT", or "NO_TRADE"
        val regime: MarketRegime,
        val playbook: PlaybookType,
        val score: Int,
        val rsi: Double,
        val adx: Double,
        val atr: Double,
        val atrPct: Double,
        val volumeRatio: Double,
        val hasHtfAlignment: Boolean,
        val hasEmaCross: Boolean,
        val hasSmcZone: Boolean,
        val hasStructureBreak: Boolean,
        val structureLabel: String,
        val hasRsiDivergence: Boolean,
        val divergenceLabel: String,
        val hasLiquiditySweep: Boolean,
        val hasVolumeSpike: Boolean,
        val stopLossPrice: Double,
        val tp1Price: Double,
        val tp2Price: Double,
        val tp3Price: Double,
        val riskRewardRatio: Double,
        val suggestedOrderType: String, // "LIMIT @ ZONE", "MARKET CLOSE", "NO_TRADE"
        val suggestedEntryPrice: Double,
        val invalidationPrice: Double,
        val expiryBars: Int,
        val passedConditions: List<String>
    )

    data class LiquidityCheckResult(
        val isLiquid: Boolean,
        val spreadPct: Double,
        val warningFa: String = "",
        val warningEn: String = ""
    )

    data class PortfolioGuardrailResult(
        val allowed: Boolean,
        val warningsFa: List<String>,
        val warningsEn: List<String>,
        val totalOpenRiskPct: Double,
        val todayRealizedPnlPct: Double
    )

    fun instrumentSpecFor(symbol: String): InstrumentSpec {
        val clean = symbol.uppercase().replace(" ", "").trim()
        val bare = clean.replace("/", "").replace("-", "")
        return when {
            bare == "XAUUSD" || bare == "XAU" || bare == "GOLD" -> InstrumentSpec(
                cleanSymbol = "XAU/USD",
                category = AssetCategory.FOREX_GOLD,
                displayPair = "XAU/USD",
                mtSymbol = "XAUUSD",
                contractSize = 100.0,
                minLot = 0.01,
                lotStep = 0.01,
                defaultCostBps = 6.0,
                beginnerMaxRiskPct = 0.5f,
                defaultAtrMult = 1.8f
            )
            clean == "USDT/IRT" || bare == "USDTIRT" || bare.endsWith("IRT") -> InstrumentSpec(
                cleanSymbol = "USDT/IRT",
                category = AssetCategory.DOMESTIC_FIAT,
                displayPair = "USDT/IRT",
                mtSymbol = "UNSUPPORTED",
                contractSize = 1.0,
                minLot = 1.0,
                lotStep = 1.0,
                defaultCostBps = 35.0,
                beginnerMaxRiskPct = 1.0f,
                defaultAtrMult = 1.5f
            )
            else -> {
                val base = clean.replace("/USDT", "").replace("/USD", "").replace("/", "")
                InstrumentSpec(
                    cleanSymbol = base,
                    category = AssetCategory.CRYPTO_SPOT,
                    displayPair = "$base/USDT",
                    mtSymbol = "${base}USD",
                    contractSize = 1.0,
                    minLot = 0.01,
                    lotStep = 0.01,
                    defaultCostBps = 28.0,
                    beginnerMaxRiskPct = 1.0f,
                    defaultAtrMult = 1.5f
                )
            }
        }
    }

    fun evaluateGoldSession(nowMs: Long = System.currentTimeMillis()): GoldSessionInfo {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = nowMs
        }
        val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val isWeekendClosed = when (dow) {
            java.util.Calendar.SATURDAY -> true
            java.util.Calendar.FRIDAY -> hour >= 22
            java.util.Calendar.SUNDAY -> hour < 22
            else -> false
        }
        if (isWeekendClosed) {
            return GoldSessionInfo(
                status = GoldSessionStatus.WEEKEND_CLOSED,
                labelFa = "بازار طلا بسته است (تعطیلات آخر هفته)",
                labelEn = "Gold Market Closed (Weekend)",
                isOptimalLiquidity = false,
                isMarketClosed = true
            )
        }
        return when (hour) {
            in 13..16 -> GoldSessionInfo(
                status = GoldSessionStatus.LONDON_NY_OVERLAP,
                labelFa = "سشن طلایی همپوشانی لندن و نیویورک",
                labelEn = "London/NY Overlap (Peak Liquidity)",
                isOptimalLiquidity = true,
                isMarketClosed = false
            )
            in 7..12 -> GoldSessionInfo(
                status = GoldSessionStatus.LONDON,
                labelFa = "سشن لندن (نقدینگی مناسب طلا)",
                labelEn = "London Session",
                isOptimalLiquidity = true,
                isMarketClosed = false
            )
            in 17..21 -> GoldSessionInfo(
                status = GoldSessionStatus.NEW_YORK,
                labelFa = "سشن نیویورک",
                labelEn = "New York Session",
                isOptimalLiquidity = true,
                isMarketClosed = false
            )
            else -> GoldSessionInfo(
                status = GoldSessionStatus.ASIA_LOW_LIQ,
                labelFa = "سشن آسیا (نوسان کمتر / اسپرد بیشتر)",
                labelEn = "Asia Session (Lower Liquidity)",
                isOptimalLiquidity = false,
                isMarketClosed = false
            )
        }
    }

    fun evaluateAtrSpikeRatio(atrSeries: List<Double>, index: Int): Double {
        if (atrSeries.isEmpty() || index !in atrSeries.indices) return 1.0
        val start = max(0, index - 20)
        val baselineSlice = if (index > start) atrSeries.subList(start, index) else atrSeries.subList(0, index + 1)
        val meanAtr = baselineSlice.average().coerceAtLeast(1e-9)
        return (atrSeries[index] / meanAtr).coerceAtLeast(0.0)
    }

    fun calculateMtLotSize(
        riskAmountUsd: Double,
        entry: Double,
        stopLoss: Double,
        spec: InstrumentSpec
    ): MtLotCalculation {
        val stopDist = abs(entry - stopLoss)
        if (entry <= 0.0 || stopDist <= 0.0 || spec.contractSize <= 0.0) {
            return MtLotCalculation(
                exactLots = spec.minLot,
                clampedLots = spec.minLot,
                isUnderMinLot = false,
                stopDistance = 0.0,
                actualRiskAtMinLotUsd = 0.0
            )
        }
        val rawLots = (riskAmountUsd / (stopDist * spec.contractSize)).coerceAtLeast(0.0)
        val isUnderMin = rawLots < spec.minLot
        val steps = (rawLots.coerceAtLeast(spec.minLot) / spec.lotStep).let { kotlin.math.round(it) }
        val clamped = (steps * spec.lotStep).coerceIn(spec.minLot, 50.0)
        val actualRiskMin = stopDist * spec.contractSize * spec.minLot
        return MtLotCalculation(
            exactLots = rawLots,
            clampedLots = clamped,
            isUnderMinLot = isUnderMin,
            stopDistance = stopDist,
            actualRiskAtMinLotUsd = actualRiskMin
        )
    }

    fun htfFor(timeframe: String): String = when (timeframe.lowercase()) {
        "1m", "3m" -> "15m"
        "5m" -> "1h"
        "15m", "1h" -> "4h"
        "4h", "1d" -> "1d"
        else -> "4h"
    }

    fun timeframeStepMs(timeframe: String): Long = when (timeframe.lowercase()) {
        "1m" -> 60_000L
        "3m" -> 180_000L
        "5m" -> 300_000L
        "15m" -> 900_000L
        "1h" -> 3_600_000L
        "4h" -> 14_400_000L
        "1d" -> 86_400_000L
        else -> 3_600_000L
    }

    /**
     * Strips the trailing candle if its interval has not yet closed relative to `nowMs`.
     * Prevents indicator & structure signals from repainting intra-bar between consecutive scans.
     */
    fun dropUnclosedTrailingCandle(
        candles: List<Candle>,
        timeframe: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<Candle> {
        if (candles.size <= 45) return candles
        val sorted = candles.sortedBy { it.timestamp }.distinctBy { it.timestamp }
        val stepMs = timeframeStepMs(timeframe)
        val last = sorted.last()
        return if (nowMs < last.timestamp + stepMs) {
            sorted.dropLast(1)
        } else {
            sorted
        }
    }

    // -----------------------------------------------------------------
    // 1. TA4J-GRADE TECHNICAL INDICATORS (Double Precision)
    // -----------------------------------------------------------------

    fun emaSeries(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty()) return emptyList()
        val out = MutableList(values.size) { values[0] }
        if (period <= 1) return values.toList()
        val k = 2.0 / (period + 1.0)
        val seedLen = min(period, values.size)
        var ema = values.subList(0, seedLen).average()
        for (i in 0 until seedLen) {
            out[i] = values.subList(0, i + 1).average()
        }
        if (seedLen < values.size) {
            out[seedLen - 1] = ema
            for (i in seedLen until values.size) {
                ema = (values[i] - ema) * k + ema
                out[i] = ema
            }
        }
        return out
    }

    fun wilderRsiSeries(closes: List<Double>, period: Int = 14): List<Double> {
        val n = closes.size
        if (n == 0) return emptyList()
        val out = MutableList(n) { 50.0 }
        if (n <= period) return out

        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val diff = closes[i] - closes[i - 1]
            if (diff >= 0) gainSum += diff else lossSum += -diff
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period
        out[period] = if (avgLoss == 0.0) 100.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))

        for (i in (period + 1) until n) {
            val diff = closes[i] - closes[i - 1]
            val gain = if (diff > 0) diff else 0.0
            val loss = if (diff < 0) -diff else 0.0
            avgGain = ((avgGain * (period - 1)) + gain) / period
            avgLoss = ((avgLoss * (period - 1)) + loss) / period
            out[i] = if (avgLoss == 0.0) 100.0 else if (avgGain == 0.0) 0.0 else 100.0 - (100.0 / (1.0 + avgGain / avgLoss))
        }
        return out
    }

    fun wilderAtrSeries(candles: List<Candle>, period: Int = 14): List<Double> {
        val n = candles.size
        if (n == 0) return emptyList()
        val tr = MutableList(n) { 0.0 }
        tr[0] = (candles[0].high - candles[0].low).coerceAtLeast(1e-9)
        for (i in 1 until n) {
            val h = candles[i].high
            val l = candles[i].low
            val prevC = candles[i - 1].close
            tr[i] = max(h - l, max(abs(h - prevC), abs(l - prevC))).coerceAtLeast(1e-9)
        }
        val atr = MutableList(n) { tr[0] }
        val seedLen = min(period, n)
        var running = tr.subList(0, seedLen).average()
        for (i in 0 until seedLen) atr[i] = tr.subList(0, i + 1).average()
        for (i in seedLen until n) {
            running = ((running * (period - 1)) + tr[i]) / period
            atr[i] = running
        }
        return atr
    }

    fun wilderAdxSeries(candles: List<Candle>, period: Int = 14): AdxResult {
        val n = candles.size
        if (n == 0) return AdxResult(emptyList(), emptyList(), emptyList())
        val adx = MutableList(n) { 20.0 }
        val plusDi = MutableList(n) { 20.0 }
        val minusDi = MutableList(n) { 20.0 }
        if (n <= period * 2) return AdxResult(adx, plusDi, minusDi)

        val tr = MutableList(n) { 0.0 }
        val plusDm = MutableList(n) { 0.0 }
        val minusDm = MutableList(n) { 0.0 }
        for (i in 1 until n) {
            val h = candles[i].high
            val l = candles[i].low
            val prevH = candles[i - 1].high
            val prevL = candles[i - 1].low
            val prevC = candles[i - 1].close

            tr[i] = max(h - l, max(abs(h - prevC), abs(l - prevC)))
            val upMove = h - prevH
            val downMove = prevL - l
            plusDm[i] = if (upMove > downMove && upMove > 0) upMove else 0.0
            minusDm[i] = if (downMove > upMove && downMove > 0) downMove else 0.0
        }

        var smTr = tr.subList(1, period + 1).sum()
        var smPlus = plusDm.subList(1, period + 1).sum()
        var smMinus = minusDm.subList(1, period + 1).sum()
        val dxList = MutableList(n) { 0.0 }

        for (i in period until n) {
            if (i > period) {
                smTr = smTr - (smTr / period) + tr[i]
                smPlus = smPlus - (smPlus / period) + plusDm[i]
                smMinus = smMinus - (smMinus / period) + minusDm[i]
            }
            val pDi = if (smTr > 0) 100.0 * (smPlus / smTr) else 0.0
            val mDi = if (smTr > 0) 100.0 * (smMinus / smTr) else 0.0
            plusDi[i] = pDi
            minusDi[i] = mDi
            val diSum = pDi + mDi
            dxList[i] = if (diSum > 0) 100.0 * (abs(pDi - mDi) / diSum) else 0.0
        }

        val adxStart = period * 2 - 1
        if (adxStart < n) {
            var smAdx = dxList.subList(period, adxStart + 1).average()
            adx[adxStart] = smAdx
            for (i in (adxStart + 1) until n) {
                smAdx = ((smAdx * (period - 1)) + dxList[i]) / period
                adx[i] = smAdx
            }
        }
        return AdxResult(adx, plusDi, minusDi)
    }

    fun volumeRatioSeries(candles: List<Candle>, period: Int = 20): List<Double> {
        val n = candles.size
        if (n == 0) return emptyList()
        val out = MutableList(n) { 1.0 }
        for (i in 0 until n) {
            val start = max(0, i - period)
            val window = candles.subList(start, i + 1)
            val avg = window.map { it.volume }.average().coerceAtLeast(1e-9)
            out[i] = candles[i].volume / avg
        }
        return out
    }

    // -----------------------------------------------------------------
    // 2. SMART MONEY CONCEPTS (ZERO-LOOKAHEAD SWINGS & TIGHT ZONES)
    // -----------------------------------------------------------------

    fun findConfirmedSwings(
        candles: List<Candle>,
        leftBars: Int = 3,
        rightBars: Int = 3
    ): List<SwingPoint> {
        val swings = mutableListOf<SwingPoint>()
        if (candles.size < leftBars + rightBars + 1) return swings
        for (p in leftBars until (candles.size - rightBars)) {
            val pHigh = candles[p].high
            val pLow = candles[p].low
            var isSwingHigh = true
            var isSwingLow = true
            for (k in (p - leftBars)..(p + rightBars)) {
                if (k == p) continue
                if (candles[k].high >= pHigh) isSwingHigh = false
                if (candles[k].low <= pLow) isSwingLow = false
            }
            if (isSwingHigh) swings.add(SwingPoint(p, p + rightBars, pHigh, isHigh = true))
            if (isSwingLow) swings.add(SwingPoint(p, p + rightBars, pLow, isHigh = false))
        }
        return swings
    }

    private fun classifyHtfBias(
        lastClose: Double,
        emaFast: Double,
        emaSlow: Double,
        adx: Double,
        atr: Double
    ): String {
        val safeAtr = atr.coerceAtLeast(lastClose * 0.002)
        // Explicit NEUTRAL dead-zone when price sits inside ATR equilibrium band or HTF trend lacks strength
        if (adx < 17.0 || abs(lastClose - emaFast) < 0.35 * safeAtr) {
            return "NEUTRAL"
        }
        return when {
            lastClose > emaFast && emaFast >= emaSlow -> "BULLISH"
            lastClose < emaFast && emaFast <= emaSlow -> "BEARISH"
            lastClose > emaFast -> "BULLISH"
            lastClose < emaFast -> "BEARISH"
            else -> "NEUTRAL"
        }
    }

    fun evaluateHtfContext(htfCandles: List<Candle>, htfTimeframe: String): HtfContext {
        if (htfCandles.size < 25) {
            val last = htfCandles.lastOrNull()?.close ?: 0.0
            return HtfContext(htfTimeframe, "NEUTRAL", last, last, 15.0, last, 0.0)
        }
        val closes = htfCandles.map { it.close }
        val fastPeriod = if (closes.size >= 55) 50 else 20
        val slowPeriod = if (closes.size >= 200) 200 else 50
        val emaFast = emaSeries(closes, fastPeriod).last()
        val emaSlow = emaSeries(closes, slowPeriod).last()
        val adx = wilderAdxSeries(htfCandles, 14).adx.last()
        val atr = wilderAtrSeries(htfCandles, 14).last()
        val lastClose = closes.last()
        val bias = classifyHtfBias(lastClose, emaFast, emaSlow, adx, atr)
        return HtfContext(
            timeframe = htfTimeframe,
            bias = bias,
            ema50 = emaFast,
            ema200 = emaSlow,
            adx = adx,
            lastClose = lastClose,
            atr = atr
        )
    }

    private fun hasUnmitigatedBullishZone(
        candles: List<Candle>,
        index: Int,
        atr: Double
    ): SmcZoneMatch {
        val currentClose = candles[index].close
        val currentLow = candles[index].low
        val lookbackStart = max(2, index - 20)

        // Tightened tolerance: 0.20 * ATR over recent 20 closed bars
        for (k in (index - 1) downTo lookbackStart) {
            val gapLow = candles[k - 2].high
            val gapHigh = candles[k].low
            if (gapHigh > gapLow) {
                var mitigated = false
                for (m in (k + 1) until index) {
                    if (candles[m].close < gapLow) {
                        mitigated = true
                        break
                    }
                }
                if (!mitigated && currentLow <= gapHigh + 0.20 * atr && currentClose >= gapLow - 0.20 * atr) {
                    return SmcZoneMatch(
                        matched = true,
                        label = "واکنش دقیق به شکاف ارزش صعودی (Bullish FVG)",
                        zoneLow = gapLow,
                        zoneHigh = gapHigh
                    )
                }
            }
        }

        for (k in (index - 2) downTo lookbackStart) {
            val c = candles[k]
            val next = candles[k + 1]
            val isBearishCandle = c.close < c.open
            val nextImpulse = (next.close - next.open) > 1.15 * atr
            if (isBearishCandle && nextImpulse) {
                val obHigh = c.high
                val obLow = c.low
                var invalidated = false
                for (m in (k + 2) until index) {
                    if (candles[m].close < obLow) {
                        invalidated = true
                        break
                    }
                }
                if (!invalidated && currentLow <= obHigh + 0.20 * atr && currentClose >= obLow - 0.20 * atr) {
                    return SmcZoneMatch(
                        matched = true,
                        label = "پولبک به اردر بلاک تقاضا (Bullish Order Block)",
                        zoneLow = obLow,
                        zoneHigh = obHigh
                    )
                }
            }
        }
        return SmcZoneMatch(false, "")
    }

    private fun hasUnmitigatedBearishZone(
        candles: List<Candle>,
        index: Int,
        atr: Double
    ): SmcZoneMatch {
        val currentClose = candles[index].close
        val currentHigh = candles[index].high
        val lookbackStart = max(2, index - 20)

        for (k in (index - 1) downTo lookbackStart) {
            val gapHigh = candles[k - 2].low
            val gapLow = candles[k].high
            if (gapHigh > gapLow) {
                var mitigated = false
                for (m in (k + 1) until index) {
                    if (candles[m].close > gapHigh) {
                        mitigated = true
                        break
                    }
                }
                if (!mitigated && currentHigh >= gapLow - 0.20 * atr && currentClose <= gapHigh + 0.20 * atr) {
                    return SmcZoneMatch(
                        matched = true,
                        label = "برخورد دقیق به شکاف ارزش نزولی (Bearish FVG)",
                        zoneLow = gapLow,
                        zoneHigh = gapHigh
                    )
                }
            }
        }

        for (k in (index - 2) downTo lookbackStart) {
            val c = candles[k]
            val next = candles[k + 1]
            val isBullishCandle = c.close > c.open
            val nextImpulse = (next.open - next.close) > 1.15 * atr
            if (isBullishCandle && nextImpulse) {
                val obLow = c.low
                val obHigh = c.high
                var invalidated = false
                for (m in (k + 2) until index) {
                    if (candles[m].close > obHigh) {
                        invalidated = true
                        break
                    }
                }
                if (!invalidated && currentHigh >= obLow - 0.20 * atr && currentClose <= obHigh + 0.20 * atr) {
                    return SmcZoneMatch(
                        matched = true,
                        label = "پولبک به اردر بلاک عرضه (Bearish Order Block)",
                        zoneLow = obLow,
                        zoneHigh = obHigh
                    )
                }
            }
        }
        return SmcZoneMatch(false, "")
    }

    // -----------------------------------------------------------------
    // 3. REGIME-SEPARATED ORTHOGONAL PLAYBOOK SCORING (0..100 + NO_TRADE)
    // -----------------------------------------------------------------

    fun evaluateBarConfluence(
        candles: List<Candle>,
        index: Int,
        htfContext: HtfContext,
        ema20: List<Double>,
        ema50: List<Double>,
        ema200: List<Double>,
        rsi: List<Double>,
        atr: List<Double>,
        adx: AdxResult,
        volRatio: List<Double>,
        allSwings: List<SwingPoint>,
        params: StrategyParams,
        targetRrOverride: Double? = null
    ): BarSignalEvaluation {
        val c = candles[index]
        val close = c.close
        val curRsi = rsi[index]
        val curAtr = atr[index].coerceAtLeast(close * 0.002)
        val atrPct = if (close > 0.0) (curAtr / close) * 100.0 else 0.0
        val curAdx = adx.adx[index]
        val curPlusDi = adx.plusDi[index]
        val curMinusDi = adx.minusDi[index]
        val curVol = volRatio[index]

        val visibleSwings = allSwings.filter { it.confirmedAtIndex <= index }
        val recentHighs = visibleSwings.filter { it.isHigh }.takeLast(3)
        val recentLows = visibleSwings.filter { !it.isHigh }.takeLast(3)

        var bullStructure = false
        var bearStructure = false
        var bullStructureLabel = ""
        var bearStructureLabel = ""
        val lastSwingHigh = recentHighs.lastOrNull()
        val lastSwingLow = recentLows.lastOrNull()

        if (lastSwingHigh != null) {
            val brokeHigh = (max(index - 10, lastSwingHigh.confirmedAtIndex)..index).any { k ->
                candles[k].close > lastSwingHigh.price
            }
            if (brokeHigh) {
                bullStructure = true
                bullStructureLabel = if (htfContext.bias == "BEARISH") {
                    "تغییر ساختار صعودی (Bullish CHoCH)"
                } else {
                    "شکست ساختار صعودی (Bullish BOS)"
                }
            }
        }
        if (lastSwingLow != null) {
            val brokeLow = (max(index - 10, lastSwingLow.confirmedAtIndex)..index).any { k ->
                candles[k].close < lastSwingLow.price
            }
            if (brokeLow) {
                bearStructure = true
                bearStructureLabel = if (htfContext.bias == "BULLISH") {
                    "تغییر ساختار نزولی (Bearish CHoCH)"
                } else {
                    "شکست ساختار نزولی (Bearish BOS)"
                }
            }
        }

        val bullSweep = lastSwingLow != null && (max(index - 3, lastSwingLow.confirmedAtIndex)..index).any { k ->
            candles[k].low < lastSwingLow.price && candles[k].close > lastSwingLow.price
        }
        val bearSweep = lastSwingHigh != null && (max(index - 3, lastSwingHigh.confirmedAtIndex)..index).any { k ->
            candles[k].high > lastSwingHigh.price && candles[k].close < lastSwingHigh.price
        }

        // Strict zero-lookahead pivot RSI divergence (non-overlapping extremes)
        var bullDiv = false
        var bullDivLabel = ""
        if (recentLows.size >= 2) {
            val p1 = recentLows[recentLows.size - 2]
            val p2 = recentLows[recentLows.size - 1]
            if (index - p2.confirmedAtIndex <= 25 && p2.price < p1.price && rsi[p2.index] > rsi[p1.index] + 2.0 && rsi[p2.index] <= 38.0) {
                bullDiv = true
                bullDivLabel = "واگرایی مثبت RSI بین دو کف (${String.format(Locale.US, "%.1f", rsi[p1.index])} → ${String.format(Locale.US, "%.1f", rsi[p2.index])})"
            }
        }
        var bearDiv = false
        var bearDivLabel = ""
        if (recentHighs.size >= 2) {
            val p1 = recentHighs[recentHighs.size - 2]
            val p2 = recentHighs[recentHighs.size - 1]
            if (index - p2.confirmedAtIndex <= 25 && p2.price > p1.price && rsi[p2.index] < rsi[p1.index] - 2.0 && rsi[p2.index] >= 62.0) {
                bearDiv = true
                bearDivLabel = "واگرایی منفی RSI بین دو سقف (${String.format(Locale.US, "%.1f", rsi[p1.index])} → ${String.format(Locale.US, "%.1f", rsi[p2.index])})"
            }
        }

        val bullZoneMatch = hasUnmitigatedBullishZone(candles, index, curAtr)
        val bearZoneMatch = hasUnmitigatedBearishZone(candles, index, curAtr)

        // Regime classification: separate Trend vs Range clearly
        val regime = when {
            htfContext.bias == "BULLISH" && curAdx >= 18.5 && curPlusDi >= curMinusDi -> MarketRegime.TRENDING_BULL
            htfContext.bias == "BEARISH" && curAdx >= 18.5 && curMinusDi >= curPlusDi -> MarketRegime.TRENDING_BEAR
            curAdx >= 23.0 && ema20[index] > ema50[index] && close > ema50[index] && htfContext.bias != "BEARISH" -> MarketRegime.TRENDING_BULL
            curAdx >= 23.0 && ema20[index] < ema50[index] && close < ema50[index] && htfContext.bias != "BULLISH" -> MarketRegime.TRENDING_BEAR
            else -> MarketRegime.RANGING
        }

        val ltfBullEma = ema20[index] >= ema50[index] && close >= ema50[index]
        val ltfGoldenEma = ema50[index] >= ema200[index]
        val ltfBearEma = ema20[index] <= ema50[index] && close <= ema50[index]
        val ltfDeathEma = ema50[index] <= ema200[index]
        val htfBull = htfContext.bias == "BULLISH"
        val htfBear = htfContext.bias == "BEARISH"
        val hasRealVolume = candles.any { it.volume > 0.0 }

        var longScore = 0
        var shortScore = 0
        val longConds = mutableListOf<String>()
        val shortConds = mutableListOf<String>()
        val selectedPlaybook: PlaybookType

        if (regime != MarketRegime.RANGING) {
            // PLAYBOOK A: TREND CONTINUATION PULLBACK (Max 100 pts, orthogonal weights)
            selectedPlaybook = PlaybookType.TREND_PULLBACK
            val bullPullback = c.low <= ema20[index] + 0.45 * curAtr || abs(close - ema20[index]) <= 0.75 * curAtr
            val bearPullback = c.high >= ema20[index] - 0.45 * curAtr || abs(close - ema20[index]) <= 0.75 * curAtr

            if (regime == MarketRegime.TRENDING_BULL) {
                if (htfBull) {
                    longScore += 25
                    longConds.add("هم‌جهتی روند تایم‌فریم بالا (${htfContext.timeframe.uppercase()} Bullish)")
                } else if (curAdx >= 22.0 && curPlusDi > curMinusDi) {
                    longScore += 18
                    longConds.add("روند قوی در تایم اجرا ADX=${String.format(Locale.US, "%.1f", curAdx)}")
                }

                if (params.enableEmaCross && ltfBullEma) {
                    longScore += if (ltfGoldenEma && bullPullback) 20 else if (ltfGoldenEma) 15 else 12
                    longConds.add(if (bullPullback) "پولبک به ساختار صعودی EMA 20/50" else "آرایش صعودی EMA 20/50/200")
                }

                if (params.enableOrderBlock && bullZoneMatch.matched) {
                    longScore += 25
                    longConds.add(bullZoneMatch.label)
                }

                if (params.enableChoch && bullStructure) {
                    longScore += 15
                    longConds.add(bullStructureLabel)
                }

                // Non-overlapping pullback RSI zone (32..49.5) + Volume spike (redistributed when spot FX omits volume)
                var momVol = 0
                if (hasRealVolume) {
                    if (curRsi in 32.0..49.5) {
                        momVol += 8
                        longConds.add("مومنتوم پولبک بهینه خرید (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                    }
                    if (params.enableVolumeFilter && curVol >= 1.15) {
                        momVol += 7
                        longConds.add("جهش حجم تاییدی (${String.format(Locale.US, "%.2fx", curVol)})")
                    }
                } else {
                    if (curRsi in 32.0..52.0) {
                        momVol += 10
                        longConds.add("مومنتوم پولبک بهینه خرید (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                    }
                    if (c.close > c.open && curAdx >= 20.0) {
                        momVol += 5
                        longConds.add("بسته‌شدن کندل تاییدی صعودی (Spot FX)")
                    }
                }
                longScore += momVol
            } else {
                if (htfBear) {
                    shortScore += 25
                    shortConds.add("هم‌جهتی روند تایم‌فریم بالا (${htfContext.timeframe.uppercase()} Bearish)")
                } else if (curAdx >= 22.0 && curMinusDi > curPlusDi) {
                    shortScore += 18
                    shortConds.add("روند نزولی قوی ADX=${String.format(Locale.US, "%.1f", curAdx)}")
                }

                if (params.enableEmaCross && ltfBearEma) {
                    shortScore += if (ltfDeathEma && bearPullback) 20 else if (ltfDeathEma) 15 else 12
                    shortConds.add(if (bearPullback) "پولبک به ساختار نزولی EMA 20/50" else "آرایش نزولی EMA 20/50/200")
                }

                if (params.enableOrderBlock && bearZoneMatch.matched) {
                    shortScore += 25
                    shortConds.add(bearZoneMatch.label)
                }

                if (params.enableChoch && bearStructure) {
                    shortScore += 15
                    shortConds.add(bearStructureLabel)
                }

                // Non-overlapping pullback RSI zone (50.5..68) + Volume spike (redistributed when spot FX omits volume)
                var momVol = 0
                if (hasRealVolume) {
                    if (curRsi in 50.5..68.0) {
                        momVol += 8
                        shortConds.add("مومنتوم پولبک بهینه فروش (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                    }
                    if (params.enableVolumeFilter && curVol >= 1.15) {
                        momVol += 7
                        shortConds.add("جهش حجم تاییدی (${String.format(Locale.US, "%.2fx", curVol)})")
                    }
                } else {
                    if (curRsi in 48.0..68.0) {
                        momVol += 10
                        shortConds.add("مومنتوم پولبک بهینه فروش (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                    }
                    if (c.close < c.open && curAdx >= 20.0) {
                        momVol += 5
                        shortConds.add("بسته‌شدن کندل تاییدی نزولی (Spot FX)")
                    }
                }
                shortScore += momVol
            }
        } else {
            // PLAYBOOK B: RANGE / MEAN-REVERSION LIQUIDITY SWEEP (Max 100 pts)
            selectedPlaybook = PlaybookType.RANGE_REVERSAL
            val sweepW = if (hasRealVolume) 30 else 33
            val divW = if (hasRealVolume) 28 else 30
            val structW = if (hasRealVolume) 22 else 24
            val zoneW = if (hasRealVolume) 12 else 13

            // Bullish reversal inside range
            if (bullSweep) {
                longScore += sweepW
                longConds.add("جمع‌آوری نقدینگی کف (Sell-Side Liquidity Sweep)")
            }
            if (params.enableRsiDiv && bullDiv) {
                longScore += divW
                longConds.add(bullDivLabel)
            }
            if (params.enableChoch && bullStructure) {
                longScore += structW
                longConds.add(bullStructureLabel)
            }
            if (params.enableOrderBlock && bullZoneMatch.matched) {
                longScore += zoneW
                longConds.add(bullZoneMatch.label)
            }
            if (hasRealVolume && params.enableVolumeFilter && curVol >= 1.15) {
                longScore += 8
                longConds.add("افزایش حجم برگشتی (${String.format(Locale.US, "%.2fx", curVol)})")
            }

            // Bearish reversal inside range
            if (bearSweep) {
                shortScore += sweepW
                shortConds.add("جمع‌آوری نقدینگی سقف (Buy-Side Liquidity Sweep)")
            }
            if (params.enableRsiDiv && bearDiv) {
                shortScore += divW
                shortConds.add(bearDivLabel)
            }
            if (params.enableChoch && bearStructure) {
                shortScore += structW
                shortConds.add(bearStructureLabel)
            }
            if (params.enableOrderBlock && bearZoneMatch.matched) {
                shortScore += zoneW
                shortConds.add(bearZoneMatch.label)
            }
            if (hasRealVolume && params.enableVolumeFilter && curVol >= 1.15) {
                shortScore += 8
                shortConds.add("افزایش حجم برگشتی (${String.format(Locale.US, "%.2fx", curVol)})")
            }
        }

        longScore = longScore.coerceIn(0, 100)
        shortScore = shortScore.coerceIn(0, 100)

        val dominantScore = max(longScore, shortScore)
        val isTie = abs(longScore - shortScore) < 6 && dominantScore < 65
        val hasValidSignal = dominantScore >= 40 && !isTie

        val chooseLong = longScore >= shortScore
        val finalDirection = if (!hasValidSignal) "NO_TRADE" else if (chooseLong) "LONG" else "SHORT"
        val finalPlaybook = if (!hasValidSignal) PlaybookType.NO_TRADE else selectedPlaybook

        val atrMult = params.atrMultiplier.toDouble().coerceIn(1.0, 3.0)
        val (slPrice, riskDist) = if (finalDirection != "SHORT") {
            val atrStop = close - (atrMult * curAtr)
            val structuralLow = recentLows.lastOrNull()?.price
            val candidate = if (structuralLow != null && structuralLow < close) {
                min(atrStop, structuralLow - (0.3 * curAtr))
            } else atrStop
            val clampedDist = (close - candidate).coerceIn(0.8 * curAtr, 2.8 * curAtr)
            (close - clampedDist) to clampedDist
        } else {
            val atrStop = close + (atrMult * curAtr)
            val structuralHigh = recentHighs.lastOrNull()?.price
            val candidate = if (structuralHigh != null && structuralHigh > close) {
                max(atrStop, structuralHigh + (0.3 * curAtr))
            } else atrStop
            val clampedDist = (candidate - close).coerceIn(0.8 * curAtr, 2.8 * curAtr)
            (close + clampedDist) to clampedDist
        }

        val rr = targetRrOverride ?: if (dominantScore >= 76) 2.2 else 2.0
        val tp1Mult = max(1.2, rr * 0.75)
        val tp2Mult = rr
        val tp3Mult = rr + 1.0

        val tp1 = if (finalDirection != "SHORT") close + (riskDist * tp1Mult) else close - (riskDist * tp1Mult)
        val tp2 = if (finalDirection != "SHORT") close + (riskDist * tp2Mult) else close - (riskDist * tp2Mult)
        val tp3 = if (finalDirection != "SHORT") close + (riskDist * tp3Mult) else close - (riskDist * tp3Mult)

        val zoneMatch = if (finalDirection == "SHORT") bearZoneMatch else bullZoneMatch
        val useLimit = finalDirection != "NO_TRADE" && zoneMatch.matched && zoneMatch.zoneHigh > zoneMatch.zoneLow
        val suggestedOrderType = when {
            finalDirection == "NO_TRADE" -> "NO_TRADE"
            useLimit -> "LIMIT @ ZONE"
            else -> "MARKET CLOSE"
        }
        val suggestedEntry = if (useLimit) (zoneMatch.zoneLow + zoneMatch.zoneHigh) / 2.0 else close
        val invalidation = if (finalDirection == "SHORT") slPrice * 1.002 else slPrice * 0.998
        val expiryBars = if (useLimit) 6 else 1

        val condList = when (finalDirection) {
            "LONG" -> longConds
            "SHORT" -> shortConds
            else -> mutableListOf(
                "عدم همگرایی کافی در وضعیت فعلی (${if (regime == MarketRegime.RANGING) "بازار رنج" else "تضاد اندیکاتورها"}) — انتظار برای ساختار واضح‌تر (NO_TRADE)"
            )
        }

        val finalDivLabel = when (finalDirection) {
            "LONG" -> if (bullDiv) bullDivLabel else "RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
            "SHORT" -> if (bearDiv) bearDivLabel else "RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
            else -> "خنثی • RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
        }
        val finalStructLabel = when (finalDirection) {
            "LONG" -> if (bullStructure) bullStructureLabel else "رژیم: ${regime.name} • HTF: ${htfContext.bias}"
            "SHORT" -> if (bearStructure) bearStructureLabel else "رژیم: ${regime.name} • HTF: ${htfContext.bias}"
            else -> "بدون موقعیت (NO_TRADE) • ADX=${String.format(Locale.US, "%.1f", curAdx)}"
        }

        return BarSignalEvaluation(
            direction = finalDirection,
            regime = regime,
            playbook = finalPlaybook,
            score = if (finalDirection == "NO_TRADE") dominantScore.coerceAtMost(45) else dominantScore,
            rsi = curRsi,
            adx = curAdx,
            atr = curAtr,
            atrPct = atrPct,
            volumeRatio = curVol,
            hasHtfAlignment = if (finalDirection == "LONG") htfBull else if (finalDirection == "SHORT") htfBear else false,
            hasEmaCross = if (finalDirection == "LONG") (ltfBullEma || ltfGoldenEma) else if (finalDirection == "SHORT") (ltfBearEma || ltfDeathEma) else false,
            hasSmcZone = if (finalDirection == "LONG") bullZoneMatch.matched else if (finalDirection == "SHORT") bearZoneMatch.matched else false,
            hasStructureBreak = if (finalDirection == "LONG") bullStructure else if (finalDirection == "SHORT") bearStructure else false,
            structureLabel = finalStructLabel,
            hasRsiDivergence = if (finalDirection == "LONG") bullDiv else if (finalDirection == "SHORT") bearDiv else false,
            divergenceLabel = finalDivLabel,
            hasLiquiditySweep = if (finalDirection == "LONG") bullSweep else if (finalDirection == "SHORT") bearSweep else false,
            hasVolumeSpike = curVol >= 1.15,
            stopLossPrice = slPrice,
            tp1Price = tp1,
            tp2Price = tp2,
            tp3Price = tp3,
            riskRewardRatio = tp2Mult,
            suggestedOrderType = suggestedOrderType,
            suggestedEntryPrice = suggestedEntry,
            invalidationPrice = invalidation,
            expiryBars = expiryBars,
            passedConditions = condList
        )
    }

    // -----------------------------------------------------------------
    // 4. UNIFIED ZERO-LOOKAHEAD BACKTESTER (PARTIAL EXIT + COSTS + OOS)
    // -----------------------------------------------------------------

    private fun runUnifiedSimulation(
        symbol: String,
        timeframe: String,
        ltfCandles: List<Candle>,
        htfCandles: List<Candle>,
        dataSource: String,
        baseParams: StrategyParams,
        minScoreThreshold: Int,
        atrMultiplier: Float,
        targetRr: Double,
        directionFilter: String,
        initialEquity: Double,
        riskPerTradePercent: Float,
        roundTripCostBps: Double = 28.0 // 20 bps round-trip fees + 8 bps slippage
    ): DetailedBacktestReport? {
        val sortedLtf = ltfCandles
            .filter { it.close.isFinite() && it.high.isFinite() && it.low.isFinite() && it.open.isFinite() && it.close > 0.0 && it.high > 0.0 && it.low > 0.0 }
            .sortedBy { it.timestamp }
            .distinctBy { it.timestamp }
        if (sortedLtf.size < 80) return null

        val sortedHtf = htfCandles
            .filter { it.close.isFinite() && it.high.isFinite() && it.low.isFinite() && it.open.isFinite() && it.close > 0.0 && it.high > 0.0 && it.low > 0.0 }
            .sortedBy { it.timestamp }
            .distinctBy { it.timestamp }
        val htfTf = htfFor(timeframe)
        val useHtf = if (sortedHtf.size >= 25) sortedHtf else sortedLtf
        val htfStepMs = timeframeStepMs(if (sortedHtf.size >= 25) htfTf else timeframe)
        val ltfStepMs = timeframeStepMs(timeframe)

        val htfCloses = useHtf.map { it.close }
        val htfFastP = if (htfCloses.size >= 55) 50 else 20
        val htfSlowP = if (htfCloses.size >= 200) 200 else 50
        val htfEmaFast = emaSeries(htfCloses, htfFastP)
        val htfEmaSlow = emaSeries(htfCloses, htfSlowP)
        val htfAdx = wilderAdxSeries(useHtf, 14).adx
        val htfAtr = wilderAtrSeries(useHtf, 14)

        val closes = sortedLtf.map { it.close }
        val ema20 = emaSeries(closes, 20)
        val ema50 = emaSeries(closes, min(50, closes.size))
        val ema200 = emaSeries(closes, min(200, closes.size))
        val rsi = wilderRsiSeries(closes, 14)
        val atr = wilderAtrSeries(sortedLtf, 14)
        val adx = wilderAdxSeries(sortedLtf, 14)
        val volRatio = volumeRatioSeries(sortedLtf, 20)
        val allSwings = findConfirmedSwings(sortedLtf, leftBars = 3, rightBars = 3)

        val safeInitialEquity = initialEquity.takeIf { it.isFinite() && it > 0.0 } ?: 10_000.0
        val safeRiskPct = riskPerTradePercent.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val safeCostBps = roundTripCostBps.takeIf { it.isFinite() && it >= 0.0 } ?: 28.0
        val safeTargetRr = targetRr.takeIf { it.isFinite() && it > 0.1 } ?: 2.0

        val effectiveParams = baseParams.copy(atrMultiplier = atrMultiplier.coerceIn(0.5f, 4.0f))
        val trades = mutableListOf<BacktestTradeRecord>()
        val equityCurve = mutableListOf(safeInitialEquity)

        var equity = safeInitialEquity
        var peakEquity = safeInitialEquity
        var maxDrawdownPct = 0.0
        var wins = 0
        var losses = 0
        var grossProfitR = 0.0
        var grossLossR = 0.0
        var totalFeesPaidUsd = 0.0

        val startSimIdx = 50
        val lastSimIndex = sortedLtf.size - 8
        val oosStartIndex = startSimIdx + ((lastSimIndex - startSimIdx) * 0.60).toInt()

        var isTrades = 0
        var isWins = 0
        var isNetR = 0.0
        var oosTrades = 0
        var oosWins = 0
        var oosNetR = 0.0

        var htfPtr = 0
        var nextAllowedEntryIndex = startSimIdx
        var i = startSimIdx

        while (i <= lastSimIndex) {
            val ltfCloseTs = sortedLtf[i].timestamp + ltfStepMs
            // Strictly advance HTF only for HTF candles whose full interval closed <= ltfCloseTs (Zero Lookahead)
            while (htfPtr + 1 < useHtf.size && (useHtf[htfPtr + 1].timestamp + htfStepMs) <= ltfCloseTs) {
                htfPtr++
            }
            if (i < nextAllowedEntryIndex) {
                i++
                continue
            }

            val hClose = htfCloses[htfPtr]
            val hFast = htfEmaFast[htfPtr]
            val hSlow = htfEmaSlow[htfPtr]
            val hAdxVal = htfAdx[htfPtr]
            val hAtrVal = htfAtr[htfPtr]
            val hBias = classifyHtfBias(hClose, hFast, hSlow, hAdxVal, hAtrVal)
            val pointHtfCtx = HtfContext(htfTf, hBias, hFast, hSlow, hAdxVal, hClose, hAtrVal)

            val eval = evaluateBarConfluence(
                candles = sortedLtf,
                index = i,
                htfContext = pointHtfCtx,
                ema20 = ema20,
                ema50 = ema50,
                ema200 = ema200,
                rsi = rsi,
                atr = atr,
                adx = adx,
                volRatio = volRatio,
                allSwings = allSwings,
                params = effectiveParams,
                targetRrOverride = safeTargetRr
            )

            if (eval.direction == "NO_TRADE") {
                i++
                continue
            }
            val dirAllowed = directionFilter == "ALL" || eval.direction.equals(directionFilter, ignoreCase = true)
            if (!dirAllowed || eval.score < minScoreThreshold) {
                i++
                continue
            }

            val isLong = eval.direction == "LONG"
            val entry = sortedLtf[i].close
            val initialSl = eval.stopLossPrice
            val risk = abs(entry - initialSl).coerceAtLeast(1e-9)
            val tp1 = eval.tp1Price
            val tp2 = eval.tp2Price
            val tp3 = eval.tp3Price
            val tp1R = abs(tp1 - entry) / risk
            val tp2R = abs(tp2 - entry) / risk
            val tp3R = abs(tp3 - entry) / risk

            var activeWeight = 1.0
            var realizedR = 0.0
            var tp1Hit = false
            var tp2Hit = false
            var currentSl = initialSl
            var exitBar = min(sortedLtf.size - 1, i + 45)
            var exitPrice = sortedLtf[exitBar].close

            for (j in (i + 1)..min(sortedLtf.size - 1, i + 45)) {
                val barHigh = sortedLtf[j].high
                val barLow = sortedLtf[j].low
                val hitSl = if (isLong) barLow <= currentSl else barHigh >= currentSl

                if (hitSl) {
                    // Conservative worst-case: check stop-loss before target checks on the same bar
                    realizedR += if (tp1Hit) 0.0 else (-1.0 * activeWeight)
                    activeWeight = 0.0
                    exitBar = j
                    exitPrice = currentSl
                    break
                }

                if (!tp1Hit) {
                    val hitTp1 = if (isLong) barHigh >= tp1 else barLow <= tp1
                    if (hitTp1) {
                        realizedR += 0.50 * tp1R
                        activeWeight -= 0.50
                        tp1Hit = true
                        currentSl = entry // Move SL to Breakeven after TP1!
                    }
                }
                if (tp1Hit && !tp2Hit) {
                    val hitTp2 = if (isLong) barHigh >= tp2 else barLow <= tp2
                    if (hitTp2) {
                        realizedR += 0.30 * tp2R
                        activeWeight -= 0.30
                        tp2Hit = true
                    }
                }
                if (tp2Hit && activeWeight > 0.0) {
                    val hitTp3 = if (isLong) barHigh >= tp3 else barLow <= tp3
                    if (hitTp3) {
                        realizedR += activeWeight * tp3R
                        activeWeight = 0.0
                        exitBar = j
                        exitPrice = tp3
                        break
                    }
                }
            }

            if (activeWeight > 0.0) {
                val closeExit = sortedLtf[exitBar].close
                val remR = if (isLong) (closeExit - entry) / risk else (entry - closeExit) / risk
                realizedR += activeWeight * remR
                exitPrice = closeExit
            }

            // Deduct round-trip exchange fee & slippage converted into R-multiples
            val costPct = safeCostBps / 10_000.0
            val costInR = (entry * costPct) / risk
            val netPnlR = (realizedR - costInR).let { if (it.isFinite()) it else 0.0 }

            val riskDollar = equity * (safeRiskPct.toDouble() / 100.0)
            val feeUsd = riskDollar * costInR
            val pnlUsd = (riskDollar * netPnlR).let { if (it.isFinite()) it else 0.0 }
            totalFeesPaidUsd += feeUsd
            equity = (equity + pnlUsd).let { if (it.isFinite()) it else safeInitialEquity }.coerceAtLeast(1.0)
            equityCurve.add(equity)

            if (equity > peakEquity) peakEquity = equity
            val dd = if (peakEquity > 0.0) ((peakEquity - equity) / peakEquity) * 100.0 else 0.0
            if (dd > maxDrawdownPct) maxDrawdownPct = dd

            val outcomeLabel = when {
                netPnlR > 0.05 -> "WIN"
                netPnlR < -0.05 -> "LOSS"
                else -> "BE"
            }

            if (netPnlR > 0.0) {
                wins++
                grossProfitR += netPnlR
            } else {
                losses++
                grossLossR += abs(netPnlR)
            }

            val isOos = i >= oosStartIndex
            if (isOos) {
                oosTrades++
                if (netPnlR > 0.0) oosWins++
                oosNetR += netPnlR
            } else {
                isTrades++
                if (netPnlR > 0.0) isWins++
                isNetR += netPnlR
            }

            trades.add(
                BacktestTradeRecord(
                    tradeNumber = trades.size + 1,
                    direction = eval.direction,
                    entryTimestamp = sortedLtf[i].timestamp,
                    exitTimestamp = sortedLtf[exitBar].timestamp,
                    entryPrice = entry,
                    stopLoss = initialSl,
                    takeProfit = tp2,
                    exitPrice = exitPrice,
                    confluenceScore = eval.score,
                    pnlR = netPnlR,
                    pnlUsd = pnlUsd,
                    outcome = outcomeLabel,
                    durationBars = exitBar - i,
                    reasons = eval.passedConditions.take(3),
                    isOutOfSample = isOos,
                    feeCostUsd = feeUsd,
                    playbook = eval.playbook.name
                )
            )

            nextAllowedEntryIndex = exitBar + 2
            i = nextAllowedEntryIndex
        }

        val total = wins + losses
        val winRate = if (total > 0) (wins.toDouble() / total.toDouble()) * 100.0 else 0.0
        val pf = when {
            grossLossR > 0.0 -> grossProfitR / grossLossR
            grossProfitR > 0.0 -> 9.9
            else -> 0.0
        }
        val expectancy = if (total > 0) (grossProfitR - grossLossR) / total.toDouble() else 0.0
        val netReturnPct = ((equity - safeInitialEquity) / safeInitialEquity) * 100.0

        return DetailedBacktestReport(
            symbol = symbol,
            timeframe = timeframe,
            htfTimeframe = htfTf,
            dataSource = dataSource,
            candleCount = sortedLtf.size,
            startTimestamp = sortedLtf.first().timestamp,
            endTimestamp = sortedLtf.last().timestamp,
            minScoreThreshold = minScoreThreshold,
            atrMultiplier = atrMultiplier,
            targetRr = safeTargetRr,
            directionFilter = directionFilter,
            totalTrades = total,
            wins = wins,
            losses = losses,
            winRatePct = winRate,
            profitFactor = pf,
            expectancyR = expectancy,
            initialEquity = safeInitialEquity,
            finalEquity = equity,
            netReturnPct = netReturnPct,
            maxDrawdownPct = maxDrawdownPct,
            equityCurve = equityCurve,
            trades = trades.reversed(),
            inSampleTrades = isTrades,
            inSampleWinRatePct = if (isTrades > 0) (isWins.toDouble() / isTrades) * 100.0 else 0.0,
            inSampleExpectancyR = if (isTrades > 0) isNetR / isTrades else 0.0,
            oosTrades = oosTrades,
            oosWinRatePct = if (oosTrades > 0) (oosWins.toDouble() / oosTrades) * 100.0 else 0.0,
            oosExpectancyR = if (oosTrades > 0) oosNetR / oosTrades else 0.0,
            roundTripCostBps = safeCostBps,
            totalFeesPaidUsd = totalFeesPaidUsd
        )
    }

    fun runHistoricalBacktest(
        candles: List<Candle>,
        htfCandles: List<Candle>,
        timeframe: String,
        params: StrategyParams,
        minScoreThreshold: Int = 52,
        symbol: String = "SCAN"
    ): BacktestStats {
        val spec = instrumentSpecFor(symbol)
        val report = runUnifiedSimulation(
            symbol = symbol,
            timeframe = timeframe,
            ltfCandles = candles,
            htfCandles = htfCandles,
            dataSource = "Scanner",
            baseParams = params,
            minScoreThreshold = minScoreThreshold,
            atrMultiplier = params.atrMultiplier,
            targetRr = 2.0,
            directionFilter = "ALL",
            initialEquity = params.accountBalance,
            riskPerTradePercent = params.riskPerTradePercent,
            roundTripCostBps = spec.defaultCostBps
        ) ?: return BacktestStats(0, 0, 0, 0.0, 0.0, 0.0)

        return BacktestStats(
            totalTrades = report.totalTrades,
            wins = report.wins,
            losses = report.losses,
            winRatePct = report.winRatePct,
            profitFactor = report.profitFactor,
            expectancyR = report.expectancyR,
            inSampleTrades = report.inSampleTrades,
            inSampleExpectancyR = report.inSampleExpectancyR,
            oosTrades = report.oosTrades,
            oosWinRatePct = report.oosWinRatePct,
            oosExpectancyR = report.oosExpectancyR,
            roundTripCostBps = report.roundTripCostBps
        )
    }

    fun runDetailedBacktest(
        symbol: String,
        timeframe: String,
        ltfCandles: List<Candle>,
        htfCandles: List<Candle>,
        dataSource: String,
        baseParams: StrategyParams,
        minScoreThreshold: Int = 55,
        atrMultiplier: Float = 1.5f,
        targetRr: Double = 2.0,
        directionFilter: String = "ALL",
        initialEquity: Double = 10000.0,
        riskPerTradePercent: Float = 1.0f,
        roundTripCostBps: Double = -1.0
    ): DetailedBacktestReport? {
        val closedLtf = dropUnclosedTrailingCandle(ltfCandles, timeframe)
        val htfTf = htfFor(timeframe)
        val closedHtf = dropUnclosedTrailingCandle(htfCandles, htfTf)
        val effectiveCostBps = if (roundTripCostBps >= 0.0) roundTripCostBps else instrumentSpecFor(symbol).defaultCostBps
        return runUnifiedSimulation(
            symbol = symbol,
            timeframe = timeframe,
            ltfCandles = closedLtf,
            htfCandles = closedHtf,
            dataSource = dataSource,
            baseParams = baseParams,
            minScoreThreshold = minScoreThreshold,
            atrMultiplier = atrMultiplier,
            targetRr = targetRr,
            directionFilter = directionFilter,
            initialEquity = initialEquity,
            riskPerTradePercent = riskPerTradePercent,
            roundTripCostBps = effectiveCostBps
        )
    }

    // -----------------------------------------------------------------
    // 5. FULL MULTI-TIMEFRAME SCANNER ENTRY POINT
    // -----------------------------------------------------------------

    fun analyzeAssetTimeframe(
        symbol: String,
        timeframe: String,
        ltfCandles: List<Candle>,
        htfCandles: List<Candle>,
        dataSource: String,
        params: StrategyParams,
        scannedAtLabel: String = "کندل بسته‌شده"
    ): ScannerOpportunity? {
        if (ltfCandles.size < 40) return null

        val sortedLtf = dropUnclosedTrailingCandle(ltfCandles, timeframe)
        val htfTf = htfFor(timeframe)
        val sortedHtf = dropUnclosedTrailingCandle(htfCandles, htfTf)
        if (sortedLtf.size < 40) return null

        val htfCtx = evaluateHtfContext(if (sortedHtf.size >= 25) sortedHtf else sortedLtf, htfTf)

        val closes = sortedLtf.map { it.close }
        val ema20 = emaSeries(closes, 20)
        val ema50 = emaSeries(closes, min(50, closes.size))
        val ema200 = emaSeries(closes, min(200, closes.size))
        val rsi = wilderRsiSeries(closes, 14)
        val atr = wilderAtrSeries(sortedLtf, 14)
        val adx = wilderAdxSeries(sortedLtf, 14)
        val volRatio = volumeRatioSeries(sortedLtf, 20)
        val allSwings = findConfirmedSwings(sortedLtf, leftBars = 3, rightBars = 3)

        val evalIdx = sortedLtf.lastIndex
        val latest = evaluateBarConfluence(
            candles = sortedLtf,
            index = evalIdx,
            htfContext = htfCtx,
            ema20 = ema20,
            ema50 = ema50,
            ema200 = ema200,
            rsi = rsi,
            atr = atr,
            adx = adx,
            volRatio = volRatio,
            allSwings = allSwings,
            params = params
        )

        val bt = runHistoricalBacktest(
            candles = sortedLtf,
            htfCandles = sortedHtf,
            timeframe = timeframe,
            params = params,
            minScoreThreshold = 52,
            symbol = symbol
        )

        val spec = instrumentSpecFor(symbol)
        val atrSpikeRatio = evaluateAtrSpikeRatio(atr, evalIdx)
        val isGold = spec.category == AssetCategory.FOREX_GOLD || spec.cleanSymbol == "PAXG"
        val goldSession = if (isGold) evaluateGoldSession() else null

        val isIrt = symbol.contains("IRT")
        fun fmt(v: Double): String = if (isIrt) {
            "${NumberFormat.getNumberInstance(Locale.US).format(v.toLong())} ت"
        } else {
            when {
                v < 0.01 -> String.format(Locale.US, "$%.6f", v)
                v < 1.0 -> String.format(Locale.US, "$%.4f", v)
                else -> String.format(Locale.US, "$%,.2f", v)
            }
        }

        val entry = latest.suggestedEntryPrice
        // Sample-size + Expectancy gate: never award A+ with < 15 historical trades or negative expectancy!
        val grade = when {
            latest.direction == "NO_TRADE" -> "NO_TRADE"
            latest.score >= 76 && bt.totalTrades >= 15 && bt.expectancyR > 0.10 -> "A+ GRADE"
            latest.score >= 52 && (bt.totalTrades < 15 || bt.expectancyR >= -0.05) -> "B GRADE"
            else -> "FILTERED"
        }

        val dualConfirmed = latest.direction != "NO_TRADE" &&
            ((latest.hasHtfAlignment && latest.hasSmcZone) || (latest.hasRsiDivergence && latest.hasStructureBreak))

        val bePrice = if (latest.direction == "SHORT") {
            entry - abs(entry - latest.stopLossPrice) * 0.8
        } else {
            entry + abs(entry - latest.stopLossPrice) * 0.8
        }

        val enrichedConditions = latest.passedConditions.toMutableList()
        if (atrSpikeRatio >= 2.2) {
            enrichedConditions.add("⚠️ هشدار جهش نوسان / خبر کلان (ATR ${String.format(Locale.US, "%.1fx", atrSpikeRatio)}) — ورود با ریسک پایین")
        }
        if (goldSession != null) {
            enrichedConditions.add("🕒 ${goldSession.labelFa}")
        }

        return ScannerOpportunity(
            id = "MTF-${symbol}-${timeframe}",
            symbol = symbol,
            timeframe = timeframe,
            direction = latest.direction,
            entryPrice = fmt(entry),
            stopLoss = fmt(latest.stopLossPrice),
            tp1 = fmt(latest.tp1Price),
            tp2 = fmt(latest.tp2Price),
            tp3 = fmt(latest.tp3Price),
            riskReward = "1:${String.format(Locale.US, "%.1f", latest.riskRewardRatio)}",
            confluenceScore = latest.score,
            grade = grade,
            passedConditions = enrichedConditions,
            scannedAt = "$scannedAtLabel • ${sortedLtf.size} کندل",
            isDualConfirmed = dualConfirmed,
            divergenceType = latest.divergenceLabel,
            structureBreakType = latest.structureLabel,
            breakevenPrice = fmt(bePrice),
            dataSource = dataSource,
            candleCount = sortedLtf.size,
            rsiValue = latest.rsi,
            adxValue = latest.adx,
            atrPercent = latest.atrPct,
            volumeRatio = latest.volumeRatio,
            htfBias = "${htfCtx.timeframe.uppercase()} ${htfCtx.bias}",
            backtestWinRate = if (bt.totalTrades > 0) bt.winRatePct else null,
            backtestTrades = bt.totalTrades,
            backtestProfitFactor = if (bt.totalTrades > 0) bt.profitFactor else null,
            entryPriceValue = entry,
            stopLossValue = latest.stopLossPrice,
            tp1Value = latest.tp1Price,
            tp2Value = latest.tp2Price,
            tp3Value = latest.tp3Price,
            riskRewardNumeric = latest.riskRewardRatio,
            playbook = latest.playbook.name,
            suggestedOrderType = latest.suggestedOrderType,
            invalidationValue = latest.invalidationPrice,
            expiryBars = latest.expiryBars,
            backtestExpectancyR = if (bt.totalTrades > 0) bt.expectancyR else null,
            oosWinRate = if (bt.oosTrades > 0) bt.oosWinRatePct else null,
            oosExpectancyR = if (bt.oosTrades > 0) bt.oosExpectancyR else null,
            oosTrades = bt.oosTrades,
            sessionBadge = goldSession?.labelFa ?: "",
            atrSpikeRatio = atrSpikeRatio,
            isVolumeAvailable = sortedLtf.any { it.volume > 0.0 }
        )
    }

    // -----------------------------------------------------------------
    // 6. LIQUIDITY SPREAD & PORTFOLIO RISK GUARDRAILS
    // -----------------------------------------------------------------

    fun checkOrderBookLiquidity(
        orderBook: NobitexOrderBook?,
        maxSpreadPct: Double = 0.65
    ): LiquidityCheckResult {
        if (orderBook == null || orderBook.bestBid <= 0.0 || orderBook.bestAsk <= 0.0) {
            return LiquidityCheckResult(isLiquid = true, spreadPct = 0.0)
        }
        val mid = (orderBook.bestBid + orderBook.bestAsk) / 2.0
        val spreadPct = if (mid > 0.0) ((orderBook.bestAsk - orderBook.bestBid) / mid) * 100.0 else 0.0
        val liquid = spreadPct <= maxSpreadPct
        return LiquidityCheckResult(
            isLiquid = liquid,
            spreadPct = spreadPct,
            warningFa = if (!liquid) "اسپرد بالای دفتر سفارش (${String.format(Locale.US, "%.2f%%", spreadPct)} > ${maxSpreadPct}%) — ریسک لغزش قیمت بالاست" else "",
            warningEn = if (!liquid) "Wide OrderBook Spread (${String.format(Locale.US, "%.2f%%", spreadPct)} > ${maxSpreadPct}%) — High slippage risk" else ""
        )
    }

    fun evaluatePortfolioGuardrails(
        openTrades: List<TradeRecord>,
        closedTrades: List<TradeRecord>,
        newSymbol: String,
        newDirection: String,
        accountBalance: Double,
        nowMs: Long = System.currentTimeMillis(),
        maxOpenRiskPct: Double = 4.0,
        dailyLossLimitPct: Double = 3.0
    ): PortfolioGuardrailResult {
        val warningsFa = mutableListOf<String>()
        val warningsEn = mutableListOf<String>()
        val safeBalance = accountBalance.coerceAtLeast(1.0)

        val openRiskDollars = openTrades.filter { it.status == TradeStatus.OPEN }.sumOf { it.riskAmount }
        val openRiskPct = (openRiskDollars / safeBalance) * 100.0
        if (openRiskPct >= maxOpenRiskPct) {
            warningsFa.add("هشدار ریسک باز: مجموع ریسک معاملات باز فعلی (${String.format(Locale.US, "%.1f%%", openRiskPct)}) از سقف پیشنهادی ${maxOpenRiskPct}% بیشتر است")
            warningsEn.add("Open risk notice: Current open portfolio risk (${String.format(Locale.US, "%.1f%%", openRiskPct)}) exceeds ${maxOpenRiskPct}% guideline")
        }

        // Daily realized loss check (last 24h) — advisory only (no hard block)
        val dayAgo = nowMs - 86_400_000L
        val recentClosedPnl = closedTrades
            .filter { it.status != TradeStatus.OPEN && it.timestampMs >= dayAgo }
            .sumOf { it.pnl }
        val dailyLossPct = if (recentClosedPnl < 0.0) (abs(recentClosedPnl) / safeBalance) * 100.0 else 0.0
        if (dailyLossPct >= dailyLossLimitPct) {
            warningsFa.add("هشدار ضرر روزانه: مجموع ضرر ۲۴ ساعت گذشته به -${String.format(Locale.US, "%.1f%%", dailyLossPct)} رسیده است (آستانه پیشنهادی: ${dailyLossLimitPct}%)")
            warningsEn.add("Daily loss notice: Realized 24h loss reached -${String.format(Locale.US, "%.1f%%", dailyLossPct)} (guideline: ${dailyLossLimitPct}%)")
        }

        // Correlation cluster check across major crypto beta assets vs Gold cluster
        val correlatedMajors = setOf("BTC", "ETH", "SOL", "TON", "ADA", "AVAX", "DOGE", "XRP")
        val goldCluster = setOf("XAUUSD", "XAU/USD", "XAU", "GOLD", "PAXG", "XAUT")
        val cleanNew = newSymbol.replace("/USDT", "").replace("/USD", "").replace("/", "").uppercase()
        if (cleanNew in goldCluster || newSymbol.uppercase() == "XAU/USD") {
            val sameDirGold = openTrades.count { t ->
                t.status == TradeStatus.OPEN &&
                    t.direction.equals(newDirection, ignoreCase = true) &&
                    goldCluster.any { g -> t.symbol.uppercase().replace("/", "").startsWith(g.replace("/", "")) }
            }
            if (sameDirGold >= 1) {
                warningsFa.add("هشدار همبستگی طلا: هم‌اکنون $sameDirGold معامله باز هم‌جهت ($newDirection) روی طلا/پکس‌گلد دارید")
                warningsEn.add("Gold correlation warning: $sameDirGold same-side ($newDirection) Gold/PAXG position already open")
            }
        } else if (cleanNew in correlatedMajors) {
            val sameDirMajors = openTrades.count { t ->
                t.status == TradeStatus.OPEN &&
                    t.direction.equals(newDirection, ignoreCase = true) &&
                    correlatedMajors.any { m -> t.symbol.uppercase().startsWith(m) }
            }
            if (sameDirMajors >= 2) {
                warningsFa.add("هشدار همبستگی: $sameDirMajors معامله باز هم‌جهت ($newDirection) روی آلت‌کوین‌ها/بیت‌کوین دارید")
                warningsEn.add("Correlation warning: $sameDirMajors same-side ($newDirection) positions already open on correlated majors")
            }
        }

        return PortfolioGuardrailResult(
            allowed = true,
            warningsFa = warningsFa,
            warningsEn = warningsEn,
            totalOpenRiskPct = openRiskPct,
            todayRealizedPnlPct = (recentClosedPnl / safeBalance) * 100.0
        )
    }
}
