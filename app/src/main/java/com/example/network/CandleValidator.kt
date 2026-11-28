package com.example.network

import com.example.Candle
import java.util.Locale

data class ValidatedCandleSeries(
    val candles: List<Candle>,
    val report: CandleValidationReport
)

data class Aggregated3mResult(
    val candles: List<Candle>,
    val report: CandleValidationReport
)

/**
 * Validates OHLCV candle series integrity, enforces UTC ascending uniqueness,
 * removes corrupted/unclosed candles, tracks gaps, and prevents incompatible
 * multi-timeframe source mixing.
 */
object CandleValidator {

    fun timeframeStepMs(interval: String): Long = when (interval.lowercase(Locale.US).trim()) {
        "1m" -> 60_000L
        "3m" -> 180_000L
        "5m" -> 300_000L
        "15m" -> 900_000L
        "30m" -> 1_800_000L
        "1h" -> 3_600_000L
        "4h" -> 14_400_000L
        "1d" -> 86_400_000L
        else -> 3_600_000L
    }

    fun staleThresholdMs(interval: String, marketType: GoldMarketType): Long {
        if (marketType == GoldMarketType.HISTORICAL_ARCHIVE) return Long.MAX_VALUE
        val step = timeframeStepMs(interval)
        // Allow up to 3 bar intervals before flagging stale during live hours
        return (step * 3L).coerceAtLeast(180_000L)
    }

    fun isValidOhlcBar(c: Candle): Boolean {
        if (c.timestamp <= 0L) return false
        if (!c.open.isFinite() || !c.high.isFinite() || !c.low.isFinite() || !c.close.isFinite()) return false
        if (c.open <= 0.0 || c.high <= 0.0 || c.low <= 0.0 || c.close <= 0.0) return false
        val maxBody = maxOf(c.open, c.close)
        val minBody = minOf(c.open, c.close)
        if (c.high + 1e-12 < maxBody) return false
        if (c.low - 1e-12 > minBody) return false
        if (c.high < c.low) return false
        return true
    }

