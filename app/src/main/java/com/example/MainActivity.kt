package com.example

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.network.QuickExecutionStatus
import com.example.ui.screens.*
import com.example.ui.theme.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val mainViewModel: MarketDataViewModel = viewModel()
            val themePreset by mainViewModel.themePreset.collectAsState()
            val view = LocalView.current

            if (!view.isInEditMode) {
                SideEffect {
                    val window = (view.context as? Activity)?.window
                    if (window != null) {
                        val controller = WindowCompat.getInsetsController(window, view)
                        controller.isAppearanceLightStatusBars = !themePreset.isDark
                        controller.isAppearanceLightNavigationBars = !themePreset.isDark
                    }
                }
            }

            MyApplicationTheme(themePreset = themePreset) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = AppBackground
                ) {
                    QuantProAppRoot(viewModel = mainViewModel)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuantProAppRoot(viewModel: MarketDataViewModel = viewModel()) {
    val currentLanguage by viewModel.currentLanguage.collectAsState()
    val isFa = currentLanguage == "FA"
    val layoutDirection = if (isFa) LayoutDirection.Rtl else LayoutDirection.Ltr

    val themePreset by viewModel.themePreset.collectAsState()
    val watchlistSymbols by viewModel.watchlistSymbols.collectAsState()

    val selectedAsset by viewModel.selectedAsset.collectAsState()
    val price by viewModel.price.collectAsState()
    val change by viewModel.change.collectAsState()
    val isLoadingPrice by viewModel.isLoadingPrice.collectAsState()
    val advisorSetup by viewModel.advisorSetup.collectAsState()
    val params by viewModel.params.collectAsState()
    val trades by viewModel.trades.collectAsState()
    val nobitexOrderBook by viewModel.nobitexOrderBook.collectAsState()
    val isLoadingNobitex by viewModel.isLoadingNobitex.collectAsState()
    val nobitexMarkets by viewModel.nobitexMarkets.collectAsState()
    val serverPriority by viewModel.serverPriority.collectAsState()
    val scannerOpportunities by viewModel.scannerOpportunities.collectAsState()
    val scannerAuditStatus by viewModel.scannerAuditStatus.collectAsState()
    val activeChartOpportunity by viewModel.activeChartOpportunity.collectAsState()
    val requestOpenFullscreen by viewModel.requestOpenFullscreen.collectAsState()
    val isScanning by viewModel.isScanning.collectAsState()
    val selectedScannerTimeframe by viewModel.selectedScannerTimeframe.collectAsState()
    val scannerDirectionFilter by viewModel.scannerDirectionFilter.collectAsState()
    val selectedOppForRiskCalc by viewModel.selectedOppForRiskCalc.collectAsState()
    val pendingOrderRequest by viewModel.pendingOrderRequest.collectAsState()
    val backtestLabState by viewModel.backtestLabState.collectAsState()
    val authorProfile by viewModel.authorProfile.collectAsState()
    val dataFreshness by viewModel.dataFreshness.collectAsState()
    val selectedExchangeSource by viewModel.selectedExchangeSource.collectAsState()
    val symbolFeedErrors by viewModel.symbolFeedErrors.collectAsState()
    val metaTraderBridgeConfig by viewModel.metaTraderBridgeConfig.collectAsState()
    val showTwelveDataWarning = false
    val quickExecutionStatus by viewModel.quickExecutionStatus.collectAsState()
    val isVerifyingMetaApi by viewModel.isVerifyingMetaApi.collectAsState()
    val metaApiVerificationNote by viewModel.metaApiVerificationNote.collectAsState()
    val isVerifyingAwsBridge by viewModel.isVerifyingAwsBridge.collectAsState()
    val awsVerificationNote by viewModel.awsVerificationNote.collectAsState()
    val context = LocalContext.current

    val candles by viewModel.candles.collectAsState()
    val htfCandles by viewModel.htfCandles.collectAsState()
    val isLoadingCandles by viewModel.isLoadingCandles.collectAsState()
    val chartType by viewModel.chartType.collectAsState()
    val chartTimeframe by viewModel.chartTimeframe.collectAsState()
    val showEma by viewModel.showEma.collectAsState()
    val showOrderBlocks by viewModel.showOrderBlocks.collectAsState()
    val showVolume by viewModel.showVolume.collectAsState()
    val tomanPrice by viewModel.tomanPrice.collectAsState()
    val chartEngineMode by viewModel.chartEngineMode.collectAsState()
    val goldDiagnostics by viewModel.goldDiagnostics.collectAsState()
    val isTestingGoldConnection by viewModel.isTestingGoldConnection.collectAsState()
    val dukascopyImportMessage by viewModel.dukascopyImportMessage.collectAsState()
    val goldMacroAlerts by viewModel.goldMacroAlerts.collectAsState()

    val dukascopyPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importDukascopyHistoricalFile(it, chartTimeframe, context) }
    }

    var showOrderDialog by remember { mutableStateOf(false) }
    var showOrderBookDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showAddCryptoDialog by remember { mutableStateOf(false) }
    var showBacktestLab by remember { mutableStateOf(false) }
    var backtestInitSymbol by remember { mutableStateOf("BTC") }
    var backtestInitTf by remember { mutableStateOf("1h") }
    var isFullscreenChart by remember { mutableStateOf(false) }
    var userMessage by remember { mutableStateOf<String?>(null) }
    var currentTab by remember { mutableStateOf("MARKET") }
    var moreSubSection by remember { mutableStateOf("PARAMS") }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.attachContext(context)
    }

    LaunchedEffect(requestOpenFullscreen) {
        if (requestOpenFullscreen) {
            isFullscreenChart = true
            viewModel.clearFullscreenRequest()
        }
    }

    LaunchedEffect(userMessage) {
        userMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            userMessage = null
        }
    }

    LaunchedEffect(dukascopyImportMessage) {
        dukascopyImportMessage?.let { msg ->
            userMessage = msg
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !isFullscreenChart,
            drawerContent = {
                AppNavigationDrawerContent(
                    currentTab = currentTab,
                    selectedAsset = selectedAsset,
                    price = price,
                    currentPreset = themePreset,
                    isFa = isFa,
                    onNavigateToTab = { tab -> currentTab = tab },
                    onOpenAddCrypto = { showAddCryptoDialog = true },
                    onOpenOrderBook = { showOrderBookDialog = true },
                    onOpenBacktestLab = {
                        backtestInitSymbol = if (selectedAsset.contains("IRT")) "BTC" else selectedAsset
                        backtestInitTf = chartTimeframe
                        showBacktestLab = true
                    },
                    onOpenAboutGuide = {
                        moreSubSection = "ABOUT"
                        currentTab = "MORE"
                    },
                    onSelectTheme = { preset ->
                        viewModel.setThemePreset(preset)
                        userMessage = if (isFa) "قالب به «${preset.nameFa}» تغییر یافت" else "Theme switched to ${preset.nameEn}"
                    },
                    onToggleLanguage = { viewModel.toggleLanguage() },
                    onRefreshFeeds = {
                        viewModel.fetchRealTimeData()
                        userMessage = if (isFa) "در حال بروزرسانی قیمت‌های لحظه‌ای..." else "Refreshing live market feeds..."
                    },
                    onCloseDrawer = { scope.launch { drawerState.close() } }
                )
            }
        ) {
            Scaffold(
                containerColor = DarkCanvasBackground,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    FrostedTopBar(
                        currentTab = currentTab,
                        selectedAsset = selectedAsset,
                        price = price,
                        change = change,
                        isLoading = isLoadingPrice,
                        isFa = isFa,
                        nobitexOrderBook = nobitexOrderBook,
                        nobitexMarkets = nobitexMarkets,
                        dataFreshness = dataFreshness,
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onOpenThemeSwitcher = { showThemeDialog = true },
                        onOpenNobitexDepth = { showOrderBookDialog = true },
                        onToggleLanguage = { viewModel.toggleLanguage() },
                        onRefresh = { viewModel.fetchRealTimeData() }
                    )
                },
                bottomBar = {
                    FrostedFloatingBottomNav(
                        currentTab = currentTab,
                        isFa = isFa,
                        onTabSelected = { currentTab = it }
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    AmbientBackdropGlow()

                    AnimatedContent(
                        targetState = currentTab,
                        label = "TabTransition"
                    ) { targetTab ->
                        when (targetTab) {
                            "MARKET" -> {
                                MarketView(
                                    markets = nobitexMarkets,
                                    selectedAsset = selectedAsset,
                                    serverPriority = serverPriority,
                                    isFa = isFa,
                                    dataFreshness = dataFreshness,
                                    nobitexOrderBook = nobitexOrderBook,
                                    selectedExchangeSource = selectedExchangeSource,
                                    symbolFeedErrors = symbolFeedErrors,
                                    missingTwelveDataKey = showTwelveDataWarning,
                                    goldDiagnostics = goldDiagnostics,
                                    isTestingGoldConnection = isTestingGoldConnection,
                                    dukascopyImportMessage = dukascopyImportMessage,
                                    goldMacroAlerts = goldMacroAlerts,
                                    onSelectExchangeSource = { viewModel.setExchangeSource(it) },
                                    onOpenAddCrypto = { showAddCryptoDialog = true },
                                    onSelectAsset = { viewModel.selectAsset(it) },
                                    onNavigateToChart = { sym ->
                                        viewModel.selectAsset(sym)
                                        currentTab = "CHART"
                                    },
                                    onOpenOrderBook = { sym ->
                                        viewModel.selectAsset(sym)
                                        showOrderBookDialog = true
                                    },
                                    onQuickOrder = { sym ->
                                        viewModel.selectAsset(sym)
                                        showOrderDialog = true
                                    },
                                    onTestGoldConnection = { viewModel.runGoldDataConnectionTest() },
                                    onImportDukascopyFile = {
                                        dukascopyPickerLauncher.launch(arrayOf("text/*", "application/json", "*/*"))
                                    }
                                )
                            }
                            "CHART" -> {
                                ChartView(
                                    selectedAsset = selectedAsset,
                                    price = price,
                                    tomanPrice = tomanPrice,
                                    change = change,
                                    candles = candles,
                                    htfCandles = htfCandles,
                                    isLoadingCandles = isLoadingCandles,
                                    chartType = chartType,
                                    chartTimeframe = chartTimeframe,
                                    showEma = showEma,
                                    showOrderBlocks = showOrderBlocks,
                                    showVolume = showVolume,
                                    isFa = isFa,
                                    chartEngineMode = chartEngineMode,
                                    watchlistSymbols = watchlistSymbols,
                                    nobitexOrderBook = nobitexOrderBook,
                                    nobitexMarkets = nobitexMarkets,
                                    dataFreshness = dataFreshness,
                                    selectedExchangeSource = selectedExchangeSource,
                                    activeFeedError = symbolFeedErrors[selectedAsset],
                                    missingTwelveDataKey = showTwelveDataWarning,
                                    quickExecutionStatus = quickExecutionStatus,
                                    params = params,
                                    goldDiagnostics = goldDiagnostics,
                                    goldMacroAlerts = goldMacroAlerts,
                                    onSelectExchangeSource = { viewModel.setExchangeSource(it) },
                                    onToggleChartEngine = { viewModel.setChartEngineMode(it) },
                                    activeOpportunity = activeChartOpportunity,
                                    isExternalFullscreen = isFullscreenChart,
                                    onSelectAsset = { viewModel.selectAsset(it) },
                                    onSelectTimeframe = { viewModel.setChartTimeframe(it) },
                                    onToggleChartType = { viewModel.setChartType(if (chartType == "CANDLES") "LINE" else "CANDLES") },
                                    onToggleEma = { viewModel.toggleEma() },
                                    onToggleOrderBlocks = { viewModel.toggleOrderBlocks() },
                                    onToggleVolume = { viewModel.toggleVolume() },
                                    onOpenFullscreen = { isFullscreenChart = true },
                                    onCloseFullscreen = { isFullscreenChart = false },
                                    onOpenRiskCalculator = { opp -> viewModel.openRiskCalculator(opp) },
                                    onOpenExecuteDialog = { showOrderDialog = true },
                                    onOpenOrderBook = { sym ->
                                        viewModel.selectAsset(sym)
                                        showOrderBookDialog = true
                                    },
                                    onSendOrder = { opp -> viewModel.requestOrderFromOpportunity(opp) },
                                    onQuickExecute = { opp -> viewModel.quickExecuteOpportunity(opp, context) }
                                )
                            }
                            "SCANNER" -> {
                                ScannerView(
                                    opportunities = scannerOpportunities,
                                    isScanning = isScanning,
                                    selectedTimeframe = selectedScannerTimeframe,
                                    selectedDirection = scannerDirectionFilter,
                                    auditStatus = scannerAuditStatus,
                                    isFa = isFa,
                                    selectedExchangeSource = selectedExchangeSource,
                                    goldFeedError = symbolFeedErrors["XAU/USD"],
                                    missingTwelveDataKey = showTwelveDataWarning,
                                    quickExecutionStatus = quickExecutionStatus,
                                    goldMacroAlerts = goldMacroAlerts,
                                    onSelectTimeframe = { viewModel.setScannerTimeframe(it) },
                                    onSelectDirection = { viewModel.setScannerDirectionFilter(it) },
                                    onRescan = { viewModel.runSmartScanner() },
                                    onOpenRiskCalculator = { opp -> viewModel.openRiskCalculator(opp) },
                                    onSendOrder = { opp -> viewModel.requestOrderFromOpportunity(opp) },
                                    onQuickExecute = { opp -> viewModel.quickExecuteOpportunity(opp, context) },
                                    onOpenBacktestLab = { sym, tf ->
                                        backtestInitSymbol = if (sym.contains("IRT")) "BTC" else sym
                                        backtestInitTf = tf
                                        showBacktestLab = true
                                    },
                                    onSelectOpportunity = { opp ->
                                        viewModel.selectOpportunity(opp, openFullscreen = false)
                                        currentTab = "CHART"
                                        userMessage = if (isFa) "جفت‌ارز ${opp.symbol} (${opp.timeframe}) با تحلیل روی چارت باز شد!" else "Loaded ${opp.symbol} (${opp.timeframe}) with setup on chart!"
                                    }
                                )
                            }
                            "JOURNAL" -> {
                                HistoryView(
                                    trades = trades,
                                    params = params,
                                    isFa = isFa,
                                    liveMarkets = nobitexMarkets,
                                    onCloseTrade = { id, asWin ->
                                        viewModel.closeTrade(id, asWin)
                                        userMessage = if (isFa) {
                                            if (asWin) "معامله با سود (تارگت) بسته شد!" else "معامله با حد ضرر بسته شد!"
                                        } else {
                                            if (asWin) "Trade closed as WIN (+PnL)!" else "Trade closed as LOSS (-Risk)"
                                        }
                                    },
                                    onClearHistory = {
                                        viewModel.clearHistory()
                                        userMessage = if (isFa) "ژورنال معاملات پاکسازی شد." else "Trade journal cleared."
                                    }
                                )
                            }
                            "MORE" -> {
                                MoreView(
                                    params = params,
                                    trades = trades,
                                    serverPriority = serverPriority,
                                    currentTheme = themePreset,
                                    authorProfile = authorProfile,
                                    selectedSubSection = moreSubSection,
                                    isFa = isFa,
                                    dataFreshness = dataFreshness,
                                    bridgeConfig = metaTraderBridgeConfig,
                                    isVerifyingMetaApi = isVerifyingMetaApi,
                                    metaApiVerificationNote = metaApiVerificationNote,
                                    isVerifyingAwsBridge = isVerifyingAwsBridge,
                                    awsVerificationNote = awsVerificationNote,
                                    onSaveBridgeConfig = { viewModel.saveMetaTraderBridgeConfig(it) },
                                    onVerifyMetaApi = { tok, accId -> viewModel.verifyAndSaveMetaApiConnection(tok, accId) },
                                    onVerifyAwsBridge = { url, sec -> viewModel.verifyAndSaveAwsBridge(url, sec) },
                                    onSelectSubSection = { moreSubSection = it },
                                    onSelectTheme = { preset ->
                                        viewModel.setThemePreset(preset)
                                        userMessage = if (isFa) "قالب به «${preset.nameFa}» تغییر یافت" else "Theme switched to ${preset.nameEn}"
                                    },
                                    onSaveAuthorProfile = { updated ->
                                        viewModel.saveAuthorProfile(context, updated)
                                        userMessage = if (isFa) "مشخصات نویسنده (${updated.name}) با موفقیت ذخیره شد." else "Author profile (${updated.name}) saved."
                                    },
                                    onUpdateRisk = { viewModel.setAccountRisk(it) },
                                    onUpdateBalance = { viewModel.setAccountBalance(it) },
                                    onUpdateAtr = { viewModel.setAtrMultiplier(it) },
                                    onUpdateTimeframe = { viewModel.setPreferredTimeframe(it) },
                                    onToggleRule = { viewModel.toggleRule(it) },
                                    onUpdateGoldContractSpec = { viewModel.updateGoldContractSpec(it) },
                                    onUpdateConfluenceWeights = { viewModel.updateConfluenceWeights(it) },
                                    onUpdateBrokerOffset = { viewModel.updateBrokerServerOffsetMinutes(it) },
                                    onToggleLanguage = { viewModel.toggleLanguage() },
                                    onResetData = {
                                        viewModel.clearHistory()
                                        userMessage = if (isFa) "آمار معاملات بازنشانی شد." else "Journal & statistics reset."
                                    }
                                )
                            }
                        }
                    }

                    // Non-blocking 1-Tap Quick Execution Feedback Banner
                    AnimatedVisibility(
                        visible = quickExecutionStatus !is QuickExecutionStatus.Idle,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 14.dp, vertical = 84.dp)
                    ) {
                        val status = quickExecutionStatus
                        val borderColor = when (status) {
                            is QuickExecutionStatus.Sending -> Cyan400
                            is QuickExecutionStatus.Success -> AppBullish
                            is QuickExecutionStatus.Error -> AppBearish
                            else -> AppBorder
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(AppSurface.copy(alpha = 0.96f))
                                .border(1.2.dp, borderColor, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("quick_execution_status_banner"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (status) {
                                is QuickExecutionStatus.Sending -> {
                                    CircularProgressIndicator(color = Cyan400, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(
                                        text = if (isFa) "در حال ارسال فوری ${status.symbol} (${status.direction}) به ${status.channelLabel}..."
                                        else "Executing ${status.symbol} (${status.direction}) via ${status.channelLabel}...",
                                        color = AppText,
                                        fontSize = 11.5.sp,
                                        fontFamily = VazirmatnFontFamily,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                is QuickExecutionStatus.Success -> {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = AppBullish, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = status.message,
                                        color = AppText,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        fontFamily = VazirmatnFontFamily,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!metaTraderBridgeConfig.hasMetaApiCredentials && !metaTraderBridgeConfig.hasWebhookUrl) {
                                        Text(
                                            text = if (isFa) "اتصال خودکار" else "Auto Bridge",
                                            color = Cyan300,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = VazirmatnFontFamily,
                                            modifier = Modifier
                                                .clickable {
                                                    viewModel.clearQuickExecutionStatus()
                                                    moreSubSection = "PARAMS"
                                                    currentTab = "MORE"
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.clearQuickExecutionStatus() },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Filled.Close, contentDescription = if (isFa) "بستن پیام" else "Dismiss", tint = AppTextSecondary, modifier = Modifier.size(16.dp))
                                    }
                                }
                                is QuickExecutionStatus.Error -> {
                                    Icon(Icons.Filled.Warning, contentDescription = null, tint = AppBearish, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = status.message,
                                        color = AppText,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        fontFamily = VazirmatnFontFamily,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (status.needsBridgeSetup) {
                                        Text(
                                            text = if (isFa) "تنظیم پل MT5" else "Setup Bridge",
                                            color = Cyan300,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = VazirmatnFontFamily,
                                            modifier = Modifier
                                                .clickable {
                                                    viewModel.clearQuickExecutionStatus()
                                                    moreSubSection = "PARAMS"
                                                    currentTab = "MORE"
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.clearQuickExecutionStatus() },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Filled.Close, contentDescription = if (isFa) "بستن خطا" else "Dismiss", tint = AppTextSecondary, modifier = Modifier.size(16.dp))
                                    }
                                }
                                else -> {}
                            }
                        }
                    }
                }
            }
        }

        if (showThemeDialog) {
            LiveThemeSwitcherDialog(
                currentPreset = themePreset,
                isFa = isFa,
                onSelectPreset = { preset ->
                    viewModel.setThemePreset(preset)
                    userMessage = if (isFa) "قالب به «${preset.nameFa}» تغییر یافت" else "Theme switched to ${preset.nameEn}"
                },
                onDismiss = { showThemeDialog = false }
            )
        }

        if (showAddCryptoDialog) {
            AddCryptoSymbolDialog(
                watchlistSymbols = watchlistSymbols,
                isFa = isFa,
                onAddSymbol = { rawSym ->
                    val added = viewModel.addWatchlistSymbol(rawSym)
                    if (added) {
                        userMessage = if (isFa) "ارز «${rawSym.uppercase()}» به منتخب‌ها اضافه شد و در حال دریافت قیمت زنده است." else "${rawSym.uppercase()} added to Favorites; fetching live feed."
                    }
                },
                onRemoveSymbol = { sym ->
                    viewModel.removeWatchlistSymbol(sym)
                    userMessage = if (isFa) "نماد $sym از منتخب‌ها حذف شد." else "$sym removed from Favorites."
                },
                onSelectAndOpen = { sym ->
                    viewModel.selectAsset(sym)
                },
                onDismiss = { showAddCryptoDialog = false }
            )
        }

        if (showBacktestLab) {
            BacktestLabDialog(
                initialSymbol = backtestInitSymbol,
                initialTimeframe = backtestInitTf,
                watchlistSymbols = watchlistSymbols.filter { !it.contains("IRT") }.ifEmpty { listOf("XAU/USD", "BTC", "ETH", "PAXG", "SOL") },
                currentParams = params,
                backtestState = backtestLabState,
                isFa = isFa,
                onRunBacktest = { sym, tf, limit, minScore, atrMult, rr, dir, costModel ->
                    viewModel.runInteractiveBacktest(
                        symbol = sym,
                        timeframe = tf,
                        candleLimit = limit,
                        minScoreThreshold = minScore,
                        atrMultiplier = atrMult,
                        targetRr = rr,
                        directionFilter = dir,
                        costModel = costModel
                    )
                },
                onCancelBacktest = {
                    viewModel.clearBacktestLabState()
                },
                onApplyParams = { atrMult, tf ->
                    viewModel.setAtrMultiplier(atrMult)
                    viewModel.setPreferredTimeframe(tf.uppercase())
                    viewModel.runSmartScanner()
                    showBacktestLab = false
                    userMessage = if (isFa) "پارامترهای بهینه‌شده (ATR=${atrMult}x و TF=${tf.uppercase()}) اعمال شد و اسکن مجدد آغاز شد." else "Applied ATR=${atrMult}x & TF=${tf.uppercase()} to live strategy & started rescan."
                },
                onDismiss = {
                    showBacktestLab = false
                    viewModel.clearBacktestLabState()
                }
            )
        }

        if (showOrderBookDialog) {
            FrostedOrderBookDialog(
                nobitexOrderBook = nobitexOrderBook,
                isLoading = isLoadingNobitex,
                isFa = isFa,
                onDismiss = { showOrderBookDialog = false },
                onExecuteClick = {
                    showOrderBookDialog = false
                    viewModel.selectAsset("USDT/IRT")
                    showOrderDialog = true
                }
            )
        }

        if (showOrderDialog) {
            FrostedOrderExecutionDialog(
                asset = selectedAsset,
                currentPrice = price,
                accountBalance = params.accountBalance,
                riskPercent = params.riskPerTradePercent,
                advisorSetup = advisorSetup,
                isFa = isFa,
                customGoldSpec = params.goldContractSpecOverride,
                onDismiss = { showOrderDialog = false },
                onConfirmOrder = { dir, entryStr, slStr, tpStr, riskPct, lot ->
                    showOrderDialog = false
                    fun parseNum(s: String): Double =
                        s.replace("$", "").replace("تومان", "").replace("ت", "").replace(",", "").trim().toDoubleOrNull() ?: 0.0
                    val e = parseNum(entryStr)
                    val s = parseNum(slStr)
                    val t = parseNum(tpStr)
                    val stopDist = kotlin.math.abs(e - s)
                    val rrStr = if (stopDist > 0.0) {
                        String.format(java.util.Locale.US, "1:%.2f", kotlin.math.abs(t - e) / stopDist)
                    } else advisorSetup?.riskReward?.takeIf { it != "--" }

                    val newTrade = viewModel.executeTrade(
                        symbol = selectedAsset,
                        direction = dir,
                        entryPrice = entryStr,
                        riskPercent = riskPct,
                        balance = params.accountBalance,
                        customSl = slStr,
                        customTp = tpStr,
                        customRiskReward = rrStr,
                        lotSize = lot,
                        platform = "In-App Paper"
                    )
                    userMessage = if (isFa) {
                        "معامله آزمایشی ${newTrade.id} (${newTrade.symbol} • $dir) با موفقیت در ژورنال ثبت شد."
                    } else {
                        "Paper trade ${newTrade.id} (${newTrade.symbol} • $dir) recorded in simulation journal."
                    }
                }
            )
        }

        selectedOppForRiskCalc?.let { opp ->
            PositionRiskCalculatorDialog(
                opportunity = opp,
                currentAsset = selectedAsset,
                currentPriceStr = price,
                viewModel = viewModel,
                isFa = isFa,
                onDismiss = { viewModel.closeRiskCalculator() }
            )
        }

        pendingOrderRequest?.let { req ->
            val guardrails = remember(req, trades, params) {
                viewModel.evaluateOrderGuardrails(req.symbol, req.direction)
            }
            val liquidity = remember(req, nobitexOrderBook) {
                viewModel.checkCurrentOrderBookLiquidity()
            }
            MetaTraderOrderConfirmationDialog(
                request = req,
                isFa = isFa,
                accountBalance = params.accountBalance,
                riskPercent = params.riskPerTradePercent,
                guardrailResult = guardrails,
                liquidityResult = liquidity,
                bridgeConfig = metaTraderBridgeConfig,
                onSendMetaApiOrder = { sym, dir, lot, e, sl, tp1, isLim ->
                    viewModel.executeViaMetaApiOrder(
                        symbol = sym,
                        direction = dir,
                        volumeLots = lot,
                        entryPrice = e,
                        stopLoss = sl,
                        takeProfit = tp1,
                        isLimitOrder = isLim,
                        comment = "Dialog ${req.playbook}"
                    )
                },
                onSendWebhook = { url, json -> viewModel.dispatchMql5Webhook(url, json) },
                onDismiss = { viewModel.closeOrderConfirmation() },
                onConfirmAndSend = { dir, orderType, entryVal, slVal, tp1Val, riskPct, lotSize, _, _ ->
                    viewModel.closeOrderConfirmation()
                    val isIrt = req.symbol.contains("IRT", ignoreCase = true)
                    fun fmtOut(v: Double): String = when {
                        isIrt -> String.format(java.util.Locale.US, "%,.0f تومان", v)
                        v < 1.0 -> String.format(java.util.Locale.US, "$%.4f", v)
                        else -> String.format(java.util.Locale.US, "$%,.2f", v)
                    }
                    val stopDist = kotlin.math.abs(entryVal - slVal)
                    val rrStr = if (stopDist > 0.0) {
                        String.format(java.util.Locale.US, "1:%.2f", kotlin.math.abs(tp1Val - entryVal) / stopDist)
                    } else req.riskReward

                    val newTrade = viewModel.executeTrade(
                        symbol = req.symbol,
                        direction = dir,
                        entryPrice = fmtOut(entryVal),
                        riskPercent = riskPct,
                        balance = params.accountBalance,
                        customSl = fmtOut(slVal),
                        customTp = fmtOut(tp1Val),
                        customRiskReward = rrStr,
                        lotSize = lotSize,
                        platform = if (isIrt) "Simulation (IRT)" else "In-App Paper ($orderType)"
                    )
                    userMessage = if (isFa) {
                        "معامله آزمایشی ${newTrade.id} (${req.symbol} • $dir) با موفقیت در ژورنال داخلی ثبت شد."
                    } else {
                        "Paper trade ${newTrade.id} (${req.symbol} • $dir) recorded in your in-app journal."
                    }
                }
            )
        }
    }
}

