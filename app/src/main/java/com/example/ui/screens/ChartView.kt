package com.example.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.Candle
import com.example.FrostedGlassCard
import com.example.NobitexMarketItem
import com.example.NobitexOrderBook
import com.example.ScannerOpportunity
import com.example.StrategyParams
import com.example.TradingViewLiveChartCard
import com.example.network.DataFreshnessState
import com.example.network.ExchangeSource
import com.example.network.FreshnessStatus
import com.example.network.QuickExecutionStatus
import com.example.quant.QuantScannerEngine
import com.example.ui.theme.*
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

@Composable
fun ChartView(
    selectedAsset: String,
    price: String,
    tomanPrice: String,
    change: String,
    candles: List<Candle>,
    isLoadingCandles: Boolean,
    chartType: String,
    chartTimeframe: String,
    showEma: Boolean,
    showOrderBlocks: Boolean,
    showVolume: Boolean,
    isFa: Boolean,
    chartEngineMode: String = "BINANCE_TV_CLOUD",
    watchlistSymbols: List<String> = listOf("XAU/USD", "BTC", "ETH", "PAXG", "SOL", "USDT/IRT"),
    nobitexOrderBook: NobitexOrderBook? = null,
    nobitexMarkets: List<NobitexMarketItem> = emptyList(),
    dataFreshness: DataFreshnessState = DataFreshnessState(),
    selectedExchangeSource: ExchangeSource = ExchangeSource.AUTO,
    activeFeedError: String? = null,
    missingTwelveDataKey: Boolean = false,
    quickExecutionStatus: QuickExecutionStatus = QuickExecutionStatus.Idle,
    onSelectExchangeSource: (ExchangeSource) -> Unit = {},
    onToggleChartEngine: (String) -> Unit = {},
    activeOpportunity: ScannerOpportunity? = null,
    isExternalFullscreen: Boolean = false,
    onSelectAsset: (String) -> Unit,
    onSelectTimeframe: (String) -> Unit,
    onToggleChartType: () -> Unit,
    onToggleEma: () -> Unit,
    onToggleOrderBlocks: () -> Unit,
    onToggleVolume: () -> Unit,
    onOpenFullscreen: () -> Unit,
    onCloseFullscreen: () -> Unit,
    onOpenRiskCalculator: (ScannerOpportunity?) -> Unit,
    onOpenExecuteDialog: () -> Unit,
    onOpenOrderBook: (String) -> Unit = {},
    onSendOrder: (ScannerOpportunity) -> Unit,
    onQuickExecute: (ScannerOpportunity) -> Unit = onSendOrder
) {
    val assets = remember(watchlistSymbols, selectedAsset) {
        if (watchlistSymbols.contains(selectedAsset)) watchlistSymbols
        else watchlistSymbols + selectedAsset
    }
    var selectedSubTab by remember { mutableStateOf("Quote") }

    val numericPrice = remember(price) {
        val clean = price.replace("$", "").replace("تومان", "").replace("ت", "").replace(",", "").trim()
        clean.toDoubleOrNull() ?: 0.0
    }
    val isToman = selectedAsset == "USDT/IRT"
    val isPositive = !change.contains("-")

    val usdtTomanRate = remember(nobitexMarkets) {
        nobitexMarkets.find { it.symbol == "USDT/IRT" }?.priceToman ?: 0.0
    }
    val marketItem = remember(nobitexMarkets, selectedAsset) {
        nobitexMarkets.find { it.symbol == selectedAsset }
    }
    val matchingOb = remember(nobitexOrderBook, selectedAsset) {
        nobitexOrderBook?.takeIf {
            it.bestBid > 0.0 && it.bestAsk > 0.0 &&
                it.symbol.startsWith(selectedAsset.substringBefore("/"), ignoreCase = true)
        }
    }
    val liquidityCheck = remember(matchingOb) {
        QuantScannerEngine.checkOrderBookLiquidity(matchingOb)
    }

    val (dayLow, dayHigh) = remember(candles, marketItem, numericPrice, isToman, usdtTomanRate) {
        when {
            candles.isNotEmpty() -> {
                val recent = candles.takeLast(24)
                val minLow = recent.minOf { it.low }
                val maxHigh = recent.maxOf { it.high }
                minLow to maxHigh
            }
            marketItem != null && isToman && marketItem.dayHighToman > marketItem.dayLowToman -> {
                marketItem.dayLowToman to marketItem.dayHighToman
            }
            marketItem != null && !isToman && usdtTomanRate > 0.0 && marketItem.dayHighToman > marketItem.dayLowToman -> {
                (marketItem.dayLowToman / usdtTomanRate) to (marketItem.dayHighToman / usdtTomanRate)
            }
            else -> numericPrice to numericPrice
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(modifier = Modifier.height(2.dp))

        // 1. Asset Horizontal Strip (Institutional Monospace)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            assets.forEach { sym ->
                val isSel = selectedAsset == sym
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSel) IbkrBid.copy(alpha = 0.22f) else IbkrSurface)
                        .border(1.dp, if (isSel) IbkrBid else IbkrBorder, RoundedCornerShape(6.dp))
                        .clickable { onSelectAsset(sym) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = sym,
                        color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // 1.1 Active Exchange Selector Badge + Explicit Feed Error Notice
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isFa) "منبع:" else "Feed:",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontFamily = VazirmatnFontFamily
            )
            ExchangeSource.entries.filter { it != ExchangeSource.TWELVE_DATA }.forEach { src ->
                val isSel = selectedExchangeSource == src
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSel) IbkrBid.copy(alpha = 0.22f) else IbkrSurface)
                        .border(1.dp, if (isSel) IbkrBid else IbkrBorder, RoundedCornerShape(6.dp))
                        .clickable { onSelectExchangeSource(src) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isFa) src.labelFa else src.labelEn,
                        color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }
        }

        if (selectedAsset.contains("XAU", ignoreCase = true) || selectedAsset.equals("PAXG", ignoreCase = true)) {
            val goldSession = remember(selectedAsset) { QuantScannerEngine.evaluateGoldSession() }
            val sessionColor = when (goldSession.status) {
                QuantScannerEngine.GoldSessionStatus.LONDON_NY_OVERLAP -> Amber400
                QuantScannerEngine.GoldSessionStatus.WEEKEND_CLOSED -> IbkrRed
                else -> IbkrGreen
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(sessionColor.copy(alpha = 0.12f))
                    .border(1.dp, sessionColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isFa) "${goldSession.labelFa} • اسپرد کمتر / نوسان تمیز" else "${goldSession.labelEn}",
                    color = sessionColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily
                )
                Text(
                    text = if (isFa) "100oz/Lot" else "100oz/Lot",
                    color = IbkrTextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (!activeFeedError.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(IbkrRed.copy(alpha = 0.12f))
                    .border(1.dp, IbkrRed.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "⚠️ $activeFeedError",
                    color = IbkrRed,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily
                )
            }
        }

        // 2. IBKR Professional Quote Header (From Screenshot 6)
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = IbkrBid
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Top Row: Big Price + Bid/Ask Spread Box
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    // Left: Big Price & Change %
                    Column {
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = price,
                                color = IbkrTextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            if (isToman) {
                                Text("تومان", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = change,
                                color = if (isPositive) IbkrGreen else IbkrRed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace
                            )
                            if (tomanPrice.isNotEmpty() && !isToman) {
                                Text(
                                    text = "≈ $tomanPrice",
                                    color = IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    // Right: Real OrderBook Ask / Bid Stack (Zero fake 1.0003 multipliers)
                    Column(horizontalAlignment = Alignment.End) {
                        val askText = if (matchingOb != null) {
                            "${NumberFormat.getNumberInstance(Locale.US).format(matchingOb.bestAsk.toLong())} ت"
                        } else "--"
                        val bidText = if (matchingOb != null) {
                            "${NumberFormat.getNumberInstance(Locale.US).format(matchingOb.bestBid.toLong())} ت"
                        } else "--"
                        val spreadText = if (matchingOb != null) {
                            String.format(Locale.US, "Spread %.2f%%", liquidityCheck.spreadPct)
                        } else if (isFa) {
                            "اسپرد: ناموجود"
                        } else {
                            "Spread: N/A"
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "Ask", color = IbkrAsk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = askText,
                                color = IbkrAsk,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "Bid", color = IbkrBid, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = bidText,
                                color = IbkrBid,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(
                            text = spreadText,
                            color = if (matchingOb != null && !liquidityCheck.isLiquid) Amber400 else IbkrTextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // Wide Spread Warning Pill
                if (matchingOb != null && !liquidityCheck.isLiquid) {
                    Text(
                        text = if (isFa) liquidityCheck.warningFa else liquidityCheck.warningEn,
                        color = Amber400,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = VazirmatnFontFamily
                    )
                }

                // Middle Row: Honest Data Freshness & Range Header
                val statusColor = when (dataFreshness.status) {
                    FreshnessStatus.LIVE -> IbkrGreen
                    FreshnessStatus.STALE -> Amber400
                    FreshnessStatus.OFFLINE -> IbkrRed
                }
                val statusText = when (dataFreshness.status) {
                    FreshnessStatus.LIVE -> if (isFa) "فید زنده • ${dataFreshness.source}" else "Live • ${dataFreshness.source}"
                    FreshnessStatus.STALE -> if (isFa) "داده قدیمی (${dataFreshness.minutesOld()}m)" else "Stale (${dataFreshness.minutesOld()}m)"
                    FreshnessStatus.OFFLINE -> if (isFa) "آفلاین • بدون اتصال" else "Offline • No feed"
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = statusText,
                            color = statusColor,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    Text(
                        text = if (isFa) "محدوده نوسان کندلی" else "Candle Range",
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }

                // Range Slider
                TodayRangeBar(
                    low = dayLow,
                    high = dayHigh,
                    current = numericPrice,
                    isToman = isToman
                )
            }
        }

        // 3. Sub-tabs (Quote, Analysis, Order Book)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(IbkrSurface)
                .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("Quote", "Analysis", "Order Book").forEach { tab ->
                val isSel = selectedSubTab == tab
                val tabTag = when (tab) {
                    "Quote" -> "chart_subtab_quote"
                    "Analysis" -> "chart_subtab_analysis"
                    else -> "chart_subtab_orderbook"
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag(tabTag)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSel) IbkrBid.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { selectedSubTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (tab) {
                            "Quote" -> if (isFa) "قیمت و چارت" else "Quote"
                            "Analysis" -> if (isFa) "تحلیل کوانت" else "Analysis"
                            else -> if (isFa) "دفتر سفارشات" else "Order Book"
                        },
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }
        }

        when (selectedSubTab) {
            "Quote" -> {
                // Active Opportunity Banner (if routed from Scanner)
                activeOpportunity?.let { opp ->
                    val isLong = opp.direction == "LONG"
                    val badgeColor = if (isLong) IbkrGreen else IbkrRed
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(IbkrSurfaceVariant)
                            .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .background(badgeColor.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(opp.direction, color = badgeColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                }
                                Text(
                                    text = "${opp.divergenceType} (${opp.timeframe})",
                                    color = IbkrTextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = VazirmatnFontFamily
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "R:R ${opp.riskReward}",
                                    color = IbkrBid,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                IconButton(
                                    onClick = { onSendOrder(opp) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("chart_edit_order_button")
                                ) {
                                    Icon(
                                        Icons.Filled.Tune,
                                        contentDescription = if (isFa) "ویرایش جزئیات سفارش" else "Edit Order",
                                        tint = IbkrTextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                val isSending = quickExecutionStatus is QuickExecutionStatus.Sending
                                Button(
                                    onClick = { onQuickExecute(opp) },
                                    enabled = !isSending,
                                    colors = ButtonDefaults.buttonColors(containerColor = badgeColor),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("chart_quick_execute_button")
                                ) {
                                    if (isSending) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                    } else {
                                        Icon(
                                            Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(2.dp))
                                    }
                                    Text(
                                        if (isFa) "ورود سریع MT5" else "1-Tap MT5",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = VazirmatnFontFamily
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Dual Engine TradingView Chart Card
                TradingViewLiveChartCard(
                    asset = selectedAsset,
                    currentPrice = price,
                    tomanPrice = tomanPrice,
                    candles = candles,
                    isLoading = isLoadingCandles,
                    chartType = chartType,
                    chartTimeframe = chartTimeframe,
                    showEma = showEma,
                    showOrderBlocks = showOrderBlocks,
                    showVolume = showVolume,
                    isFa = isFa,
                    chartEngineMode = chartEngineMode,
                    selectedExchangeSource = selectedExchangeSource,
                    activeFeedError = activeFeedError,
                    onToggleChartEngine = onToggleChartEngine,
                    activeOpportunity = activeOpportunity,
                    isExternalFullscreen = isExternalFullscreen,
                    onOpenFullscreen = onOpenFullscreen,
                    onCloseFullscreen = onCloseFullscreen,
                    onSelectTimeframe = onSelectTimeframe,
                    onToggleChartType = onToggleChartType,
                    onToggleEma = onToggleEma,
                    onToggleOrderBlocks = onToggleOrderBlocks,
                    onToggleVolume = onToggleVolume,
                    onSelectAsset = onSelectAsset,
                    onOpenRiskCalculator = onOpenRiskCalculator,
                    onSendOpportunityOrder = onSendOrder
                )

                // 5. Quick Institutional Trading Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onOpenRiskCalculator(activeOpportunity) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = IbkrTextPrimary),
                        border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrBorder))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("📐", fontSize = 11.sp)
                            Text(if (isFa) "محاسبه ریسک" else "Risk Calc", fontSize = 11.sp, fontFamily = VazirmatnFontFamily, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Button(
                        onClick = onOpenExecuteDialog,
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("chart_execute_paper_order_button"),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = IbkrBid)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.FlashOn, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text(if (isFa) "ثبت سفارش آزمایشی" else "Trade Order", fontSize = 11.5.sp, fontFamily = VazirmatnFontFamily, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }

            "Analysis" -> {
                ChartQuantAnalysisPanel(
                    selectedAsset = selectedAsset,
                    chartTimeframe = chartTimeframe,
                    candles = candles,
                    isLoadingCandles = isLoadingCandles,
                    activeOpportunity = activeOpportunity,
                    isToman = isToman,
                    isFa = isFa,
                    onOpenRiskCalculator = onOpenRiskCalculator,
                    onOpenExecuteDialog = onOpenExecuteDialog,
                    onSendOrder = onSendOrder,
                    onQuickExecute = onQuickExecute
                )
            }

            else -> {
                ChartOrderBookPanel(
                    selectedAsset = selectedAsset,
                    price = price,
                    dayLow = dayLow,
                    dayHigh = dayHigh,
                    isToman = isToman,
                    matchingOb = matchingOb,
                    liquidityCheck = liquidityCheck,
                    dataFreshness = dataFreshness,
                    isFa = isFa,
                    onOpenFullOrderBook = { onOpenOrderBook(selectedAsset) },
                    onOpenExecuteDialog = onOpenExecuteDialog
                )
            }
        }

        Spacer(modifier = Modifier.height(80.dp))
    }
}

@Composable
private fun ChartQuantAnalysisPanel(
    selectedAsset: String,
    chartTimeframe: String,
    candles: List<Candle>,
    isLoadingCandles: Boolean,
    activeOpportunity: ScannerOpportunity?,
    isToman: Boolean,
    isFa: Boolean,
    onOpenRiskCalculator: (ScannerOpportunity?) -> Unit,
    onOpenExecuteDialog: () -> Unit,
    onSendOrder: (ScannerOpportunity) -> Unit,
    onQuickExecute: (ScannerOpportunity) -> Unit
) {
    val analysisSnapshot = remember(candles, selectedAsset, chartTimeframe) {
        val closed = QuantScannerEngine.dropUnclosedTrailingCandle(candles, chartTimeframe)
        if (closed.size < 30) null
        else {
            val closes = closed.map { it.close }
            val ema20 = QuantScannerEngine.emaSeries(closes, 20)
            val ema50 = QuantScannerEngine.emaSeries(closes, min(50, closes.size))
            val ema200 = QuantScannerEngine.emaSeries(closes, min(200, closes.size))
            val rsi = QuantScannerEngine.wilderRsiSeries(closes, 14)
            val atr = QuantScannerEngine.wilderAtrSeries(closed, 14)
            val adx = QuantScannerEngine.wilderAdxSeries(closed, 14)
            val volRatio = QuantScannerEngine.volumeRatioSeries(closed, 20)
            val swings = QuantScannerEngine.findConfirmedSwings(closed, 3, 3)
            val htfCtx = QuantScannerEngine.evaluateHtfContext(closed, QuantScannerEngine.htfFor(chartTimeframe))
            val eval = QuantScannerEngine.evaluateBarConfluence(
                candles = closed,
                index = closed.lastIndex,
                htfContext = htfCtx,
                ema20 = ema20,
                ema50 = ema50,
                ema200 = ema200,
                rsi = rsi,
                atr = atr,
                adx = adx,
                volRatio = volRatio,
                allSwings = swings,
                params = StrategyParams()
            )
            Pair(eval, Triple(ema20.lastOrNull() ?: 0.0, ema50.lastOrNull() ?: 0.0, htfCtx))
        }
    }

    fun fmtPx(v: Double): String {
        if (v <= 0.0) return "--"
        return when {
            isToman -> String.format(Locale.US, "%,.0f ت", v)
            v < 1.0 -> String.format(Locale.US, "$%.4f", v)
            else -> String.format(Locale.US, "$%,.2f", v)
        }
    }

    FrostedGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chart_analysis_panel"),
        accentGlow = IbkrBid
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (isFa) "تحلیل کوانت زنده روی کندل بسته‌شده" else "Live Closed-Bar Quant Analysis",
                        color = IbkrTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                    Text(
                        text = "$selectedAsset • ${chartTimeframe.uppercase()} (${candles.size} bars)",
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Icon(Icons.Filled.Analytics, contentDescription = null, tint = IbkrBid, modifier = Modifier.size(20.dp))
            }

            if (analysisSnapshot == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(IbkrSurfaceVariant)
                        .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isLoadingCandles) {
                            if (isFa) "در حال دریافت کندل‌های لحظه‌ای برای محاسبه اندیکاتورها..." else "Loading live candles for indicator calculation..."
                        } else {
                            if (isFa) "برای محاسبه دقیق EMA/RSI/ADX حداقل ۳۰ کندل بسته‌شده نیاز است (فعلاً ${candles.size} کندل)."
                            else "At least 30 closed candles are required for Quant indicators (currently ${candles.size})."
                        },
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            } else {
                val (eval, extras) = analysisSnapshot
                val (ema20Val, ema50Val, htfCtx) = extras
                val dirColor = when (eval.direction) {
                    "LONG" -> IbkrGreen
                    "SHORT" -> IbkrRed
                    else -> Amber400
                }
                val regimeLabel = when (eval.regime) {
                    QuantScannerEngine.MarketRegime.TRENDING_BULL -> if (isFa) "روند صعودی (Bull Trend)" else "Bullish Trend"
                    QuantScannerEngine.MarketRegime.TRENDING_BEAR -> if (isFa) "روند نزولی (Bear Trend)" else "Bearish Trend"
                    QuantScannerEngine.MarketRegime.RANGING -> if (isFa) "بازار رنج / خنثی (Ranging)" else "Ranging"
                }

                // Signal Summary Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(dirColor.copy(alpha = 0.12f))
                        .border(1.dp, dirColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${eval.direction} • ${eval.playbook.name}",
                            color = dirColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = regimeLabel,
                            color = IbkrTextSecondary,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "${eval.score}/100",
                            color = IbkrTextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "HTF: ${htfCtx.bias}",
                            color = IbkrBid,
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // Quantitative KPI Grid (EMA 20 vs 50, RSI, ADX, ATR%)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuantKpiBox(
                        title = "RSI (14)",
                        value = String.format(Locale.US, "%.1f", eval.rsi),
                        valueColor = when {
                            eval.rsi >= 70.0 -> IbkrRed
                            eval.rsi <= 30.0 -> IbkrGreen
                            else -> IbkrTextPrimary
                        },
                        modifier = Modifier.weight(1f)
                    )
                    QuantKpiBox(
                        title = "ADX (14)",
                        value = String.format(Locale.US, "%.1f", eval.adx),
                        valueColor = if (eval.adx >= 22.0) IbkrGreen else IbkrTextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    QuantKpiBox(
                        title = "ATR %",
                        value = String.format(Locale.US, "%.2f%%", eval.atrPct),
                        valueColor = Amber400,
                        modifier = Modifier.weight(1f)
                    )
                    QuantKpiBox(
                        title = "EMA 20/50",
                        value = if (ema20Val >= ema50Val) "BULL" else "BEAR",
                        valueColor = if (ema20Val >= ema50Val) IbkrGreen else IbkrRed,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Trade Plan Box (Entry / SL / TP1 / TP2 / R:R)
                val targetOpp = activeOpportunity ?: if (eval.direction != "NO_TRADE") {
                    ScannerOpportunity(
                        id = "${selectedAsset}_${chartTimeframe}_LIVE",
                        symbol = selectedAsset,
                        timeframe = chartTimeframe,
                        direction = eval.direction,
                        entryPrice = fmtPx(eval.suggestedEntryPrice),
                        stopLoss = fmtPx(eval.stopLossPrice),
                        tp1 = fmtPx(eval.tp1Price),
                        tp2 = fmtPx(eval.tp2Price),
                        tp3 = fmtPx(eval.tp3Price),
                        riskReward = "1:${String.format(Locale.US, "%.1f", eval.riskRewardRatio)}",
                        confluenceScore = eval.score,
                        grade = if (eval.score >= 76) "A+ GRADE" else "B GRADE",
                        passedConditions = eval.passedConditions,
                        scannedAt = "LIVE",
                        divergenceType = eval.divergenceLabel.ifBlank { eval.playbook.name },
                        structureBreakType = eval.structureLabel,
                        entryPriceValue = eval.suggestedEntryPrice,
                        stopLossValue = eval.stopLossPrice,
                        tp1Value = eval.tp1Price,
                        tp2Value = eval.tp2Price,
                        tp3Value = eval.tp3Price,
                        riskRewardNumeric = eval.riskRewardRatio,
                        playbook = eval.playbook.name,
                        suggestedOrderType = eval.suggestedOrderType
                    )
                } else null

                if (eval.suggestedEntryPrice > 0.0 && eval.stopLossPrice > 0.0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(IbkrSurfaceVariant)
                            .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (isFa) "ورود" else "Entry", color = IbkrTextSecondary, fontSize = 10.sp, fontFamily = VazirmatnFontFamily)
                            Text(fmtPx(eval.suggestedEntryPrice), color = IbkrTextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("SL", color = IbkrRed, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            Text(fmtPx(eval.stopLossPrice), color = IbkrRed, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("TP1", color = IbkrGreen, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            Text(fmtPx(eval.tp1Price), color = IbkrGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("R:R", color = Amber400, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            Text("1:${String.format(Locale.US, "%.1f", eval.riskRewardRatio)}", color = Amber400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                if (eval.passedConditions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (isFa) "شرایط تایید‌شده ساختار:" else "Confirmed Structure Rules:",
                            color = IbkrTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = VazirmatnFontFamily
                        )
                        eval.passedConditions.take(5).forEach { cond ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = IbkrGreen, modifier = Modifier.size(13.dp))
                                Text(cond, color = IbkrTextPrimary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onOpenRiskCalculator(targetOpp) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrBorder))
                    ) {
                        Text(if (isFa) "محاسبه ریسک" else "Risk Calc", fontSize = 11.sp, color = IbkrTextPrimary, fontFamily = VazirmatnFontFamily)
                    }
                    if (targetOpp != null) {
                        Button(
                            onClick = { onQuickExecute(targetOpp) },
                            modifier = Modifier.weight(1.2f),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = dirColor)
                        ) {
                            Text(if (isFa) "ورود سریع MT5" else "1-Tap MT5", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, fontFamily = VazirmatnFontFamily)
                        }
                    } else {
                        Button(
                            onClick = onOpenExecuteDialog,
                            modifier = Modifier.weight(1.2f),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = IbkrBid)
                        ) {
                            Text(if (isFa) "ثبت سفارش آزمایشی" else "Trade Order", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, fontFamily = VazirmatnFontFamily)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuantKpiBox(
    title: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(IbkrSurfaceVariant)
            .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(title, color = IbkrTextSecondary, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace)
        Text(value, color = valueColor, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun ChartOrderBookPanel(
    selectedAsset: String,
    price: String,
    dayLow: Double,
    dayHigh: Double,
    isToman: Boolean,
    matchingOb: NobitexOrderBook?,
    liquidityCheck: QuantScannerEngine.LiquidityCheckResult,
    dataFreshness: DataFreshnessState,
    isFa: Boolean,
    onOpenFullOrderBook: () -> Unit,
    onOpenExecuteDialog: () -> Unit
) {
    fun fmtVal(v: Double): String {
        if (v <= 0.0) return "--"
        return when {
            isToman -> String.format(Locale.US, "%,.0f ت", v)
            v < 1.0 -> String.format(Locale.US, "$%.4f", v)
            else -> String.format(Locale.US, "$%,.2f", v)
        }
    }

    FrostedGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chart_orderbook_panel"),
        accentGlow = IbkrBid
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (isFa) "دفتر سفارشات و نقدینگی ($selectedAsset)" else "Order Book & Liquidity ($selectedAsset)",
                        color = IbkrTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                    Text(
                        text = dataFreshness.source.ifBlank { if (isFa) "فید زنده بازار" else "Live Market Feed" },
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
                Icon(Icons.Filled.ViewList, contentDescription = null, tint = IbkrBid, modifier = Modifier.size(20.dp))
            }

            if (matchingOb != null && (matchingOb.bids.isNotEmpty() || matchingOb.asks.isNotEmpty())) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(IbkrSurfaceVariant)
                        .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Bid: ${String.format(Locale.US, "%,.0f", matchingOb.bestBid)}",
                        color = IbkrBid,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Spread: ${String.format(Locale.US, "%.2f%%", liquidityCheck.spreadPct)}",
                        color = if (liquidityCheck.isLiquid) IbkrGreen else Amber400,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Ask: ${String.format(Locale.US, "%,.0f", matchingOb.bestAsk)}",
                        color = IbkrAsk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Asks (sell wall)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isFa) "صف فروش (Asks)" else "Asks",
                        color = IbkrAsk,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = VazirmatnFontFamily
                    )
                    matchingOb.asks.take(6).reversed().forEach { entry ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(4.dp))
                                .background(IbkrSurfaceVariant)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(entry.depthPercent.coerceIn(0.08f, 1f))
                                    .background(IbkrRed.copy(alpha = 0.16f))
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%,.0f ت", entry.price),
                                    color = IbkrAsk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%.3f", entry.volume),
                                    color = IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }

                // Bids (buy wall)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isFa) "صف خرید (Bids)" else "Bids",
                        color = IbkrBid,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = VazirmatnFontFamily
                    )
                    matchingOb.bids.take(6).forEach { entry ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(4.dp))
                                .background(IbkrSurfaceVariant)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(entry.depthPercent.coerceIn(0.08f, 1f))
                                    .background(IbkrGreen.copy(alpha = 0.16f))
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%,.0f ت", entry.price),
                                    color = IbkrBid,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%.3f", entry.volume),
                                    color = IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(IbkrSurfaceVariant)
                        .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isFa) "نمای لحظه‌ای بازار و محدوده نوسان واقعی" else "Live Quote & Real Range Summary",
                        color = IbkrTextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (isFa) "قیمت فعلی:" else "Last Price:", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                        Text(price, color = IbkrTextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (isFa) "کف / سقف نوسان:" else "Low / High:", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                        Text("${fmtVal(dayLow)} — ${fmtVal(dayHigh)}", color = IbkrTextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(
                        text = if (isFa) "عمق صف خرید/فروش (DOM) به صورت زنده برای جفت‌ارزهای تومانی نوبیتکس نمایش داده می‌شود؛ برای اونس طلا یا کریپتوی جهانی از نقدینگی اسپات XAUT/PAXG استفاده می‌گردد."
                        else "Live DOM levels are provided by Nobitex IRT markets; global spot Gold/Crypto liquidity is streamed directly via exchange feeds.",
                        color = IbkrTextSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenFullOrderBook,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chart_open_full_orderbook_button"),
                    shape = RoundedCornerShape(8.dp),
                    border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrBorder))
                ) {
                    Text(
                        if (isFa) "باز کردن دفتر سفارش کامل" else "Full Order Book",
                        fontSize = 11.sp,
                        color = IbkrTextPrimary,
                        fontFamily = VazirmatnFontFamily
                    )
                }
                Button(
                    onClick = onOpenExecuteDialog,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = IbkrBid)
                ) {
                    Text(
                        if (isFa) "ثبت سفارش آزمایشی" else "Trade Order",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }
        }
    }
}

/**
 * Today's Range Slider Component from IBKR Mobile Screenshot 6.
 * Shows day low, day high, a gradient track, and a triangle marker indicating current position.
 */
@Composable
fun TodayRangeBar(
    low: Double,
    high: Double,
    current: Double,
    isToman: Boolean
) {
    val progress = if (high > low) {
        ((current - low) / (high - low)).toFloat().coerceIn(0.05f, 0.95f)
    } else 0.5f

    fun fmt(v: Double): String {
        return if (isToman) {
            String.format(Locale.US, "%,.0f", v)
        } else {
            if (v < 1.0) String.format(Locale.US, "%.4f", v)
            else String.format(Locale.US, "%,.2f", v)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackHeight = 4.dp.toPx()
                val trackY = size.height / 2f
                val cornerRadius = 2.dp.toPx()

                // Background Track
                drawRoundRect(
                    color = Color(0xFF232A36),
                    topLeft = Offset(0f, trackY - trackHeight / 2f),
                    size = androidx.compose.ui.geometry.Size(size.width, trackHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(cornerRadius, cornerRadius)
                )

                // Active Progress Track (Emerald Green)
                val activeWidth = size.width * progress
                drawRoundRect(
                    color = Color(0xFF30D158),
                    topLeft = Offset(0f, trackY - trackHeight / 2f),
                    size = androidx.compose.ui.geometry.Size(activeWidth, trackHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(cornerRadius, cornerRadius)
                )

                // Indicator Marker (Inverted white triangle)
                val markerX = size.width * progress
                val trianglePath = Path().apply {
                    moveTo(markerX - 4.dp.toPx(), 0f)
                    lineTo(markerX + 4.dp.toPx(), 0f)
                    lineTo(markerX, trackY - 2.dp.toPx())
                    close()
                }
                drawPath(path = trianglePath, color = Color.White)
            }
        }

        // Low & High Labels
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (low > 0.0) fmt(low) else "--",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = if (high > 0.0) fmt(high) else "--",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