    fun validateSeries(
        rawCandles: List<Candle>,
        interval: String,
        nowMs: Long = System.currentTimeMillis(),
        dropIncompleteTrailingBar: Boolean = true,
        isWeekendOrMarketClosed: Boolean = false,
        marketType: GoldMarketType = GoldMarketType.SPOT_FX
    ): ValidatedCandleSeries {
        val received = rawCandles.size
        if (received == 0) {
            return ValidatedCandleSeries(
                candles = emptyList(),
                report = CandleValidationReport(
                    receivedCount = 0,
                    validCount = 0,
                    isValid = false,
                    errors = listOf("هیچ کندلی از منبع دریافت نشد.")
                )
            )
        }

        val errors = mutableListOf<String>()
        var wasChronological = true
        for (i in 1 until rawCandles.size) {
            if (rawCandles[i].timestamp < rawCandles[i - 1].timestamp) {
                wasChronological = false
                break
            }
        }

        var invalidOhlcCount = 0
        val sanitized = ArrayList<Candle>(received)
        for (c in rawCandles) {
            if (isValidOhlcBar(c)) {
                val cleanVol = if (c.volume.isFinite() && c.volume >= 0.0) c.volume else 0.0
                sanitized.add(if (cleanVol == c.volume) c else c.copy(volume = cleanVol))
            } else {
                invalidOhlcCount++
            }
        }
        if (invalidOhlcCount > 0) {
            errors.add("$invalidOhlcCount کندل با قیمت یا Timestamp نامعتبر حذف شد.")
        }

        val sorted = sanitized.sortedBy { it.timestamp }
        val deduped = ArrayList<Candle>(sorted.size)
        var dupCount = 0
        for (c in sorted) {
            if (deduped.isNotEmpty() && deduped.last().timestamp == c.timestamp) {
                dupCount++
                // Retain the later record in same-timestamp duplicate pairs
                deduped[deduped.lastIndex] = c
            } else {
                deduped.add(c)
            }
        }
        if (dupCount > 0) {
            errors.add("$dupCount کندل با Timestamp تکراری شناسایی و پاک‌سازی شد.")
        }

        val stepMs = timeframeStepMs(interval)
        var droppedIncomplete = 0
        val closedOnly = if (dropIncompleteTrailingBar && deduped.isNotEmpty()) {
            val mutable = deduped.toMutableList()
            while (mutable.isNotEmpty() && nowMs < mutable.last().timestamp + stepMs) {
                mutable.removeAt(mutable.lastIndex)
                droppedIncomplete++
            }
            mutable
        } else {
            deduped
        }
        if (droppedIncomplete > 0) {
            errors.add("$droppedIncomplete کندل جاری/بسته‌نشده برای جلوگیری از Repaint حذف شد.")
        }

        var gapCount = 0
        for (i in 1 until closedOnly.size) {
            val delta = closedOnly[i].timestamp - closedOnly[i - 1].timestamp
            // For Spot/CFD FX weekend gaps (~48h) don't count as corrupt intra-session gaps if market was closed;
            // still count intra-session step skips.
            if (delta > stepMs + 1_000L) {
                val isFxWeekendGap = (marketType == GoldMarketType.SPOT_FX || marketType == GoldMarketType.CFD_BROKER) &&
                    delta >= 42 * 3_600_000L && delta <= 56 * 3_600_000L
                if (!isFxWeekendGap) {
                    gapCount += ((delta / stepMs).toInt() - 1).coerceAtLeast(1)
                }
            }
        }
        if (gapCount > 0) {
            errors.add("$gapCount گپ زمانی بین کندل‌ها مشاهده شد.")
        }

        val lastTs = closedOnly.lastOrNull()?.timestamp ?: 0L
        val ageMs = if (lastTs > 0L) (nowMs - lastTs).coerceAtLeast(0L) else Long.MAX_VALUE
        val threshold = staleThresholdMs(interval, marketType)
        val isStale = if (isWeekendOrMarketClosed || marketType == GoldMarketType.HISTORICAL_ARCHIVE) {
            false
        } else {
            closedOnly.isEmpty() || ageMs > threshold
        }
        if (isStale && closedOnly.isNotEmpty()) {
            val mins = ageMs / 60_000L
            errors.add("داده کندلی قدیمی است (آخرین کندل مربوط به ${mins} دقیقه پیش).")
        }

        val report = CandleValidationReport(
            receivedCount = received,
            validCount = closedOnly.size,
            droppedIncompleteCount = droppedIncomplete,
            duplicateTimestampCount = dupCount,
            gapCount = gapCount,
            invalidOhlcCount = invalidOhlcCount,
            staleAgeMs = if (lastTs > 0L) ageMs else 0L,
            isChronological = wasChronological,
            isStale = isStale,
            isValid = closedOnly.isNotEmpty(),
            errors = errors
        )
        return ValidatedCandleSeries(candles = closedOnly, report = report)
    }

