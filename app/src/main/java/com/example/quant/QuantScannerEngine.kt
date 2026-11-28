package com.example.quant

import com.example.Candle
import com.example.NobitexOrderBook
import com.example.ScannerOpportunity
import com.example.StrategyParams
import com.example.TradeRecord
import com.example.TradeStatus
import com.example.network.CandleValidator
import com.example.network.GoldMarketType
import com.example.network.PriceBasis
import com.example.network.VolumeDataQuality
import com.example.network.VolumeType
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Institutional Quantitative Multi-Timeframe + Smart Money Concepts (SMC) + Backtesting Engine.
 *
 * Core engineering guarantees:
 * - Closed-bar evaluation only (unclosed trailing candle is trimmed before scoring/scanning).
 * - Strict EMA validity (EMA50 requires >= 50 bars, EMA200 requires >= 200 bars; no fake length-clamped EMAs).
 * - Strict HTF synchronization (no LTF fallback when HTF bars are unavailable; HTF=UNAVAILABLE yields 0 HTF score).
 * - Volume baseline strictly excludes current bar and spot FX / zero-volume feeds never gain false volume points.
 * - 8-state Market Regime + 6 orthogonal configurable scoring groups + explicit SignalStatus lifecycle.
 * - Zero-lookahead Backtester with MARKET next-bar open & LIMIT zone fill/expiry, intra-bar SL-first + 1-tier/bar limit,
 *   IS/OOS boundary purge, Walk-Forward folds, and full Spread/Commission/Slippage/Swap/Delay cost modeling.
 */
object QuantScannerEngine {

    enum class MarketRegime(
        val labelFa: String,
        val labelEn: String,
        val isTrending: Boolean,
        val isBullishTrend: Boolean,
        val isBearishTrend: Boolean
    ) {
        STRONG_BULLISH_TREND("روند صعودی قوی", "Strong Bullish Trend", true, true, false),
        WEAK_BULLISH_TREND("روند صعودی ضعیف", "Weak Bullish Trend", true, true, false),
        STRONG_BEARISH_TREND("روند نزولی قوی", "Strong Bearish Trend", true, false, true),
        WEAK_BEARISH_TREND("روند نزولی ضعیف", "Weak Bearish Trend", true, false, true),
        RANGE("بازار رنج / خنثی", "Range / Sideways", false, false, false),
        HIGH_VOLATILITY("نوسان شدید غیرعادی", "High Volatility Spike", false, false, false),
        LOW_VOLATILITY("کم‌نوسان / فشرده", "Low Volatility Compression", false, false, false),
        UNCLEAR_INSUFFICIENT_DATA("نامشخص / داده ناکافی", "Unclear / Insufficient Data", false, false, false)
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
        DAILY_ROLLOVER_BREAK,
        US_HOLIDAY_REDUCED_LIQ,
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
        val defaultAtrMult: Float,
        val tickSize: Double = 0.01,
        val tickValue: Double = 1.0,
        val maxLot: Double = 50.0,
        val profitCurrency: String = "USD",
        val accountCurrency: String = "USD",
        val conversionRateToAccount: Double = 1.0,
        val isUserCustomized: Boolean = false
    )

    data class GoldSessionInfo(
        val status: GoldSessionStatus,
        val labelFa: String,
        val labelEn: String,
        val isOptimalLiquidity: Boolean,
        val isMarketClosed: Boolean,
        val nyTimeLabel: String = "",
        val londonTimeLabel: String = "",
        val spreadExpectationFa: String = "",
        val spreadExpectationEn: String = ""
    )

    data class MtLotCalculation(
        val exactLots: Double,
        val clampedLots: Double,
        val isUnderMinLot: Boolean,
        val stopDistance: Double,
        val actualRiskAtMinLotUsd: Double,
        val isOverMaxLot: Boolean = false,
        val theoreticalRiskAccountCcy: Double = 0.0,
        val postRoundingRiskAccountCcy: Double = 0.0,
        val ticksAtStop: Double = 0.0,
        val tickValueUsed: Double = 1.0,
        val conversionRateUsed: Double = 1.0,
        val accountCurrency: String = "USD",
        val profitCurrency: String = "USD",
        val hasValidSpec: Boolean = true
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
        val bias: String, // "BULLISH", "BEARISH", "NEUTRAL", "UNAVAILABLE"
        val ema50: Double,
        val ema200: Double,
        val adx: Double,
        val lastClose: Double,
        val atr: Double = 0.0,
        val isAvailable: Boolean = true,
        val isEma50Valid: Boolean = true,
        val isEma200Valid: Boolean = true,
        val barCount: Int = 0
    )

    data class SmcZoneMatch(
        val matched: Boolean,
        val label: String,
        val zoneLow: Double = 0.0,
        val zoneHigh: Double = 0.0,
        val detail: SmcZoneDetail? = null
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
        val roundTripCostBps: Double = 28.0,
        val walkForwardFolds: List<WalkForwardFoldSummary> = emptyList()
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
        val outcome: String, // "WIN", "LOSS", "BE", "TIMEOUT", "IS_BOUNDARY"
        val durationBars: Int,
        val reasons: List<String>,
        val isOutOfSample: Boolean = false,
        val feeCostUsd: Double = 0.0,
        val playbook: String = "TREND_PULLBACK",
        val orderType: String = "MARKET CLOSE",
        val swapCostUsd: Double = 0.0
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
        val totalFeesPaidUsd: Double = 0.0,
        val executionCostModel: ExecutionCostModel = ExecutionCostModel(),
        val walkForwardFolds: List<WalkForwardFoldSummary> = emptyList(),
        val expiredLimitOrders: Int = 0,
        val canceledInvalidOrders: Int = 0,
        val shortTimeframeWarning: String = "",
        val gradeRationale: String = ""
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
        val passedConditions: List<String>,
        val signalStatus: SignalStatus = SignalStatus.VALID_SIGNAL,
        val groupBreakdown: ConfluenceGroupBreakdown = ConfluenceGroupBreakdown(),
        val structureEvents: List<MarketStructureEvent> = emptyList(),
        val smcZones: List<SmcZoneDetail> = emptyList(),
        val indicatorValidity: IndicatorValidity? = null,
        val invalidationReason: String = "",
        val scoringDisclaimerFa: String = "امتیاز همگرایی الگوریتمی (۰ تا ۱۰۰) — بیانگر احتمال برد قطعی نیست"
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

    // -----------------------------------------------------------------
    // 0. CONTRACT SPECS, GOLD SESSIONS (DST-AWARE), & MT LOT SIZING
    // -----------------------------------------------------------------

    fun computeTickValue(contractSize: Double, tickSize: Double): Double {
        if (!contractSize.isFinite() || !tickSize.isFinite() || contractSize <= 0.0 || tickSize <= 0.0) return 0.0
        return contractSize * tickSize
    }

    fun instrumentSpecFor(
        symbol: String,
        customGoldOverride: EditableContractSpec? = null
    ): InstrumentSpec {
        val clean = symbol.uppercase().replace(" ", "").trim()
        val bare = clean.replace("/", "").replace("-", "")
        return when {
            bare == "XAUUSD" || bare == "XAU" || bare == "GOLD" -> {
                val base = InstrumentSpec(
                    cleanSymbol = "XAU/USD",
                    category = AssetCategory.FOREX_GOLD,
                    displayPair = "XAU/USD",
                    mtSymbol = "XAUUSD",
                    contractSize = 100.0,
                    minLot = 0.01,
                    lotStep = 0.01,
                    defaultCostBps = 6.0,
                    beginnerMaxRiskPct = 0.5f,
                    defaultAtrMult = 1.8f,
                    tickSize = 0.01,
                    tickValue = 1.0,
                    maxLot = 50.0,
                    profitCurrency = "USD",
                    accountCurrency = "USD",
                    conversionRateToAccount = 1.0
                )
                if (customGoldOverride != null && customGoldOverride.isCustomOverride) {
                    val cSize = customGoldOverride.contractSize.takeIf { it.isFinite() && it > 0.0 } ?: base.contractSize
                    val tSize = customGoldOverride.tickSize.takeIf { it.isFinite() && it > 0.0 } ?: base.tickSize
                    val tVal = customGoldOverride.tickValue.takeIf { it.isFinite() && it > 0.0 } ?: computeTickValue(cSize, tSize)
                    val minL = customGoldOverride.minLot.takeIf { it.isFinite() && it > 0.0 } ?: base.minLot
                    val maxL = customGoldOverride.maxLot.takeIf { it.isFinite() && it >= minL } ?: base.maxLot
                    val stepL = customGoldOverride.lotStep.takeIf { it.isFinite() && it > 0.0 } ?: base.lotStep
                    val conv = customGoldOverride.conversionRateToAccount.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                    base.copy(
                        contractSize = cSize,
                        tickSize = tSize,
                        tickValue = tVal,
                        minLot = minL,
                        maxLot = maxL,
                        lotStep = stepL,
                        profitCurrency = customGoldOverride.profitCurrency.ifBlank { "USD" }.uppercase(),
                        accountCurrency = customGoldOverride.accountCurrency.ifBlank { "USD" }.uppercase(),
                        conversionRateToAccount = conv,
                        isUserCustomized = true
                    )
                } else {
                    base
                }
            }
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
                defaultAtrMult = 1.5f,
                tickSize = 1.0,
                tickValue = 1.0,
                maxLot = 1_000_000.0,
                profitCurrency = "IRT",
                accountCurrency = "IRT"
            )
            else -> {
                val baseSym = clean.replace("/USDT", "").replace("/USD", "").replace("/", "")
                InstrumentSpec(
                    cleanSymbol = baseSym,
                    category = AssetCategory.CRYPTO_SPOT,
                    displayPair = "$baseSym/USDT",
                    mtSymbol = "${baseSym}USD",
                    contractSize = 1.0,
                    minLot = 0.01,
                    lotStep = 0.01,
                    defaultCostBps = 28.0,
                    beginnerMaxRiskPct = 1.0f,
                    defaultAtrMult = 1.5f,
                    tickSize = 0.01,
                    tickValue = 0.01,
                    maxLot = 500.0,
                    profitCurrency = "USD",
                    accountCurrency = "USD"
                )
            }
        }
    }

    private fun isMajorUsHolidayNy(nyCal: Calendar): Pair<Boolean, String> {
        val month = nyCal.get(Calendar.MONTH) + 1
        val day = nyCal.get(Calendar.DAY_OF_MONTH)
        val dow = nyCal.get(Calendar.DAY_OF_WEEK)
        val dayOfWeekInMonth = nyCal.get(Calendar.DAY_OF_WEEK_IN_MONTH)

        return when {
            month == 1 && day == 1 -> true to "New Year's Day"
            month == 6 && day == 19 -> true to "Juneteenth"
            month == 7 && day == 4 -> true to "US Independence Day"
            month == 12 && day == 25 -> true to "Christmas Day"
            month == 1 && dow == Calendar.MONDAY && dayOfWeekInMonth == 3 -> true to "MLK Jr. Day"
            month == 2 && dow == Calendar.MONDAY && dayOfWeekInMonth == 3 -> true to "Presidents' Day"
            month == 5 && dow == Calendar.MONDAY && day >= 25 -> true to "Memorial Day"
            month == 9 && dow == Calendar.MONDAY && dayOfWeekInMonth == 1 -> true to "Labor Day"
            month == 11 && dow == Calendar.THURSDAY && dayOfWeekInMonth == 4 -> true to "US Thanksgiving"
            else -> false to ""
        }
    }

