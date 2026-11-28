package com.example

import android.os.Bundle
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.network.DataFreshnessState
import com.example.network.FreshnessStatus
import com.example.quant.EditableContractSpec
import com.example.quant.QuantScannerEngine
import com.example.ui.theme.*
import com.example.ui.screens.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable Frosted Glass Container with dual-gradient refraction border
 */
@Composable
fun FrostedGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    accentGlow: Color? = null,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = ThemeState.current.isDark
    val backgroundBrush = if (accentGlow != null) {
        Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    accentGlow.copy(alpha = 0.14f),
                    IbkrSurface,
                    IbkrSurfaceVariant.copy(alpha = 0.9f)
                )
            } else {
                listOf(
                    accentGlow.copy(alpha = 0.08f),
                    IbkrSurface,
                    IbkrSurface
                )
            },
            start = Offset(0f, 0f),
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        )
    } else {
        Brush.verticalGradient(
            colors = if (isDark) {
                listOf(IbkrSurfaceVariant.copy(alpha = 0.85f), IbkrSurface)
            } else {
                listOf(IbkrSurface, IbkrSurface)
            }
        )
    }

    val rimBrush = Brush.verticalGradient(
        colors = listOf(
            FrostedBorderTop,
            FrostedBorderBottom
        )
    )

    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundBrush)
            .border(borderWidth, rimBrush, shape)
            .padding(18.dp),
        content = content
    )
}

@Composable
fun AmbientBackdropGlow() {
    val isDark = ThemeState.current.isDark
    val accent = ThemeState.current.accent
    val bullish = ThemeState.current.bullish
    Canvas(modifier = Modifier.fillMaxSize()) {
        val width = size.width
        val height = size.height
        val alphaTop = if (isDark) 0.12f else 0.05f
        val alphaMid = if (isDark) 0.13f else 0.04f
        val alphaBottom = if (isDark) 0.08f else 0.03f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = alphaTop), Color.Transparent),
                center = Offset(width * 0.9f, height * 0.12f),
                radius = width * 0.7f
            )
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Indigo600.copy(alpha = alphaMid), Color.Transparent),
                center = Offset(width * 0.05f, height * 0.45f),
                radius = width * 0.65f
            )
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(bullish.copy(alpha = alphaBottom), Color.Transparent),
                center = Offset(width * 0.85f, height * 0.8f),
                radius = width * 0.6f
            )
        )
    }
}

// -------------------------------------------------------------
// POSITION SIZE & RISK CALCULATOR DIALOG
// -------------------------------------------------------------
@Composable
fun PositionRiskCalculatorDialog(
    opportunity: ScannerOpportunity?,
    currentAsset: String,
    currentPriceStr: String,
    viewModel: MarketDataViewModel,
    isFa: Boolean,
    onDismiss: () -> Unit
) {
    fun parsePrice(str: String): Double {
        return str.replace("$", "").replace("تومان", "").replace(",", "").trim().toDoubleOrNull() ?: 1.0
    }

    val assetSymbol = opportunity?.symbol ?: currentAsset
    val isToman = assetSymbol.contains("IRT", ignoreCase = true) || currentPriceStr.contains("تومان")
    val isShort = opportunity?.direction?.equals("SHORT", ignoreCase = true) == true
    val defaultEntry = opportunity?.let {
        if (it.entryPriceValue > 0.0) it.entryPriceValue else parsePrice(it.entryPrice)
    } ?: parsePrice(currentPriceStr)
    val defaultSl = opportunity?.let {
        if (it.stopLossValue > 0.0) it.stopLossValue else parsePrice(it.stopLoss)
    } ?: (if (isShort) defaultEntry * 1.015 else defaultEntry * 0.985)
    val defaultTp1 = opportunity?.let {
        if (it.tp1Value > 0.0) it.tp1Value else parsePrice(it.tp1)
    } ?: (if (isShort) defaultEntry * 0.97 else defaultEntry * 1.03)
    val defaultTp2 = opportunity?.let {
        if (it.tp2Value > 0.0) it.tp2Value else parsePrice(it.tp2)
    } ?: (if (isShort) defaultEntry * 0.95 else defaultEntry * 1.05)

    var equityText by remember { mutableStateOf("10000") }
    var selectedRiskPct by remember { mutableFloatStateOf(1.0f) }
    val decFmt = if (isToman) "%.0f" else if (defaultEntry < 1.0) "%.4f" else "%.2f"
    var entryText by remember { mutableStateOf(String.format(Locale.US, decFmt, defaultEntry)) }
    var slText by remember { mutableStateOf(String.format(Locale.US, decFmt, defaultSl)) }
    var tp1Text by remember { mutableStateOf(String.format(Locale.US, decFmt, defaultTp1)) }
    var tp2Text by remember { mutableStateOf(String.format(Locale.US, decFmt, defaultTp2)) }

    val equity = equityText.toDoubleOrNull() ?: 10000.0
    val entry = entryText.toDoubleOrNull() ?: defaultEntry
    val sl = slText.toDoubleOrNull() ?: defaultSl
    val tp1 = tp1Text.toDoubleOrNull() ?: defaultTp1
    val tp2 = tp2Text.toDoubleOrNull() ?: defaultTp2

    val calcResult = remember(equity, selectedRiskPct, entry, sl, tp1, tp2, isShort) {
        viewModel.calculateRiskParameters(
            equity = equity,
            riskPct = selectedRiskPct,
            entry = entry,
            sl = sl,
            tp1 = tp1,
            tp2 = tp2,
            isShort = isShort
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xD906090F))
                .clickable { onDismiss() }
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            FrostedGlassCard(
                modifier = Modifier
                    .fillMaxWidth(0.96f)
                    .clickable(enabled = false) {},
                accentGlow = if (isShort) Rose500 else Cyan500
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("🧮", fontSize = 16.sp)
                            Column {
                                Text(
                                    if (isFa) "ماشین‌حساب هوشمند مدیریت سرمایه و حجم" else "Smart Position Size & Risk Calculator",
                                    color = Slate50,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = VazirmatnFontFamily
                                )
                                Text(
                                    "${if (isToman) "USDT/IRT" else "$assetSymbol/USDT"} • ${if (isShort) "🔴 SHORT" else "🟢 LONG"}",
                                    color = if (isShort) Rose400 else Emerald400,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = if (isFa) "بستن" else "Close",
                                tint = Slate400
                            )
                        }
                    }

                    // Equity Input & Risk % selector
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isFa) "کل موجودی حساب ($):" else "Account Equity ($):", color = Slate300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            BasicTextField(
                                value = equityText,
                                onValueChange = { equityText = it },
                                textStyle = TextStyle(color = Slate50, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF0F172A))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                singleLine = true
                            )
                        }

                        // Risk % Chips
                        Column(modifier = Modifier.weight(1.2f)) {
                            Text(if (isFa) "درصد ریسک در معامله:" else "Risk % per Trade:", color = Slate300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(0.5f, 1.0f, 2.0f, 3.0f).forEach { r ->
                                    val isSel = selectedRiskPct == r
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isSel) Blue600.copy(alpha = 0.6f) else Color(0x18FFFFFF))
                                            .border(1.dp, if (isSel) Cyan400 else Color.Transparent, RoundedCornerShape(6.dp))
                                            .clickable { selectedRiskPct = r }
                                            .padding(horizontal = 6.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            "$r%",
                                            color = if (isSel) Cyan300 else Slate400,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Price Level Inputs (Entry, SL, TP1)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isFa) "نقطه ورود:" else "Entry:", color = Slate300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            BasicTextField(
                                value = entryText,
                                onValueChange = { entryText = it },
                                textStyle = TextStyle(color = Slate100, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF0F172A))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                singleLine = true
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isFa) "حد ضرر (SL):" else "Stop Loss:", color = Rose400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            BasicTextField(
                                value = slText,
                                onValueChange = { slText = it },
                                textStyle = TextStyle(color = Rose400, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF0F172A))
                                    .border(1.dp, Rose400.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                singleLine = true
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isFa) "حد سود ۱ (TP1):" else "TP1:", color = Emerald400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                            BasicTextField(
                                value = tp1Text,
                                onValueChange = { tp1Text = it },
                                textStyle = TextStyle(color = Emerald400, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF0F172A))
                                    .border(1.dp, Emerald400.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 5.dp),
                                singleLine = true
                            )
                        }
                    }

                    // Calculation Results Grid
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF0B111E))
                            .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(if (isFa) "حداکثر ضرر مجاز:" else "Max Risk Amount:", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        "$${String.format(Locale.US, "%,.2f", calcResult.totalRiskAmount)} (${selectedRiskPct}%)",
                                        color = Rose400,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(if (isFa) "فاصله استاپ:" else "Stop Distance:", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        String.format(Locale.US, "%.2f%%", calcResult.stopDistancePercent),
                                        color = Amber400,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }

                            HorizontalDivider(color = Color(0x18FFFFFF))

                            val displayUnits = if (isToman) calcResult.positionSizeUnits * entry else calcResult.positionSizeUnits
                            val displayTotal = if (isToman) calcResult.positionSizeTotalValue * entry else calcResult.positionSizeTotalValue

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(if (isFa) "حجم مجاز معامله:" else "Position Size (Units):", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        if (isToman) "${String.format(Locale.US, "%,.1f", displayUnits)} USDT"
                                        else "${String.format(Locale.US, if (calcResult.positionSizeUnits < 1.0) "%.4f" else "%.2f", calcResult.positionSizeUnits)} $assetSymbol",
                                        color = Cyan300,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(if (isFa) "ارزش کل موقعیت:" else "Total Position Value:", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        if (isToman) "${String.format(Locale.US, "%,.0f تومان", displayTotal)}"
                                        else "$${String.format(Locale.US, "%,.2f", calcResult.positionSizeTotalValue)}",
                                        color = Slate100,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }

                            HorizontalDivider(color = Color(0x18FFFFFF))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(if (isFa) "سود در TP1 (هدف اول):" else "Profit at TP1:", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        if (isToman) "+${String.format(Locale.US, "%,.0f تومان", calcResult.tp1ProfitAmount * entry)}"
                                        else "+$${String.format(Locale.US, "%,.2f", calcResult.tp1ProfitAmount)}",
                                        color = Emerald400,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(if (isFa) "نسبت ریسک به ریوارد:" else "Risk / Reward Ratio:", color = Slate400, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    Text(
                                        "R:R ${calcResult.riskRewardRatio}",
                                        color = Amber400,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }

                            if (!isToman && (assetSymbol.contains("XAU", ignoreCase = true) || assetSymbol.equals("PAXG", ignoreCase = true))) {
                                val goldSpec = QuantScannerEngine.instrumentSpecFor(assetSymbol)
                                val mtLot = QuantScannerEngine.calculateMtLotSize(calcResult.totalRiskAmount, entry, sl, goldSpec)
                                HorizontalDivider(color = Color(0x18FFFFFF))
                                Text(
                                    text = if (isFa) "لات استاندارد: ${String.format(Locale.US, "%.2f Lot", mtLot.clampedLots)} • تیک SL: ${String.format(Locale.US, "%.0f", mtLot.ticksAtStop)} • ریسک تئوری: $${String.format(Locale.US, "%.2f", mtLot.theoreticalRiskAccountCcy)} → واقعی پس از گردشدن: $${String.format(Locale.US, "%.2f", mtLot.postRoundingRiskAccountCcy)} (Tick=$${String.format(Locale.US, "%.2f", mtLot.tickValueUsed)}, Conv=${mtLot.conversionRateUsed})"
                                    else "MT Lot: ${String.format(Locale.US, "%.2f Lot", mtLot.clampedLots)} • Ticks: ${String.format(Locale.US, "%.0f", mtLot.ticksAtStop)} • Theoretical: $${String.format(Locale.US, "%.2f", mtLot.theoreticalRiskAccountCcy)} → Post-Rounding: $${String.format(Locale.US, "%.2f", mtLot.postRoundingRiskAccountCcy)} (Tick=$${String.format(Locale.US, "%.2f", mtLot.tickValueUsed)}, Conv=${mtLot.conversionRateUsed})",
                                    color = if (mtLot.isUnderMinLot) Amber300 else Slate300,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }

                    // Breakeven Automation Rule Banner
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Indigo600.copy(alpha = 0.2f))
                            .border(1.dp, Indigo400.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("🛡️", fontSize = 12.sp)
                            Text(
                                calcResult.breakevenRule,
                                color = Indigo200,
                                fontSize = 11.sp,
                                fontFamily = VazirmatnFontFamily,
                                lineHeight = 16.sp
                            )
                        }
                    }

                    // Action Button
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan500),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (isFa) "تایید و بازگشت به معامله" else "Apply & Close",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }
        }
    }
}


