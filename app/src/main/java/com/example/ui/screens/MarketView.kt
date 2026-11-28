package com.example.ui.screens

import androidx.compose.animation.*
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.NobitexMarketItem
import com.example.NobitexOrderBook
import com.example.network.ApiKeyStatus
import com.example.network.DataFreshnessState
import com.example.network.ExchangeSource
import com.example.network.FreshnessStatus
import com.example.network.GoldDiagnosticsState
import com.example.network.GoldMarketType
import com.example.quant.MacroEventAlert
import com.example.quant.QuantScannerEngine
import com.example.ui.theme.*
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Watchlist View matching IBKR institutional tabular style.
 * Displays a global Exchange Source selector, DST-aware Gold session status, US Macro Calendar alerts,
 * XAU/USD Data Diagnostics & Quality Provenance, Dukascopy CSV/JSON archive import, and live orderbook/OHLCV.
 */
@Composable
fun MarketView(
    markets: List<NobitexMarketItem>,
    selectedAsset: String,
    serverPriority: String,
    isFa: Boolean,
    dataFreshness: DataFreshnessState = DataFreshnessState(),
    nobitexOrderBook: NobitexOrderBook? = null,
    selectedExchangeSource: ExchangeSource = ExchangeSource.AUTO,
    symbolFeedErrors: Map<String, String> = emptyMap(),
    missingTwelveDataKey: Boolean = false,
    goldDiagnostics: GoldDiagnosticsState = GoldDiagnosticsState(),
    isTestingGoldConnection: Boolean = false,
    dukascopyImportMessage: String? = null,
    goldMacroAlerts: List<MacroEventAlert> = emptyList(),
    onSelectExchangeSource: (ExchangeSource) -> Unit = {},
    onOpenAddCrypto: () -> Unit = {},
    onSelectAsset: (String) -> Unit,
    onNavigateToChart: (String) -> Unit,
    onOpenOrderBook: (String) -> Unit,
    onQuickOrder: (String) -> Unit,
    onTestGoldConnection: () -> Unit = {},
    onImportDukascopyFile: () -> Unit = {}
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedListTab by remember { mutableStateOf("Favorites") } // Favorites, Gold, Crypto, Toman
    var expandedSymbol by remember { mutableStateOf<String?>("XAU/USD") }
    val goldSession = remember(markets) { QuantScannerEngine.evaluateGoldSession() }

    val usdtTomanRate = remember(markets) {
        markets.find { it.symbol == "USDT/IRT" }?.priceToman ?: 0.0
    }

    val filteredMarkets = remember(markets, searchQuery, selectedListTab) {
        markets.filter { item ->
            val matchQuery = searchQuery.isEmpty() ||
                item.symbol.contains(searchQuery, ignoreCase = true) ||
                item.nameFa.contains(searchQuery, ignoreCase = true) ||
                item.nameEn.contains(searchQuery, ignoreCase = true)
            val matchTab = when (selectedListTab) {
                "Gold" -> item.symbol.contains("XAU", ignoreCase = true) || item.symbol.equals("PAXG", ignoreCase = true)
                "Crypto" -> !item.symbol.contains("IRT") && !item.symbol.contains("XAU", ignoreCase = true)
                "Toman" -> item.symbol.contains("IRT") || item.priceToman > 0.0
                else -> true
            }
            matchQuery && matchTab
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

        // 0. Live Data Freshness & Feed Status Banner
        val freshColor = when (dataFreshness.status) {
            FreshnessStatus.LIVE -> IbkrGreen
            FreshnessStatus.STALE -> Amber400
            FreshnessStatus.OFFLINE -> IbkrRed
        }
        val minsOld = dataFreshness.minutesOld()
        val freshText = when (dataFreshness.status) {
            FreshnessStatus.LIVE -> if (isFa) {
                "فید زنده متصل • ${dataFreshness.source} (${dataFreshness.lastUpdatedLabel})"
            } else {
                "Live Feed • ${dataFreshness.source} (${dataFreshness.lastUpdatedLabel})"
            }
            FreshnessStatus.STALE -> if (isFa) {
                "داده قدیمی (${minsOld.coerceAtLeast(1)} دقیقه پیش) • ${dataFreshness.source}"
            } else {
                "Stale Data (${minsOld.coerceAtLeast(1)}m ago) • ${dataFreshness.source}"
            }
            FreshnessStatus.OFFLINE -> if (isFa) {
                "عدم دریافت فید زنده • ${dataFreshness.errorDetail.ifBlank { serverPriority }}"
            } else {
                "Unavailable / Offline • ${dataFreshness.errorDetail.ifBlank { "No live exchange feed" }}"
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(freshColor.copy(alpha = 0.12f))
                .border(1.dp, freshColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(freshColor)
            )
            Text(
                text = freshText,
                color = freshColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily
            )
        }

        // 0.1 Global Exchange Source Selector Bar (governs Watchlist, Chart, Scanner & Backtest)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(IbkrSurface)
                .border(1.dp, IbkrBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isFa) "منبع داده قیمت، چارت و اسکنر:" else "Global Exchange Feed:",
                    color = IbkrTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily
                )
                Text(
                    text = if (isFa) selectedExchangeSource.labelFa else selectedExchangeSource.labelEn,
                    color = IbkrBid,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ExchangeSource.entries.forEach { source ->
                    val isSel = selectedExchangeSource == source
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("exchange_chip_${source.name.lowercase()}")
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) IbkrBid.copy(alpha = 0.22f) else IbkrSurfaceVariant)
                            .border(1.dp, if (isSel) IbkrBid else IbkrBorder, RoundedCornerShape(8.dp))
                            .clickable { onSelectExchangeSource(source) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isFa) source.labelFa else source.labelEn,
                            color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }
        }

        // 0.2 Gold Market Session Status Pill (7 DST-aware institutional session states)
        val goldSessionColor = when (goldSession.status) {
            QuantScannerEngine.GoldSessionStatus.LONDON_NY_OVERLAP -> Amber400
            QuantScannerEngine.GoldSessionStatus.LONDON,
            QuantScannerEngine.GoldSessionStatus.NEW_YORK -> IbkrGreen
            QuantScannerEngine.GoldSessionStatus.ASIA_LOW_LIQ -> IbkrBid
            QuantScannerEngine.GoldSessionStatus.DAILY_ROLLOVER_BREAK,
            QuantScannerEngine.GoldSessionStatus.US_HOLIDAY_REDUCED_LIQ -> Amber400
            QuantScannerEngine.GoldSessionStatus.WEEKEND_CLOSED -> IbkrRed
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(goldSessionColor.copy(alpha = 0.10f))
                .border(1.dp, goldSessionColor.copy(alpha = 0.40f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isFa) "طلا (XAU/USD): ${goldSession.labelFa}" else "Gold Session: ${goldSession.labelEn}",
                    color = goldSessionColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (isFa) "ریسک تازه‌کار ≤ ۰.۵٪" else "Risk Cap 0.5%",
                    color = IbkrTextSecondary,
                    fontSize = 11.sp,
                    fontFamily = VazirmatnFontFamily
                )
            }
            if (goldSession.nyTimeLabel.isNotBlank() || goldSession.londonTimeLabel.isNotBlank()) {
                Text(
                    text = "NY: ${goldSession.nyTimeLabel} • LDN: ${goldSession.londonTimeLabel}",
                    color = IbkrTextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        // 0.25 US Macro Calendar Proximity Alert Banner
        if (goldMacroAlerts.isNotEmpty()) {
            val topAlert = goldMacroAlerts.first()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Amber400.copy(alpha = 0.14f))
                    .border(1.dp, Amber400.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = Amber400, modifier = Modifier.size(15.dp))
                Text(
                    text = if (isFa) "هشدار خبر اقتصادی طلا: ${topAlert.messageFa}" else "Gold Macro Alert: ${topAlert.messageEn}",
                    color = Amber400,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily
                )
            }
        }

        // 0.28 Collapsible XAUUSD DATA DIAGNOSTICS Panel
        var showDiagnostics by remember { mutableStateOf(false) }
        val diagBorderColor = when {
            goldDiagnostics.isProxy -> Amber400
            goldDiagnostics.freshnessStatus == FreshnessStatus.LIVE -> IbkrGreen
            else -> IbkrBid
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("xauusd_diagnostics_card")
                .clip(RoundedCornerShape(10.dp))
                .background(IbkrSurface)
                .border(1.dp, diagBorderColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDiagnostics = !showDiagnostics },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isFa) "XAUUSD DATA DIAGNOSTICS • تشخیص کیفیت داده طلا" else "XAUUSD DATA DIAGNOSTICS",
                        color = diagBorderColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "${goldDiagnostics.actualSourceSymbol} • ${goldDiagnostics.sourceProvider} • ${if (isFa) goldDiagnostics.marketType.labelFa else goldDiagnostics.marketType.labelEn}",
                        color = IbkrTextSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
                Icon(
                    imageVector = if (showDiagnostics) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (isFa) "باز و بسته کردن تشخیص داده طلا" else "Toggle Gold Diagnostics",
                    tint = diagBorderColor
                )
            }

            if (goldDiagnostics.isProxy) {
                Text(
                    text = if (isFa) "⚠️ ${goldDiagnostics.proxyNoticeFa.ifBlank { "داده فعلی طلا از توکن جانشین XAUT/PAXG تامین شده است، نه اسپات مستقیم XAU/USD." }}"
                    else "⚠️ ${goldDiagnostics.proxyNoticeEn.ifBlank { "Using Crypto Proxy (XAUT/PAXG), NOT Spot XAU/USD." }}",
                    color = Amber400,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily
                )
            }

            AnimatedVisibility(visible = showDiagnostics) {
                val utcFmt = remember {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                }
                val lastCandleUtc = if (goldDiagnostics.lastCandleTimestampUtcMs > 0L) {
                    utcFmt.format(Date(goldDiagnostics.lastCandleTimestampUtcMs))
                } else "--"
                val isGoldLive = goldDiagnostics.freshnessStatus == FreshnessStatus.LIVE &&
                    goldDiagnostics.marketType != GoldMarketType.HISTORICAL_ARCHIVE
                val liveVsArchiveLabel = when {
                    goldDiagnostics.marketType == GoldMarketType.HISTORICAL_ARCHIVE ->
                        if (isFa) "آرشیو تاریخی (غيرزنده)" else "Historical Archive (Not Live)"
                    isGoldLive -> if (isFa) "زنده (Live)" else "Live"
                    goldDiagnostics.cacheStatus == com.example.network.CacheStateStatus.STALE_ON_ERROR ->
                        if (isFa) "کش منقضی (Stale)" else "Stale Cache"
                    else -> if (isFa) "آفلاین / ناموجود" else "Offline / Unavailable"
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    HorizontalDivider(color = IbkrBorder)
                    DiagnosticRow("Requested / Actual", "${goldDiagnostics.requestedSymbol} → ${goldDiagnostics.actualSourceSymbol}")
                    DiagnosticRow("Provider / Market", "${goldDiagnostics.sourceProvider} (${if (isFa) goldDiagnostics.marketType.labelFa else goldDiagnostics.marketType.labelEn})")
                    DiagnosticRow("Price Basis / Proxy", "${goldDiagnostics.priceBasis.name} • Proxy=${goldDiagnostics.isProxy}")
                    DiagnosticRow("Feed State", "$liveVsArchiveLabel • ${if (isFa) goldDiagnostics.cacheStatus.labelFa else goldDiagnostics.cacheStatus.labelEn}")
                    DiagnosticRow("API Key Status", if (isFa) goldDiagnostics.apiKeyStatus.labelFa else goldDiagnostics.apiKeyStatus.labelEn)
                    DiagnosticRow("Candles / Gaps", "Rx ${goldDiagnostics.receivedCandleCount} / Valid ${goldDiagnostics.validCandleCount} • Gaps ${goldDiagnostics.gapCount}")
                    DiagnosticRow("Last Candle UTC", "$lastCandleUtc (${goldDiagnostics.dataLatencyMs}ms)")
                    if (goldDiagnostics.dukascopyLoadedCount > 0) {
                        DiagnosticRow("Dukascopy Archive", "${goldDiagnostics.dukascopyLoadedCount} bars (${goldDiagnostics.dukascopyTimeframe})")
                    }
                    if (goldDiagnostics.ltfHtfMismatchNotice.isNotBlank()) {
                        Text(
                            text = "⚠️ ${goldDiagnostics.ltfHtfMismatchNotice}",
                            color = Amber400,
                            fontSize = 10.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    if (goldDiagnostics.lastErrorMessage.isNotBlank()) {
                        Text(
                            text = "⛔ ${goldDiagnostics.lastErrorMessage}",
                            color = IbkrRed,
                            fontSize = 10.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    if (goldDiagnostics.lastTestResultMessage.isNotBlank()) {
                        Text(
                            text = goldDiagnostics.lastTestResultMessage,
                            color = if (goldDiagnostics.lastTestSucceeded == true) IbkrGreen else Amber400,
                            fontSize = 10.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    if (!dukascopyImportMessage.isNullOrBlank()) {
                        Text(
                            text = dukascopyImportMessage,
                            color = IbkrBid,
                            fontSize = 10.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onTestGoldConnection,
                            enabled = !isTestingGoldConnection,
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, IbkrBid.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("test_gold_connection_button")
                        ) {
                            Text(
                                text = if (isTestingGoldConnection) (if (isFa) "در حال تست..." else "Testing...")
                                else (if (isFa) "تست اتصال طلا" else "Test Gold Feed"),
                                color = IbkrBid,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = VazirmatnFontFamily
                            )
                        }
                        OutlinedButton(
                            onClick = onImportDukascopyFile,
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Amber400.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("import_dukascopy_button")
                        ) {
                            Text(
                                text = if (isFa) "ایمپورت Dukascopy" else "Import Dukascopy",
                                color = Amber400,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = VazirmatnFontFamily
                            )
                        }
                    }
                }
            }
        }

        // 0.3 Pinned Exchange Symbol Error Banners (TwelveData warning removed for keyless Gold)

        if (symbolFeedErrors.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(IbkrRed.copy(alpha = 0.10f))
                    .border(1.dp, IbkrRed.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = if (isFa) "هشدار دریافت داده از منبع انتخابی (${selectedExchangeSource.labelFa}):"
                    else "Feed Unavailable on ${selectedExchangeSource.labelEn}:",
                    color = IbkrRed,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily
                )
                symbolFeedErrors.entries.take(4).forEach { (sym, msg) ->
                    Text(
                        text = "• $sym: $msg",
                        color = IbkrTextPrimary,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }
        }

        // 1. IBKR Watchlist Sub-Tabs (+, Favorites, Gold, Crypto, Toman)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(38.dp)
                    .testTag("add_watchlist_symbol_button")
                    .clip(RoundedCornerShape(8.dp))
                    .background(IbkrBidBg)
                    .border(1.dp, IbkrBid.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .clickable { onOpenAddCrypto() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = if (isFa) "افزودن ارز یا اونس طلا" else "Add Symbol",
                    tint = IbkrBid,
                    modifier = Modifier.size(18.dp)
                )
            }

            listOf(
                "Favorites" to (if (isFa) "همه منتخب‌ها" else "Favorites"),
                "Gold" to (if (isFa) "اونس طلا" else "Gold (XAU)"),
                "Crypto" to (if (isFa) "ارزهای دیجیتال" else "Crypto (USDT)"),
                "Toman" to (if (isFa) "بازار تومانی" else "Toman (IRT)")
            ).forEach { (tabKey, tabLabel) ->
                val isSel = selectedListTab == tabKey
                Column(
                    modifier = Modifier
                        .clickable { selectedListTab = tabKey }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = tabLabel,
                        color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = VazirmatnFontFamily
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(2.dp)
                            .background(if (isSel) IbkrBid else Color.Transparent)
                    )
                }
            }
        }

        // 2. Table Column Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IbkrSurface)
                .border(1.dp, IbkrBorder, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isFa) "نماد" else "Instrument",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily,
                modifier = Modifier.weight(2.0f)
            )
            Text(
                text = if (isFa) "آخرین" else "Last",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily,
                modifier = Modifier.weight(1.5f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End
            )
            Text(
                text = if (isFa) "تغییر" else "Change",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily,
                modifier = Modifier.weight(1.2f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End
            )
            Text(
                text = if (isFa) "تغییر %" else "Chg %",
                color = IbkrTextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily,
                modifier = Modifier.weight(1.3f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End
            )
        }

        // 3. Table Rows (or Honest Empty/Offline Card)
        if (filteredMarkets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp))
                    .background(IbkrSurface)
                    .border(1.dp, IbkrBorder, RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isFa) "داده‌ای برای این فیلتر از منبع «${selectedExchangeSource.labelFa}» دریافت نشد. منبع دیگری انتخاب کنید یا اتصال را بررسی نمایید."
                    else "No live ticker data received from ${selectedExchangeSource.labelEn}. Try another source or check network.",
                    color = IbkrTextSecondary,
                    fontSize = 12.sp,
                    fontFamily = VazirmatnFontFamily
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp))
                    .border(1.dp, IbkrBorder, RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp)),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                filteredMarkets.forEach { item ->
                    val isExpanded = expandedSymbol == item.symbol
                    val isSelected = selectedAsset == item.symbol
                    val isPos = item.dayChange >= 0
                    val color = if (isPos) IbkrGreen else IbkrRed
                    val isToman = item.symbol.contains("IRT")

                    val lastFormatted = if (isToman) {
                        NumberFormat.getNumberInstance(Locale.US).format(item.priceToman.toLong())
                    } else {
                        if (item.priceUsdt < 1.0) String.format(Locale.US, "%.4f", item.priceUsdt)
                        else String.format(Locale.US, "%,.2f", item.priceUsdt)
                    }

                    val changeFormatted = String.format(Locale.US, "%+.2f", item.dayChange * (if (isToman) item.priceToman else item.priceUsdt) * 0.01)
                    val pctFormatted = String.format(Locale.US, "%+.2f%%", item.dayChange)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) IbkrBid.copy(alpha = 0.08f) else IbkrSurface)
                            .clickable {
                                onSelectAsset(item.symbol)
                                expandedSymbol = if (isExpanded) null else item.symbol
                            }
                    ) {
                        // Main Compact Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(2.0f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = item.symbol,
                                        color = IbkrTextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) IbkrBid else Color.Transparent)
                                    )
                                }
                                val rowFeedLabel = when {
                                    isToman -> "NOBITEX • IRT"
                                    item.symbol.contains("XAU", ignoreCase = true) -> when {
                                        goldDiagnostics.isProxy -> if (isFa) "طلای جانشین (Proxy) • ${goldDiagnostics.actualSourceSymbol}" else "GOLD PROXY • ${goldDiagnostics.actualSourceSymbol}"
                                        selectedExchangeSource == ExchangeSource.META_API -> "MT5 BROKER • XAUUSD (CFD)"
                                        selectedExchangeSource == ExchangeSource.TWELVE_DATA -> "TWELVE DATA • XAU/USD Spot"
                                        selectedExchangeSource == ExchangeSource.OANDA -> "OANDA v20 • XAU_USD"
                                        selectedExchangeSource == ExchangeSource.DUKASCOPY -> "DUKASCOPY • Historical Archive"
                                        selectedExchangeSource == ExchangeSource.OKX -> "PROXY GOLD • OKX XAUT"
                                        selectedExchangeSource == ExchangeSource.BINANCE -> "PROXY GOLD • BINANCE PAXG"
                                        selectedExchangeSource == ExchangeSource.BYBIT -> "PROXY GOLD • BYBIT XAUT"
                                        selectedExchangeSource == ExchangeSource.KUCOIN -> "PROXY GOLD • KUCOIN PAXG"
                                        else -> "${goldDiagnostics.sourceProvider} • ${goldDiagnostics.actualSourceSymbol}"
                                    }
                                    item.symbol.equals("PAXG", ignoreCase = true) || item.symbol.equals("XAUT", ignoreCase = true) ->
                                        if (isFa) "توکن طلای کریپتو (Proxy)" else "CRYPTO GOLD PROXY"
                                    selectedExchangeSource == ExchangeSource.AUTO -> "GLOBAL SPOT • USDT"
                                    else -> "${selectedExchangeSource.labelEn.uppercase()} • USDT"
                                }
                                Text(
                                    text = rowFeedLabel,
                                    color = if (item.symbol.contains("XAU", ignoreCase = true)) Amber400 else IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }

                            Text(
                                text = lastFormatted,
                                color = IbkrTextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1.5f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End
                            )

                            Text(
                                text = changeFormatted,
                                color = color,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1.2f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End
                            )

                            Text(
                                text = pctFormatted,
                                color = color,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1.3f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.End
                            )
                        }

                        // Expanded Details: Real 24h High / Low & Real OrderBook if active
                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            val matchingOb = nobitexOrderBook?.takeIf {
                                it.symbol.startsWith(item.symbol.substringBefore("/"), ignoreCase = true)
                            }
                            val highVal = when {
                                isToman -> item.dayHighToman
                                usdtTomanRate > 0.0 && item.dayHighToman > 0.0 -> item.dayHighToman / usdtTomanRate
                                else -> item.priceUsdt
                            }
                            val lowVal = when {
                                isToman -> item.dayLowToman
                                usdtTomanRate > 0.0 && item.dayLowToman > 0.0 -> item.dayLowToman / usdtTomanRate
                                else -> item.priceUsdt
                            }
                            fun fmtRange(v: Double): String = if (isToman) {
                                NumberFormat.getNumberInstance(Locale.US).format(v.toLong())
                            } else if (v < 1.0) {
                                String.format(Locale.US, "%.4f", v)
                            } else {
                                String.format(Locale.US, "%,.2f", v)
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(IbkrSurfaceVariant)
                                    .border(1.dp, IbkrBorder.copy(alpha = 0.5f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Real OrderBook Bid/Ask when loaded, or Real 24H Low / High boxes
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(IbkrBidBg)
                                            .border(1.dp, IbkrBid.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        val bidTxt = if (matchingOb != null && matchingOb.bestBid > 0.0) {
                                            "BID ${NumberFormat.getNumberInstance(Locale.US).format(matchingOb.bestBid.toLong())} ت"
                                        } else {
                                            "24H LOW ${fmtRange(lowVal)}"
                                        }
                                        Text(
                                            text = bidTxt,
                                            color = IbkrBid,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(IbkrAskBg)
                                            .border(1.dp, IbkrAsk.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        val askTxt = if (matchingOb != null && matchingOb.bestAsk > 0.0) {
                                            "ASK ${NumberFormat.getNumberInstance(Locale.US).format(matchingOb.bestAsk.toLong())} ت"
                                        } else {
                                            "24H HIGH ${fmtRange(highVal)}"
                                        }
                                        Text(
                                            text = askTxt,
                                            color = IbkrAsk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }

                                // Mini Trend Curve & Real 24h Range / Volume
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1.2f)
                                            .height(48.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(IbkrCanvas)
                                            .border(1.dp, IbkrBorder, RoundedCornerShape(6.dp))
                                            .padding(4.dp)
                                    ) {
                                        IbkrMiniSparkline(
                                            isBullish = isPos,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(text = if (isFa) "کف / سقف ۲۴ساعته" else "24H L / H", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                        Text(
                                            text = "${fmtRange(lowVal)} / ${fmtRange(highVal)}",
                                            color = IbkrTextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        val volStr = when {
                                            item.volume24h >= 1_000_000_000 -> String.format(Locale.US, "%.1fB", item.volume24h / 1_000_000_000.0)
                                            item.volume24h >= 1_000_000 -> String.format(Locale.US, "%.1fM", item.volume24h / 1_000_000.0)
                                            item.volume24h >= 1_000 -> String.format(Locale.US, "%.1fK", item.volume24h / 1_000.0)
                                            item.volume24h > 0.0 -> String.format(Locale.US, "%.1f", item.volume24h)
                                            else -> "--"
                                        }
                                        Text(text = if (isFa) "حجم ۲۴ ساعته" else "24h Volume", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                        Text(
                                            text = volStr,
                                            color = IbkrTextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }

                                // Direct Action Buttons (View Chart, Trade, Order Book)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        onClick = { onNavigateToChart(item.symbol) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(6.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = IbkrBid),
                                        contentPadding = PaddingValues(vertical = 6.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Icon(Icons.Filled.ShowChart, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                            Text(if (isFa) "نمودار زنده" else "View Chart", fontSize = 11.sp, fontFamily = VazirmatnFontFamily, color = Color.White)
                                        }
                                    }

                                    OutlinedButton(
                                        onClick = { onQuickOrder(item.symbol) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(6.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = IbkrTextPrimary),
                                        border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrBorder)),
                                        contentPadding = PaddingValues(vertical = 6.dp)
                                    ) {
                                        Text(if (isFa) "سفارش سریع" else "Trade", fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    }

                                    OutlinedButton(
                                        onClick = { onOpenOrderBook(item.symbol) },
                                        modifier = Modifier.weight(0.9f),
                                        shape = RoundedCornerShape(6.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = IbkrTextSecondary),
                                        border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrBorder)),
                                        contentPadding = PaddingValues(vertical = 6.dp)
                                    ) {
                                        Text(if (isFa) "عمق بازار" else "Book", fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(80.dp))
    }
}

/**
 * Mini Canvas Sparkline for Watchlist Rows (Screenshot 5).
 * Renders smooth price action curve with institutional gradient fill.
 */
@Composable
fun IbkrMiniSparkline(
    isBullish: Boolean,
    modifier: Modifier = Modifier
) {
    val strokeColor = if (isBullish) IbkrGreen else IbkrRed
    val fillColor = strokeColor.copy(alpha = 0.2f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Simulated normalized points for intraday trend
        val points = if (isBullish) {
            listOf(0.8f, 0.75f, 0.65f, 0.7f, 0.55f, 0.6f, 0.4f, 0.35f, 0.2f)
        } else {
            listOf(0.2f, 0.3f, 0.35f, 0.45f, 0.4f, 0.6f, 0.65f, 0.75f, 0.85f)
        }

        val stepX = w / (points.size - 1)
        val linePath = Path()
        val fillPath = Path()

        fillPath.moveTo(0f, h)
        linePath.moveTo(0f, points[0] * h)
        fillPath.lineTo(0f, points[0] * h)

        for (i in 1 until points.size) {
            val prevX = (i - 1) * stepX
            val prevY = points[i - 1] * h
            val curX = i * stepX
            val curY = points[i] * h

            val midX = (prevX + curX) / 2f
            linePath.cubicTo(midX, prevY, midX, curY, curX, curY)
            fillPath.cubicTo(midX, prevY, midX, curY, curX, curY)
        }

        fillPath.lineTo(w, h)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(fillColor, Color.Transparent),
                startY = 0f,
                endY = h
            )
        )

        drawPath(
            path = linePath,
            color = strokeColor,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx())
        )
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = IbkrTextSecondary,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = value,
            color = IbkrTextPrimary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace
        )
    }
}