    /**
     * Strictly aggregates 1m candles into closed 3m candles:
     * - Exactly 3 valid 1m bars required per bucket
     * - Timestamps must match exact consecutive 0m, +1m, +2m offsets within the 3m bucket
     * - Any missing-minute gap drops the incomplete bucket completely
     * - Unclosed trailing bucket (nowMs < bucketTs + 180_000L) is never emitted
     */
    fun aggregate1mTo3mStrict(
        oneMinCandles: List<Candle>,
        nowMs: Long = System.currentTimeMillis()
    ): Aggregated3mResult {
        val validated1m = validateSeries(
            rawCandles = oneMinCandles,
            interval = "1m",
            nowMs = nowMs,
            dropIncompleteTrailingBar = true,
            marketType = GoldMarketType.CRYPTO_PROXY
        )
        if (validated1m.candles.isEmpty()) {
            return Aggregated3mResult(
                candles = emptyList(),
                report = validated1m.report.copy(
                    errors = validated1m.report.errors + "کندل ۱ دقیقه‌ای معتبری برای ساخت ۳ دقیقه‌ای وجود ندارد."
                )
            )
        }

        val step1m = 60_000L
        val step3m = 180_000L
        val grouped = validated1m.candles.groupBy { (it.timestamp / step3m) * step3m }
        val sortedBuckets = grouped.keys.sorted()

        val out = ArrayList<Candle>(sortedBuckets.size)
        var droppedIncompleteBuckets = validated1m.report.droppedIncompleteCount
        var bucketGaps = 0
        val errs = validated1m.report.errors.toMutableList()

        for (bucketTs in sortedBuckets) {
            if (nowMs < bucketTs + step3m) {
                droppedIncompleteBuckets++
                continue
            }
            val bars = (grouped[bucketTs] ?: emptyList()).sortedBy { it.timestamp }
            val hasExactThreeConsecutive = bars.size == 3 &&
                bars[0].timestamp == bucketTs &&
                bars[1].timestamp == bucketTs + step1m &&
                bars[2].timestamp == bucketTs + 2 * step1m
            if (!hasExactThreeConsecutive) {
                droppedIncompleteBuckets++
                bucketGaps++
                continue
            }
            out.add(
                Candle(
                    timestamp = bucketTs,
                    open = bars[0].open,
                    high = maxOf(bars[0].high, bars[1].high, bars[2].high),
                    low = minOf(bars[0].low, bars[1].low, bars[2].low),
                    close = bars[2].close,
                    volume = bars.sumOf { it.volume }
                )
            )
        }

        if (bucketGaps > 0) {
            errs.add("$bucketGaps باکت ۳ دقیقه‌ای به‌دلیل نبود سه کندل متوالی ۱ دقیقه‌ای حذف شد.")
        }

        val finalReport = validated1m.report.copy(
            validCount = out.size,
            droppedIncompleteCount = droppedIncompleteBuckets,
            gapCount = validated1m.report.gapCount + bucketGaps,
            isValid = out.isNotEmpty(),
            errors = errs
        )
        return Aggregated3mResult(candles = out, report = finalReport)
    }

    /**
     * Verifies compatibility between LTF and HTF series so incompatible sources
     * or Price Basis mismatches are never silently combined.
     */
    fun checkLtfHtfCompatibility(
        ltfMeta: MarketDataMetadata?,
        htfMeta: MarketDataMetadata?
    ): Pair<String, String> {
        if (ltfMeta == null || htfMeta == null) return "" to ""
        val faWarnings = mutableListOf<String>()
        val enWarnings = mutableListOf<String>()

        if (ltfMeta.sourceProvider != htfMeta.sourceProvider &&
            ltfMeta.sourceProvider != "Offline" &&
            htfMeta.sourceProvider != "Offline"
        ) {
            faWarnings.add("منبع LTF (${ltfMeta.sourceProvider}) با HTF (${htfMeta.sourceProvider}) متفاوت است.")
            enWarnings.add("LTF source (${ltfMeta.sourceProvider}) differs from HTF (${htfMeta.sourceProvider}).")
        }
        if (ltfMeta.marketType != htfMeta.marketType &&
            ltfMeta.marketType != GoldMarketType.UNAVAILABLE &&
            htfMeta.marketType != GoldMarketType.UNAVAILABLE
        ) {
            faWarnings.add("نوع بازار LTF (${ltfMeta.marketType.labelFa}) با HTF (${htfMeta.marketType.labelFa}) هم‌تراز نیست.")
            enWarnings.add("LTF market type (${ltfMeta.marketType.labelEn}) differs from HTF (${htfMeta.marketType.labelEn}).")
        }
        if (ltfMeta.priceBasis != htfMeta.priceBasis &&
            ltfMeta.priceBasis != PriceBasis.UNKNOWN &&
            htfMeta.priceBasis != PriceBasis.UNKNOWN
        ) {
            faWarnings.add("Price Basis بین تایم پایین (${ltfMeta.priceBasis.name}) و بالا (${htfMeta.priceBasis.name}) متفاوت است.")
            enWarnings.add("Price basis mismatch between LTF (${ltfMeta.priceBasis.name}) and HTF (${htfMeta.priceBasis.name}).")
        }

        return faWarnings.joinToString(" • ") to enWarnings.joinToString(" • ")
    }
}