// -------------------------------------------------------------
// TOP BAR & NAVIGATION
// -------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrostedTopBar(
    currentTab: String,
    selectedAsset: String,
    price: String,
    change: String,
    isLoading: Boolean,
    isFa: Boolean,
    nobitexOrderBook: NobitexOrderBook?,
    nobitexMarkets: List<NobitexMarketItem> = emptyList(),
    dataFreshness: DataFreshnessState = DataFreshnessState(),
    onOpenMenu: () -> Unit = {},
    onOpenThemeSwitcher: () -> Unit = {},
    onOpenNobitexDepth: () -> Unit,
    onToggleLanguage: () -> Unit,
    onRefresh: () -> Unit
) {
    val titleText = when (currentTab) {
        "MARKET" -> if (isFa) "دیده‌بان بازارها" else "Watchlists"
        "CHART" -> if (selectedAsset.contains("IRT")) "USDT/IRT" else "$selectedAsset/USDT"
        "SCANNER" -> if (isFa) "اسکنر هوشمند همگرایی" else "Smart Scanner"
        "JOURNAL" -> if (isFa) "پورتفوی و ژورنال" else "Portfolio"
        "MORE" -> if (isFa) "تنظیمات و ریسک" else "Settings"
        else -> "QuantPro"
    }

    val freshColor = when (dataFreshness.status) {
        FreshnessStatus.LIVE -> IbkrGreen
        FreshnessStatus.STALE -> Amber400
        FreshnessStatus.OFFLINE -> IbkrRed
    }
    val minsOld = dataFreshness.minutesOld()
    val subtitleBadge = when (dataFreshness.status) {
        FreshnessStatus.LIVE -> if (isFa) "زنده" else "LIVE"
        FreshnessStatus.STALE -> if (minsOld > 0) "${minsOld}m" else (if (isFa) "قدیمی" else "STALE")
        FreshnessStatus.OFFLINE -> if (isFa) "آفلاین" else "OFFLINE"
    }

    TopAppBar(
        navigationIcon = {
            IconButton(
                onClick = onOpenMenu,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("top_bar_menu_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = if (isFa) "منوی اصلی" else "Menu",
                    tint = IbkrTextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    titleText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = IbkrTextPrimary,
                    fontFamily = VazirmatnFontFamily,
                    maxLines = 1
                )
                Row(
                    modifier = Modifier
                        .background(IbkrSurfaceVariant, RoundedCornerShape(5.dp))
                        .border(0.8.dp, freshColor.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(freshColor)
                    )
                    Text(
                        text = subtitleBadge,
                        fontSize = 11.sp,
                        color = freshColor,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = VazirmatnFontFamily,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        },
        actions = {
            // Live Nobitex Tether Toman Badge (No hardcoded fake price fallback)
            val usdtMarket = nobitexMarkets.find { it.symbol == "USDT/IRT" }
            val liveUsdtToman = usdtMarket?.priceToman?.takeIf { it > 0.0 }
                ?: nobitexOrderBook?.takeIf { it.symbol == "USDT/IRT" && it.lastTradePrice > 0.0 }?.lastTradePrice
                ?: 0.0
            val tomanPriceFormatted = if (liveUsdtToman > 0.0) String.format(Locale.US, "%,.0f", liveUsdtToman) else "--"
            val usdtChange = usdtMarket?.dayChange
            val dotColor = when {
                liveUsdtToman <= 0.0 -> IbkrTextSecondary
                (usdtChange ?: 0.0) >= 0.0 -> IbkrGreen
                else -> IbkrRed
            }

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(6.dp))
                    .background(IbkrSurface)
                    .border(1.dp, IbkrBorder, RoundedCornerShape(6.dp))
                    .clickable { onOpenNobitexDepth() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .background(dotColor, CircleShape)
                    )
                    Text(
                        text = "USDT",
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = tomanPriceFormatted,
                        color = IbkrTextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            // Refresh button
            IconButton(
                onClick = onRefresh,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = if (isFa) "بروزرسانی قیمت‌های زنده" else "Refresh market feeds",
                        tint = IbkrTextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Live Theme Switcher Quick Button
            IconButton(
                onClick = onOpenThemeSwitcher,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("top_bar_theme_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Palette,
                    contentDescription = if (isFa) "سوییچر قالب" else "Switch Theme",
                    tint = IbkrBid,
                    modifier = Modifier.size(19.dp)
                )
            }

            // Language Toggle Chip
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(6.dp))
                    .background(IbkrSurface)
                    .border(1.dp, IbkrBorder, RoundedCornerShape(6.dp))
                    .clickable { onToggleLanguage() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isFa) "FA" else "EN",
                    color = IbkrBid,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = IbkrCanvas,
            titleContentColor = IbkrTextPrimary
        )
    )
}


@Composable
fun FrostedOrderBookCard(
    nobitexOrderBook: NobitexOrderBook?,
    isLoading: Boolean,
    isFa: Boolean,
    onExecuteClick: () -> Unit
) {
    FrostedGlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        accentGlow = IbkrBid
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (isFa) "دفتر سفارش لحظه‌ای نوبیتکس" else "Nobitex Live OrderBook",
                        color = IbkrTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = nobitexOrderBook?.symbol ?: "USDT/IRT",
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = AppTheme.colors.accent
                    )
                } else if (nobitexOrderBook != null) {
                    val spreadPct = if (nobitexOrderBook.bestBid > 0.0) {
                        (nobitexOrderBook.spread / nobitexOrderBook.bestBid) * 100.0
                    } else 0.0
                    Surface(
                        color = if (spreadPct > 0.5) Rose500.copy(alpha = 0.16f) else Emerald500.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (isFa) String.format(Locale.US, "اسپرد: %,.0f ت (%.2f%%)", nobitexOrderBook.spread, spreadPct)
                            else String.format(Locale.US, "Spread: %,.0f T (%.2f%%)", nobitexOrderBook.spread, spreadPct),
                            color = if (spreadPct > 0.5) Rose400 else Emerald400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (nobitexOrderBook == null) {
                Surface(
                    color = AppTheme.colors.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isFa) {
                            "عمق بازار نوبیتکس در دسترس نیست. پس از برقراری ارتباط با API داده‌های واقعی نمایش داده می‌شوند."
                        } else {
                            "Nobitex order book depth unavailable. Real bids and asks will appear once the API responds."
                        },
                        color = IbkrTextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (isFa) "بهترین فروش (Ask)" else "Asks",
                            color = Rose400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        nobitexOrderBook.asks.take(5).forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%,.0f", entry.price),
                                    color = Rose400,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%.2f", entry.volume),
                                    color = IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (isFa) "بهترین خرید (Bid)" else "Bids",
                            color = Emerald400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        nobitexOrderBook.bids.take(5).forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%,.0f", entry.price),
                                    color = Emerald400,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = String.format(Locale.US, "%.2f", entry.volume),
                                    color = IbkrTextSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = AppTheme.colors.border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (isFa) String.format(Locale.US, "بازه ۲۴س: %,.0f - %,.0f", nobitexOrderBook.dayLow, nobitexOrderBook.dayHigh)
                        else String.format(Locale.US, "24H: %,.0f - %,.0f", nobitexOrderBook.dayLow, nobitexOrderBook.dayHigh),
                        color = IbkrTextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = nobitexOrderBook.lastUpdated,
                        color = AppTheme.colors.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Button(
                    onClick = onExecuteClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("orderbook_paper_trade_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AppTheme.colors.accent)
                ) {
                    Text(
                        text = if (isFa) "ثبت معامله آزمایشی (شبیه‌سازی) تتر" else "Open USDT/IRT Paper Trade",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun FrostedOrderBookDialog(
    nobitexOrderBook: NobitexOrderBook?,
    isLoading: Boolean,
    isFa: Boolean,
    onDismiss: () -> Unit,
    onExecuteClick: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .background(Color(0x30FFFFFF))
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = if (isFa) "بستن دفتر سفارش" else "Close order book",
                            tint = Slate200,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                FrostedOrderBookCard(
                    nobitexOrderBook = nobitexOrderBook,
                    isLoading = isLoading,
                    isFa = isFa,
                    onExecuteClick = {
                        onDismiss()
                        onExecuteClick()
                    }
                )
            }
        }
    }
}

@Composable
fun FrostedOrderExecutionDialog(
    asset: String,
    currentPrice: String,
    accountBalance: Double,
    riskPercent: Float,
    advisorSetup: AdvisorSetup?,
    isFa: Boolean,
    customGoldSpec: EditableContractSpec = EditableContractSpec(),
    onDismiss: () -> Unit,
    onConfirmOrder: (direction: String, entryPrice: String, sl: String, tp1: String, riskPct: Float, lotSize: Double) -> Unit
) {
    val isToman = asset.contains("IRT") || currentPrice.contains("تومان")
    val spec = remember(asset, customGoldSpec) { QuantScannerEngine.instrumentSpecFor(asset, customGoldSpec) }
    val isGold = spec.category == QuantScannerEngine.AssetCategory.FOREX_GOLD

    fun parseNumericPrice(raw: String?): Double? =
        raw?.replace("$", "")?.replace("تومان", "")?.replace("ت", "")?.replace(",", "")?.trim()?.toDoubleOrNull()

    val initialEntryVal = advisorSetup?.entryPriceValue?.takeIf { it > 0.0 }
        ?: parseNumericPrice(advisorSetup?.entryPrice)
        ?: parseNumericPrice(currentPrice)
        ?: 0.0
    val initDir = if (advisorSetup?.type.equals("SHORT", ignoreCase = true)) "SHORT" else "LONG"
    val decFmt = if (isToman) "%.0f" else if (initialEntryVal in 0.0001..0.9999) "%.4f" else "%.2f"
    val initSlVal = advisorSetup?.stopLossValue?.takeIf { it > 0.0 }
        ?: parseNumericPrice(advisorSetup?.stopLoss)
        ?: if (initDir == "SHORT") initialEntryVal * 1.015 else initialEntryVal * 0.985
    val initTpVal = advisorSetup?.tp1Value?.takeIf { it > 0.0 }
        ?: parseNumericPrice(advisorSetup?.tp1)
        ?: if (initDir == "SHORT") initialEntryVal * 0.97 else initialEntryVal * 1.03

    var direction by remember { mutableStateOf(initDir) }
    var orderType by remember { mutableStateOf(advisorSetup?.suggestedOrderType?.ifBlank { "MARKET" } ?: "MARKET") }
    var entryText by remember { mutableStateOf(if (initialEntryVal > 0.0) String.format(Locale.US, decFmt, initialEntryVal) else "") }
    var slText by remember { mutableStateOf(if (initSlVal > 0.0) String.format(Locale.US, decFmt, initSlVal) else "") }
    var tp1Text by remember { mutableStateOf(if (initTpVal > 0.0) String.format(Locale.US, decFmt, initTpVal) else "") }
    var selectedRiskPct by remember {
        mutableFloatStateOf(if (isGold) min(riskPercent, spec.beginnerMaxRiskPct) else riskPercent)
    }

    val entryNum = entryText.replace(",", "").toDoubleOrNull() ?: initialEntryVal
    val slNum = slText.replace(",", "").toDoubleOrNull() ?: initSlVal
    val tpNum = tp1Text.replace(",", "").toDoubleOrNull() ?: initTpVal
    val riskAmount = accountBalance * (selectedRiskPct / 100.0)
    val lotCalc = remember(riskAmount, entryNum, slNum, spec) {
        QuantScannerEngine.calculateMtLotSize(riskAmount, entryNum, slNum, spec)
    }
    val stopDist = kotlin.math.abs(entryNum - slNum)
    val tpDist = kotlin.math.abs(tpNum - entryNum)
    val rrText = if (stopDist > 0.0) String.format(Locale.US, "1:%.2f", tpDist / stopDist) else "--"
    val isLong = direction == "LONG"

    fun fmtMoney(v: Double): String = if (isToman) String.format(Locale.US, "%,.0f تومان", v) else "$${String.format(Locale.US, "%,.2f", v)}"

    Dialog(onDismissRequest = onDismiss) {
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            accentGlow = if (isToman) Amber400 else if (isLong) Emerald500 else Rose500
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isFa) "تیکت سفارش آزمایشی (قابل ویرایش)" else "IN-APP PAPER ORDER TICKET",
                            color = Slate400,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                        Text(
                            text = when {
                                isToman -> "USDT/IRT"
                                isGold -> "XAU/USD (GOLD)"
                                else -> "$asset/USDT"
                            },
                            color = Slate100,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Filled.Close, contentDescription = if (isFa) "بستن" else "Close", tint = Slate400)
                    }
                }

                // Editable Direction + Order Type Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("LONG" to if (isFa) "خرید (BUY)" else "BUY / LONG", "SHORT" to if (isFa) "فروش (SELL)" else "SELL / SHORT").forEach { (dirKey, dirLbl) ->
                        val isSel = direction == dirKey
                        val clr = if (dirKey == "LONG") Emerald500 else Rose500
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) clr.copy(alpha = 0.25f) else Color(0x14FFFFFF))
                                .border(1.dp, if (isSel) clr else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                                .clickable { direction = dirKey }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(dirLbl, color = if (isSel) Color.White else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = VazirmatnFontFamily)
                        }
                    }
                    listOf("MARKET", "LIMIT").forEach { ot ->
                        val isSel = orderType == ot
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) Amber400.copy(alpha = 0.25f) else Color(0x14FFFFFF))
                                .border(1.dp, if (isSel) Amber400 else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                                .clickable { orderType = ot }
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(ot, color = if (isSel) Amber300 else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                // Editable Entry / SL / TP1 fields
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TicketPriceField(
                        label = if (isFa) "قیمت ورود" else "Entry",
                        value = entryText,
                        onValueChange = { entryText = it },
                        accent = Cyan300,
                        modifier = Modifier.weight(1f)
                    )
                    TicketPriceField(
                        label = if (isFa) "حد ضرر SL" else "Stop Loss",
                        value = slText,
                        onValueChange = { slText = it },
                        accent = Rose400,
                        modifier = Modifier.weight(1f)
                    )
                    TicketPriceField(
                        label = if (isFa) "حد سود TP1" else "Target TP1",
                        value = tp1Text,
                        onValueChange = { tp1Text = it },
                        accent = Emerald400,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Risk % Selector (Beginner-safe Gold 0.5% notice)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isGold) {
                            if (isFa) "درصد ریسک (توصیه طلا برای تازه‌کار ≤ ۰.۵٪):" else "Risk % (Gold beginner cap ≤ 0.5%):"
                        } else {
                            if (isFa) "درصد ریسک معامله:" else "Risk % per trade:"
                        },
                        color = if (isGold && selectedRiskPct > spec.beginnerMaxRiskPct) Amber300 else Slate300,
                        fontSize = 11.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.25f, 0.5f, 1.0f, 2.0f).forEach { r ->
                            val isSel = kotlin.math.abs(selectedRiskPct - r) < 0.05f
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSel) Blue600.copy(alpha = 0.5f) else Color(0x18FFFFFF))
                                    .border(1.dp, if (isSel) Cyan400 else Color(0x22FFFFFF), RoundedCornerShape(6.dp))
                                    .clickable { selectedRiskPct = r }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text("$r%", color = if (isSel) Cyan300 else Slate300, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }

                // Live Lot & Risk Summary
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0B111E))
                        .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        FrostedOrderParamRow(if (isFa) "ریسک تئوری (${selectedRiskPct}٪)" else "Theoretical Risk", fmtMoney(lotCalc.theoreticalRiskAccountCcy), isFa)
                        FrostedOrderParamRow(if (isFa) "ریسک واقعی پس از گردشدن" else "Post-Rounding Risk (${lotCalc.accountCurrency})", fmtMoney(lotCalc.postRoundingRiskAccountCcy), isFa)
                        FrostedOrderParamRow(if (isFa) "نسبت R:R محاسبه‌شده" else "Computed R:R", rrText, isFa)
                        FrostedOrderParamRow(
                            title = if (isFa) if (isGold) "حجم MT5 (${spec.contractSize.toInt()} انس)" else "حجم پیشنهادی" else "Calculated Lot",
                            value = if (isGold) "${String.format(Locale.US, "%.2f Lot", lotCalc.clampedLots)} (${String.format(Locale.US, "%.1f oz", lotCalc.clampedLots * spec.contractSize)})"
                            else String.format(Locale.US, "%.2f Lot", lotCalc.clampedLots),
                            isFa = isFa
                        )
                        if (isGold) {
                            FrostedOrderParamRow(
                                title = if (isFa) "تیک SL / ارزش تیک / نرخ تبدیل" else "SL Ticks / TickVal / Conv",
                                value = "${String.format(Locale.US, "%.0f", lotCalc.ticksAtStop)}t • $${String.format(Locale.US, "%.2f", lotCalc.tickValueUsed)} • x${lotCalc.conversionRateUsed}",
                                isFa = isFa
                            )
                        }
                    }
                }

                if (isGold && lotCalc.isUnderMinLot) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Amber500.copy(alpha = 0.16f))
                            .border(1.dp, Amber400.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = if (isFa) "⚠️ با سرمایه و فاصله حدضرر فعلی، حجم واقعی طلا کمتر از حداقل ۰.۰۱ لات است (${String.format(Locale.US, "%.3f", lotCalc.exactLots)} لات). ثبت روی حداقل ۰.۰۱ لات ریسک دلاری واقعی شما را به حدود $${String.format(Locale.US, "%.1f", lotCalc.actualRiskAtMinLotUsd)} افزایش می‌دهد."
                            else "⚠️ Exact Gold risk size (${String.format(Locale.US, "%.3f", lotCalc.exactLots)} lots) is below broker 0.01 min lot. Using 0.01 lot increases real risk to ~$${String.format(Locale.US, "%.1f", lotCalc.actualRiskAtMinLotUsd)}.",
                            color = Amber300,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily,
                            lineHeight = 16.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Slate300)
                    ) {
                        Text(if (isFa) "انصراف" else "Cancel", fontFamily = VazirmatnFontFamily)
                    }

                    Button(
                        onClick = {
                            val fmtOut: (Double) -> String = { v ->
                                if (isToman) String.format(Locale.US, "%,.0f تومان", v)
                                else if (v < 1.0) String.format(Locale.US, "$%.4f", v)
                                else String.format(Locale.US, "$%,.2f", v)
                            }
                            onConfirmOrder(
                                direction,
                                fmtOut(entryNum),
                                fmtOut(slNum),
                                fmtOut(tpNum),
                                selectedRiskPct,
                                lotCalc.clampedLots
                            )
                        },
                        enabled = entryNum > 0.0 && slNum > 0.0 && tpNum > 0.0,
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_order_submit"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isToman) Amber400 else Emerald600,
                            contentColor = if (isToman) DarkCanvasBackground else Color.White
                        )
                    ) {
                        Text(
                            if (isFa) "ثبت آزمایشی در ژورنال" else "Record Paper Order",
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TicketPriceField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(text = label, color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = Slate100, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 7.dp)
        )
    }
}

