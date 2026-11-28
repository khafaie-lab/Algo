package com.example

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.quant.ExecutionCostModel
import com.example.quant.QuantScannerEngine
import com.example.ui.theme.*
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BacktestLabDialog(
    initialSymbol: String,
    initialTimeframe: String,
    watchlistSymbols: List<String>,
    currentParams: StrategyParams,
    backtestState: BacktestLabState,
    isFa: Boolean,
    onRunBacktest: (
        symbol: String,
        timeframe: String,
        candleLimit: Int,
        minScore: Int,
        atrMult: Float,
        targetRr: Double,
        directionFilter: String,
        costModel: ExecutionCostModel?
    ) -> Unit,
    onCancelBacktest: () -> Unit = {},
    onApplyParams: (atrMult: Float, timeframe: String) -> Unit,
    onDismiss: () -> Unit
) {
    val cleanInitSymbol = remember(initialSymbol, watchlistSymbols) {
        if (initialSymbol.contains("IRT", ignoreCase = true) || initialSymbol.isBlank()) {
            watchlistSymbols.firstOrNull { !it.contains("IRT", ignoreCase = true) } ?: "XAU/USD"
        } else {
            initialSymbol
        }
    }
    var selectedSymbol by remember { mutableStateOf(cleanInitSymbol) }
    var selectedTimeframe by remember {
        mutableStateOf(if (initialTimeframe == "ALL" || initialTimeframe.isBlank()) "1h" else initialTimeframe)
    }
    var isSimpleMode by remember { mutableStateOf(true) }
    var activePreset by remember { mutableStateOf("BALANCED") }
    var candleLimit by remember { mutableIntStateOf(500) }
    var minScore by remember { mutableIntStateOf(58) }
    var atrMult by remember { mutableFloatStateOf(currentParams.atrMultiplier) }
    var targetRr by remember { mutableDoubleStateOf(2.0) }
    var directionFilter by remember { mutableStateOf("ALL") }
    var spreadUnits by remember { mutableDoubleStateOf(0.25) }
    var commissionUsd by remember { mutableDoubleStateOf(7.0) }
    var slippageBps by remember { mutableDoubleStateOf(2.5) }
    var swapPerNight by remember { mutableDoubleStateOf(-4.5) }
    var executionDelayBars by remember { mutableIntStateOf(0) }
    val tradePageSize = 15
    var loadedTradeCount by remember(backtestState) { mutableIntStateOf(tradePageSize) }

    fun currentCostModel(): ExecutionCostModel = ExecutionCostModel(
        spreadPriceUnits = spreadUnits,
        commissionUsdPerLotRoundTrip = commissionUsd,
        slippageBps = slippageBps,
        swapLongUsdPerLotNight = swapPerNight,
        swapShortUsdPerLotNight = swapPerNight * -0.25,
        executionDelayBars = executionDelayBars
    )

    val symbolOptions = remember(watchlistSymbols, selectedSymbol) {
        (listOf("XAU/USD", selectedSymbol) + watchlistSymbols)
            .filter { !it.contains("IRT", ignoreCase = true) && it.isNotBlank() }
            .distinct()
    }

    val listState = rememberLazyListState()
    val dateFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.US) }
    val numFmt = remember { NumberFormat.getNumberInstance(Locale.US) }
    val latestOnCancel by rememberUpdatedState(onCancelBacktest)

    DisposableEffect(Unit) {
        onDispose {
            latestOnCancel()
        }
    }

    // Auto-run once when dialog opens so the user sees immediate results
    LaunchedEffect(cleanInitSymbol) {
        onRunBacktest(
            selectedSymbol,
            selectedTimeframe,
            candleLimit,
            minScore,
            atrMult,
            targetRr,
            directionFilter,
            currentCostModel()
        )
    }

    val isLoading = backtestState is BacktestLabState.Loading
    var loadingElapsedSec by remember(isLoading) { mutableIntStateOf(0) }
    LaunchedEffect(isLoading) {
        if (isLoading) {
            loadingElapsedSec = 0
            while (true) {
                kotlinx.coroutines.delay(1_000L)
                loadingElapsedSec += 1
            }
        }
    }

    BackHandler(enabled = true) {
        onCancelBacktest()
        onDismiss()
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(50f)
            .pointerInput(Unit) { detectTapGestures {} }
            .testTag("backtest_lab_dialog"),
        color = AppBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .background(AppAccent.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                .border(1.dp, AppAccent.copy(alpha = 0.45f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Science, contentDescription = null, tint = AppAccent, modifier = Modifier.size(19.dp))
                        }
                        Column {
                            Text(
                                text = if (isFa) "آزمایشگاه بک‌تست (بررسی عملکرد گذشته)" else "Quant Backtest Lab",
                                color = AppText,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = MinimalPersianFontFamily
                            )
                            Text(
                                text = if (isFa) "آزمایش استراتژی روی کندل‌های واقعی گذشته با کسر هزینه معامله"
                                else "Walk-forward simulation with realistic fees & slippage",
                                color = AppTextSecondary,
                                fontSize = 11.sp,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = if (isFa) "بستن آزمایشگاه بک‌تست" else "Close Backtest Lab",
                            tint = AppTextSecondary
                        )
                    }
                }

                // Simple vs Advanced Mode Tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AppSurfaceVariant)
                        .border(1.dp, AppBorder, RoundedCornerShape(10.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSimpleMode) AppAccent.copy(alpha = 0.22f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (isSimpleMode) AppAccent else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { isSimpleMode = true }
                            .padding(vertical = 8.dp)
                            .testTag("backtest_mode_simple"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isFa) "حالت ساده (تازه‌کار)" else "Simple Mode (Beginner)",
                            color = if (isSimpleMode) AppAccent else AppTextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = MinimalPersianFontFamily
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (!isSimpleMode) AppAccent.copy(alpha = 0.22f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (!isSimpleMode) AppAccent else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { isSimpleMode = false }
                            .padding(vertical = 8.dp)
                            .testTag("backtest_mode_advanced"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Filled.Tune,
                                contentDescription = null,
                                tint = if (!isSimpleMode) AppAccent else AppTextSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (isFa) "تنظیمات پیشرفته" else "Advanced Tuning",
                                color = if (!isSimpleMode) AppAccent else AppTextSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }
                    }
                }

                // Virtualized Paginated LazyColumn Body (prevents memory pressure & scroll crashes)
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("backtest_lab_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item(key = "controls_card") {
                    // 1. Controls Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppSurfaceVariant)
                            .border(1.dp, AppBorder, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isSimpleMode) {
                            Text(
                                text = if (isFa) "بک‌تست یعنی شبیه‌سازی معاملات روی کندل‌های واقعی گذشته تا پیش از ورود واقعی مطمئن شوید استراتژی در مجموع سودآور بوده است. یک حالت آماده انتخاب کنید:"
                                else "Pick a 1-tap preset below to test how the strategy performed on historical candles after realistic trading costs:",
                                color = AppTextSecondary,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }

                        // Asset Selector
                        SelectorStrip(
                            label = if (isFa) "نماد:" else "Asset:",
                            options = symbolOptions.map { sym ->
                                val title = if (sym == "XAU/USD") (if (isFa) "XAU/USD (طلا)" else "XAU/USD (Gold)") else sym
                                sym to title
                            },
                            selectedKey = selectedSymbol,
                            onSelect = { selectedSymbol = it }
                        )

                        // Timeframe Selector (includes 1m, 3m, 5m scalping timeframes)
                        SelectorStrip(
                            label = if (isFa) "تایم‌فریم:" else "TF:",
                            options = listOf("1m", "3m", "5m", "15m", "1h", "4h", "1d").map { it to it.uppercase() },
                            selectedKey = selectedTimeframe,
                            onSelect = { tf ->
                                selectedTimeframe = tf
                                if (tf in listOf("1m", "3m", "5m") && candleLimit < 1000) {
                                    candleLimit = 1000
                                }
                            }
                        )

                        if (selectedTimeframe in listOf("1m", "3m", "5m")) {
                            val tfNote = when {
                                selectedTimeframe == "3m" && selectedSymbol.contains("XAU", ignoreCase = true) ->
                                    if (isFa) "تایم ۳ دقیقه طلا از کندل مستقیم AronMarkets MT5 یا تجمیع دقیق کندل‌های ۱ دقیقه واقعی تامین می‌شود."
                                    else "3m Gold bars load natively from AronMarkets MT5 or aggregate from real 1m bars."
                                selectedTimeframe == "1m" ->
                                    if (isFa) "عمق ۱۰۰۰ کندل ≈ ۱۶.۶ ساعت معاملاتی اخیر (مناسب اسکالپ سریع)"
                                    else "1000 bars ≈ 16.6 hours of 1m price action (Scalping)"
                                selectedTimeframe == "3m" ->
                                    if (isFa) "عمق ۱۰۰۰ کندل ≈ ۵۰ ساعت معاملاتی اخیر (مناسب اسکالپ ۳ دقیقه)"
                                    else "1000 bars ≈ 50 hours of 3m price action"
                                else ->
                                    if (isFa) "عمق ۱۰۰۰ کندل ≈ ۳.۵ روز معاملاتی اخیر (تایم‌فریم ۵ دقیقه)"
                                    else "1000 bars ≈ 3.5 days of 5m price action"
                            }
                            Text(
                                text = tfNote,
                                color = Cyan300,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                fontFamily = MinimalPersianFontFamily
                            )
                        }

                        // 1-Tap Beginner Presets
                        Text(
                            text = if (isFa) "پریست‌های آماده (تک‌لمسی):" else "1-Tap Strategy Presets:",
                            color = AppTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = MinimalPersianFontFamily
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PresetChip(
                                title = if (isFa) "محافظه‌کارانه (تازه‌کار)" else "Conservative",
                                subtitle = if (isFa) "امتیاز +70 • کم‌ریسک" else "Score 70+ • Low Risk",
                                selected = activePreset == "CONSERVATIVE",
                                accent = Emerald400,
                                testTag = "backtest_preset_conservative",
                                onClick = {
                                    activePreset = "CONSERVATIVE"
                                    minScore = 70
                                    atrMult = 1.5f
                                    targetRr = 2.0
                                    candleLimit = if (selectedTimeframe in listOf("1m", "3m", "5m")) 1000 else 500
                                    directionFilter = "ALL"
                                    loadedTradeCount = tradePageSize
                                    onRunBacktest(selectedSymbol, selectedTimeframe, candleLimit, 70, 1.5f, 2.0, "ALL", currentCostModel())
                                }
                            )
                            PresetChip(
                                title = if (isFa) "متعادل (استاندارد)" else "Balanced",
                                subtitle = if (isFa) "امتیاز +58 • متعارف" else "Score 58+ • Standard",
                                selected = activePreset == "BALANCED",
                                accent = AppAccent,
                                testTag = "backtest_preset_balanced",
                                onClick = {
                                    activePreset = "BALANCED"
                                    minScore = 58
                                    atrMult = 1.5f
                                    targetRr = 2.0
                                    candleLimit = if (selectedTimeframe in listOf("1m", "3m", "5m")) 1000 else 500
                                    directionFilter = "ALL"
                                    loadedTradeCount = tradePageSize
                                    onRunBacktest(selectedSymbol, selectedTimeframe, candleLimit, 58, 1.5f, 2.0, "ALL", currentCostModel())
                                }
                            )
                            PresetChip(
                                title = if (isFa) "اسکالپ طلا ۳ دقیقه" else "Gold 3m Scalp",
                                subtitle = if (isFa) "طلا 3M • امتیاز +58" else "XAU/USD 3M • 58+",
                                selected = activePreset == "GOLD_3M",
                                accent = Cyan400,
                                testTag = "backtest_preset_gold_3m",
                                onClick = {
                                    activePreset = "GOLD_3M"
                                    selectedSymbol = "XAU/USD"
                                    selectedTimeframe = "3m"
                                    minScore = 58
                                    atrMult = 1.5f
                                    targetRr = 2.0
                                    candleLimit = 1000
                                    directionFilter = "ALL"
                                    loadedTradeCount = tradePageSize
                                    onRunBacktest("XAU/USD", "3m", 1000, 58, 1.5f, 2.0, "ALL", currentCostModel())
                                }
                            )
                            PresetChip(
                                title = if (isFa) "تخصصی طلا (1H)" else "Gold (XAU/USD 1H)",
                                subtitle = if (isFa) "طلا 1H • امتیاز +62" else "XAU/USD 1H • 62+",
                                selected = activePreset == "GOLD",
                                accent = Amber400,
                                testTag = "backtest_preset_gold",
                                onClick = {
                                    activePreset = "GOLD"
                                    selectedSymbol = "XAU/USD"
                                    selectedTimeframe = "1h"
                                    minScore = 62
                                    atrMult = 1.5f
                                    targetRr = 2.0
                                    candleLimit = 500
                                    directionFilter = "ALL"
                                    loadedTradeCount = tradePageSize
                                    onRunBacktest("XAU/USD", "1h", 500, 62, 1.5f, 2.0, "ALL", currentCostModel())
                                }
                            )
                        }

                        // Granular Advanced Controls (collapsed in Simple Mode)
                        AnimatedVisibility(visible = !isSimpleMode) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                HorizontalDivider(color = AppBorder.copy(alpha = 0.6f))
                                SelectorStrip(
                                    label = if (isFa) "عمق تاریخچه:" else "History:",
                                    options = listOf(
                                        260 to (if (isFa) "۲۶۰ کندل" else "260 bars"),
                                        500 to (if (isFa) "۵۰۰ کندل" else "500 bars"),
                                        1000 to (if (isFa) "۱۰۰۰ کندل" else "1000 bars")
                                    ),
                                    selectedKey = candleLimit,
                                    onSelect = { candleLimit = it; activePreset = "CUSTOM" }
                                )
                                SelectorStrip(
                                    label = if (isFa) "حداقل امتیاز ورود:" else "Min Score:",
                                    options = listOf(45, 58, 70, 78).map { it to "$it+" },
                                    selectedKey = minScore,
                                    onSelect = { minScore = it; activePreset = "CUSTOM" }
                                )
                                SelectorStrip(
                                    label = if (isFa) "ضریب SL (ATR):" else "SL ATR:",
                                    options = listOf(1.0f, 1.5f, 2.0f, 2.5f).map { it to "${it}x" },
                                    selectedKey = atrMult,
                                    onSelect = { atrMult = it; activePreset = "CUSTOM" }
                                )
                                SelectorStrip(
                                    label = if (isFa) "نسبت R:R هدف:" else "Target R:R:",
                                    options = listOf(1.5, 2.0, 2.5, 3.0).map { it to "1:$it" },
                                    selectedKey = targetRr,
                                    onSelect = { targetRr = it; activePreset = "CUSTOM" }
                                )
                                SelectorStrip(
                                    label = if (isFa) "جهت:" else "Side:",
                                    options = listOf(
                                        "ALL" to (if (isFa) "خرید و فروش" else "Both"),
                                        "LONG" to (if (isFa) "فقط Long" else "Long Only"),
                                        "SHORT" to (if (isFa) "فقط Short" else "Short Only")
                                    ),
                                    selectedKey = directionFilter,
                                    onSelect = { directionFilter = it; activePreset = "CUSTOM" }
                                )
                                SelectorStrip(
                                    label = if (isFa) "اسپرد:" else "Spread:",
                                    options = listOf(0.15, 0.25, 0.40, 0.70).map { it to "$$it" },
                                    selectedKey = spreadUnits,
                                    onSelect = { spreadUnits = it }
                                )
                                SelectorStrip(
                                    label = if (isFa) "کمیسیون:" else "Comm/Lot:",
                                    options = listOf(0.0, 4.0, 7.0, 12.0).map { it to "$${it.toInt()}" },
                                    selectedKey = commissionUsd,
                                    onSelect = { commissionUsd = it }
                                )
                                SelectorStrip(
                                    label = if (isFa) "اسلیپیج/تاخیر:" else "Slip/Delay:",
                                    options = listOf(0 to "0b", 1 to "+1b", 2 to "+2b"),
                                    selectedKey = executionDelayBars,
                                    onSelect = { executionDelayBars = it }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    loadedTradeCount = tradePageSize
                                    onRunBacktest(
                                        selectedSymbol,
                                        selectedTimeframe,
                                        candleLimit,
                                        minScore,
                                        atrMult,
                                        targetRr,
                                        directionFilter,
                                        currentCostModel()
                                    )
                                },
                                enabled = !isLoading,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AppAccent),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("run_backtest_button")
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        if (isFa) "در حال شبیه‌سازی..." else "Running...",
                                        color = Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                } else {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        if (isFa) "اجرای بک‌تست" else "Run Backtest",
                                        color = Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = { onApplyParams(atrMult, selectedTimeframe) },
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, AppBullish.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = AppBullish, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    if (isFa) "اعمال به اسکنر" else "Apply Params",
                                    color = AppBullish,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = MinimalPersianFontFamily
                                )
                            }
                        }
                    }
                    }

                    // 2. State-Handled Results View
                    when (backtestState) {
                        is BacktestLabState.Idle -> {
                            item(key = "state_idle") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (isFa) "یک نماد و پریست انتخاب کرده و روی «اجرای بک‌تست» بزنید." else "Select a preset or parameters and tap Run Backtest.",
                                        color = AppTextSecondary,
                                        fontSize = 12.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                }
                            }
                        }
                        is BacktestLabState.Loading -> {
                            item(key = "state_loading") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppSurfaceVariant)
                                        .border(1.dp, AppAccent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                        .padding(20.dp)
                                        .testTag("backtest_loading_card"),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator(color = AppAccent, modifier = Modifier.size(32.dp))
                                    Text(
                                        text = if (isFa) "در حال بارگذاری کندل‌های $selectedSymbol ($selectedTimeframe) و شبیه‌سازی..."
                                        else "Loading $selectedSymbol ($selectedTimeframe) bars & running simulation...",
                                        color = AppText,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                    Text(
                                        text = if (isFa) "زمان سپری‌شده: ${loadingElapsedSec} ثانیه (حداکثر ۲۵ ثانیه)"
                                        else "Elapsed: ${loadingElapsedSec}s (25s timeout)",
                                        color = AppTextSecondary,
                                        fontSize = 11.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                    OutlinedButton(
                                        onClick = onCancelBacktest,
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, AppBearish.copy(alpha = 0.6f)),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("cancel_backtest_button")
                                    ) {
                                        Text(
                                            text = if (isFa) "لغو بارگذاری" else "Cancel Loading",
                                            color = AppBearish,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                            }
                        }
                        is BacktestLabState.Error -> {
                            item(key = "state_error") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppBearish.copy(alpha = 0.12f))
                                        .border(1.dp, AppBearish.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = backtestState.message,
                                        color = AppBearish,
                                        fontSize = 11.5.sp,
                                        lineHeight = 17.sp,
                                        fontFamily = MinimalPersianFontFamily
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            loadedTradeCount = tradePageSize
                                            onRunBacktest(
                                                selectedSymbol,
                                                selectedTimeframe,
                                                candleLimit,
                                                minScore,
                                                atrMult,
                                                targetRr,
                                                directionFilter,
                                                currentCostModel()
                                            )
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, AppAccent.copy(alpha = 0.65f)),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("retry_backtest_button")
                                    ) {
                                        Text(
                                            text = if (isFa) "تلاش مجدد" else "Retry Backtest",
                                            color = AppAccent,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                            }
                        }
                        is BacktestLabState.Success -> {
                            val report = backtestState.report
                            val pagedTrades = report.trades.take(loadedTradeCount)
                            val remainingTrades = (report.trades.size - pagedTrades.size).coerceAtLeast(0)

                            item(key = "verdict_and_audit") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    BeginnerVerdictCard(report = report, isFa = isFa)

                                    if (report.shortTimeframeWarning.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Amber400.copy(alpha = 0.14f))
                                                .border(1.dp, Amber400.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                                .padding(8.dp)
                                        ) {
                                            Text(
                                                text = "⚠️ ${report.shortTimeframeWarning}",
                                                color = Amber400,
                                                fontSize = 10.5.sp,
                                                fontFamily = MinimalPersianFontFamily
                                            )
                                        }
                                    }

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(AppSurfaceVariant)
                                            .border(1.dp, AppBorder, RoundedCornerShape(8.dp))
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = "${report.dataSource} • ${report.candleCount} کندل (${report.timeframe.uppercase()} + ${report.htfTimeframe.uppercase()}) • هزینه ${report.roundTripCostBps.toInt()}bps",
                                            color = AppAccent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        if (report.startTimestamp > 0L && report.endTimestamp > 0L) {
                                            Text(
                                                text = "${dateFmt.format(Date(report.startTimestamp))} → ${dateFmt.format(Date(report.endTimestamp))}",
                                                color = AppTextSecondary,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                        val cm = report.executionCostModel
                                        Text(
                                            text = "Spread=${cm.spreadPriceUnits} • Comm=$${cm.commissionUsdPerLotRoundTrip}/lot • Slip=${cm.slippageBps}bps • Delay=${cm.executionDelayBars}b • Expired=${report.expiredLimitOrders} • Canceled=${report.canceledInvalidOrders}",
                                            color = AppTextSecondary,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        if (report.gradeRationale.isNotBlank()) {
                                            Text(
                                                text = report.gradeRationale,
                                                color = AppText,
                                                fontSize = 10.5.sp,
                                                fontFamily = MinimalPersianFontFamily
                                            )
                                        }
                                    }

                                    if (report.walkForwardFolds.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            report.walkForwardFolds.forEach { fold ->
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(7.dp))
                                                        .background(AppSurfaceVariant)
                                                        .border(1.dp, AppBorder, RoundedCornerShape(7.dp))
                                                        .padding(horizontal = 8.dp, vertical = 5.dp)
                                                ) {
                                                    Text(
                                                        text = "Fold #${fold.foldIndex}: IS ${String.format(Locale.US, "%+.2fR", fold.isExpectancyR)} | OOS ${String.format(Locale.US, "%+.2fR", fold.oosExpectancyR)} (${fold.oosTrades}T)",
                                                        color = if (fold.oosExpectancyR >= 0.0) AppBullish else AppBearish,
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "امید ریاضی (Expectancy)" else "Expectancy (R)",
                                                value = String.format(Locale.US, "%+.2fR", report.expectancyR),
                                                sub = "PF ${String.format(Locale.US, "%.2f", report.profitFactor)} • ${report.wins}W/${report.losses}L",
                                                hint = if (isFa) "میانگین سود یا زیان در هر معامله (مثبت یعنی سودآور)" else "Avg R gained per trade (> 0 is profitable)",
                                                accent = if (report.expectancyR > 0.0) AppBullish else AppBearish
                                            )
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "نرخ برد (Win Rate)" else "Win Rate",
                                                value = String.format(Locale.US, "%.1f%%", report.winRatePct),
                                                sub = if (isFa) "${report.totalTrades} معامله بسته" else "${report.totalTrades} closed trades",
                                                hint = if (isFa) "درصد معاملات برنده (با R:R=2 حتی ۳۵٪ هم سودده است)" else "% winning trades (35%+ wins at 1:2 R:R)",
                                                accent = if (report.winRatePct >= 45.0) AppBullish else Amber400
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "نمونه آموزشی (IS ۶۰٪)" else "In-Sample (60%)",
                                                value = String.format(Locale.US, "%+.2fR", report.inSampleExpectancyR),
                                                sub = "WR ${String.format(Locale.US, "%.0f%%", report.inSampleWinRatePct)} (${report.inSampleTrades}T)",
                                                hint = if (isFa) "عملکرد روی ۶۰٪ کندل‌های قدیمی‌تر" else "Performance on first 60% of history",
                                                accent = if (report.inSampleExpectancyR >= 0.0) AppBullish else AppBearish
                                            )
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "آزمون جدید (OOS ۴۰٪)" else "Out-of-Sample (40%)",
                                                value = String.format(Locale.US, "%+.2fR", report.oosExpectancyR),
                                                sub = "WR ${String.format(Locale.US, "%.0f%%", report.oosWinRatePct)} (${report.oosTrades}T)",
                                                hint = if (isFa) "آزمون واقعی روی ۴۰٪ کندل‌های اخیر (مهم‌ترین سنجه)" else "Unseen recent 40% bars (key robustness test)",
                                                accent = if (report.oosExpectancyR > 0.0) AppBullish else Amber400
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "بازده خالص (با کسر هزینه)" else "Net Return (After Fees)",
                                                value = String.format(Locale.US, "%+.2f%%", report.netReturnPct),
                                                sub = "$${String.format(Locale.US, "%,.0f", report.initialEquity)} → $${String.format(Locale.US, "%,.0f", report.finalEquity)}",
                                                hint = if (isFa) "سود یا زیان کل حساب با فرض ریسک ۱٪ در هر ترید" else "Cumulative return after spread & slippage",
                                                accent = if (report.netReturnPct >= 0.0) AppBullish else AppBearish
                                            )
                                            KpiTile(
                                                modifier = Modifier.weight(1f),
                                                label = if (isFa) "حداکثر افت سرمایه (DD)" else "Max Drawdown & Fees",
                                                value = String.format(Locale.US, "-%.2f%%", report.maxDrawdownPct),
                                                sub = "${report.roundTripCostBps.toInt()}bps: -$${String.format(Locale.US, "%.1f", report.totalFeesPaidUsd)}",
                                                hint = if (isFa) "بیشترین ریزش موقت حساب در بدترین دوره (کمتر = امن‌تر)" else "Worst peak-to-trough drop (lower is safer)",
                                                accent = if (report.maxDrawdownPct <= 10.0) AppBullish else AppBearish
                                            )
                                        }
                                    }

                                    EquityCurveCard(report = report, isFa = isFa)

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (isFa) "تاریخچه معاملات شبیه‌سازی‌شده (${report.trades.size} معامله)" else "Simulated Historical Trades (${report.trades.size})",
                                            color = AppText,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                        if (report.trades.isNotEmpty()) {
                                            Text(
                                                text = if (isFa) "${pagedTrades.size} / ${report.trades.size}" else "${pagedTrades.size} / ${report.trades.size}",
                                                color = AppTextSecondary,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }

                            if (report.trades.isEmpty()) {
                                item(key = "trades_empty") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(AppSurfaceVariant)
                                            .padding(16.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (isFa) "با حداقل امتیاز ${report.minScoreThreshold} هیچ معامله‌ای در این بازه ثبت نشد. از پریست «متعادل» استفاده کنید یا حداقل امتیاز را پایین‌تر بیاورید."
                                            else "No trades met min score ${report.minScoreThreshold}. Try the Balanced preset or lower Min Score.",
                                            color = AppTextSecondary,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            fontFamily = MinimalPersianFontFamily
                                        )
                                    }
                                }
                            } else {
                                items(
                                    items = pagedTrades,
                                    key = { it.tradeNumber }
                                ) { tr ->
                                    BacktestTradeRow(
                                        trade = tr,
                                        isIrt = report.symbol.contains("IRT"),
                                        isFa = isFa,
                                        dateFmt = dateFmt,
                                        numFmt = numFmt
                                    )
                                }

                                if (remainingTrades > 0) {
                                    item(key = "trades_pagination_footer") {
                                        val nextBatch = minOf(tradePageSize, remainingTrades)
                                        OutlinedButton(
                                            onClick = { loadedTradeCount += tradePageSize },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .minimumInteractiveComponentSize()
                                                .testTag("backtest_load_more_button"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text(
                                                text = if (isFa) "بارگذاری صفحه بعد (+$nextBatch از $remainingTrades باقی‌مانده)"
                                                else "Load Next Page (+$nextBatch of $remainingTrades remaining)",
                                                color = AppAccent,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = MinimalPersianFontFamily
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
        }
    }
}

@Composable
private fun PresetChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accent.copy(alpha = 0.18f) else AppSurface)
            .border(1.dp, if (selected) accent else AppBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = if (selected) accent else AppText,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MinimalPersianFontFamily
        )
        Text(
            text = subtitle,
            color = AppTextSecondary,
            fontSize = 10.5.sp,
            fontFamily = MinimalPersianFontFamily
        )
    }
}

