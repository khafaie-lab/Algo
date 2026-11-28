package com.example.quant

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

enum class MacroEventImpact(val labelFa: String, val labelEn: String) {
    HIGH("تاثیر بسیار بالا", "HIGH"),
    MEDIUM("تاثیر متوسط", "MEDIUM")
}

enum class MacroEventCategory(val labelFa: String, val labelEn: String) {
    NFP("گزارش اشتغال آمریکا (NFP)", "US NFP"),
    CPI("تورم مصرف‌کننده آمریکا (CPI)", "US CPI"),
    FOMC("نرخ بهره و بیانیه فدرال رزرو (FOMC)", "FOMC Rate Decision"),
    PCE("شاخص تورم Core PCE", "US Core PCE"),
    FED_SPEECH("سخنرانی رئیس فدرال رزرو", "Fed Chair Speech"),
    CUSTOM("رویداد دستی کاربر", "Custom Event")
}

data class MacroEventItem(
    val id: String,
    val titleFa: String,
    val titleEn: String,
    val category: MacroEventCategory,
    val timestampUtcMs: Long,
    val impact: MacroEventImpact = MacroEventImpact.HIGH,
    val isUserCustom: Boolean = false
)

enum class MacroAlertSeverity {
    CRITICAL_WINDOW, // Within +/- 30 min of high-impact release
    UPCOMING_SOON,   // Within 30..120 min before release
    POST_EVENT_VOL   // 30..90 min after release
}

data class MacroEventAlert(
    val event: MacroEventItem,
    val minutesFromEvent: Long, // negative = upcoming, positive = elapsed since release
    val severity: MacroAlertSeverity,
    val messageFa: String,
    val messageEn: String
)

/**
 * Advisory US Macroeconomic & Gold Event Risk Calendar.
 * Strictly advisory (never hard-blocks user trade execution).
 * All times are computed in DST-aware America/New_York and exposed in UTC milliseconds.
 */
object GoldMacroCalendar {

    private val nyTz: TimeZone get() = TimeZone.getTimeZone("America/New_York")