fun formatMtBrokerSymbol(symbol: String, brokerSuffix: String): String {
    val cleanSym = symbol.replace("/", "").replace(" ", "").uppercase()
    val baseMtSymbol = when {
        cleanSym.startsWith("XAU") || cleanSym == "GOLD" -> "XAUUSD"
        cleanSym.startsWith("PAXG") -> "PAXGUSD"
        cleanSym.startsWith("BTC") -> "BTCUSD"
        cleanSym.startsWith("ETH") -> "ETHUSD"
        cleanSym.startsWith("SOL") -> "SOLUSD"
        cleanSym.startsWith("TON") -> "TONUSD"
        cleanSym.startsWith("DOGE") -> "DOGEUSD"
        cleanSym.endsWith("USD") -> cleanSym
        else -> "${cleanSym}USD"
    }
    return "$baseMtSymbol$brokerSuffix"
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, value))
    } catch (_: Exception) {}
}

fun openMetaTraderStore(context: Context, preferMt5: Boolean) {
    val packageName = if (preferMt5) "net.metaquotes.metatrader5" else "net.metaquotes.metatrader4"
    try {
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(marketIntent)
    } catch (_: Exception) {
        try {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        } catch (_: Exception) {}
    }
}

/**
 * Explicitly launches MetaTrader ONLY when installed (never hijacks to Play Store).
 * Also copies structured trade parameters to clipboard.
 */