    /**
     * DST-aware Spot Gold session detector using real `Europe/London` & `America/New_York` timezones.
     * Detects Weekend Closure, NY 17:00-18:00 Daily Rollover Break, Major US Holidays,
     * London/NY Overlap, London, New York, and Asia Low Liquidity sessions.
     */
    fun evaluateGoldSession(
        nowMs: Long = System.currentTimeMillis(),
        brokerServerOffsetMinutes: Int = 0
    ): GoldSessionInfo {
        val adjustedMs = nowMs + brokerServerOffsetMinutes * 60_000L
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val lonTz = TimeZone.getTimeZone("Europe/London")

        val nyCal = Calendar.getInstance(nyTz).apply { timeInMillis = adjustedMs }
        val lonCal = Calendar.getInstance(lonTz).apply { timeInMillis = adjustedMs }

        val nyFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = nyTz }
        val lonFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = lonTz }
        val nyLabel = nyFmt.format(Date(adjustedMs)) + " NY"
        val lonLabel = lonFmt.format(Date(adjustedMs)) + " LON"

        val nyDow = nyCal.get(Calendar.DAY_OF_WEEK)
        val nyHour = nyCal.get(Calendar.HOUR_OF_DAY)
        val lonHour = lonCal.get(Calendar.HOUR_OF_DAY)
        val lonMin = lonCal.get(Calendar.MINUTE)

        val isWeekendClosed = when (nyDow) {
            Calendar.SATURDAY -> true
            Calendar.FRIDAY -> nyHour >= 17
            Calendar.SUNDAY -> nyHour < 18
            else -> false
        }
        if (isWeekendClosed) {
            return GoldSessionInfo(
                status = GoldSessionStatus.WEEKEND_CLOSED,
                labelFa = "بازار اسپات طلا بسته است (تعطیلات آخر هفته)",
                labelEn = "Spot Gold Closed (Weekend)",
                isOptimalLiquidity = false,
                isMarketClosed = true,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "بازار فارکس بسته است — فقط XAUT/PAXG با تگ جانشین فعال است",
                spreadExpectationEn = "Spot FX closed — only tagged XAUT/PAXG proxy available"
            )
        }

        // Daily CME/FX rollover maintenance window: 17:00-18:00 America/New_York (Mon-Thu)
        if (nyDow in Calendar.MONDAY..Calendar.THURSDAY && nyHour == 17) {
            return GoldSessionInfo(
                status = GoldSessionStatus.DAILY_ROLLOVER_BREAK,
                labelFa = "توقف/رول‌اور روزانه بازار طلا (۱۷ تا ۱۸ نیویورک) — اسپرد بسیار باز",
                labelEn = "Daily Gold Rollover Break (17:00-18:00 NY) — Wide Spreads",
                isOptimalLiquidity = false,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "هشدار رول‌اور: اسپرد بروکرها در این ساعت شدیداً افزایش می‌یابد",
                spreadExpectationEn = "Rollover window: expect severe spread widening & swap charge"
            )
        }

        val (isHoliday, holidayName) = isMajorUsHolidayNy(nyCal)
        if (isHoliday && nyHour >= 12) {
            return GoldSessionInfo(
                status = GoldSessionStatus.US_HOLIDAY_REDUCED_LIQ,
                labelFa = "کاهش نقدینگی تعطیلی آمریکا ($holidayName) — احتمال بسته شدن زودهنگام",
                labelEn = "US Holiday Thin Liquidity ($holidayName)",
                isOptimalLiquidity = false,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "نقدینگی محدود تعطیلات — لغزش و اسپرد بالاتر از معمول",
                spreadExpectationEn = "Holiday session — thinner depth and wider spreads"
            )
        }

        val londonOpen = lonHour in 8..16 && !(lonHour == 16 && lonMin > 30)
        val nyOpen = nyHour in 8..16

        return when {
            londonOpen && nyOpen -> GoldSessionInfo(
                status = GoldSessionStatus.LONDON_NY_OVERLAP,
                labelFa = "سشن طلایی همپوشانی لندن و نیویورک",
                labelEn = "London/NY Overlap (Peak Liquidity)",
                isOptimalLiquidity = true,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "بهترین نقدینگی و کمترین اسپرد روزانه طلا",
                spreadExpectationEn = "Optimal Gold liquidity and tightest spreads"
            )
            londonOpen -> GoldSessionInfo(
                status = GoldSessionStatus.LONDON,
                labelFa = "سشن لندن (نقدینگی مناسب طلا)",
                labelEn = "London Session",
                isOptimalLiquidity = true,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "نقدینگی خوب و ساختار روند شفاف",
                spreadExpectationEn = "Healthy European session liquidity"
            )
            nyOpen -> GoldSessionInfo(
                status = GoldSessionStatus.NEW_YORK,
                labelFa = "سشن نیویورک (حساس به اخبار آمریکا)",
                labelEn = "New York Session",
                isOptimalLiquidity = true,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "نقدینگی بالا؛ مراقب نوسانات اخبار اقتصادی آمریکا باشید",
                spreadExpectationEn = "High NY liquidity; watch US macro releases"
            )
            else -> GoldSessionInfo(
                status = GoldSessionStatus.ASIA_LOW_LIQ,
                labelFa = "سشن آسیا (نوسان کمتر / اسپرد بیشتر)",
                labelEn = "Asia Session (Lower Liquidity)",
                isOptimalLiquidity = false,
                isMarketClosed = false,
                nyTimeLabel = nyLabel,
                londonTimeLabel = lonLabel,
                spreadExpectationFa = "حجم کمتر و ریسک تله نقدینگی؛ اسپرد کمی بازتر است",
                spreadExpectationEn = "Lower session depth and slightly wider spreads"
            )
        }
    }

    fun evaluateAtrSpikeRatio(atrSeries: List<Double>, index: Int): Double {
        if (atrSeries.isEmpty() || index !in atrSeries.indices) return 1.0
        val start = max(0, index - 20)
        val baselineSlice = (if (index > start) atrSeries.subList(start, index) else atrSeries.subList(0, index + 1))
            .filter { it.isFinite() && it > 0.0 }
        if (baselineSlice.isEmpty()) return 1.0
        val meanAtr = baselineSlice.average().coerceAtLeast(1e-9)
        val cur = atrSeries[index].takeIf { it.isFinite() && it > 0.0 } ?: meanAtr
        return (cur / meanAtr).coerceAtLeast(0.0)
    }

    /**
     * Exact Broker-Grade MT4/MT5 Position & Risk Sizing.
     * Supports Contract Size, Tick Size, Tick Value, Min/Max Lot, Lot Step, Profit/Account Currency Conversion.
     * Never hard-blocks under-min-lot orders: exposes exact vs post-rounding risk transparently.
     */
    fun calculateMtLotSize(
        riskAmountUsd: Double,
        entry: Double,
        stopLoss: Double,
        spec: InstrumentSpec
    ): MtLotCalculation {
        val stopDist = abs(entry - stopLoss)
        val validSpec = entry.isFinite() && entry > 0.0 &&
            stopLoss.isFinite() && stopLoss > 0.0 &&
            stopDist > 0.0 &&
            spec.contractSize.isFinite() && spec.contractSize > 0.0 &&
            spec.tickSize.isFinite() && spec.tickSize > 0.0 &&
            spec.minLot > 0.0 && spec.lotStep > 0.0 &&
            spec.conversionRateToAccount.isFinite() && spec.conversionRateToAccount > 0.0

        if (!validSpec) {
            return MtLotCalculation(
                exactLots = spec.minLot.coerceAtLeast(0.01),
                clampedLots = spec.minLot.coerceAtLeast(0.01),
                isUnderMinLot = false,
                stopDistance = stopDist.takeIf { it.isFinite() } ?: 0.0,
                actualRiskAtMinLotUsd = 0.0,
                theoreticalRiskAccountCcy = riskAmountUsd.coerceAtLeast(0.0),
                postRoundingRiskAccountCcy = 0.0,
                tickValueUsed = spec.tickValue,
                conversionRateUsed = spec.conversionRateToAccount,
                accountCurrency = spec.accountCurrency,
                profitCurrency = spec.profitCurrency,
                hasValidSpec = false
            )
        }

        val effectiveTickValue = if (spec.tickValue.isFinite() && spec.tickValue > 0.0) {
            spec.tickValue
        } else {
            spec.contractSize * spec.tickSize
        }
        val ticksAtStop = stopDist / spec.tickSize
        val riskPerLotAccountCcy = (ticksAtStop * effectiveTickValue * spec.conversionRateToAccount)
            .coerceAtLeast(1e-9)

        val safeTargetRisk = riskAmountUsd.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val rawLots = (safeTargetRisk / riskPerLotAccountCcy).coerceAtLeast(0.0)
        val isUnderMin = rawLots < spec.minLot
        val maxBound = spec.maxLot.coerceAtLeast(spec.minLot)
        val isOverMax = rawLots > maxBound

        val clampedBase = rawLots.coerceIn(spec.minLot, maxBound)
        val steps = round(clampedBase / spec.lotStep)
        val clamped = (steps * spec.lotStep).coerceIn(spec.minLot, maxBound)

        val actualRiskMin = spec.minLot * riskPerLotAccountCcy
        val postRoundingRisk = clamped * riskPerLotAccountCcy

        return MtLotCalculation(
            exactLots = rawLots,
            clampedLots = clamped,
            isUnderMinLot = isUnderMin,
            stopDistance = stopDist,
            actualRiskAtMinLotUsd = actualRiskMin,
            isOverMaxLot = isOverMax,
            theoreticalRiskAccountCcy = safeTargetRisk,
            postRoundingRiskAccountCcy = postRoundingRisk,
            ticksAtStop = ticksAtStop,
            tickValueUsed = effectiveTickValue,
            conversionRateUsed = spec.conversionRateToAccount,
            accountCurrency = spec.accountCurrency,
            profitCurrency = spec.profitCurrency,
            hasValidSpec = true
        )
    }

    fun htfFor(timeframe: String): String = when (timeframe.lowercase()) {
        "1m", "3m" -> "15m"
        "5m" -> "1h"
        "15m", "1h" -> "4h"
        "4h", "1d" -> "1d"
        else -> "4h"
    }

    fun timeframeStepMs(timeframe: String): Long = CandleValidator.timeframeStepMs(timeframe)

    fun dropUnclosedTrailingCandle(
        candles: List<Candle>,
        timeframe: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<Candle> {
        if (candles.isEmpty()) return emptyList()
        val sorted = candles
            .filter {
                it.timestamp > 0L &&
                    it.open.isFinite() && it.high.isFinite() && it.low.isFinite() && it.close.isFinite() &&
                    it.open > 0.0 && it.high > 0.0 && it.low > 0.0 && it.close > 0.0
            }
            .sortedBy { it.timestamp }
            .distinctBy { it.timestamp }
        if (sorted.isEmpty()) return emptyList()
        val stepMs = timeframeStepMs(timeframe)
        val last = sorted.last()
        return if (nowMs < last.timestamp + stepMs) {
            sorted.dropLast(1)
        } else {
            sorted
        }
    }

    // -----------------------------------------------------------------
    // 1. STRICT INDICATORS (DOUBLE PRECISION + HONEST WARMUP VALIDITY)
    // -----------------------------------------------------------------

    /**
     * Strict EMA series: returns Double.NaN for bars before `period - 1` so UI/signals never
     * misrepresent an EMA-200 calculated on only 50 candles as a genuine 200-period EMA.
     */
    fun emaSeriesStrict(values: List<Double>, period: Int): List<Double> {
        val n = values.size
        if (n == 0) return emptyList()
        if (period <= 1) return values.toList()
        val out = MutableList(n) { Double.NaN }
        if (n < period) return out

        val k = 2.0 / (period + 1.0)
        var ema = values.subList(0, period).average()
        out[period - 1] = ema
        for (i in period until n) {
            ema = (values[i] - ema) * k + ema
            out[i] = ema
        }
        return out
    }

    /**
     * Legacy non-NaN EMA helper retained for existing signature callers; prefer `emaSeriesStrict`.
     */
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

    /**
     * Computes prior-N baseline volume ratio strictly EXCLUDING current candle `i`
     * so an extreme current volume bar does not dilute its own average.
     */
    fun volumeRatioSeries(candles: List<Candle>, period: Int = 20): List<Double> {
        val n = candles.size
        if (n == 0) return emptyList()
        val out = MutableList(n) { 1.0 }
        for (i in 0 until n) {
            if (i == 0 || !candles[i].volume.isFinite() || candles[i].volume <= 0.0) {
                out[i] = 1.0
                continue
            }
            val start = max(0, i - period)
            val priorValid = candles.subList(start, i)
                .map { it.volume }
                .filter { it.isFinite() && it > 0.0 }
            if (priorValid.isEmpty()) {
                out[i] = 1.0
            } else {
                val avg = priorValid.average().coerceAtLeast(1e-9)
                out[i] = candles[i].volume / avg
            }
        }
        return out
    }

    fun classifyVolumeDataQuality(
        candles: List<Candle>,
        isSpotFx: Boolean = false
    ): Pair<VolumeType, VolumeDataQuality> {
        if (candles.isEmpty()) return VolumeType.UNAVAILABLE to VolumeDataQuality.MISSING_OR_ZERO
        val nonZeroCount = candles.count { it.volume.isFinite() && it.volume > 0.0 }
        val ratio = nonZeroCount.toDouble() / candles.size.toDouble()
        return when {
            ratio < 0.35 -> VolumeType.UNAVAILABLE to VolumeDataQuality.MISSING_OR_ZERO
            isSpotFx -> VolumeType.TICK_VOLUME to VolumeDataQuality.TICK_ONLY
            else -> VolumeType.REAL_EXCHANGE to VolumeDataQuality.VALID_REAL
        }
    }

    // -----------------------------------------------------------------
    // 2. SMART MONEY CONCEPTS (ZERO-LOOKAHEAD SWINGS, EVENTS & ZONES)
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
        if (!emaFast.isFinite() || !lastClose.isFinite() || lastClose <= 0.0) return "UNAVAILABLE"
        val safeAtr = atr.takeIf { it.isFinite() && it > 0.0 } ?: (lastClose * 0.002)
        if (!adx.isFinite() || adx < 17.0 || abs(lastClose - emaFast) < 0.35 * safeAtr) {
            return "NEUTRAL"
        }
        return if (emaSlow.isFinite()) {
            when {
                lastClose > emaFast && emaFast >= emaSlow -> "BULLISH"
                lastClose < emaFast && emaFast <= emaSlow -> "BEARISH"
                lastClose > emaFast -> "BULLISH"
                lastClose < emaFast -> "BEARISH"
                else -> "NEUTRAL"
            }
        } else {
            when {
                lastClose > emaFast -> "BULLISH"
                lastClose < emaFast -> "BEARISH"
                else -> "NEUTRAL"
            }
        }
    }

    /**
     * Strict HTF evaluator: requires at least 50 closed HTF candles for valid EMA50.
     * Never falls back to shorter periods or LTF candles; returns UNAVAILABLE when < 50 bars.
     */
    fun evaluateHtfContext(htfCandles: List<Candle>, htfTimeframe: String): HtfContext {
        if (htfCandles.size < 50) {
            val last = htfCandles.lastOrNull()?.close ?: 0.0
            return HtfContext(
                timeframe = htfTimeframe,
                bias = "UNAVAILABLE",
                ema50 = Double.NaN,
                ema200 = Double.NaN,
                adx = Double.NaN,
                lastClose = last,
                atr = 0.0,
                isAvailable = false,
                isEma50Valid = false,
                isEma200Valid = false,
                barCount = htfCandles.size
            )
        }
        val closes = htfCandles.map { it.close }
        val ema50 = emaSeriesStrict(closes, 50).last()
        val has200 = closes.size >= 200
        val ema200 = if (has200) emaSeriesStrict(closes, 200).last() else Double.NaN
        val adx = wilderAdxSeries(htfCandles, 14).adx.last()
        val atr = wilderAtrSeries(htfCandles, 14).last()
        val lastClose = closes.last()
        val bias = classifyHtfBias(lastClose, ema50, ema200, adx, atr)
        return HtfContext(
            timeframe = htfTimeframe,
            bias = bias,
            ema50 = ema50,
            ema200 = ema200,
            adx = adx,
            lastClose = lastClose,
            atr = atr,
            isAvailable = true,
            isEma50Valid = ema50.isFinite(),
            isEma200Valid = has200 && ema200.isFinite(),
            barCount = htfCandles.size
        )
    }

    private fun detectBullishZones(
        candles: List<Candle>,
        index: Int,
        atr: Double
    ): Pair<SmcZoneMatch, List<SmcZoneDetail>> {
        val currentClose = candles[index].close
        val currentLow = candles[index].low
        val lookbackStart = max(2, index - 24)
        val details = mutableListOf<SmcZoneDetail>()
        var bestMatch = SmcZoneMatch(false, "")

        // Bullish FVG
        for (k in (index - 1) downTo lookbackStart) {
            val gapLow = candles[k - 2].high
            val gapHigh = candles[k].low
            if (gapHigh > gapLow) {
                var invalidated = false
                var touches = 0
                for (m in (k + 1) until index) {
                    if (candles[m].low <= gapHigh) touches++
                    if (candles[m].close < gapLow) {
                        invalidated = true
                        break
                    }
                }
                val isTouchingNow = !invalidated && currentLow <= gapHigh + 0.20 * atr && currentClose >= gapLow - 0.20 * atr
                val mid = (gapLow + gapHigh) / 2.0
                val distPct = if (currentClose > 0.0) ((currentClose - mid) / currentClose) * 100.0 else 0.0
                val d = SmcZoneDetail(
                    zoneType = "BULLISH_FVG",
                    labelFa = "شکاف ارزش صعودی (Bullish FVG)",
                    labelEn = "Bullish FVG",
                    zoneLow = gapLow,
                    zoneHigh = gapHigh,
                    createdAtIndex = k,
                    createdAtTimestamp = candles[k].timestamp,
                    touchCount = touches + (if (isTouchingNow) 1 else 0),
                    distanceToPricePct = distPct,
                    isMitigated = touches > 0 || isTouchingNow,
                    isInvalidated = invalidated
                )
                if (!invalidated && details.size < 4) details.add(d)
                if (isTouchingNow && !bestMatch.matched) {
                    bestMatch = SmcZoneMatch(
                        matched = true,
                        label = "واکنش دقیق به شکاف ارزش صعودی (Bullish FVG)",
                        zoneLow = gapLow,
                        zoneHigh = gapHigh,
                        detail = d
                    )
                }
            }
        }

        // Bullish Order Block
        for (k in (index - 2) downTo lookbackStart) {
            val c = candles[k]
            val next = candles[k + 1]
            val isBearishCandle = c.close < c.open
            val nextImpulse = (next.close - next.open) > 1.15 * atr
            if (isBearishCandle && nextImpulse) {
                val obHigh = c.high
                val obLow = c.low
                var invalidated = false
                var touches = 0
                for (m in (k + 2) until index) {
                    if (candles[m].low <= obHigh) touches++
                    if (candles[m].close < obLow) {
                        invalidated = true
                        break
                    }
                }
                val isTouchingNow = !invalidated && currentLow <= obHigh + 0.20 * atr && currentClose >= obLow - 0.20 * atr
                val mid = (obLow + obHigh) / 2.0
                val distPct = if (currentClose > 0.0) ((currentClose - mid) / currentClose) * 100.0 else 0.0
                val d = SmcZoneDetail(
                    zoneType = "BULLISH_OB",
                    labelFa = "اردر بلاک تقاضا (Bullish OB)",
                    labelEn = "Bullish Order Block",
                    zoneLow = obLow,
                    zoneHigh = obHigh,
                    createdAtIndex = k,
                    createdAtTimestamp = candles[k].timestamp,
                    touchCount = touches + (if (isTouchingNow) 1 else 0),
                    distanceToPricePct = distPct,
                    isMitigated = touches > 0 || isTouchingNow,
                    isInvalidated = invalidated
                )
                if (!invalidated && details.size < 5) details.add(d)
                if (isTouchingNow && !bestMatch.matched) {
                    bestMatch = SmcZoneMatch(
                        matched = true,
                        label = "پولبک به اردر بلاک تقاضا (Bullish Order Block)",
                        zoneLow = obLow,
                        zoneHigh = obHigh,
                        detail = d
                    )
                }
            }
        }
        return bestMatch to details
    }

    private fun detectBearishZones(
        candles: List<Candle>,
        index: Int,
        atr: Double
    ): Pair<SmcZoneMatch, List<SmcZoneDetail>> {
        val currentClose = candles[index].close
        val currentHigh = candles[index].high
        val lookbackStart = max(2, index - 24)
        val details = mutableListOf<SmcZoneDetail>()
        var bestMatch = SmcZoneMatch(false, "")

        for (k in (index - 1) downTo lookbackStart) {
            val gapHigh = candles[k - 2].low
            val gapLow = candles[k].high
            if (gapHigh > gapLow) {
                var invalidated = false
                var touches = 0
                for (m in (k + 1) until index) {
                    if (candles[m].high >= gapLow) touches++
                    if (candles[m].close > gapHigh) {
                        invalidated = true
                        break
                    }
                }
                val isTouchingNow = !invalidated && currentHigh >= gapLow - 0.20 * atr && currentClose <= gapHigh + 0.20 * atr
                val mid = (gapLow + gapHigh) / 2.0
                val distPct = if (currentClose > 0.0) ((mid - currentClose) / currentClose) * 100.0 else 0.0
                val d = SmcZoneDetail(
                    zoneType = "BEARISH_FVG",
                    labelFa = "شکاف ارزش نزولی (Bearish FVG)",
                    labelEn = "Bearish FVG",
                    zoneLow = gapLow,
                    zoneHigh = gapHigh,
                    createdAtIndex = k,
                    createdAtTimestamp = candles[k].timestamp,
                    touchCount = touches + (if (isTouchingNow) 1 else 0),
                    distanceToPricePct = distPct,
                    isMitigated = touches > 0 || isTouchingNow,
                    isInvalidated = invalidated
                )
                if (!invalidated && details.size < 4) details.add(d)
                if (isTouchingNow && !bestMatch.matched) {
                    bestMatch = SmcZoneMatch(
                        matched = true,
                        label = "برخورد دقیق به شکاف ارزش نزولی (Bearish FVG)",
                        zoneLow = gapLow,
                        zoneHigh = gapHigh,
                        detail = d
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
                var touches = 0
                for (m in (k + 2) until index) {
                    if (candles[m].high >= obLow) touches++
                    if (candles[m].close > obHigh) {
                        invalidated = true
                        break
                    }
                }
                val isTouchingNow = !invalidated && currentHigh >= obLow - 0.20 * atr && currentClose <= obHigh + 0.20 * atr
                val mid = (obLow + obHigh) / 2.0
                val distPct = if (currentClose > 0.0) ((mid - currentClose) / currentClose) * 100.0 else 0.0
                val d = SmcZoneDetail(
                    zoneType = "BEARISH_OB",
                    labelFa = "اردر بلاک عرضه (Bearish OB)",
                    labelEn = "Bearish Order Block",
                    zoneLow = obLow,
                    zoneHigh = obHigh,
                    createdAtIndex = k,
                    createdAtTimestamp = candles[k].timestamp,
                    touchCount = touches + (if (isTouchingNow) 1 else 0),
                    distanceToPricePct = distPct,
                    isMitigated = touches > 0 || isTouchingNow,
                    isInvalidated = invalidated
                )
                if (!invalidated && details.size < 5) details.add(d)
                if (isTouchingNow && !bestMatch.matched) {
                    bestMatch = SmcZoneMatch(
                        matched = true,
                        label = "پولبک به اردر بلاک عرضه (Bearish Order Block)",
                        zoneLow = obLow,
                        zoneHigh = obHigh,
                        detail = d
                    )
                }
            }
        }
        return bestMatch to details
    }

    // -----------------------------------------------------------------
    // 3. 8-STATE REGIME + 6 ORTHOGONAL GROUPS CONFLUENCE SCORING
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
        targetRrOverride: Double? = null,
        volumeQuality: VolumeDataQuality? = null
    ): BarSignalEvaluation {
        val c = candles[index]
        val close = c.close
        val curRsi = rsi[index]
        val curAtr = atr[index].coerceAtLeast(close * 0.002)
        val atrPct = if (close > 0.0) (curAtr / close) * 100.0 else 0.0
        val atrSpike = evaluateAtrSpikeRatio(atr, index)
        val curAdx = adx.adx[index]
        val curPlusDi = adx.plusDi[index]
        val curMinusDi = adx.minusDi[index]
        val curVol = volRatio[index]

        val curEma20 = ema20.getOrNull(index)?.takeIf { it.isFinite() } ?: Double.NaN
        val curEma50 = ema50.getOrNull(index)?.takeIf { it.isFinite() } ?: Double.NaN
        val curEma200 = ema200.getOrNull(index)?.takeIf { it.isFinite() } ?: Double.NaN
        val isEma20Valid = curEma20.isFinite()
        val isEma50Valid = curEma50.isFinite()
        val isEma200Valid = curEma200.isFinite()

        val resolvedVolQuality = volumeQuality ?: classifyVolumeDataQuality(candles).second
        val indicatorValidity = IndicatorValidity(
            ema20Valid = isEma20Valid,
            ema50Valid = isEma50Valid,
            ema200Valid = isEma200Valid,
            rsiValid = index >= 14,
            atrValid = index >= 14,
            adxValid = index >= 28,
            ltfBarCount = index + 1,
            htfBarCount = htfContext.barCount,
            htfAvailable = htfContext.isAvailable,
            volumeType = when (resolvedVolQuality) {
                VolumeDataQuality.VALID_REAL -> VolumeType.REAL_EXCHANGE
                VolumeDataQuality.TICK_ONLY -> VolumeType.TICK_VOLUME
                VolumeDataQuality.MISSING_OR_ZERO -> VolumeType.UNAVAILABLE
            },
            volumeDataQuality = resolvedVolQuality
        )

        val visibleSwings = allSwings.filter { it.confirmedAtIndex <= index }
        val recentHighs = visibleSwings.filter { it.isHigh }.takeLast(4)
        val recentLows = visibleSwings.filter { !it.isHigh }.takeLast(4)
        val structureEvents = mutableListOf<MarketStructureEvent>()

        val lastSwingHigh = recentHighs.lastOrNull()
        val lastSwingLow = recentLows.lastOrNull()

        var bullStructure = false
        var bearStructure = false
        var bullStructureLabel = ""
        var bearStructureLabel = ""

        // Event-based BOS / CHoCH with explicit confirmation index & expiry window (10 bars)
        if (lastSwingHigh != null) {
            val firstBreakBar = (lastSwingHigh.confirmedAtIndex..index).firstOrNull { k ->
                candles[k].close > lastSwingHigh.price
            }
            if (firstBreakBar != null) {
                val expiresAt = firstBreakBar + 10
                val invalidatedLater = ((firstBreakBar + 1)..index).any { k ->
                    lastSwingLow != null && candles[k].close < lastSwingLow.price
                }
                val isValid = index <= expiresAt && !invalidatedLater
                val evType = if (htfContext.bias == "BEARISH") StructureEventType.CHOCH else StructureEventType.BOS
                structureEvents.add(
                    MarketStructureEvent(
                        type = evType,
                        direction = "BULLISH",
                        occurredAtTimestamp = candles[firstBreakBar].timestamp,
                        occurredAtIndex = firstBreakBar,
                        confirmedAtIndex = lastSwingHigh.confirmedAtIndex,
                        levelPrice = lastSwingHigh.price,
                        expiresAtIndex = expiresAt,
                        isValid = isValid,
                        isInvalidated = invalidatedLater
                    )
                )
                if (isValid) {
                    bullStructure = true
                    bullStructureLabel = if (evType == StructureEventType.CHOCH) {
                        "تغییر ساختار صعودی (Bullish CHoCH)"
                    } else {
                        "شکست ساختار صعودی (Bullish BOS)"
                    }
                }
            }
        }

        if (lastSwingLow != null) {
            val firstBreakBar = (lastSwingLow.confirmedAtIndex..index).firstOrNull { k ->
                candles[k].close < lastSwingLow.price
            }
            if (firstBreakBar != null) {
                val expiresAt = firstBreakBar + 10
                val invalidatedLater = ((firstBreakBar + 1)..index).any { k ->
                    lastSwingHigh != null && candles[k].close > lastSwingHigh.price
                }
                val isValid = index <= expiresAt && !invalidatedLater
                val evType = if (htfContext.bias == "BULLISH") StructureEventType.CHOCH else StructureEventType.BOS
                structureEvents.add(
                    MarketStructureEvent(
                        type = evType,
                        direction = "BEARISH",
                        occurredAtTimestamp = candles[firstBreakBar].timestamp,
                        occurredAtIndex = firstBreakBar,
                        confirmedAtIndex = lastSwingLow.confirmedAtIndex,
                        levelPrice = lastSwingLow.price,
                        expiresAtIndex = expiresAt,
                        isValid = isValid,
                        isInvalidated = invalidatedLater
                    )
                )
                if (isValid) {
                    bearStructure = true
                    bearStructureLabel = if (evType == StructureEventType.CHOCH) {
                        "تغییر ساختار نزولی (Bearish CHoCH)"
                    } else {
                        "شکست ساختار نزولی (Bearish BOS)"
                    }
                }
            }
        }

        // Liquidity Sweeps + Reclaim within 4-bar expiry
        val bullSweepBar = lastSwingLow?.let { swLow ->
            (max(index - 4, swLow.confirmedAtIndex)..index).lastOrNull { k ->
                candles[k].low < swLow.price && candles[k].close > swLow.price
            }
        }
        val bearSweepBar = lastSwingHigh?.let { swHigh ->
            (max(index - 4, swHigh.confirmedAtIndex)..index).lastOrNull { k ->
                candles[k].high > swHigh.price && candles[k].close < swHigh.price
            }
        }
        val bullSweep = bullSweepBar != null
        val bearSweep = bearSweepBar != null
        if (bullSweepBar != null && lastSwingLow != null) {
            structureEvents.add(
                MarketStructureEvent(
                    type = StructureEventType.LIQUIDITY_SWEEP,
                    direction = "BULLISH",
                    occurredAtTimestamp = candles[bullSweepBar].timestamp,
                    occurredAtIndex = bullSweepBar,
                    confirmedAtIndex = bullSweepBar,
                    levelPrice = lastSwingLow.price,
                    expiresAtIndex = bullSweepBar + 4,
                    isValid = true
                )
            )
        }
        if (bearSweepBar != null && lastSwingHigh != null) {
            structureEvents.add(
                MarketStructureEvent(
                    type = StructureEventType.LIQUIDITY_SWEEP,
                    direction = "BEARISH",
                    occurredAtTimestamp = candles[bearSweepBar].timestamp,
                    occurredAtIndex = bearSweepBar,
                    confirmedAtIndex = bearSweepBar,
                    levelPrice = lastSwingHigh.price,
                    expiresAtIndex = bearSweepBar + 4,
                    isValid = true
                )
            )
        }

        // Equal Highs / Equal Lows detection (within 0.25 * ATR)
        val hasEqh = recentHighs.size >= 2 &&
            abs(recentHighs[recentHighs.size - 1].price - recentHighs[recentHighs.size - 2].price) <= 0.25 * curAtr
        val hasEql = recentLows.size >= 2 &&
            abs(recentLows[recentLows.size - 1].price - recentLows[recentLows.size - 2].price) <= 0.25 * curAtr
        if (hasEqh) {
            val h = recentHighs.last()
            structureEvents.add(
                MarketStructureEvent(
                    type = StructureEventType.EQUAL_HIGHS,
                    direction = "BEARISH",
                    occurredAtTimestamp = candles[h.index].timestamp,
                    occurredAtIndex = h.index,
                    confirmedAtIndex = h.confirmedAtIndex,
                    levelPrice = h.price,
                    expiresAtIndex = h.confirmedAtIndex + 20,
                    isValid = index <= h.confirmedAtIndex + 20
                )
            )
        }
        if (hasEql) {
            val l = recentLows.last()
            structureEvents.add(
                MarketStructureEvent(
                    type = StructureEventType.EQUAL_LOWS,
                    direction = "BULLISH",
                    occurredAtTimestamp = candles[l.index].timestamp,
                    occurredAtIndex = l.index,
                    confirmedAtIndex = l.confirmedAtIndex,
                    levelPrice = l.price,
                    expiresAtIndex = l.confirmedAtIndex + 20,
                    isValid = index <= l.confirmedAtIndex + 20
                )
            )
        }

        // Zero-lookahead pivot RSI divergence
        var bullDiv = false
        var bullDivLabel = ""
        if (recentLows.size >= 2) {
            val p1 = recentLows[recentLows.size - 2]
            val p2 = recentLows[recentLows.size - 1]
            if (index - p2.confirmedAtIndex <= 25 && p2.price < p1.price && rsi[p2.index] > rsi[p1.index] + 2.0 && rsi[p2.index] <= 40.0) {
                bullDiv = true
                bullDivLabel = "واگرایی مثبت RSI بین دو کف (${String.format(Locale.US, "%.1f", rsi[p1.index])} → ${String.format(Locale.US, "%.1f", rsi[p2.index])})"
            }
        }
        var bearDiv = false
        var bearDivLabel = ""
        if (recentHighs.size >= 2) {
            val p1 = recentHighs[recentHighs.size - 2]
            val p2 = recentHighs[recentHighs.size - 1]
            if (index - p2.confirmedAtIndex <= 25 && p2.price > p1.price && rsi[p2.index] < rsi[p1.index] - 2.0 && rsi[p2.index] >= 60.0) {
                bearDiv = true
                bearDivLabel = "واگرایی منفی RSI بین دو سقف (${String.format(Locale.US, "%.1f", rsi[p1.index])} → ${String.format(Locale.US, "%.1f", rsi[p2.index])})"
            }
        }

        val (bullZoneMatch, bullZoneDetails) = detectBullishZones(candles, index, curAtr)
        val (bearZoneMatch, bearZoneDetails) = detectBearishZones(candles, index, curAtr)
        val allZoneDetails = (bullZoneDetails + bearZoneDetails).take(6)

        // 8-state Market Regime Classification
        val ltfBullEma = isEma20Valid && isEma50Valid && curEma20 >= curEma50 && close >= curEma50
        val ltfGoldenEma = isEma50Valid && isEma200Valid && curEma50 >= curEma200
        val ltfBearEma = isEma20Valid && isEma50Valid && curEma20 <= curEma50 && close <= curEma50
        val ltfDeathEma = isEma50Valid && isEma200Valid && curEma50 <= curEma200
        val htfBull = htfContext.isAvailable && htfContext.bias == "BULLISH"
        val htfBear = htfContext.isAvailable && htfContext.bias == "BEARISH"

        val regime = when {
            index + 1 < 40 || !isEma20Valid -> MarketRegime.UNCLEAR_INSUFFICIENT_DATA
            atrSpike >= 2.8 && curAdx < 22.0 -> MarketRegime.HIGH_VOLATILITY
            atrPct < 0.04 && curAdx < 14.0 -> MarketRegime.LOW_VOLATILITY
            htfBull && curAdx >= 25.0 && curPlusDi >= curMinusDi && ltfBullEma -> MarketRegime.STRONG_BULLISH_TREND
            htfBear && curAdx >= 25.0 && curMinusDi >= curPlusDi && ltfBearEma -> MarketRegime.STRONG_BEARISH_TREND
            (htfBull && curAdx >= 18.5 && curPlusDi >= curMinusDi) ||
                (isEma50Valid && curAdx >= 23.0 && curEma20 > curEma50 && close > curEma50 && !htfBear) -> MarketRegime.WEAK_BULLISH_TREND
            (htfBear && curAdx >= 18.5 && curMinusDi >= curPlusDi) ||
                (isEma50Valid && curAdx >= 23.0 && curEma20 < curEma50 && close < curEma50 && !htfBull) -> MarketRegime.WEAK_BEARISH_TREND
            else -> MarketRegime.RANGE
        }

        // Configurable 6-group normalized weights
        val w = params.groupWeights
        val wTotal = w.totalWeight.toDouble()
        fun scaledPts(rawRatio: Double, groupMax: Int): Int =
            round(rawRatio.coerceIn(0.0, 1.0) * (groupMax.toDouble() / wTotal) * 100.0).toInt()

        var longConds = mutableListOf<String>()
        var shortConds = mutableListOf<String>()
        var longBreakdown = ConfluenceGroupBreakdown()
        var shortBreakdown = ConfluenceGroupBreakdown()
        var longScore = 0
        var shortScore = 0
        val selectedPlaybook: PlaybookType

        if (regime == MarketRegime.HIGH_VOLATILITY || regime == MarketRegime.LOW_VOLATILITY || regime == MarketRegime.UNCLEAR_INSUFFICIENT_DATA) {
            selectedPlaybook = PlaybookType.NO_TRADE
        } else if (regime.isTrending) {
            selectedPlaybook = PlaybookType.TREND_PULLBACK
            val bullPullback = isEma20Valid && (c.low <= curEma20 + 0.45 * curAtr || abs(close - curEma20) <= 0.75 * curAtr)
            val bearPullback = isEma20Valid && (c.high >= curEma20 - 0.45 * curAtr || abs(close - curEma20) <= 0.75 * curAtr)

            if (regime.isBullishTrend) {
                var structPts = 0
                var liqPts = 0
                var trendPts = 0
                var momPts = 0
                var entryPts = 0
                var condPts = 0

                if (params.enableChoch && bullStructure) {
                    structPts = scaledPts(1.0, w.marketStructure)
                    longConds.add(bullStructureLabel)
                } else if (htfBull && ltfBullEma && curAdx >= 24.0 && close > curEma20) {
                    structPts = scaledPts(0.50, w.marketStructure)
                    longConds.add("ساختار روند صعودی هم‌سو (Directional Continuation)")
                }
                if (params.enableOrderBlock && bullZoneMatch.matched) {
                    liqPts = scaledPts(if (bullSweep) 1.0 else 0.85, w.liquidity)
                    longConds.add(bullZoneMatch.label)
                } else if (bullSweep) {
                    liqPts = scaledPts(0.75, w.liquidity)
                    longConds.add("جمع‌آوری نقدینگی کف (Bullish Sweep)")
                }

                val trendRatio = when {
                    htfBull && params.enableEmaCross && ltfBullEma -> if (ltfGoldenEma) 1.0 else 0.88
                    htfBull -> 0.72
                    params.enableEmaCross && ltfBullEma -> 0.65
                    else -> 0.0
                }
                trendPts = scaledPts(trendRatio, w.trend)
                if (htfBull) longConds.add("هم‌جهتی روند تایم‌فریم بالا (${htfContext.timeframe.uppercase()} Bullish)")
                if (params.enableEmaCross && ltfBullEma) {
                    longConds.add(
                        if (ltfGoldenEma) "آرایش صعودی کامل EMA 20/50/200"
                        else if (isEma50Valid) "آرایش صعودی EMA 20/50"
                        else "روند صعودی کوتاه‌مدت"
                    )
                }

                val momRatio = when {
                    params.enableRsiDiv && bullDiv -> 1.0
                    curRsi in 32.0..54.0 -> 0.85
                    curRsi in 54.0..74.0 -> 0.65
                    else -> 0.25
                }
                momPts = scaledPts(momRatio, w.momentum)
                if (curRsi in 32.0..54.0) longConds.add("مومنتوم پولبک بهینه خرید (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                else if (curRsi in 54.0..74.0) longConds.add("مومنتوم صعودی هم‌سو (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                if (params.enableRsiDiv && bullDiv) longConds.add(bullDivLabel)

                val entryRatio = when {
                    bullZoneMatch.matched && bullPullback -> 1.0
                    bullPullback || (c.close > c.open) -> 0.72
                    else -> 0.30
                }
                entryPts = scaledPts(entryRatio, w.entryQuality)
                if (bullPullback) longConds.add("پولبک به میانگین متحرک EMA20")

                // Real volume filter ONLY scores when VolumeDataQuality == VALID_REAL (zero fake volume score on Spot FX!)
                val volConfirmed = resolvedVolQuality == VolumeDataQuality.VALID_REAL &&
                    params.enableVolumeFilter && curVol >= 1.15
                val condRatio = when {
                    curAdx >= 23.0 && volConfirmed -> 1.0
                    curAdx >= 18.5 && c.close > c.open -> 0.75
                    curAdx >= 18.5 -> 0.55
                    else -> 0.25
                }
                condPts = scaledPts(condRatio, w.marketConditions)
                if (volConfirmed) longConds.add("جهش حجم واقعی (${String.format(Locale.US, "%.2fx", curVol)})")
                if (curAdx >= 20.0) longConds.add("قدرت روند مناسب ADX=${String.format(Locale.US, "%.1f", curAdx)}")

                longBreakdown = ConfluenceGroupBreakdown(structPts, liqPts, trendPts, momPts, entryPts, condPts)
                longScore = structPts + liqPts + trendPts + momPts + entryPts + condPts
            } else {
                var structPts = 0
                var liqPts = 0
                var trendPts = 0
                var momPts = 0
                var entryPts = 0
                var condPts = 0

                if (params.enableChoch && bearStructure) {
                    structPts = scaledPts(1.0, w.marketStructure)
                    shortConds.add(bearStructureLabel)
                } else if (htfBear && ltfBearEma && curAdx >= 24.0 && close < curEma20) {
                    structPts = scaledPts(0.50, w.marketStructure)
                    shortConds.add("ساختار روند نزولی هم‌سو (Directional LH/LL)")
                }
                if (params.enableOrderBlock && bearZoneMatch.matched) {
                    liqPts = scaledPts(if (bearSweep) 1.0 else 0.85, w.liquidity)
                    shortConds.add(bearZoneMatch.label)
                } else if (bearSweep) {
                    liqPts = scaledPts(0.75, w.liquidity)
                    shortConds.add("جمع‌آوری نقدینگی سقف (Bearish Sweep)")
                }

                val trendRatio = when {
                    htfBear && params.enableEmaCross && ltfBearEma -> if (ltfDeathEma) 1.0 else 0.88
                    htfBear -> 0.72
                    params.enableEmaCross && ltfBearEma -> 0.65
                    else -> 0.0
                }
                trendPts = scaledPts(trendRatio, w.trend)
                if (htfBear) shortConds.add("هم‌جهتی روند تایم‌فریم بالا (${htfContext.timeframe.uppercase()} Bearish)")
                if (params.enableEmaCross && ltfBearEma) {
                    shortConds.add(
                        if (ltfDeathEma) "آرایش نزولی کامل EMA 20/50/200"
                        else if (isEma50Valid) "آرایش نزولی EMA 20/50"
                        else "روند نزولی کوتاه‌مدت"
                    )
                }

                val momRatio = when {
                    params.enableRsiDiv && bearDiv -> 1.0
                    curRsi in 46.0..68.0 -> 0.85
                    curRsi in 26.0..46.0 -> 0.65
                    else -> 0.25
                }
                momPts = scaledPts(momRatio, w.momentum)
                if (curRsi in 46.0..68.0) shortConds.add("مومنتوم پولبک بهینه فروش (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                else if (curRsi in 26.0..46.0) shortConds.add("مومنتوم نزولی هم‌سو (RSI=${String.format(Locale.US, "%.1f", curRsi)})")
                if (params.enableRsiDiv && bearDiv) shortConds.add(bearDivLabel)

                val entryRatio = when {
                    bearZoneMatch.matched && bearPullback -> 1.0
                    bearPullback || (c.close < c.open) -> 0.72
                    else -> 0.30
                }
                entryPts = scaledPts(entryRatio, w.entryQuality)
                if (bearPullback) shortConds.add("پولبک به میانگین متحرک EMA20")

                val volConfirmed = resolvedVolQuality == VolumeDataQuality.VALID_REAL &&
                    params.enableVolumeFilter && curVol >= 1.15
                val condRatio = when {
                    curAdx >= 23.0 && volConfirmed -> 1.0
                    curAdx >= 18.5 && c.close < c.open -> 0.75
                    curAdx >= 18.5 -> 0.55
                    else -> 0.25
                }
                condPts = scaledPts(condRatio, w.marketConditions)
                if (volConfirmed) shortConds.add("جهش حجم واقعی (${String.format(Locale.US, "%.2fx", curVol)})")
                if (curAdx >= 20.0) shortConds.add("قدرت روند مناسب ADX=${String.format(Locale.US, "%.1f", curAdx)}")

                shortBreakdown = ConfluenceGroupBreakdown(structPts, liqPts, trendPts, momPts, entryPts, condPts)
                shortScore = structPts + liqPts + trendPts + momPts + entryPts + condPts
            }
        } else {
            // PLAYBOOK B: RANGE MEAN-REVERSION LIQUIDITY SWEEP (strictly no trend-continuation in RANGE)
            selectedPlaybook = PlaybookType.RANGE_REVERSAL
            val volConfirmed = resolvedVolQuality == VolumeDataQuality.VALID_REAL &&
                params.enableVolumeFilter && curVol >= 1.15

            // Long inside range
            val lStruct = if (params.enableChoch && bullStructure) scaledPts(1.0, w.marketStructure) else 0
            val lLiq = when {
                bullSweep && hasEql -> scaledPts(1.0, w.liquidity)
                bullSweep || (params.enableOrderBlock && bullZoneMatch.matched) -> scaledPts(0.85, w.liquidity)
                hasEql -> scaledPts(0.45, w.liquidity)
                else -> 0
            }
            val lTrend = if (htfBull) scaledPts(0.65, w.trend) else 0
            val lMom = if (params.enableRsiDiv && bullDiv) scaledPts(1.0, w.momentum) else if (curRsi <= 34.0) scaledPts(0.55, w.momentum) else 0
            val lEntry = if (bullZoneMatch.matched) scaledPts(0.90, w.entryQuality) else if (c.close > c.open) scaledPts(0.45, w.entryQuality) else 0
            val lCond = if (volConfirmed) scaledPts(0.90, w.marketConditions) else scaledPts(0.40, w.marketConditions)

            if (bullSweep) longConds.add("جمع‌آوری نقدینگی کف و بازگشت (Bullish Sweep)")
            if (hasEql) longConds.add("کف‌های هم‌تراز نقدینگی (EQL)")
            if (params.enableRsiDiv && bullDiv) longConds.add(bullDivLabel)
            if (params.enableChoch && bullStructure) longConds.add(bullStructureLabel)
            if (params.enableOrderBlock && bullZoneMatch.matched) longConds.add(bullZoneMatch.label)
            if (volConfirmed) longConds.add("افزایش حجم برگشتی (${String.format(Locale.US, "%.2fx", curVol)})")
            longBreakdown = ConfluenceGroupBreakdown(lStruct, lLiq, lTrend, lMom, lEntry, lCond)
            longScore = lStruct + lLiq + lTrend + lMom + lEntry + lCond

            // Short inside range
            val sStruct = if (params.enableChoch && bearStructure) scaledPts(1.0, w.marketStructure) else 0
            val sLiq = when {
                bearSweep && hasEqh -> scaledPts(1.0, w.liquidity)
                bearSweep || (params.enableOrderBlock && bearZoneMatch.matched) -> scaledPts(0.85, w.liquidity)
                hasEqh -> scaledPts(0.45, w.liquidity)
                else -> 0
            }
            val sTrend = if (htfBear) scaledPts(0.65, w.trend) else 0
            val sMom = if (params.enableRsiDiv && bearDiv) scaledPts(1.0, w.momentum) else if (curRsi >= 66.0) scaledPts(0.55, w.momentum) else 0
            val sEntry = if (bearZoneMatch.matched) scaledPts(0.90, w.entryQuality) else if (c.close < c.open) scaledPts(0.45, w.entryQuality) else 0
            val sCond = if (volConfirmed) scaledPts(0.90, w.marketConditions) else scaledPts(0.40, w.marketConditions)

            if (bearSweep) shortConds.add("جمع‌آوری نقدینگی سقف و بازگشت (Bearish Sweep)")
            if (hasEqh) shortConds.add("سقف‌های هم‌تراز نقدینگی (EQH)")
            if (params.enableRsiDiv && bearDiv) shortConds.add(bearDivLabel)
            if (params.enableChoch && bearStructure) shortConds.add(bearStructureLabel)
            if (params.enableOrderBlock && bearZoneMatch.matched) shortConds.add(bearZoneMatch.label)
            if (volConfirmed) shortConds.add("افزایش حجم برگشتی (${String.format(Locale.US, "%.2fx", curVol)})")
            shortBreakdown = ConfluenceGroupBreakdown(sStruct, sLiq, sTrend, sMom, sEntry, sCond)
            shortScore = sStruct + sLiq + sTrend + sMom + sEntry + sCond
        }

        longScore = longScore.coerceIn(0, 100)
        shortScore = shortScore.coerceIn(0, 100)

        val dominantScore = max(longScore, shortScore)
        val isTie = abs(longScore - shortScore) < 6 && dominantScore < 65
        val blockedRegime = regime == MarketRegime.HIGH_VOLATILITY ||
            regime == MarketRegime.LOW_VOLATILITY ||
            regime == MarketRegime.UNCLEAR_INSUFFICIENT_DATA
        val hasValidSignal = !blockedRegime && dominantScore >= 40 && !isTie

        val chooseLong = longScore >= shortScore
        val finalDirection = if (!hasValidSignal) "NO_TRADE" else if (chooseLong) "LONG" else "SHORT"
        val finalPlaybook = if (!hasValidSignal) PlaybookType.NO_TRADE else selectedPlaybook

        val finalSignalStatus = when {
            regime == MarketRegime.UNCLEAR_INSUFFICIENT_DATA -> SignalStatus.INSUFFICIENT_DATA
            hasValidSignal -> SignalStatus.VALID_SIGNAL
            !blockedRegime && dominantScore in 28..39 -> SignalStatus.WAITING_FOR_CONFIRMATION
            else -> SignalStatus.NO_TRADE
        }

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
                when (regime) {
                    MarketRegime.HIGH_VOLATILITY -> "نوسان غیرعادی (${String.format(Locale.US, "%.1fx ATR", atrSpike)}) — ورود جدید متوقف است"
                    MarketRegime.LOW_VOLATILITY -> "فشردگی و کم‌نوسانی بازار — منتظر شکست و مومنتوم واضح بمانید"
                    MarketRegime.UNCLEAR_INSUFFICIENT_DATA -> "تعداد کندل‌ها برای محاسبه معتبر کافی نیست"
                    else -> "عدم همگرایی کافی در وضعیت فعلی (${regime.labelFa}) — انتظار برای تایید ساختار"
                }
            )
        }

        val finalDivLabel = when (finalDirection) {
            "LONG" -> if (bullDiv) bullDivLabel else "RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
            "SHORT" -> if (bearDiv) bearDivLabel else "RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
            else -> "خنثی • RSI(14)=${String.format(Locale.US, "%.1f", curRsi)}"
        }
        val finalStructLabel = when (finalDirection) {
            "LONG" -> if (bullStructure) bullStructureLabel else "رژیم: ${regime.labelFa} • HTF: ${htfContext.bias}"
            "SHORT" -> if (bearStructure) bearStructureLabel else "رژیم: ${regime.labelFa} • HTF: ${htfContext.bias}"
            else -> "${finalSignalStatus.labelEn} • ${regime.labelFa} • ADX=${String.format(Locale.US, "%.1f", curAdx)}"
        }

        val invalidReason = when {
            finalDirection == "SHORT" -> "بسته شدن کندل بالای $invalidation"
            finalDirection == "LONG" -> "بسته شدن کندل زیر $invalidation"
            else -> ""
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
            hasVolumeSpike = resolvedVolQuality == VolumeDataQuality.VALID_REAL && curVol >= 1.15,
            stopLossPrice = slPrice,
            tp1Price = tp1,
            tp2Price = tp2,
            tp3Price = tp3,
            riskRewardRatio = tp2Mult,
            suggestedOrderType = suggestedOrderType,
            suggestedEntryPrice = suggestedEntry,
            invalidationPrice = invalidation,
            expiryBars = expiryBars,
            passedConditions = condList,
            signalStatus = finalSignalStatus,
            groupBreakdown = if (chooseLong) longBreakdown else shortBreakdown,
            structureEvents = structureEvents.takeLast(8),
            smcZones = allZoneDetails,
            indicatorValidity = indicatorValidity,
            invalidationReason = invalidReason
        )
    }

    // -----------------------------------------------------------------
    // 4. INSTITUTIONAL ZERO-LOOKAHEAD BACKTESTER
    //    (NEXT-BAR MARKET & LIMIT EXPIRY, 1-TIER/BAR, IS/OOS PURGE, WALK-FORWARD)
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
        roundTripCostBps: Double = 28.0,
        costModelOverride: ExecutionCostModel? = null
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
        val hasRealHtf = sortedHtf.size >= 50
        val htfStepMs = timeframeStepMs(htfTf)
        val ltfStepMs = timeframeStepMs(timeframe)

        val htfCloses = if (hasRealHtf) sortedHtf.map { it.close } else emptyList()
        val htfEma50 = if (hasRealHtf) emaSeriesStrict(htfCloses, 50) else emptyList()
        val htfHas200 = htfCloses.size >= 200
        val htfEma200 = if (htfHas200) emaSeriesStrict(htfCloses, 200) else emptyList()
        val htfAdx = if (hasRealHtf) wilderAdxSeries(sortedHtf, 14).adx else emptyList()
        val htfAtr = if (hasRealHtf) wilderAtrSeries(sortedHtf, 14) else emptyList()

        val closes = sortedLtf.map { it.close }
        val ema20 = emaSeriesStrict(closes, 20)
        val ema50 = emaSeriesStrict(closes, 50)
        val ema200 = emaSeriesStrict(closes, 200)
        val rsi = wilderRsiSeries(closes, 14)
        val atr = wilderAtrSeries(sortedLtf, 14)
        val adx = wilderAdxSeries(sortedLtf, 14)
        val volRatio = volumeRatioSeries(sortedLtf, 20)
        val spec = instrumentSpecFor(symbol, baseParams.goldContractSpecOverride)
        val volQuality = classifyVolumeDataQuality(
            sortedLtf,
            isSpotFx = spec.category == AssetCategory.FOREX_GOLD
        ).second
        val allSwings = findConfirmedSwings(sortedLtf, leftBars = 3, rightBars = 3)

        val safeInitialEquity = initialEquity.takeIf { it.isFinite() && it > 0.0 } ?: 10_000.0
        val safeRiskPct = riskPerTradePercent.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val safeCostBps = roundTripCostBps.takeIf { it.isFinite() && it >= 0.0 } ?: spec.defaultCostBps
        val safeTargetRr = targetRr.takeIf { it.isFinite() && it > 0.1 } ?: 2.0

        val costModel = costModelOverride ?: ExecutionCostModel(
            spreadPriceUnits = if (spec.category == AssetCategory.FOREX_GOLD) 0.25 else 0.0,
            commissionUsdPerLotRoundTrip = if (spec.category == AssetCategory.FOREX_GOLD) 7.0 else 0.0,
            slippageBps = (safeCostBps / 2.0).coerceAtLeast(1.0),
            swapLongUsdPerLotNight = if (spec.category == AssetCategory.FOREX_GOLD) -4.2 else 0.0,
            swapShortUsdPerLotNight = if (spec.category == AssetCategory.FOREX_GOLD) 1.0 else 0.0,
            executionDelayBars = 0
        )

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
        var expiredLimitOrders = 0
        var canceledInvalidOrders = 0

        val startSimIdx = 50
        val lastSimIndex = sortedLtf.size - 8
        if (lastSimIndex <= startSimIdx) return null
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
            if (hasRealHtf) {
                while (htfPtr + 1 < sortedHtf.size && (sortedHtf[htfPtr + 1].timestamp + htfStepMs) <= ltfCloseTs) {
                    htfPtr++
                }
            }
            if (i < nextAllowedEntryIndex) {
                i++
                continue
            }

            val pointHtfCtx = if (hasRealHtf && htfPtr in htfEma50.indices && htfEma50[htfPtr].isFinite()) {
                val hClose = htfCloses[htfPtr]
                val hFast = htfEma50[htfPtr]
                val hSlow = if (htfHas200) htfEma200[htfPtr] else Double.NaN
                val hAdxVal = htfAdx[htfPtr]
                val hAtrVal = htfAtr[htfPtr]
                val hBias = classifyHtfBias(hClose, hFast, hSlow, hAdxVal, hAtrVal)
                HtfContext(
                    timeframe = htfTf,
                    bias = hBias,
                    ema50 = hFast,
                    ema200 = hSlow,
                    adx = hAdxVal,
                    lastClose = hClose,
                    atr = hAtrVal,
                    isAvailable = true,
                    isEma50Valid = true,
                    isEma200Valid = hSlow.isFinite(),
                    barCount = htfPtr + 1
                )
            } else {
                HtfContext(
                    timeframe = htfTf,
                    bias = "UNAVAILABLE",
                    ema50 = Double.NaN,
                    ema200 = Double.NaN,
                    adx = Double.NaN,
                    lastClose = sortedLtf[i].close,
                    atr = 0.0,
                    isAvailable = false,
                    isEma50Valid = false,
                    isEma200Valid = false,
                    barCount = sortedHtf.size
                )
            }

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
                targetRrOverride = safeTargetRr,
                volumeQuality = volQuality
            )

            if (eval.direction == "NO_TRADE" || eval.signalStatus != SignalStatus.VALID_SIGNAL) {
                i++
                continue
            }
            val dirAllowed = directionFilter == "ALL" || eval.direction.equals(directionFilter, ignoreCase = true)
            if (!dirAllowed || eval.score < minScoreThreshold) {
                i++
                continue
            }

            val isLong = eval.direction == "LONG"
            val isLimitOrder = eval.suggestedOrderType.contains("LIMIT", ignoreCase = true)
            val phaseCeiling = if (i < oosStartIndex) oosStartIndex - 1 else sortedLtf.size - 1

            // Realistic Order Entry: MARKET fills on next bar open (plus execution delay); LIMIT waits for zone fill
            var actualEntryIdx = -1
            var rawEntryPrice = 0.0

            if (!isLimitOrder) {
                val targetBar = i + 1 + costModel.executionDelayBars.coerceIn(0, 3)
                if (targetBar <= phaseCeiling) {
                    actualEntryIdx = targetBar
                    rawEntryPrice = sortedLtf[targetBar].open
                }
            } else {
                val limitPrice = eval.suggestedEntryPrice
                val expiryLimit = min(phaseCeiling, i + eval.expiryBars.coerceAtLeast(1))
                var canceled = false
                for (wBar in (i + 1 + costModel.executionDelayBars.coerceIn(0, 2))..expiryLimit) {
                    val b = sortedLtf[wBar]
                    // If price breaks invalidation before filling the limit, cancel cleanly
                    val invalidated = if (isLong) b.low <= eval.invalidationPrice else b.high >= eval.invalidationPrice
                    if (invalidated) {
                        canceledInvalidOrders++
                        canceled = true
                        break
                    }
                    val touchedLimit = if (isLong) b.low <= limitPrice else b.high >= limitPrice
                    if (touchedLimit) {
                        actualEntryIdx = wBar
                        rawEntryPrice = if (isLong) min(limitPrice, b.open.takeIf { it <= limitPrice } ?: limitPrice)
                        else max(limitPrice, b.open.takeIf { it >= limitPrice } ?: limitPrice)
                        break
                    }
                }
                if (!canceled && actualEntryIdx == -1) {
                    expiredLimitOrders++
                }
            }

            if (actualEntryIdx == -1 || actualEntryIdx >= phaseCeiling) {
                i++
                continue
            }

            // Apply half-spread + adverse slippage on entry
            val halfSpread = (costModel.spreadPriceUnits / 2.0).coerceAtLeast(0.0)
            val entrySlip = rawEntryPrice * (costModel.slippageBps / 10_000.0)
            val isGapBar = actualEntryIdx > 0 && abs(sortedLtf[actualEntryIdx].open - sortedLtf[actualEntryIdx - 1].close) > atr[i] * 1.8
            val gapMult = if (isGapBar) costModel.weekendGapSlippageMult else 1.0
            val entry = if (isLong) {
                rawEntryPrice + (halfSpread + entrySlip) * gapMult
            } else {
                (rawEntryPrice - (halfSpread + entrySlip) * gapMult).coerceAtLeast(1e-6)
            }

            val initialSl = eval.stopLossPrice
            // Skip invalid signal if entry bar gapped beyond stop-loss
            if ((isLong && entry <= initialSl) || (!isLong && entry >= initialSl)) {
                canceledInvalidOrders++
                i = actualEntryIdx + 1
                continue
            }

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
            val maxSimBar = min(phaseCeiling, actualEntryIdx + 45)
            var exitBar = maxSimBar
            var exitPrice = sortedLtf[exitBar].close
            var hitBoundaryExit = false

            for (j in (actualEntryIdx + 1)..maxSimBar) {
                val barHigh = sortedLtf[j].high
                val barLow = sortedLtf[j].low
                // Worst-case intra-bar rule: check stop-loss FIRST
                val hitSl = if (isLong) barLow <= currentSl else barHigh >= currentSl
                if (hitSl) {
                    val stopExitPx = if (isLong) (currentSl - entrySlip) else (currentSl + entrySlip)
                    val stopR = if (isLong) (stopExitPx - entry) / risk else (entry - stopExitPx) / risk
                    realizedR += activeWeight * stopR
                    activeWeight = 0.0
                    exitBar = j
                    exitPrice = stopExitPx
                    break
                }

                // Conservative rule: at most ONE target tier advance per closed candle (no single-bar multi-TP sweep without tick data)
                if (!tp1Hit) {
                    val hitTp1 = if (isLong) barHigh >= tp1 else barLow <= tp1
                    if (hitTp1) {
                        realizedR += 0.50 * tp1R
                        activeWeight -= 0.50
                        tp1Hit = true
                        currentSl = entry // Move SL to Breakeven after TP1
                        continue
                    }
                }
                if (tp1Hit && !tp2Hit) {
                    val hitTp2 = if (isLong) barHigh >= tp2 else barLow <= tp2
                    if (hitTp2) {
                        realizedR += 0.30 * tp2R
                        activeWeight -= 0.30
                        tp2Hit = true
                        continue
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
                if (i < oosStartIndex && exitBar == oosStartIndex - 1) {
                    hitBoundaryExit = true
                }
                val closeExit = sortedLtf[exitBar].close
                val remR = if (isLong) (closeExit - entry) / risk else (entry - closeExit) / risk
                realizedR += activeWeight * remR
                exitPrice = closeExit
            }

            // Deduct round-trip commission + exit slippage + overnight swap
            val effectiveCostBps = if (costModelOverride != null) {
                costModel.approxRoundTripBps(entry, spec.contractSize)
            } else {
                safeCostBps
            }
            val costPct = effectiveCostBps / 10_000.0
            val holdingMs = (sortedLtf[exitBar].timestamp - sortedLtf[actualEntryIdx].timestamp).coerceAtLeast(0L)
            val nights = (holdingMs / 86_400_000.0)
            val riskDollar = equity * (safeRiskPct.toDouble() / 100.0)
            val estimatedLots = (riskDollar / (risk * spec.contractSize.coerceAtLeast(1.0))).coerceAtLeast(spec.minLot)
            val swapPerNightUsd = if (isLong) costModel.swapLongUsdPerLotNight else costModel.swapShortUsdPerLotNight
            val swapUsd = abs(nights * swapPerNightUsd * estimatedLots).let { if (swapPerNightUsd < 0) it else 0.0 }
            val fundingCostUsd = if (costModel.fundingBpsPer8h > 0.0) {
                val periods8h = holdingMs / (8 * 3_600_000.0)
                estimatedLots * spec.contractSize * entry * (costModel.fundingBpsPer8h / 10_000.0) * periods8h
            } else 0.0

            val costInR = ((entry * costPct) / risk) + if (riskDollar > 0.0) ((swapUsd + fundingCostUsd) / riskDollar) else 0.0
            val netPnlR = (realizedR - costInR).let { if (it.isFinite()) it else 0.0 }

            val feeUsd = riskDollar * costInR
            val pnlUsd = (riskDollar * netPnlR).let { if (it.isFinite()) it else 0.0 }
            totalFeesPaidUsd += feeUsd
            equity = (equity + pnlUsd).let { if (it.isFinite()) it else safeInitialEquity }.coerceAtLeast(1.0)
            equityCurve.add(equity)

            if (equity > peakEquity) peakEquity = equity
            val dd = if (peakEquity > 0.0) ((peakEquity - equity) / peakEquity) * 100.0 else 0.0
            if (dd > maxDrawdownPct) maxDrawdownPct = dd

            val outcomeLabel = when {
                hitBoundaryExit -> "IS_BOUNDARY"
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

            val isOos = actualEntryIdx >= oosStartIndex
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
                    entryTimestamp = sortedLtf[actualEntryIdx].timestamp,
                    exitTimestamp = sortedLtf[exitBar].timestamp,
                    entryPrice = entry,
                    stopLoss = initialSl,
                    takeProfit = tp2,
                    exitPrice = exitPrice,
                    confluenceScore = eval.score,
                    pnlR = netPnlR,
                    pnlUsd = pnlUsd,
                    outcome = outcomeLabel,
                    durationBars = (exitBar - actualEntryIdx).coerceAtLeast(1),
                    reasons = eval.passedConditions.take(3),
                    isOutOfSample = isOos,
                    feeCostUsd = feeUsd,
                    playbook = eval.playbook.name,
                    orderType = eval.suggestedOrderType,
                    swapCostUsd = swapUsd
                )
            )

            nextAllowedEntryIndex = if (i < oosStartIndex && exitBar >= oosStartIndex - 2) {
                oosStartIndex
            } else {
                exitBar + 2
            }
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
        val oosWinRate = if (oosTrades > 0) (oosWins.toDouble() / oosTrades) * 100.0 else 0.0
        val oosExp = if (oosTrades > 0) oosNetR / oosTrades else 0.0

        // Compute 3-fold Walk-Forward consistency across ordered trades
        val walkForwardFolds = computeWalkForwardFolds(trades)

        val shortTfWarning = if (timeframe.lowercase() in setOf("1m", "3m")) {
            "تایم‌فریم $timeframe برای طلا حساسیت بسیار بالایی به اسپرد، اسلیپیج و رول‌اور دارد؛ نتایج نیازمند نمونه آماری بزرگ‌تر است."
        } else ""

        val gradeRationale = when {
            oosTrades < 5 -> "INSUFFICIENT_SAMPLE (تعداد معاملات OOS=${oosTrades} کمتر از ۵ است)"
            oosExp > 0.10 && pf >= 1.25 -> "OOS تاییدشده: Expectancy=${String.format(Locale.US, "%+.2fR", oosExp)}, PF=${String.format(Locale.US, "%.2f", pf)}"
            else -> "عملکرد OOS نیاز به بهینه‌سازی یا فیلتر سخت‌گیرانه‌تر دارد (${String.format(Locale.US, "%+.2fR", oosExp)})"
        }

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
            oosWinRatePct = oosWinRate,
            oosExpectancyR = oosExp,
            roundTripCostBps = if (costModelOverride != null) {
                costModel.approxRoundTripBps(sortedLtf.last().close, spec.contractSize)
            } else safeCostBps,
            totalFeesPaidUsd = totalFeesPaidUsd,
            executionCostModel = costModel,
            walkForwardFolds = walkForwardFolds,
            expiredLimitOrders = expiredLimitOrders,
            canceledInvalidOrders = canceledInvalidOrders,
            shortTimeframeWarning = shortTfWarning,
            gradeRationale = gradeRationale
        )
    }

    private fun computeWalkForwardFolds(chronologicalTrades: List<BacktestTradeRecord>): List<WalkForwardFoldSummary> {
        if (chronologicalTrades.size < 9) return emptyList()
        val foldSize = chronologicalTrades.size / 3
        if (foldSize < 3) return emptyList()
        return (0 until 3).map { foldIdx ->
            val from = foldIdx * foldSize
            val to = if (foldIdx == 2) chronologicalTrades.size else (foldIdx + 1) * foldSize
            val slice = chronologicalTrades.subList(from, to)
            val split = (slice.size * 0.6).toInt().coerceAtLeast(1)
            val isPart = slice.subList(0, split)
            val oosPart = slice.subList(split, slice.size)
            val isExp = if (isPart.isNotEmpty()) isPart.map { it.pnlR }.average() else 0.0
            val oosExp = if (oosPart.isNotEmpty()) oosPart.map { it.pnlR }.average() else 0.0
            val oosWr = if (oosPart.isNotEmpty()) (oosPart.count { it.pnlR > 0.0 }.toDouble() / oosPart.size) * 100.0 else 0.0
            WalkForwardFoldSummary(
                foldIndex = foldIdx + 1,
                isTrades = isPart.size,
                oosTrades = oosPart.size,
                isExpectancyR = isExp,
                oosExpectancyR = oosExp,
                oosWinRatePct = oosWr
            )
        }
    }

    fun runHistoricalBacktest(
        candles: List<Candle>,
        htfCandles: List<Candle>,
        timeframe: String,
        params: StrategyParams,
        minScoreThreshold: Int = 52,
        symbol: String = "SCAN"
    ): BacktestStats {
        val spec = instrumentSpecFor(symbol, params.goldContractSpecOverride)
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
            roundTripCostBps = report.roundTripCostBps,
            walkForwardFolds = report.walkForwardFolds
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
        roundTripCostBps: Double = -1.0,
        costModel: ExecutionCostModel? = null
    ): DetailedBacktestReport? {
        val closedLtf = dropUnclosedTrailingCandle(ltfCandles, timeframe)
        val htfTf = htfFor(timeframe)
        val closedHtf = dropUnclosedTrailingCandle(htfCandles, htfTf)
        val effectiveCostBps = if (roundTripCostBps >= 0.0) {
            roundTripCostBps
        } else {
            instrumentSpecFor(symbol, baseParams.goldContractSpecOverride).defaultCostBps
        }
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
            roundTripCostBps = effectiveCostBps,
            costModelOverride = costModel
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
        scannedAtLabel: String = "کندل بسته‌شده",
        qualityAttribution: DataQualityAttribution? = null,
        macroAlerts: List<MacroEventAlert> = emptyList()
    ): ScannerOpportunity? {
        if (ltfCandles.size < 40) return null

        val sortedLtf = dropUnclosedTrailingCandle(ltfCandles, timeframe)
        val htfTf = htfFor(timeframe)
        val sortedHtf = dropUnclosedTrailingCandle(htfCandles, htfTf)
        if (sortedLtf.size < 40) return null

        // Strict HTF check: NEVER fall back sortedHtf to sortedLtf!
        val htfCtx = evaluateHtfContext(sortedHtf, htfTf)

        val closes = sortedLtf.map { it.close }
        val ema20 = emaSeriesStrict(closes, 20)
        val ema50 = emaSeriesStrict(closes, 50)
        val ema200 = emaSeriesStrict(closes, 200)
        val rsi = wilderRsiSeries(closes, 14)
        val atr = wilderAtrSeries(sortedLtf, 14)
        val adx = wilderAdxSeries(sortedLtf, 14)
        val volRatio = volumeRatioSeries(sortedLtf, 20)

        val spec = instrumentSpecFor(symbol, params.goldContractSpecOverride)
        val isGold = spec.category == AssetCategory.FOREX_GOLD || spec.cleanSymbol == "PAXG" || spec.cleanSymbol == "XAUT"
        val (volType, volQuality) = classifyVolumeDataQuality(
            sortedLtf,
            isSpotFx = spec.category == AssetCategory.FOREX_GOLD && !(qualityAttribution?.isProxy ?: false)
        )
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
            params = params,
            volumeQuality = volQuality
        )

        val bt = runHistoricalBacktest(
            candles = sortedLtf,
            htfCandles = sortedHtf,
            timeframe = timeframe,
            params = params,
            minScoreThreshold = 52,
            symbol = symbol
        )

        val atrSpikeRatio = evaluateAtrSpikeRatio(atr, evalIdx)
        val goldSession = if (isGold) {
            evaluateGoldSession(brokerServerOffsetMinutes = params.brokerServerOffsetMinutes)
        } else null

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
        // Strict OOS + sample-size Gate for A+ Grade
        val grade = when {
            latest.direction == "NO_TRADE" -> "NO_TRADE"
            bt.totalTrades < 5 -> "B GRADE (LOW SAMPLE)"
            latest.score >= 76 &&
                bt.totalTrades >= 15 &&
                bt.expectancyR > 0.10 &&
                (bt.oosTrades < 5 || bt.oosExpectancyR > 0.0) -> "A+ GRADE"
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
        if (!htfCtx.isAvailable) {
            enrichedConditions.add("ℹ️ داده تایم بالا (${htfTf.uppercase()}) کمتر از ۵۰ کندل است — امتیاز HTF صفر لحاظ شد")
        }
        if (qualityAttribution?.isProxy == true) {
            enrichedConditions.add("⚠️ منبع جانشین‌شده کریپتو (${qualityAttribution.marketType.labelFa}) — اسپات واقعی XAU/USD نیست")
        }
        if (qualityAttribution?.isLtfHtfCompatible == false && qualityAttribution.compatibilityWarning.isNotBlank()) {
            enrichedConditions.add("⚠️ ${qualityAttribution.compatibilityWarning}")
        }
        if (atrSpikeRatio >= 2.2) {
            enrichedConditions.add("⚠️ هشدار جهش نوسان / خبر کلان (ATR ${String.format(Locale.US, "%.1fx", atrSpikeRatio)}) — ورود با ریسک پایین")
        }
        if (goldSession != null) {
            enrichedConditions.add("🕒 ${goldSession.labelFa}")
        }
        val topMacro = macroAlerts.firstOrNull()
        if (isGold && topMacro != null) {
            enrichedConditions.add(topMacro.messageFa)
        }

        val generatedTs = System.currentTimeMillis()
        val expiresAtTs = generatedTs + (latest.expiryBars * timeframeStepMs(timeframe))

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
            isVolumeAvailable = volQuality == VolumeDataQuality.VALID_REAL,
            signalStatus = latest.signalStatus,
            regimeLabel = latest.regime.labelFa,
            isEma50Valid = latest.indicatorValidity?.ema50Valid ?: false,
            isEma200Valid = latest.indicatorValidity?.ema200Valid ?: false,
            isHtfAvailable = htfCtx.isAvailable,
            volumeType = volType,
            volumeDataQuality = volQuality,
            isProxyGold = qualityAttribution?.isProxy ?: false,
            marketTypeLabel = qualityAttribution?.marketType?.labelFa ?: "",
            priceBasisLabel = qualityAttribution?.priceBasis?.labelEn ?: "",
            isLtfHtfCompatible = qualityAttribution?.isLtfHtfCompatible ?: true,
            compatibilityWarning = qualityAttribution?.compatibilityWarning ?: "",
            groupBreakdown = latest.groupBreakdown,
            structureEvents = latest.structureEvents,
            smcZones = latest.smcZones,
            invalidationReason = latest.invalidationReason,
            generatedAtTimestampMs = generatedTs,
            expiresAtTimestampMs = expiresAtTs,
            macroAlertSummary = topMacro?.messageFa ?: ""
        )
    }

    // -----------------------------------------------------------------
    // 6. LIQUIDITY SPREAD & PORTFOLIO RISK GUARDRAILS (ADVISORY ONLY)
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

    /**
     * Strictly Advisory Portfolio Risk Guardrails (Rule 4: NEVER hard-blocks trade execution; `allowed` stays `true`).
     */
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

        val dayAgo = nowMs - 86_400_000L
        val recentClosedPnl = closedTrades
            .filter { it.status != TradeStatus.OPEN && it.timestampMs >= dayAgo }
            .sumOf { it.pnl }
        val dailyLossPct = if (recentClosedPnl < 0.0) (abs(recentClosedPnl) / safeBalance) * 100.0 else 0.0
        if (dailyLossPct >= dailyLossLimitPct) {
            warningsFa.add("هشدار ضرر روزانه: مجموع ضرر ۲۴ ساعت گذشته به -${String.format(Locale.US, "%.1f%%", dailyLossPct)} رسیده است (آستانه پیشنهادی: ${dailyLossLimitPct}%)")
            warningsEn.add("Daily loss notice: Realized 24h loss reached -${String.format(Locale.US, "%.1f%%", dailyLossPct)} (guideline: ${dailyLossLimitPct}%)")
        }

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
