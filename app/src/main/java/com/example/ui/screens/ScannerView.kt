package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.FrostedGlassCard
import com.example.ScannerOpportunity
import com.example.network.ExchangeSource
import com.example.network.QuickExecutionStatus
import com.example.network.VolumeDataQuality
import com.example.quant.MacroEventAlert
import com.example.quant.SignalStatus
import com.example.ui.theme.*
import java.util.Locale

@Composable
fun ScannerView(
    opportunities: List<ScannerOpportunity>,
    isScanning: Boolean,
    selectedTimeframe: String,
    selectedDirection: String = "ALL",
    auditStatus: String = "",
    isFa: Boolean,
    selectedExchangeSource: ExchangeSource = ExchangeSource.AUTO,
    goldFeedError: String? = null,
    missingTwelveDataKey: Boolean = false,
    quickExecutionStatus: QuickExecutionStatus = QuickExecutionStatus.Idle,
    goldMacroAlerts: List<MacroEventAlert> = emptyList(),
    onSelectTimeframe: (String) -> Unit,
    onSelectDirection: (String) -> Unit = {},
    onRescan: () -> Unit,
    onOpenRiskCalculator: (ScannerOpportunity) -> Unit = {},
    onSendOrder: (ScannerOpportunity) -> Unit = {},
    onQuickExecute: (ScannerOpportunity) -> Unit = onSendOrder,
    onOpenBacktestLab: (symbol: String, timeframe: String) -> Unit = { _, _ -> },
    onSelectOpportunity: (ScannerOpportunity) -> Unit
) {
    val filteredList = remember(opportunities, selectedTimeframe, selectedDirection) {
        opportunities.filter { opp ->
            val tfMatch = when (selectedTimeframe) {
                "ALL" -> true
                "SCALP" -> opp.timeframe.lowercase() in setOf("1m", "3m", "5m")
                else -> opp.timeframe.equals(selectedTimeframe, ignoreCase = true)
            }
            val dirMatch = (selectedDirection == "ALL" || opp.direction.equals(selectedDirection, ignoreCase = true))
            tfMatch && dirMatch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(modifier = Modifier.height(4.dp))

        // 1. Scanner Hero Banner
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = AppAccent
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .background(AppAccent.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                .border(1.dp, AppAccent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Radar, contentDescription = null, tint = AppAccent, modifier = Modifier.size(20.dp))
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                if (isFa) "اسکنر کوانتوم چندتایم‌فریمی (MTF + SMC)" else "Quant MTF + SMC Scanner",
                                color = AppText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = MinimalPersianFontFamily
                            )
                            Text(
                                if (isFa) "تحلیل صرفاً روی کندل‌های بسته‌شده + بک‌تست OOS" else "Closed-bar OHLCV Playbooks + OOS Backtest",
                                color = AppTextSecondary,
                                fontSize = 11.sp,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                val firstOpp = filteredList.firstOrNull() ?: opportunities.firstOrNull()
                                onOpenBacktestLab(firstOpp?.symbol ?: "BTC", firstOpp?.timeframe ?: "1h")
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Amber400.copy(alpha = 0.65f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("open_backtest_lab_button")
                        ) {
                            Icon(Icons.Filled.Science, contentDescription = if (isFa) "آزمایشگاه بک‌تست" else "Backtest Lab", tint = Amber400, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                if (isFa) "بک‌تست" else "Backtest",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Amber400,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }

                        Button(
                            onClick = onRescan,
                            enabled = !isScanning,
                            colors = ButtonDefaults.buttonColors(containerColor = AppAccent),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("rescan_scanner_button")
                        ) {
                            if (isScanning) {
                                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isFa) "اسکن..." else "Scanning", fontSize = 11.sp, color = Color.White, fontFamily = MinimalPersianFontFamily)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = if (isFa) "اسکن مجدد" else "Rescan", tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isFa) "اسکن مجدد" else "Rescan", fontSize = 11.sp, color = Color.White, fontFamily = MinimalPersianFontFamily)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Amber400.copy(alpha = 0.16f))
                            .border(1.dp, Amber400.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isFa) "اولویت ۱: اونس طلا (XAU/USD)" else "Priority #1: XAU/USD Gold",
                            color = Amber400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(AppSurfaceVariant)
                            .border(1.dp, AppBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isFa) "منبع: ${selectedExchangeSource.labelFa}" else "Source: ${selectedExchangeSource.labelEn}",
                            color = AppAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                }

                if (!goldFeedError.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(AppBearish.copy(alpha = 0.12f))
                            .border(1.dp, AppBearish.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "⚠️ XAU/USD: $goldFeedError",
                            color = AppBearish,
                            fontSize = 11.sp,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                }

                if (goldMacroAlerts.isNotEmpty()) {
                    val topMacro = goldMacroAlerts.first()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Amber400.copy(alpha = 0.14f))
                            .border(1.dp, Amber400.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "⚡ ${if (isFa) topMacro.messageFa else topMacro.messageEn}",
                            color = Amber400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                }

                if (auditStatus.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(AppSurfaceVariant)
                            .border(1.dp, AppBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (opportunities.any { it.direction != "NO_TRADE" }) AppBullish else Amber400)
                        )
                        Text(
                            text = auditStatus,
                            color = AppTextSecondary,
                            fontSize = 11.sp,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                }
            }
        }

        // 2. Orthogonal Playbooks Weight Card (100% Normalized per Regime)
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Indigo400
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (isFa) "پلی‌بوک‌های رژیم‌محور (وزن خالص ۱۰۰٪ + شرط N≥15 برای A+)"
                    else "Regime Playbooks (Normalized 100% + N≥15 A+ Gate)",
                    color = AppText,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MinimalPersianFontFamily
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        (if (isFa) "روند: HTF" else "Trend HTF") to "25%",
                        (if (isFa) "روند: OB/FVG" else "Trend OB/FVG") to "25%",
                        (if (isFa) "روند: BOS" else "Trend BOS") to "20%",
                        "EMA + ADX" to "30%",
                        (if (isFa) "رنج: Sweep" else "Range Sweep") to "30%",
                        (if (isFa) "رنج: واگرایی RSI" else "Range Div") to "28%",
                        (if (isFa) "رنج: CHoCH/Vol" else "Range CHoCH") to "42%"
                    ).forEach { (name, weight) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(AppSurfaceVariant)
                                .border(1.dp, AppBorder, RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(name, color = AppText, fontSize = 11.sp, fontFamily = MinimalPersianFontFamily)
                                Text(weight, color = Amber400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            }
        }

        // 3. Direction Filter Selector (ALL, LONG, SHORT, NO_TRADE)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (isFa) "فیلتر جهت:" else "Side:",
                color = AppTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = MinimalPersianFontFamily
            )

            listOf(
                "ALL" to (if (isFa) "همه" else "All"),
                "LONG" to (if (isFa) "خرید (Long)" else "Long"),
                "SHORT" to (if (isFa) "فروش (Short)" else "Short"),
                "NO_TRADE" to (if (isFa) "بدون معامله" else "No-Trade")
            ).forEach { (dir, label) ->
                val isSel = dir == selectedDirection
                val chipBg = when {
                    !isSel -> AppSurfaceVariant
                    dir == "LONG" -> AppBullish.copy(alpha = 0.22f)
                    dir == "SHORT" -> AppBearish.copy(alpha = 0.22f)
                    dir == "NO_TRADE" -> Amber400.copy(alpha = 0.22f)
                    else -> AppAccent.copy(alpha = 0.22f)
                }
                val chipBorder = when {
                    !isSel -> AppBorder
                    dir == "LONG" -> AppBullish
                    dir == "SHORT" -> AppBearish
                    dir == "NO_TRADE" -> Amber400
                    else -> AppAccent
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(chipBg)
                        .border(1.dp, chipBorder, RoundedCornerShape(8.dp))
                        .clickable { onSelectDirection(dir) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        label,
                        color = if (isSel) AppText else AppTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = MinimalPersianFontFamily
                    )
                }
            }
        }

        // 4. Timeframe Filter Selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "ALL" to if (isFa) "همه تایم‌فریم‌ها" else "ALL",
                "SCALP" to if (isFa) "اسکالپ (1m-5m)" else "Scalp (1m-5m)",
                "1m" to if (isFa) "۱ دقیقه" else "1m",
                "3m" to if (isFa) "۳ دقیقه" else "3m",
                "5m" to if (isFa) "۵ دقیقه" else "5m",
                "15m" to if (isFa) "۱۵ دقیقه" else "15m",
                "1h" to if (isFa) "۱ ساعته" else "1h",
                "4h" to if (isFa) "۴ ساعته" else "4h"
            ).forEach { (tf, label) ->
                val isSel = tf == selectedTimeframe
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSel) AppAccent.copy(alpha = 0.22f) else AppSurfaceVariant)
                        .border(1.dp, if (isSel) AppAccent else AppBorder, RoundedCornerShape(8.dp))
                        .clickable { onSelectTimeframe(tf) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("scanner_tf_${tf.lowercase()}")
                ) {
                    Text(
                        label,
                        color = if (isSel) AppText else AppTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = MinimalPersianFontFamily
                    )
                }
            }
        }

        // 5. Opportunities List (3-Tier Cards)
        if (isScanning && filteredList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = AppAccent, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Text(
                        if (isFa) "در حال واکشی کندل‌های بسته‌شده و اجرای بک‌تست OOS..." else "Fetching closed OHLCV bars & running OOS backtest...",
                        color = AppTextSecondary,
                        fontSize = 12.sp,
                        fontFamily = MinimalPersianFontFamily
                    )
                }
            }
        } else if (filteredList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (isFa) "در این فیلتر ستاپ تاییدشده‌ای یافت نشد." else "No setups found for this filter.",
                    color = AppTextSecondary,
                    fontSize = 12.sp,
                    fontFamily = MinimalPersianFontFamily
                )
            }
        } else {
            filteredList.forEachIndexed { index, opp ->
                var showDetails by remember(opp.id) { mutableStateOf(false) }
                val isNoTrade = opp.direction == "NO_TRADE"
                val isLong = opp.direction.equals("LONG", ignoreCase = true)
                val isAPlus = opp.grade.startsWith("A+")
                val accentColor = when {
                    isNoTrade -> AppTextSecondary
                    isAPlus -> AppBullish
                    else -> Amber400
                }
                val dirColor = when {
                    isNoTrade -> AppTextSecondary
                    isLong -> AppBullish
                    else -> AppBearish
                }
                val dirBg = dirColor.copy(alpha = 0.16f)
                val dirBorder = dirColor.copy(alpha = 0.55f)
                val dirText = when {
                    isNoTrade -> if (isFa) "بدون معامله" else "NO_TRADE"
                    isLong -> if (isFa) "خرید (LONG)" else "LONG"
                    else -> if (isFa) "فروش (SHORT)" else "SHORT"
                }
                val playbookShort = when (opp.playbook) {
                    "TREND_PULLBACK" -> if (isFa) "پلی‌بوک روند" else "TREND"
                    "RANGE_REVERSAL" -> if (isFa) "پلی‌بوک رنج" else "RANGE"
                    else -> if (isFa) "انتظار" else "WAIT"
                }
                val pairTitle = when {
                    opp.symbol.contains("IRT") -> "USDT/IRT"
                    opp.symbol.contains("XAU", ignoreCase = true) -> "XAU/USD (GOLD)"
                    else -> "${opp.symbol}/USDT"
                }
                val isGoldOpp = opp.symbol.contains("XAU", ignoreCase = true) || opp.symbol.equals("PAXG", ignoreCase = true)

                FrostedGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    accentGlow = if (isGoldOpp && !isNoTrade) Amber400 else accentColor
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // TIER 1: Header (Rank, Pair, TF, Playbook, Direction, Order Type, Grade)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .background(accentColor.copy(alpha = 0.18f), CircleShape)
                                        .border(1.dp, accentColor.copy(alpha = 0.55f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "#${index + 1}",
                                        color = accentColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            pairTitle,
                                            color = AppText,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(AppAccent.copy(alpha = 0.16f))
                                                .border(1.dp, AppAccent.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                opp.timeframe.uppercase(),
                                                color = AppAccent,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(dirBg)
                                                .border(1.dp, dirBorder, RoundedCornerShape(4.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                dirText,
                                                color = dirColor,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = MinimalPersianFontFamily
                                            )
                                        }
                                    }

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = playbookShort,
                                            color = AppAccent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                        Text(
                                            text = "• ${opp.suggestedOrderType}",
                                            color = Amber400,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    if (opp.regimeLabel.isNotBlank()) {
                                        Text(
                                            text = opp.regimeLabel,
                                            color = AppTextSecondary,
                                            fontSize = 10.5.sp,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                            }

                            Column(horizontalAlignment = Alignment.End) {
                                val stColor = when (opp.signalStatus) {
                                    SignalStatus.VALID_SIGNAL -> AppBullish
                                    SignalStatus.WAITING_FOR_CONFIRMATION -> Amber400
                                    SignalStatus.NO_TRADE -> AppTextSecondary
                                    SignalStatus.EXPIRED, SignalStatus.INVALIDATED, SignalStatus.DATA_UNAVAILABLE, SignalStatus.INSUFFICIENT_DATA -> AppBearish
                                }
                                Text(
                                    text = if (isFa) opp.signalStatus.labelFa else opp.signalStatus.labelEn,
                                    color = stColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = MinimalPersianFontFamily
                                )
                                Text(
                                    opp.grade,
                                    color = accentColor,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    "${opp.confluenceScore}/100",
                                    color = AppTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        // Data Provenance, Proxy, LTF/HTF Compatibility & Indicator Validity Pills
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (opp.isProxyGold) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Amber400.copy(alpha = 0.16f))
                                        .border(1.dp, Amber400.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = if (isFa) "طلای جانشین (Proxy)" else "Proxy Gold (PAXG/XAUT)",
                                        color = Amber400,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }
                            if (opp.marketTypeLabel.isNotBlank() || opp.priceBasisLabel.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(AppSurfaceVariant)
                                        .border(1.dp, AppBorder, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "${opp.marketTypeLabel} • ${opp.priceBasisLabel}",
                                        color = AppTextSecondary,
                                        fontSize = 10.5.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }
                            if (!opp.isLtfHtfCompatible && opp.compatibilityWarning.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(AppBearish.copy(alpha = 0.14f))
                                        .border(1.dp, AppBearish.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "⚠️ ${opp.compatibilityWarning}",
                                        color = AppBearish,
                                        fontSize = 10.5.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }
                            if (!opp.isHtfAvailable) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Amber400.copy(alpha = 0.14f))
                                        .border(1.dp, Amber400.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "HTF: UNAVAILABLE",
                                        color = Amber400,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            if (!opp.isEma50Valid || !opp.isEma200Valid) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(AppSurfaceVariant)
                                        .border(1.dp, Amber400.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = buildString {
                                            if (!opp.isEma50Valid) append("EMA50 N/A ")
                                            if (!opp.isEma200Valid) append("EMA200 N/A")
                                        }.trim(),
                                        color = Amber400,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            val volLabel = when (opp.volumeDataQuality) {
                                VolumeDataQuality.VALID_REAL -> if (isFa) "حجم واقعی" else "Real Vol"
                                VolumeDataQuality.TICK_ONLY -> if (isFa) "تیک‌حجم" else "Tick Vol"
                                VolumeDataQuality.MISSING_OR_ZERO -> if (isFa) "بدون حجم" else "No Vol"
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(AppSurfaceVariant)
                                    .border(1.dp, AppBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = volLabel,
                                    color = AppTextSecondary,
                                    fontSize = 10.5.sp,
                                    fontFamily = MinimalPersianFontFamily
                                )
                            }
                        }

                        if (opp.macroAlertSummary.isNotBlank()) {
                            Text(
                                text = "⚡ ${opp.macroAlertSummary}",
                                color = Amber400,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }

                        if (opp.sessionBadge.isNotBlank() || opp.atrSpikeRatio >= 2.2) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (opp.sessionBadge.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Amber400.copy(alpha = 0.14f))
                                            .border(1.dp, Amber400.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = opp.sessionBadge,
                                            color = Amber400,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                                if (opp.atrSpikeRatio >= 2.2) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(AppBearish.copy(alpha = 0.14f))
                                            .border(1.dp, AppBearish.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = if (isFa) "جهش نوسان خبری (${String.format(Locale.US, "%.1fx ATR", opp.atrSpikeRatio)})"
                                            else "News Volatility Spike (${String.format(Locale.US, "%.1fx ATR", opp.atrSpikeRatio)})",
                                            color = AppBearish,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                            }
                        }

                        // TIER 2: Key Actionable Levels Grid (Entry / SL / TP1 / TP2 / R:R + Invalidation & Expiry)
                        if (!isNoTrade) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AppSurfaceVariant)
                                    .border(1.dp, AppBorder, RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(if (isFa) "ورود" else "Entry", color = AppTextSecondary, fontSize = 11.sp, fontFamily = MinimalPersianFontFamily)
                                        Text(opp.entryPrice, color = AppText, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(if (isFa) "SL (ATR)" else "Stop Loss", color = AppBearish, fontSize = 11.sp, fontFamily = MinimalPersianFontFamily)
                                        Text(opp.stopLoss, color = AppBearish, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("TP1 (50%)", color = AppBullish, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text(opp.tp1, color = AppBullish, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("TP2 (30%)", color = AppBullish, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text(opp.tp2, color = AppBullish, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("R:R", color = Amber400, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text(opp.riskReward, color = Amber400, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                }

                                val invFormatted = if (opp.invalidationValue > 0.0) {
                                    if (opp.symbol.contains("IRT")) String.format(Locale.US, "%,.0f ت", opp.invalidationValue)
                                    else if (opp.invalidationValue < 1.0) String.format(Locale.US, "$%.4f", opp.invalidationValue)
                                    else String.format(Locale.US, "$%,.2f", opp.invalidationValue)
                                } else opp.stopLoss

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (isFa) "ابطال ایده: $invFormatted" else "Invalidation: $invFormatted",
                                        color = AppBearish,
                                        fontSize = 11.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                    Text(
                                        text = if (isFa) "انقضای سفارش: ${opp.expiryBars} کندل" else "Expiry: ${opp.expiryBars} bars",
                                        color = AppTextSecondary,
                                        fontSize = 11.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }
                        } else {
                            // Clear NO_TRADE explanation
                            opp.passedConditions.firstOrNull()?.let { reason ->
                                Text(
                                    text = reason,
                                    color = AppTextSecondary,
                                    fontSize = 11.5.sp,
                                    fontFamily = MinimalPersianFontFamily
                                )
                            }
                        }

                        // TIER 3: Collapsible Expectancy / OOS / Indicators / Checklist
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .background(AppSurfaceVariant.copy(alpha = 0.6f))
                                .clickable { showDetails = !showDetails }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val oosExpStr = opp.oosExpectancyR?.let { String.format(Locale.US, "%+.2fR", it) } ?: "--"
                            val expStr = opp.backtestExpectancyR?.let { String.format(Locale.US, "%+.2fR", it) } ?: "--"
                            Text(
                                text = if (isFa) "جزئیات آماری و اندیکاتورها (Exp: $expStr | OOS: $oosExpStr)"
                                else "Stats & Checklist (Exp: $expStr | OOS: $oosExpStr)",
                                color = AppAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = MinimalPersianFontFamily
                            )
                            Icon(
                                imageVector = if (showDetails) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                contentDescription = if (isFa) "نمایش یا بستن جزئیات" else "Toggle details",
                                tint = AppAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        AnimatedVisibility(visible = showDetails) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                // Backtest OOS + OHLCV Indicator Telemetry Strip
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(AppSurfaceVariant)
                                        .border(1.dp, AppBorder, RoundedCornerShape(8.dp))
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val expText = opp.backtestExpectancyR?.let { String.format(Locale.US, "%+.2fR", it) } ?: "--"
                                    val oosText = if (opp.oosWinRate != null) {
                                        "${String.format(Locale.US, "%.0f%%", opp.oosWinRate)} (${opp.oosTrades})"
                                    } else "--"
                                    val winRateText = if (opp.backtestWinRate != null) {
                                        "${String.format(Locale.US, "%.1f%%", opp.backtestWinRate)} (${opp.backtestTrades})"
                                    } else {
                                        if (isFa) "داده کم" else "N/A"
                                    }
                                    val pfText = opp.backtestProfitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "--"

                                    AuditStatChip(
                                        label = "Expectancy",
                                        value = expText,
                                        valueColor = if ((opp.backtestExpectancyR ?: 0.0) > 0.0) AppBullish else Amber400
                                    )
                                    AuditStatChip(
                                        label = "OOS WR",
                                        value = oosText,
                                        valueColor = if ((opp.oosExpectancyR ?: 0.0) > 0.0) AppBullish else Amber400
                                    )
                                    AuditStatChip(
                                        label = if (isFa) "Win Rate کل" else "Total WR",
                                        value = winRateText,
                                        valueColor = if ((opp.backtestWinRate ?: 0.0) >= 45.0) AppBullish else Amber400
                                    )
                                    AuditStatChip(
                                        label = "PF",
                                        value = pfText,
                                        valueColor = if ((opp.backtestProfitFactor ?: 0.0) >= 1.2) AppBullish else AppText
                                    )
                                    AuditStatChip(
                                        label = "RSI(14)",
                                        value = String.format(Locale.US, "%.1f", opp.rsiValue),
                                        valueColor = AppText
                                    )
                                    AuditStatChip(
                                        label = "ADX(14)",
                                        value = String.format(Locale.US, "%.1f", opp.adxValue),
                                        valueColor = if (opp.adxValue >= 20.0) AppBullish else AppTextSecondary
                                    )
                                    AuditStatChip(
                                        label = "ATR%",
                                        value = String.format(Locale.US, "%.2f%%", opp.atrPercent),
                                        valueColor = AppText
                                    )
                                    AuditStatChip(
                                        label = "HTF",
                                        value = opp.htfBias,
                                        valueColor = AppAccent
                                    )
                                }

                                if (opp.isDualConfirmed) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(AppBullish.copy(alpha = 0.12f))
                                            .border(0.8.dp, AppBullish.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            if (isFa) "همگرایی چندتایم‌فریمی: ${opp.divergenceType} • ${opp.structureBreakType}"
                                            else "MTF Confirmed: ${opp.divergenceType} • ${opp.structureBreakType}",
                                            color = AppBullish,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }

                                val gb = opp.groupBreakdown
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(AppSurfaceVariant)
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = "Structure ${gb.marketStructureScore} • Liq ${gb.liquidityScore} • Trend ${gb.trendScore} • Mom ${gb.momentumScore} • Entry ${gb.entryQualityScore} • Cond ${gb.marketConditionsScore}",
                                        color = AppText,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    if (opp.invalidationReason.isNotBlank()) {
                                        Text(
                                            text = opp.invalidationReason,
                                            color = AppBearish,
                                            fontSize = 10.5.sp,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    opp.passedConditions.forEach { cond ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = AppBullish, modifier = Modifier.size(14.dp))
                                            Text(cond, color = AppText, fontSize = 11.sp, fontFamily = MinimalPersianFontFamily)
                                        }
                                    }
                                }
                            }
                        }

                        // Footer: Real OHLCV Source + Action Buttons
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "${opp.dataSource} • ${opp.scannedAt}",
                                color = AppTextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onOpenBacktestLab(opp.symbol, opp.timeframe) },
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, AppAccent.copy(alpha = 0.5f)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("scanner_backtest_${opp.id}")
                                ) {
                                    Text(
                                        if (isFa) "بک‌تست" else "Backtest",
                                        color = AppAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }

                                if (!isNoTrade) {
                                    OutlinedButton(
                                        onClick = { onOpenRiskCalculator(opp) },
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Amber400.copy(alpha = 0.5f)),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text(
                                            if (isFa) "ریسک" else "Risk",
                                            color = Amber400,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }

                                Button(
                                    onClick = { onSelectOpportunity(opp) },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppAccent),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("scanner_open_chart_${opp.id}")
                                ) {
                                    Icon(Icons.Filled.CandlestickChart, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (isFa) "چارت" else "Chart",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }

                                if (!isNoTrade) {
                                    val isSendingThis = quickExecutionStatus is QuickExecutionStatus.Sending &&
                                        quickExecutionStatus.symbol.contains(opp.symbol.replace("/", ""), ignoreCase = true)
                                    OutlinedIconButton(
                                        onClick = { onSendOrder(opp) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("scanner_edit_order_${opp.id}")
                                    ) {
                                        Icon(
                                            Icons.Filled.Tune,
                                            contentDescription = if (isFa) "ویرایش جزئیات سفارش" else "Edit Order Details",
                                            tint = AppTextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }

                                    Button(
                                        onClick = { onQuickExecute(opp) },
                                        enabled = quickExecutionStatus !is QuickExecutionStatus.Sending,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isLong) AppBullish else AppBearish
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .weight(1.35f)
                                            .minimumInteractiveComponentSize()
                                            .testTag("scanner_quick_execute_${opp.id}")
                                    ) {
                                        if (isSendingThis) {
                                            CircularProgressIndicator(
                                                color = Color.White,
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        } else {
                                            Icon(
                                                Icons.Filled.Bolt,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                        }
                                        Text(
                                            if (isFa) "ورود سریع MT5" else "1-Tap MT5",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(100.dp))
    }
}

@Composable
private fun AuditStatChip(
    label: String,
    value: String,
    valueColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            color = AppTextSecondary,
            fontSize = 11.sp,
            fontFamily = MinimalPersianFontFamily
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}