    private fun nyTimestamp(year: Int, monthOneBased: Int, day: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(nyTz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /**
     * Generates First-Friday US Non-Farm Payrolls (NFP) releases at 08:30 AM New York time
     * dynamically around `nowMs` (covering previous month, current month, next 2 months).
     */
    fun generateDynamicNfpEvents(nowMs: Long = System.currentTimeMillis()): List<MacroEventItem> {
        val baseCal = Calendar.getInstance(nyTz).apply { timeInMillis = nowMs }
        val result = mutableListOf<MacroEventItem>()
        for (monthOffset in -1..2) {
            val c = (baseCal.clone() as Calendar).apply {
                add(Calendar.MONTH, monthOffset)
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 8)
                set(Calendar.MINUTE, 30)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            while (c.get(Calendar.DAY_OF_WEEK) != Calendar.FRIDAY) {
                c.add(Calendar.DAY_OF_MONTH, 1)
            }
            val yr = c.get(Calendar.YEAR)
            val mo = c.get(Calendar.MONTH) + 1
            val day = c.get(Calendar.DAY_OF_MONTH)
            result.add(
                MacroEventItem(
                    id = "NFP-$yr-$mo-$day",
                    titleFa = "گزارش اشتغال آمریکا (NFP) - 08:30 NY",
                    titleEn = "US Non-Farm Payrolls (NFP) - 08:30 ET",
                    category = MacroEventCategory.NFP,
                    timestampUtcMs = c.timeInMillis,
                    impact = MacroEventImpact.HIGH
                )
            )
        }
        return result
    }

    /**
     * Scheduled major FOMC Rate Decisions (14:00 ET) & Fed Chair Press Conferences (14:30 ET),
     * plus major US CPI / Core PCE dates for 2026–2027.
     */
    val scheduledFixedMacroEvents: List<MacroEventItem> = listOf(
        // FOMC 2026 Rate Decisions (14:00 ET) + Fed Chair Press Conference (14:30 ET)
        Triple(2026, 1, 28),
        Triple(2026, 3, 18),
        Triple(2026, 4, 29),
        Triple(2026, 6, 17),
        Triple(2026, 7, 29),
        Triple(2026, 9, 16),
        Triple(2026, 10, 28),
        Triple(2026, 12, 9),
        // FOMC 2027 baseline dates
        Triple(2027, 1, 27),
        Triple(2027, 3, 17),
        Triple(2027, 4, 28),
        Triple(2027, 6, 9)
    ).flatMap { (y, m, d) ->
        listOf(
            MacroEventItem(
                id = "FOMC-$y-$m-$d",
                titleFa = "تصمیم نرخ بهره فدرال رزرو (FOMC) - 14:00 NY",
                titleEn = "FOMC Interest Rate Decision - 14:00 ET",
                category = MacroEventCategory.FOMC,
                timestampUtcMs = nyTimestamp(y, m, d, 14, 0),
                impact = MacroEventImpact.HIGH
            ),
            MacroEventItem(
                id = "FED-PRESS-$y-$m-$d",
                titleFa = "کنفرانس خبری رئیس فدرال رزرو - 14:30 NY",
                titleEn = "Fed Chair Press Conference - 14:30 ET",
                category = MacroEventCategory.FED_SPEECH,
                timestampUtcMs = nyTimestamp(y, m, d, 14, 30),
                impact = MacroEventImpact.HIGH
            )
        )
    } + listOf(
        // US CPI (08:30 ET) 2026 key dates
        Triple(2026, 1, 13), Triple(2026, 2, 11), Triple(2026, 3, 11),
        Triple(2026, 4, 14), Triple(2026, 5, 12), Triple(2026, 6, 10),
        Triple(2026, 7, 14), Triple(2026, 8, 12), Triple(2026, 9, 11),
        Triple(2026, 10, 13), Triple(2026, 11, 12), Triple(2026, 12, 10)
    ).map { (y, m, d) ->
        MacroEventItem(
            id = "CPI-$y-$m-$d",
            titleFa = "گزارش تورم آمریکا (US CPI) - 08:30 NY",
            titleEn = "US CPI Inflation Release - 08:30 ET",
            category = MacroEventCategory.CPI,
            timestampUtcMs = nyTimestamp(y, m, d, 8, 30),
            impact = MacroEventImpact.HIGH
        )
    } + listOf(
        // US Core PCE (08:30 ET) 2026 key dates
        Triple(2026, 1, 30), Triple(2026, 2, 27), Triple(2026, 3, 27),
        Triple(2026, 4, 30), Triple(2026, 5, 29), Triple(2026, 6, 26),
        Triple(2026, 7, 31), Triple(2026, 8, 28), Triple(2026, 9, 25),
        Triple(2026, 10, 30), Triple(2026, 11, 25), Triple(2026, 12, 23)
    ).map { (y, m, d) ->
        MacroEventItem(
            id = "PCE-$y-$m-$d",
            titleFa = "شاخص تورم هسته PCE آمریکا - 08:30 NY",
            titleEn = "US Core PCE Price Index - 08:30 ET",
            category = MacroEventCategory.PCE,
            timestampUtcMs = nyTimestamp(y, m, d, 8, 30),
            impact = MacroEventImpact.HIGH
        )
    }

    fun allEvents(
        nowMs: Long = System.currentTimeMillis(),
        customEvents: List<MacroEventItem> = emptyList()
    ): List<MacroEventItem> {
        return (generateDynamicNfpEvents(nowMs) + scheduledFixedMacroEvents + customEvents)
            .distinctBy { it.id }
            .sortedBy { it.timestampUtcMs }
    }

    /**
     * Evaluates proximity to high-impact macro news for Gold (XAU/USD).
     * Strictly advisory — returns alert banners and risk/spread warnings without blocking orders.
     */
    fun evaluateProximityAlerts(
        nowMs: Long = System.currentTimeMillis(),
        customEvents: List<MacroEventItem> = emptyList(),
        lookaheadMinutes: Long = 120L,
        postWindowMinutes: Long = 60L
    ): List<MacroEventAlert> {
        val alerts = mutableListOf<MacroEventAlert>()
        for (ev in allEvents(nowMs, customEvents)) {
            val diffMin = (nowMs - ev.timestampUtcMs) / 60_000L
            when {
                abs(diffMin) <= 30L -> {
                    val timingFa = if (diffMin < 0) "${abs(diffMin)} دقیقه تا انتشار" else "${diffMin} دقیقه پس از انتشار"
                    val timingEn = if (diffMin < 0) "in ${abs(diffMin)}m" else "${diffMin}m ago"
                    alerts.add(
                        MacroEventAlert(
                            event = ev,
                            minutesFromEvent = diffMin,
                            severity = MacroAlertSeverity.CRITICAL_WINDOW,
                            messageFa = "⚠️ پنجره بحرانی خبر طلا: ${ev.titleFa} ($timingFa) — احتمال جهش اسپرد، گپ و اسلیپیج شدید",
                            messageEn = "⚠️ Critical Gold News Window: ${ev.titleEn} ($timingEn) — High spread/slippage risk"
                        )
                    )
                }
                diffMin in -lookaheadMinutes..-31L -> {
                    val minsUntil = abs(diffMin)
                    alerts.add(
                        MacroEventAlert(
                            event = ev,
                            minutesFromEvent = diffMin,
                            severity = MacroAlertSeverity.UPCOMING_SOON,
                            messageFa = "🕒 هشدار رویداد پیش‌رو (${minsUntil} دقیقه دیگر): ${ev.titleFa} — حد ضرر و حجم را محافظه‌کارانه تنظیم کنید",
                            messageEn = "🕒 Upcoming Macro Event (in ${minsUntil}m): ${ev.titleEn} — Consider conservative sizing"
                        )
                    )
                }
                diffMin in 31L..postWindowMinutes -> {
                    alerts.add(
                        MacroEventAlert(
                            event = ev,
                            minutesFromEvent = diffMin,
                            severity = MacroAlertSeverity.POST_EVENT_VOL,
                            messageFa = "⚡ نوسان پس از خبر (${diffMin} دقیقه پیش): ${ev.titleFa} — منتظر تثبیت ساختار بمانید",
                            messageEn = "⚡ Post-News Volatility (${diffMin}m ago): ${ev.titleEn} — Wait for structure confirmation"
                        )
                    )
                }
            }
        }
        return alerts.sortedBy { abs(it.minutesFromEvent) }
    }

    fun upcomingEventsWithinHours(
        nowMs: Long = System.currentTimeMillis(),
        hours: Int = 72,
        customEvents: List<MacroEventItem> = emptyList()
    ): List<MacroEventItem> {
        val windowEnd = nowMs + hours * 3_600_000L
        return allEvents(nowMs, customEvents)
            .filter { it.timestampUtcMs in (nowMs - 3_600_000L)..windowEnd }
    }

    fun buildUserCustomEvent(
        title: String,
        timestampUtcMs: Long,
        impact: MacroEventImpact = MacroEventImpact.HIGH
    ): MacroEventItem {
        val cleanTitle = title.trim().ifBlank { "Custom Macro Event" }
        return MacroEventItem(
            id = "CUSTOM-$timestampUtcMs-${cleanTitle.hashCode()}",
            titleFa = cleanTitle,
            titleEn = cleanTitle,
            category = MacroEventCategory.CUSTOM,
            timestampUtcMs = timestampUtcMs,
            impact = impact,
            isUserCustom = true
        )
    }
}
