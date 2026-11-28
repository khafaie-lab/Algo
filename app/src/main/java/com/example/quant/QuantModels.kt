package com.example.quant

import com.example.network.GoldMarketType
import com.example.network.PriceBasis
import com.example.network.VolumeDataQuality
import com.example.network.VolumeType

enum class SignalStatus(val labelFa: String, val labelEn: String) {
    VALID_SIGNAL("سیگنال معتبر", "VALID SIGNAL"),
    WAITING_FOR_CONFIRMATION("در انتظار تایید", "WAITING FOR CONFIRMATION"),
    NO_TRADE("بدون معامله", "NO TRADE"),
    EXPIRED("منقضی‌شده", "EXPIRED"),
    INVALIDATED("باطل‌شده", "INVALIDATED"),
    DATA_UNAVAILABLE("داده در دسترس نیست", "DATA UNAVAILABLE"),
    INSUFFICIENT_DATA("داده ناکافی", "INSUFFICIENT DATA")
}

enum class StructureEventType(val labelFa: String, val labelEn: String) {
    BOS("شکست ساختار (BOS)", "Break of Structure (BOS)"),
    CHOCH("تغییر ساختار (CHoCH)", "Change of Character (CHoCH)"),
    LIQUIDITY_SWEEP("جمع‌آوری نقدینگی و بازگشت", "Liquidity Sweep & Reclaim"),
    EQUAL_HIGHS("سقف‌های هم‌تراز (EQH)", "Equal Highs (EQH)"),
    EQUAL_LOWS("کف‌های هم‌تراز (EQL)", "Equal Lows (EQL)")
}

data class MarketStructureEvent(
    val type: StructureEventType,
    val direction: String, // "BULLISH" or "BEARISH"
    val occurredAtTimestamp: Long,
    val occurredAtIndex: Int,
    val confirmedAtIndex: Int,
    val levelPrice: Double,
    val expiresAtIndex: Int,
    val isValid: Boolean,
    val isMitigated: Boolean = false,
    val isInvalidated: Boolean = false
)

data class SmcZoneDetail(
    val zoneType: String, // "BULLISH_FVG", "BEARISH_FVG", "BULLISH_OB", "BEARISH_OB"
    val labelFa: String,
    val labelEn: String,
    val zoneLow: Double,
    val zoneHigh: Double,
    val createdAtIndex: Int,
    val createdAtTimestamp: Long,
    val touchCount: Int,
    val distanceToPricePct: Double,
    val isMitigated: Boolean,
    val isInvalidated: Boolean
)

data class ConfluenceGroupWeights(
    val marketStructure: Int = 20,
    val liquidity: Int = 25,
    val trend: Int = 20,
    val momentum: Int = 15,
    val entryQuality: Int = 10,
    val marketConditions: Int = 10
) {
    val totalWeight: Int
        get() = (marketStructure + liquidity + trend + momentum + entryQuality + marketConditions).coerceAtLeast(1)
}

data class ConfluenceGroupBreakdown(
    val marketStructureScore: Int = 0,
    val liquidityScore: Int = 0,
    val trendScore: Int = 0,
    val momentumScore: Int = 0,
    val entryQualityScore: Int = 0,
    val marketConditionsScore: Int = 0
)

data class IndicatorValidity(
    val ema20Valid: Boolean,
    val ema50Valid: Boolean,
    val ema200Valid: Boolean,
    val rsiValid: Boolean,
    val atrValid: Boolean,
    val adxValid: Boolean,
    val ltfBarCount: Int,
    val htfBarCount: Int,
    val htfAvailable: Boolean,
    val volumeType: VolumeType = VolumeType.UNAVAILABLE,
    val volumeDataQuality: VolumeDataQuality = VolumeDataQuality.MISSING_OR_ZERO
) {
    val summaryFa: String
        get() {
            val missing = mutableListOf<String>()
            if (!ema50Valid) missing.add("EMA50 (نیاز ≥50 کندل، فعلی: $ltfBarCount)")
            if (!ema200Valid) missing.add("EMA200 (نیاز ≥200 کندل، فعلی: $ltfBarCount)")
            if (!htfAvailable) missing.add("HTF Bias (نیاز ≥50 کندل تایم بالا)")
            return if (missing.isEmpty()) "تمام اندیکاتورهای اصلی معتبر هستند"
            else "محدودیت داده: ${missing.joinToString(" • ")}"
        }
}

data class ExecutionCostModel(
    val spreadPriceUnits: Double = 0.25, // e.g., $0.25 spread on XAU/USD (25 points)
    val commissionUsdPerLotRoundTrip: Double = 7.0,
    val slippageBps: Double = 2.5,
    val swapLongUsdPerLotNight: Double = -4.5,
    val swapShortUsdPerLotNight: Double = 1.2,
    val executionDelayBars: Int = 0, // 0 = next bar open after closed signal bar
    val fundingBpsPer8h: Double = 0.0,
    val weekendGapSlippageMult: Double = 1.5
) {
    fun approxRoundTripBps(referencePrice: Double, contractSize: Double): Double {
        if (referencePrice <= 0.0 || contractSize <= 0.0) return slippageBps * 2.0
        val spreadBps = (spreadPriceUnits / referencePrice) * 10_000.0
        val commBps = (commissionUsdPerLotRoundTrip / (referencePrice * contractSize)) * 10_000.0
        return (spreadBps + commBps + slippageBps * 2.0).coerceAtLeast(0.0)
    }
}

data class WalkForwardFoldSummary(
    val foldIndex: Int,
    val isTrades: Int,
    val oosTrades: Int,
    val isExpectancyR: Double,
    val oosExpectancyR: Double,
    val oosWinRatePct: Double
)

data class GoldTimeframePreset(
    val htfMajor: String = "4h",
    val htfMinor: String = "1h",
    val executionTf: String = "15m",
    val precisionEntryTf: String = "5m",
    val experimentalScalpTf: String = "3m",
    val requiresExtendedOosSampleForScalp: Boolean = true
)

data class EditableContractSpec(
    val contractSize: Double = 100.0,
    val tickSize: Double = 0.01,
    val tickValue: Double = 1.0,
    val minLot: Double = 0.01,
    val maxLot: Double = 50.0,
    val lotStep: Double = 0.01,
    val profitCurrency: String = "USD",
    val accountCurrency: String = "USD",
    val conversionRateToAccount: Double = 1.0,
    val isCustomOverride: Boolean = false
)

data class DataQualityAttribution(
    val marketType: GoldMarketType = GoldMarketType.UNAVAILABLE,
    val priceBasis: PriceBasis = PriceBasis.UNKNOWN,
    val isProxy: Boolean = false,
    val isLive: Boolean = false,
    val isCached: Boolean = false,
    val isLtfHtfCompatible: Boolean = true,
    val compatibilityWarning: String = ""
)