@Composable
private fun BeginnerVerdictCard(
    report: QuantScannerEngine.DetailedBacktestReport,
    isFa: Boolean
) {
    val isGood = report.expectancyR > 0.05 && report.oosExpectancyR > 0.0 && report.totalTrades >= 6
    val isMixed = !isGood && (report.expectancyR > 0.0 || report.oosExpectancyR > 0.0)
    val badgeColor = when {
        isGood -> AppBullish
        isMixed -> Amber400
        else -> AppBearish
    }
    val headline = when {
        isGood -> if (isFa) "✅ نتیجه: مثبت و قابل اتکا برای تمرین" else "✅ Verdict: Positive & Robust Edge"
        isMixed -> if (isFa) "⚠️ نتیجه: نیازمند احتیاط (نمونه کم یا OOS ضعیف)" else "⚠️ Verdict: Mixed — Needs Caution"
        else -> if (isFa) "⛔ نتیجه: در این تنظیمات زیان‌ده بوده است" else "⛔ Verdict: Negative Expectancy — Do Not Use"
    }
    val detail = when {
        isGood -> if (isFa) {
            "میانگین سود هر معامله مثبت است و در بخش آزمون جدید (OOS) نیز سودده بوده. می‌توانید با «اعمال به اسکنر» و حجم کم (۰.۵٪ برای طلا) آن را دنبال کنید."
        } else {
            "Both overall expectancy and recent unseen (OOS) candles are positive after costs. Suitable for paper-trading practice."
        }
        isMixed -> if (isFa) {
            "تعداد معاملات (${report.totalTrades}) کم است یا عملکرد در داده‌های جدید (OOS) ضعیف‌تر شده. تایم‌فریم 1H/4H یا پریست «محافظه‌کارانه» را امتحان کنید."
        } else {
            "Trade sample (${report.totalTrades}) is small or OOS weakened. Try 1H/4H or the Conservative preset."
        }
        else -> if (isFa) {
            "پس از کسر کارمزد و اسلیپیج، این تنظیمات در گذشته بازده منفی داشته است. پیشنهاد می‌شود سراغ نماد دیگر بروید یا تایم‌فریم و حداقل امتیاز را بالا ببرید."
        } else {
            "Net expectancy after spread/fees is negative on this history. Switch asset, higher timeframe, or Conservative preset."
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(badgeColor.copy(alpha = 0.12f))
            .border(1.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = if (isFa) "نتیجه بررسی برای کاربر تازه‌کار" else "Beginner Summary Verdict",
            color = AppTextSecondary,
            fontSize = 10.5.sp,
            fontFamily = MinimalPersianFontFamily
        )
        Text(
            text = headline,
            color = badgeColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MinimalPersianFontFamily
        )
        Text(
            text = detail,
            color = AppText,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = MinimalPersianFontFamily
        )
    }
}

@Composable
private fun <T> SelectorStrip(
    label: String,
    options: List<Pair<T, String>>,
    selectedKey: T,
    onSelect: (T) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            color = AppTextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MinimalPersianFontFamily
        )
        options.forEach { (key, title) ->
            val isSelected = key == selectedKey
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (isSelected) AppAccent.copy(alpha = 0.2f) else AppSurface)
                    .border(
                        1.dp,
                        if (isSelected) AppAccent else AppBorder,
                        RoundedCornerShape(7.dp)
                    )
                    .clickable { onSelect(key) }
                    .padding(horizontal = 9.dp, vertical = 6.dp)
            ) {
                Text(
                    text = title,
                    color = if (isSelected) AppAccent else AppText,
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontFamily = MinimalPersianFontFamily
                )
            }
        }
    }
}