fun launchMetaTraderOrder(
    context: Context,
    request: OrderExecutionRequest,
    lotSize: Double,
    preferMt5: Boolean,
    symbolSuffix: String = "",
    onlyIfInstalled: Boolean = true
): Boolean {
    if (request.symbol.contains("IRT", ignoreCase = true)) {
        Toast.makeText(
            context,
            "جفت‌ارز تومانی USDT/IRT روی متاتریدر پشتیبانی نمی‌شود.",
            Toast.LENGTH_SHORT
        ).show()
        return false
    }

    val mtSymbol = formatMtBrokerSymbol(request.symbol, symbolSuffix)
    val action = if (request.direction.equals("SHORT", ignoreCase = true)) "SELL" else "BUY"
    val cleanPrice = if (request.entryPriceValue > 0.0) {
        String.format(Locale.US, if (request.entryPriceValue < 1.0) "%.4f" else "%.2f", request.entryPriceValue)
    } else {
        request.entryPrice.replace("$", "").replace("تومان", "").replace(",", "").trim()
    }
    val cleanSl = if (request.stopLossValue > 0.0) {
        String.format(Locale.US, if (request.stopLossValue < 1.0) "%.4f" else "%.2f", request.stopLossValue)
    } else {
        request.stopLoss.replace("$", "").replace("تومان", "").replace(",", "").trim()
    }
    val cleanTp = if (request.tp1Value > 0.0) {
        String.format(Locale.US, if (request.tp1Value < 1.0) "%.4f" else "%.2f", request.tp1Value)
    } else {
        request.tp1.replace("$", "").replace("تومان", "").replace(",", "").trim()
    }
    val lotStr = String.format(Locale.US, "%.2f", lotSize)
    val orderTypeStr = request.suggestedOrderType.ifBlank { "MARKET" }
    val invStr = if (request.invalidationPrice.isNotBlank()) " | Inv: ${request.invalidationPrice}" else ""

    val summaryText = "$action $mtSymbol ($orderTypeStr) | Entry: $cleanPrice | SL: $cleanSl | TP1: $cleanTp$invStr | Lot: $lotStr"
    copyToClipboard(context, "MetaTrader Trade Order", summaryText)

    val packageName = if (preferMt5) "net.metaquotes.metatrader5" else "net.metaquotes.metatrader4"
    try {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            return true
        }
    } catch (_: Exception) {}

    if (!onlyIfInstalled) {
        openMetaTraderStore(context, preferMt5)
    }
    return false
}