@Composable
private fun KpiTile(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    sub: String,
    hint: String,
    accent: Color
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AppSurfaceVariant)
            .border(1.dp, AppBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            color = AppTextSecondary,
            fontSize = 11.sp,
            fontFamily = MinimalPersianFontFamily
        )
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = sub,
            color = AppText,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = hint,
            color = AppTextSecondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            fontFamily = MinimalPersianFontFamily
        )
    }
}

@Composable
private fun EquityCurveCard(
    report: QuantScannerEngine.DetailedBacktestReport,
    isFa: Boolean
) {
    val curve = remember(report.equityCurve) {
        report.equityCurve.filter { it.isFinite() }
    }
    val lineColor = if (report.netReturnPct >= 0.0) AppBullish else AppBearish
    val gridColor = AppBorder
    val baseColor = AppTextSecondary.copy(alpha = 0.5f)
    val safeInitial = if (report.initialEquity.isFinite() && report.initialEquity > 0.0) report.initialEquity else 10_000.0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppSurfaceVariant)
            .border(1.dp, AppBorder, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isFa) "منحنی رشد سرمایه (Equity Curve)" else "Simulated Equity Curve",
                color = AppText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MinimalPersianFontFamily
            )
            Text(
                text = "Peak: $${String.format(Locale.US, "%,.0f", curve.maxOrNull() ?: safeInitial)}",
                color = lineColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
        ) {
            if (curve.size < 2 || size.width <= 1f || size.height <= 1f) {
                drawLine(
                    color = baseColor,
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = 2f
                )
                return@Canvas
            }
            val minVal = curve.minOrNull() ?: safeInitial
            val maxVal = curve.maxOrNull() ?: safeInitial
            val span = (maxVal - minVal).coerceAtLeast(1.0)
            val padY = 8f
            val usableH = (size.height - padY * 2f).coerceAtLeast(1f)

            fun yOf(v: Double): Float {
                val safeV = if (v.isFinite()) v else safeInitial
                val norm = ((safeV - minVal) / span).toFloat().coerceIn(0f, 1f)
                return (size.height - padY - (norm * usableH)).coerceIn(0f, size.height)
            }

            drawLine(
                color = gridColor,
                start = Offset(0f, size.height * 0.25f),
                end = Offset(size.width, size.height * 0.25f),
                strokeWidth = 1f
            )
            drawLine(
                color = gridColor,
                start = Offset(0f, size.height * 0.75f),
                end = Offset(size.width, size.height * 0.75f),
                strokeWidth = 1f
            )
            val baseY = yOf(safeInitial)
            drawLine(
                color = baseColor,
                start = Offset(0f, baseY),
                end = Offset(size.width, baseY),
                strokeWidth = 1.5f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
            )

            val strokePath = Path()
            val fillPath = Path()
            val stepX = size.width / (curve.size - 1).coerceAtLeast(1)

            curve.forEachIndexed { idx, value ->
                val x = (idx * stepX).coerceIn(0f, size.width)
                val y = yOf(value)
                if (idx == 0) {
                    strokePath.moveTo(x, y)
                    fillPath.moveTo(x, size.height)
                    fillPath.lineTo(x, y)
                } else {
                    strokePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(size.width, size.height)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.28f), Color.Transparent)
                )
            )
            drawPath(
                path = strokePath,
                color = lineColor,
                style = Stroke(width = 3f, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
private fun BacktestTradeRow(
    trade: QuantScannerEngine.BacktestTradeRecord,
    isIrt: Boolean,
    isFa: Boolean,
    dateFmt: SimpleDateFormat,
    numFmt: NumberFormat
) {
    val isWin = trade.pnlR > 0.0
    val outcomeColor = if (isWin) AppBullish else AppBearish
    val dirColor = if (trade.direction == "LONG") AppBullish else AppBearish

    fun fmtPrice(v: Double): String = if (isIrt) {
        "${numFmt.format(v.toLong())} ت"
    } else {
        when {
            v < 0.01 -> String.format(Locale.US, "$%.6f", v)
            v < 1.0 -> String.format(Locale.US, "$%.4f", v)
            else -> String.format(Locale.US, "$%,.2f", v)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppSurfaceVariant)
            .border(1.dp, outcomeColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = "#${trade.tradeNumber}",
                    color = AppTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(dirColor.copy(alpha = 0.16f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = trade.direction,
                        color = dirColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (trade.isOutOfSample) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AppAccent.copy(alpha = 0.2f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "OOS",
                            color = AppAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                Text(
                    text = if (trade.playbook == "RANGE_REVERSAL") "RANGE" else "TREND",
                    color = AppTextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(outcomeColor.copy(alpha = 0.16f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "${trade.outcome} ${String.format(Locale.US, "%+.2fR", trade.pnlR)}",
                    color = outcomeColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val safeDate = if (trade.entryTimestamp > 0L) dateFmt.format(Date(trade.entryTimestamp)) else "--"
            Text(
                text = "$safeDate (${trade.durationBars}b) • ${fmtPrice(trade.entryPrice)} → ${fmtPrice(trade.exitPrice)}",
                color = AppText,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f)
            )
            val pnlSign = if (trade.pnlUsd >= 0.0) "+" else "-"
            Text(
                text = "$pnlSign$${String.format(Locale.US, "%.1f", kotlin.math.abs(trade.pnlUsd))}",
                color = outcomeColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