/**
 * Editable In-App Paper Order Ticket + Secondary Expandable MetaTrader 5 Assist.
 * Default action records an editable paper order inside the app without leaving to MetaTrader/Play Store.
 */
@Composable
fun MetaTraderOrderConfirmationDialog(
    request: OrderExecutionRequest,
    isFa: Boolean,
    accountBalance: Double = 10_000.0,
    riskPercent: Float = 1.0f,
    guardrailResult: QuantScannerEngine.PortfolioGuardrailResult? = null,
    liquidityResult: QuantScannerEngine.LiquidityCheckResult? = null,
    bridgeConfig: com.example.network.MetaTraderBridgeConfig = com.example.network.MetaTraderBridgeConfig(),
    onSendMetaApiOrder: (suspend (
        symbol: String,
        direction: String,
        lotSize: Double,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        isLimit: Boolean
    ) -> Result<com.example.network.MetaApiTradeResult>)? = null,
    onSendWebhook: (suspend (url: String, jsonPayload: String) -> Result<String>)? = null,
    onDismiss: () -> Unit,
    onConfirmAndSend: (
        direction: String,
        orderType: String,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        riskPct: Float,
        lotSize: Double,
        preferMt5: Boolean,
        brokerSuffix: String
    ) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isIrt = request.symbol.contains("IRT", ignoreCase = true)
    val spec = remember(request.symbol) { QuantScannerEngine.instrumentSpecFor(request.symbol) }
    val isGold = spec.category == QuantScannerEngine.AssetCategory.FOREX_GOLD

    fun parseNum(raw: String): Double =
        raw.replace("$", "").replace("تومان", "").replace("ت", "").replace(",", "").trim().toDoubleOrNull() ?: 0.0

    val initEntry = if (request.entryPriceValue > 0.0) request.entryPriceValue else parseNum(request.entryPrice)
    val initSl = if (request.stopLossValue > 0.0) request.stopLossValue else parseNum(request.stopLoss)
    val initTp1 = if (request.tp1Value > 0.0) request.tp1Value else parseNum(request.tp1)
    val decFmt = if (isIrt) "%.0f" else if (initEntry in 0.0001..0.9999) "%.4f" else "%.2f"

    var direction by remember { mutableStateOf(if (request.direction.equals("SHORT", ignoreCase = true)) "SHORT" else "LONG") }
    var orderType by remember { mutableStateOf(request.suggestedOrderType.ifBlank { "MARKET" }) }
    var entryText by remember { mutableStateOf(if (initEntry > 0.0) String.format(Locale.US, decFmt, initEntry) else "") }
    var slText by remember { mutableStateOf(if (initSl > 0.0) String.format(Locale.US, decFmt, initSl) else "") }
    var tp1Text by remember { mutableStateOf(if (initTp1 > 0.0) String.format(Locale.US, decFmt, initTp1) else "") }
    var selectedRiskPct by remember {
        mutableFloatStateOf(if (isGold) min(riskPercent, spec.beginnerMaxRiskPct) else riskPercent)
    }

    val entryVal = entryText.replace(",", "").toDoubleOrNull() ?: initEntry
    val slVal = slText.replace(",", "").toDoubleOrNull() ?: initSl
    val tp1Val = tp1Text.replace(",", "").toDoubleOrNull() ?: initTp1
    val riskAmount = accountBalance * (selectedRiskPct / 100.0)

    val autoLotCalc = remember(riskAmount, entryVal, slVal, spec) {
        QuantScannerEngine.calculateMtLotSize(riskAmount, entryVal, slVal, spec)
    }

    var lotSize by remember { mutableDoubleStateOf(request.defaultLot.coerceAtLeast(0.01)) }
    var manualLotEdited by remember { mutableStateOf(false) }
    LaunchedEffect(autoLotCalc.clampedLots) {
        if (!manualLotEdited && autoLotCalc.clampedLots > 0.0) {
            lotSize = autoLotCalc.clampedLots
        }
    }

    var showMt5Assist by remember { mutableStateOf(bridgeConfig.hasMetaApiCredentials || bridgeConfig.hasWebhookUrl) }
    var preferMt5 by remember { mutableStateOf(bridgeConfig.preferMt5) }
    var brokerSuffix by remember { mutableStateOf(bridgeConfig.brokerSuffix) }
    var webhookUrl by remember { mutableStateOf(bridgeConfig.webhookUrl) }
    var webhookStatus by remember { mutableStateOf<String?>(null) }
    var isSendingWebhook by remember { mutableStateOf(false) }
    var isSendingMetaApi by remember { mutableStateOf(false) }
    var metaApiStatus by remember { mutableStateOf<String?>(null) }
    var mtInstalledNotice by remember { mutableStateOf<String?>(null) }

    val isShort = direction.equals("SHORT", ignoreCase = true)
    val actionColor = if (isShort) Rose500 else Emerald500
    val stopDist = kotlin.math.abs(entryVal - slVal)
    val tpDist = kotlin.math.abs(tp1Val - entryVal)
    val rrStr = if (stopDist > 0.0) String.format(Locale.US, "1:%.2f", tpDist / stopDist) else request.riskReward

    Dialog(onDismissRequest = onDismiss) {
        FrostedGlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            shape = RoundedCornerShape(24.dp),
            accentGlow = actionColor
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isFa) "تیکت سفارش آزمایشی (قابل ویرایش داخل برنامه)" else "IN-APP PAPER ORDER TICKET",
                            color = Slate300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                        Text(
                            text = "${request.symbol} • ${if (isShort) "SHORT" else "LONG"}",
                            color = Slate100,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    Box(
                        modifier = Modifier
                            .background(actionColor.copy(alpha = 0.15f), RoundedCornerShape(8.dp))
                            .border(1.dp, actionColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = request.grade,
                            color = actionColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // Editable Direction & Order Type toggles
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("LONG" to if (isFa) "خرید (BUY)" else "BUY", "SHORT" to if (isFa) "فروش (SELL)" else "SELL").forEach { (k, lbl) ->
                        val isSel = direction == k
                        val c = if (k == "LONG") Emerald500 else Rose500
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) c.copy(alpha = 0.25f) else Color(0x14FFFFFF))
                                .border(1.dp, if (isSel) c else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                                .clickable { direction = k }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(lbl, color = if (isSel) Color.White else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = VazirmatnFontFamily)
                        }
                    }
                    listOf("MARKET", "LIMIT").forEach { ot ->
                        val isSel = orderType == ot
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) Amber400.copy(alpha = 0.25f) else Color(0x14FFFFFF))
                                .border(1.dp, if (isSel) Amber400 else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                                .clickable { orderType = ot }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(ot, color = if (isSel) Amber300 else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                // Advisory Risk & Correlation Warnings (informational only; never blocks submission)
                val guardrailWarnings = if (isFa) guardrailResult?.warningsFa.orEmpty() else guardrailResult?.warningsEn.orEmpty()
                if (guardrailWarnings.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Amber500.copy(alpha = 0.14f))
                            .border(1.dp, Amber400.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (isFa) "⚠️ هشدار مدیریت ریسک (صرفاً جهت اطلاع — ثبت معامله باز است):"
                            else "⚠️ Risk Advisory (Informational — Order Entry Allowed):",
                            color = Amber300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                        guardrailWarnings.forEach { warn ->
                            Text("• $warn", color = Slate200, fontSize = 11.sp, fontFamily = VazirmatnFontFamily, lineHeight = 16.sp)
                        }
                    }
                }

                if (liquidityResult != null && !liquidityResult.isLiquid) {
                    val liqMsg = if (isFa) liquidityResult.warningFa else liquidityResult.warningEn
                    if (liqMsg.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Amber500.copy(alpha = 0.15f))
                                .border(1.dp, Amber400.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(8.dp)
                        ) {
                            Text("⚠️ $liqMsg", color = Amber300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                        }
                    }
                }

                // Pre-filled Editable Entry / SL / TP1 fields
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TicketPriceField(
                        label = if (isFa) "ورود (Entry)" else "Entry",
                        value = entryText,
                        onValueChange = { entryText = it },
                        accent = Cyan300,
                        modifier = Modifier.weight(1f)
                    )
                    TicketPriceField(
                        label = if (isFa) "حد ضرر SL" else "SL",
                        value = slText,
                        onValueChange = { slText = it },
                        accent = Rose400,
                        modifier = Modifier.weight(1f)
                    )
                    TicketPriceField(
                        label = if (isFa) "هدف TP1" else "TP1",
                        value = tp1Text,
                        onValueChange = { tp1Text = it },
                        accent = Emerald400,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Risk % Selector + Gold Beginner Cap Notice
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isGold) {
                                if (isFa) "ریسک معامله (توصیه طلا ≤ ۰.۵٪):" else "Risk % (Gold beginner ≤ 0.5%):"
                            } else {
                                if (isFa) "درصد ریسک معامله:" else "Risk %:"
                            },
                            color = if (isGold && selectedRiskPct > spec.beginnerMaxRiskPct) Amber300 else Slate300,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                        Text(
                            text = "R:R $rrStr • $${String.format(Locale.US, "%.1f", riskAmount)}",
                            color = Amber300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.25f, 0.5f, 1.0f, 2.0f).forEach { r ->
                            val isSel = kotlin.math.abs(selectedRiskPct - r) < 0.05f
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSel) Blue600.copy(alpha = 0.5f) else Color(0x18FFFFFF))
                                    .border(1.dp, if (isSel) Cyan400 else Color(0x22FFFFFF), RoundedCornerShape(6.dp))
                                    .clickable {
                                        manualLotEdited = false
                                        selectedRiskPct = r
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text("$r%", color = if (isSel) Cyan300 else Slate300, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }

                if (isGold && autoLotCalc.isUnderMinLot) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Amber500.copy(alpha = 0.16f))
                            .border(1.dp, Amber400.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = if (isFa) "⚠️ حجم ریسک دقیق طلا (${String.format(Locale.US, "%.3f", autoLotCalc.exactLots)} لات) کمتر از حداقل ۰.۰۱ لات بروکر است. با ۰.۰۱ لات (۱ انس)، ریسک واقعی حدود $${String.format(Locale.US, "%.1f", autoLotCalc.actualRiskAtMinLotUsd)} می‌شود."
                            else "⚠️ Exact Gold risk size (${String.format(Locale.US, "%.3f", autoLotCalc.exactLots)} lots) is below 0.01 min lot. 0.01 lot (1 oz) risks ~$${String.format(Locale.US, "%.1f", autoLotCalc.actualRiskAtMinLotUsd)}.",
                            color = Amber300,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily,
                            lineHeight = 16.sp
                        )
                    }
                }

                // Volume / Lot Size Selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isFa) if (isGold) "حجم لات (۱۰۰ انس = ۱ لات):" else "حجم لات معامله:" else "Lot Size:",
                            color = Slate300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = VazirmatnFontFamily
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            IconButton(
                                onClick = {
                                    manualLotEdited = true
                                    if (lotSize > 0.015) lotSize = ((lotSize - 0.01) * 100).roundToInt() / 100.0
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x25FFFFFF))
                            ) {
                                Text("-", color = Slate100, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x18000000))
                                    .border(1.dp, Blue400.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    if (isGold) String.format(Locale.US, "%.2f Lot (%.0foz)", lotSize, lotSize * 100.0)
                                    else String.format(Locale.US, "%.2f Lot", lotSize),
                                    color = Amber300,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            IconButton(
                                onClick = {
                                    manualLotEdited = true
                                    if (lotSize < 50.0) lotSize = ((lotSize + 0.01) * 100).roundToInt() / 100.0
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x25FFFFFF))
                            ) {
                                Text("+", color = Slate100, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0.01, 0.02, 0.05, 0.10, 0.25, 0.50).forEach { preset ->
                            val isSel = kotlin.math.abs(lotSize - preset) < 0.005
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSel) Amber400.copy(alpha = 0.25f) else Color(0x12FFFFFF))
                                    .border(1.dp, if (isSel) Amber400 else Color(0x1FFFFFFF), RoundedCornerShape(6.dp))
                                    .clickable {
                                        manualLotEdited = true
                                        lotSize = preset
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text(String.format(Locale.US, "%.2f", preset), color = if (isSel) Amber300 else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }

                // Secondary Collapsible MT5 Assist (Honest copy chips + installed-only launch + MQL5 EA webhook)
                if (!isIrt) {
                    val mtSymbol = formatMtBrokerSymbol(request.symbol, brokerSuffix)
                    val lotStr = String.format(Locale.US, "%.2f", lotSize)
                    val entryFmtClean = String.format(Locale.US, if (entryVal < 1.0) "%.4f" else "%.2f", entryVal)
                    val slFmtClean = String.format(Locale.US, if (slVal < 1.0) "%.4f" else "%.2f", slVal)
                    val tpFmtClean = String.format(Locale.US, if (tp1Val < 1.0) "%.4f" else "%.2f", tp1Val)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x143B82F6))
                            .border(1.dp, Blue400.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showMt5Assist = !showMt5Assist },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isFa) "کمک‌یار متاتریدر ۵ و وب‌هوک EA (اختیاری)" else "MetaTrader 5 Assist & EA Webhook (Optional)",
                                color = Blue300,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = VazirmatnFontFamily
                            )
                            Icon(
                                imageVector = if (showMt5Assist) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                contentDescription = if (isFa) "باز و بسته کردن کمک‌یار متاتریدر" else "Toggle MT5 Assist",
                                tint = Blue300,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        AnimatedVisibility(visible = showMt5Assist) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = if (isFa) "نکته صادقانه: اپلیکیشن موبایل متاتریدر اجازه پرکردن خودکار فیلدهای ورود/SL/TP از بیرون را نمی‌دهد. با لمس هر مقدار آن را کپی کنید یا از وب‌هوک اکسپرت (MQL5) استفاده نمایید."
                                    else "Note: MetaQuotes mobile app blocks third-party pre-filling of order fields. Use 1-tap copy chips below or dispatch JSON to an MQL5 EA webhook.",
                                    color = Slate300,
                                    fontSize = 11.sp,
                                    fontFamily = VazirmatnFontFamily,
                                    lineHeight = 16.sp
                                )

                                // Platform + Broker Suffix
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(true to "MT5", false to "MT4").forEach { (m5, lbl) ->
                                        val isSel = preferMt5 == m5
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSel) Blue600.copy(alpha = 0.4f) else Color(0x14FFFFFF))
                                                .border(1.dp, if (isSel) Blue400 else Color(0x22FFFFFF), RoundedCornerShape(6.dp))
                                                .clickable { preferMt5 = m5 }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(lbl, color = if (isSel) Color.White else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    listOf("" to "Std", "m" to "m", ".a" to ".a", "-ECN" to "-ECN").forEach { (sfx, lbl) ->
                                        val isSel = brokerSuffix == sfx
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSel) Cyan500.copy(alpha = 0.25f) else Color(0x12FFFFFF))
                                                .border(1.dp, if (isSel) Cyan400 else Color(0x1FFFFFFF), RoundedCornerShape(6.dp))
                                                .clickable { brokerSuffix = sfx }
                                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                        ) {
                                            Text(lbl, color = if (isSel) Cyan300 else Slate300, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }

                                // 1-tap individual copy chips
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        (if (isFa) "کپی نماد" else "Symbol") to mtSymbol,
                                        "Entry" to entryFmtClean,
                                        "SL" to slFmtClean,
                                        "TP" to tpFmtClean,
                                        "Lot" to lotStr
                                    ).forEach { (chipTitle, copyVal) ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color(0x1EFFFFFF))
                                                .border(1.dp, Blue400.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                                .clickable {
                                                    copyToClipboard(context, chipTitle, copyVal)
                                                    mtInstalledNotice = if (isFa) "مقدار «$copyVal» در حافظه کپی شد." else "Copied $copyVal"
                                                }
                                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                        ) {
                                            Text("$chipTitle: $copyVal", color = Slate100, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }

                                // Launch ONLY if installed
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val updatedReq = request.copy(
                                                direction = direction,
                                                suggestedOrderType = orderType,
                                                entryPriceValue = entryVal,
                                                stopLossValue = slVal,
                                                tp1Value = tp1Val
                                            )
                                            val opened = launchMetaTraderOrder(
                                                context = context,
                                                request = updatedReq,
                                                lotSize = lotSize,
                                                preferMt5 = preferMt5,
                                                symbolSuffix = brokerSuffix,
                                                onlyIfInstalled = true
                                            )
                                            mtInstalledNotice = if (opened) {
                                                if (isFa) "مقادیر کپی شد و اپ متاتریدر باز شد." else "Copied summary & opened MetaTrader."
                                            } else {
                                                if (isFa) "همه مقادیر کپی شد، اما اپلیکیشن متاتریدر روی گوشی نصب نیست." else "Summary copied, but MetaTrader app is not installed."
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Blue400.copy(alpha = 0.6f)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            if (isFa) "کپی و باز کردن MT5" else "Copy & Open MT5",
                                            color = Blue300,
                                            fontSize = 11.sp,
                                            fontFamily = VazirmatnFontFamily
                                        )
                                    }
                                    if (mtInstalledNotice?.contains("نصب نیست") == true || mtInstalledNotice?.contains("not installed") == true) {
                                        OutlinedButton(
                                            onClick = { openMetaTraderStore(context, preferMt5) },
                                            shape = RoundedCornerShape(8.dp),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, Amber400.copy(alpha = 0.6f))
                                        ) {
                                            Text(if (isFa) "نصب از استور" else "Store", color = Amber300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                        }
                                    }
                                }

                                if (mtInstalledNotice != null) {
                                    Text(mtInstalledNotice!!, color = Cyan300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                }

                                // Optional MQL5 EA Webhook Bridge
                                if (onSendWebhook != null) {
                                    Text(
                                        if (isFa) "آدرس وب‌هوک اکسپرت متاتریدر (MQL5 EA Bridge):" else "Optional MQL5 EA Webhook URL:",
                                        color = Slate400,
                                        fontSize = 11.sp,
                                        fontFamily = VazirmatnFontFamily
                                    )
                                    BasicTextField(
                                        value = webhookUrl,
                                        onValueChange = { webhookUrl = it },
                                        textStyle = TextStyle(color = Slate100, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF0F172A))
                                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 7.dp),
                                        decorationBox = { inner ->
                                            if (webhookUrl.isEmpty()) {
                                                Text("https://your-ea-bridge.example/order", color = Slate500, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                            }
                                            inner()
                                        }
                                    )
                                    Button(
                                        onClick = {
                                            if (webhookUrl.isBlank()) {
                                                webhookStatus = if (isFa) "ابتدا آدرس وب‌هوک را وارد کنید." else "Enter a webhook URL first."
                                            } else {
                                                isSendingWebhook = true
                                                webhookStatus = null
                                                val payload = """{"symbol":"$mtSymbol","action":"$direction","orderType":"$orderType","entry":$entryFmtClean,"sl":$slFmtClean,"tp":$tpFmtClean,"lots":$lotStr}"""
                                                scope.launch {
                                                    val res = onSendWebhook(webhookUrl, payload)
                                                    isSendingWebhook = false
                                                    webhookStatus = res.fold(
                                                        onSuccess = { code -> if (isFa) "ارسال شد ($code)" else "Dispatched ($code)" },
                                                        onFailure = { err -> err.message ?: "Error" }
                                                    )
                                                }
                                            }
                                        },
                                        enabled = !isSendingWebhook,
                                        shape = RoundedCornerShape(8.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Blue600),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            if (isSendingWebhook) (if (isFa) "در حال ارسال..." else "Sending...")
                                            else (if (isFa) "ارسال JSON به وب‌هوک متاتریدر" else "Send JSON to MQL5 Webhook"),
                                            fontSize = 11.sp,
                                            color = Color.White,
                                            fontFamily = VazirmatnFontFamily
                                        )
                                    }
                                    if (webhookStatus != null) {
                                        Text(webhookStatus!!, color = Amber300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    }
                                }

                                // Direct AWS MT5 Bridge / MetaApi Cloud Execution inside Dialog when connected
                                if (onSendMetaApiOrder != null && (bridgeConfig.hasMetaApiCredentials || bridgeConfig.hasSelfHostedBridge)) {
                                    val isAwsRoute = bridgeConfig.hasSelfHostedBridge &&
                                        (bridgeConfig.executionMode != com.example.network.MetaTraderExecutionMode.METAAPI || !bridgeConfig.hasMetaApiCredentials)
                                    Button(
                                        onClick = {
                                            isSendingMetaApi = true
                                            metaApiStatus = null
                                            val isLimit = orderType.contains("LIMIT", ignoreCase = true)
                                            scope.launch {
                                                val res = onSendMetaApiOrder(
                                                    request.symbol,
                                                    direction,
                                                    lotSize,
                                                    entryVal,
                                                    slVal,
                                                    tp1Val,
                                                    isLimit
                                                )
                                                isSendingMetaApi = false
                                                metaApiStatus = res.fold(
                                                    onSuccess = { tr ->
                                                        if (isFa) "ثبت موفق در متاتریدر (#${tr.orderId ?: tr.stringCode})"
                                                        else "Executed (#${tr.orderId ?: tr.stringCode})"
                                                    },
                                                    onFailure = { err -> err.message ?: "Bridge Error" }
                                                )
                                            }
                                        },
                                        enabled = !isSendingMetaApi && entryVal > 0.0 && slVal > 0.0 && tp1Val > 0.0,
                                        shape = RoundedCornerShape(8.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Emerald600),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            if (isSendingMetaApi) {
                                                if (isFa) "در حال ارسال به متاتریدر..." else "Sending to MT5..."
                                            } else if (isAwsRoute) {
                                                if (isFa) "⚡ اجرای مستقیم در سرور AWS MT5" else "⚡ Execute Live via AWS MT5"
                                            } else {
                                                if (isFa) "⚡ اجرای مستقیم در حساب MetaApi" else "⚡ Execute Live via MetaApi"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            fontFamily = VazirmatnFontFamily
                                        )
                                    }
                                    if (metaApiStatus != null) {
                                        Text(metaApiStatus!!, color = Emerald300, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
                                    }
                                }
                            }
                        }
                    }
                }

            }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = Color(0x18FFFFFF))
                Spacer(modifier = Modifier.height(10.dp))

                // Primary In-App CTA (pinned outside scroll so always visible & clickable)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Slate300)
                    ) {
                        Text(if (isFa) "انصراف" else "Cancel", fontFamily = VazirmatnFontFamily)
                    }

                    Button(
                        onClick = {
                            onConfirmAndSend(
                                direction,
                                orderType,
                                entryVal,
                                slVal,
                                tp1Val,
                                selectedRiskPct,
                                lotSize,
                                preferMt5,
                                brokerSuffix
                            )
                        },
                        enabled = entryVal > 0.0 && slVal > 0.0 && tp1Val > 0.0,
                        modifier = Modifier
                            .weight(2f)
                            .testTag("confirm_and_send_metatrader_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isIrt) Amber500 else Emerald600,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = if (isFa) "ثبت آزمایشی در برنامه (ژورنال)" else "Confirm Paper Order (In-App)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FrostedOrderParamRow(title: String, value: String, isFa: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = Slate400, fontSize = 12.sp, fontFamily = VazirmatnFontFamily)
        Text(value, color = Slate200, fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun FrostedFloatingBottomNav(
    currentTab: String,
    isFa: Boolean,
    onTabSelected: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(IbkrSurface)
                .border(1.dp, IbkrBorder, RoundedCornerShape(16.dp))
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Markets
                FrostedBottomNavItem(
                    icon = Icons.Filled.List,
                    label = if (isFa) "بازارها" else "Markets",
                    isSelected = currentTab == "MARKET",
                    onClick = { onTabSelected("MARKET") }
                )
                // 2. Scanner
                FrostedBottomNavItem(
                    icon = Icons.Filled.Radar,
                    label = if (isFa) "اسکنر" else "Scanner",
                    isSelected = currentTab == "SCANNER",
                    onClick = { onTabSelected("SCANNER") }
                )
                // 3. Chart
                FrostedBottomNavItem(
                    icon = Icons.Filled.CandlestickChart,
                    label = if (isFa) "نمودار" else "Chart",
                    isSelected = currentTab == "CHART",
                    onClick = { onTabSelected("CHART") }
                )
                // 4. Journal / Portfolio
                FrostedBottomNavItem(
                    icon = Icons.Filled.AccountBalanceWallet,
                    label = if (isFa) "ژورنال" else "Journal",
                    isSelected = currentTab == "JOURNAL",
                    onClick = { onTabSelected("JOURNAL") }
                )
                // 5. Settings / More
                FrostedBottomNavItem(
                    icon = Icons.Filled.Settings,
                    label = if (isFa) "تنظیمات" else "Settings",
                    isSelected = currentTab == "MORE",
                    onClick = { onTabSelected("MORE") }
                )
            }
        }
    }
}

@Composable
fun FrostedBottomNavItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val activeColor = IbkrBid
    val inactiveColor = IbkrTextSecondary

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = 3.dp)
    ) {
        Box(
            modifier = Modifier
                .background(
                    if (isSelected) activeColor.copy(alpha = 0.2f) else Color.Transparent,
                    RoundedCornerShape(10.dp)
                )
                .border(
                    1.dp,
                    if (isSelected) activeColor.copy(alpha = 0.5f) else Color.Transparent,
                    RoundedCornerShape(10.dp)
                )
                .padding(horizontal = 12.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) activeColor else inactiveColor,
                modifier = Modifier.size(19.dp)
            )
        }
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected) IbkrTextPrimary else inactiveColor,
            fontFamily = VazirmatnFontFamily
        )
    }
}
