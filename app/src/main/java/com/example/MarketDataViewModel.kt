package com.example

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.JournalRepository
import com.example.data.TradeJournalDatabase
import com.example.network.CacheStateStatus
import com.example.network.CandleValidator
import com.example.network.DataFreshnessState
import com.example.network.DukascopyHistoricalStore
import com.example.network.ExchangeSource
import com.example.network.FreshnessStatus
import com.example.network.GlobalOhlcvRepository
import com.example.network.GoldDiagnosticsState
import com.example.network.GoldMarketType
import com.example.network.MetaApiBridgeClient
import com.example.network.MetaApiTradeResult
import com.example.network.MetaTraderBridgeConfig
import com.example.network.MetaTraderExecutionMode
import com.example.network.NobitexConnectionState
import com.example.network.NobitexRepository
import com.example.network.NobitexStatusType
import com.example.network.PriceBasis
import com.example.network.QuickExecutionStatus
import com.example.network.VolumeDataQuality
import com.example.network.VolumeType
import com.example.quant.ConfluenceGroupBreakdown
import com.example.quant.ConfluenceGroupWeights
import com.example.quant.DataQualityAttribution
import com.example.quant.EditableContractSpec
import com.example.quant.ExecutionCostModel
import com.example.quant.GoldMacroCalendar
import com.example.quant.GoldTimeframePreset
import com.example.quant.IndicatorValidity
import com.example.quant.MacroEventAlert
import com.example.quant.MacroEventItem
import com.example.quant.MarketStructureEvent
import com.example.quant.QuantScannerEngine
import com.example.quant.SignalStatus
import com.example.quant.SmcZoneDetail
import java.util.concurrent.ConcurrentHashMap
import com.example.ui.theme.AppThemePreset
import com.example.ui.theme.ThemeState
import com.example.ui.theme.paletteFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class TradeStatus {
    OPEN,
    WIN,
    LOSS,
    BREAKEVEN
}

data class CryptoCatalogItem(
    val symbol: String,
    val nameFa: String,
    val nameEn: String,
    val coingeckoId: String
)

val SUPPORTED_CRYPTO_CATALOG = listOf(
    CryptoCatalogItem("XAU/USD", "اونس جهانی طلا", "Global Gold (XAU/USD)", "gold-spot"),
    CryptoCatalogItem("PAXG", "طلای دیجیتال پکسوس", "PAX Gold", "pax-gold"),
    CryptoCatalogItem("BTC", "بیت‌کوین", "Bitcoin", "bitcoin"),
    CryptoCatalogItem("ETH", "اتریوم", "Ethereum", "ethereum"),
    CryptoCatalogItem("SOL", "سولانا", "Solana", "solana"),
    CryptoCatalogItem("TON", "تون‌کوین", "Toncoin", "the-open-network"),
    CryptoCatalogItem("DOGE", "دوج‌کوین", "Dogecoin", "dogecoin"),
    CryptoCatalogItem("XRP", "ریپل", "Ripple", "ripple"),
    CryptoCatalogItem("ADA", "کاردانو", "Cardano", "cardano"),
    CryptoCatalogItem("BNB", "بایننس کوین", "BNB", "binancecoin"),
    CryptoCatalogItem("AVAX", "آوالانچ", "Avalanche", "avalanche-2"),
    CryptoCatalogItem("LINK", "چین‌لینک", "Chainlink", "chainlink"),
    CryptoCatalogItem("TRX", "ترون", "TRON", "tron"),
    CryptoCatalogItem("DOT", "پولکادات", "Polkadot", "polkadot"),
    CryptoCatalogItem("LTC", "لایت‌کوین", "Litecoin", "litecoin"),
    CryptoCatalogItem("SUI", "سویی", "Sui", "sui"),
    CryptoCatalogItem("NEAR", "نیر پروتکل", "NEAR Protocol", "near"),
    CryptoCatalogItem("ARB", "آربیتروم", "Arbitrum", "arbitrum"),
    CryptoCatalogItem("OP", "اپتیمیزم", "Optimism", "optimism"),
    CryptoCatalogItem("SHIB", "شیبا اینو", "Shiba Inu", "shiba-inu"),
    CryptoCatalogItem("PEPE", "پپه", "Pepe", "pepe"),
    CryptoCatalogItem("UNI", "یونی‌سواپ", "Uniswap", "uniswap"),
    CryptoCatalogItem("AAVE", "آوه", "Aave", "aave"),
    CryptoCatalogItem("ATOM", "کازماس", "Cosmos", "cosmos"),
    CryptoCatalogItem("FET", "فچ ای‌آی", "Fetch.ai", "fetch-ai"),
    CryptoCatalogItem("USDT/IRT", "تتر (تومان)", "Tether (IRT)", "tether")
)

data class Candle(
    val timestamp: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
) {
    constructor(
        timestamp: Long,
        open: Float,
        high: Float,
        low: Float,
        close: Float,
        volume: Float
    ) : this(timestamp, open.toDouble(), high.toDouble(), low.toDouble(), close.toDouble(), volume.toDouble())
}

data class ChecklistCondition(
    val id: String,
    val title: String,
    val description: String,
    val isPassed: Boolean,
    val weight: Int
)

data class AdvisorSetup(
    val type: String, // "LONG", "SHORT", "NO_TRADE"
    val entryPrice: String,
    val stopLoss: String,
    val tp1: String, // 50% exit + move SL to BE
    val tp2: String, // 30% exit
    val tp3: String, // 20% runner
    val invalidationPrice: String,
    val riskReward: String,
    val confluenceScore: Int,
    val grade: String, // "A+ GRADE", "B GRADE", "NO_TRADE", "LOADING", "FILTERED"
    val recommendation: String,
    val entryPriceValue: Double = 0.0,
    val stopLossValue: Double = 0.0,
    val tp1Value: Double = 0.0,
    val tp2Value: Double = 0.0,
    val tp3Value: Double = 0.0,
    val invalidationValue: Double = 0.0,
    val playbook: String = "",
    val suggestedOrderType: String = "MARKET CLOSE",
    val htfBias: String = "NEUTRAL",
    val signalStatus: SignalStatus = SignalStatus.VALID_SIGNAL,
    val indicatorValidity: IndicatorValidity? = null,
    val regime: String = "",
    val marketStructureEvents: List<MarketStructureEvent> = emptyList(),
    val smcZones: List<SmcZoneDetail> = emptyList(),
    val isProxyGold: Boolean = false
)

data class OrderBookEntry(
    val price: Double,
    val volume: Double,
    val depthPercent: Float
)

data class NobitexOrderBook(
    val symbol: String = "USDT/IRT",
    val lastTradePrice: Double,
    val bestBid: Double,
    val bestAsk: Double,
    val spread: Double,
    val dayChangePercent: Double,
    val dayHigh: Double,
    val dayLow: Double,
    val volume24h: Double,
    val bids: List<OrderBookEntry>,
    val asks: List<OrderBookEntry>,
    val lastUpdated: String
)

data class NobitexMarketItem(
    val symbol: String,
    val nameFa: String,
    val nameEn: String,
    val priceUsdt: Double,
    val priceToman: Double,
    val dayChange: Double,
    val dayHighToman: Double,
    val dayLowToman: Double,
    val volume24h: Double
)

data class TradeRecord(
    val id: String,
    val symbol: String,
    val direction: String, // "LONG" or "SHORT"
    val entryPrice: String,
    val targetPrice: String,
    val stopLoss: String,
    val riskAmount: Double,
    val positionSize: String,
    val pnl: Double,
    val status: TradeStatus = TradeStatus.OPEN,
    val timestamp: String,
    val riskReward: String,
    val entryPriceValue: Double = 0.0,
    val targetPriceValue: Double = 0.0,
    val stopLossValue: Double = 0.0,
    val exitPriceValue: Double? = null,
    val positionUnits: Double = 0.0,
    val lotSize: Double = 0.0,
    val isTomanMarket: Boolean = false,
    val platform: String = "Simulation",
    val timestampMs: Long = System.currentTimeMillis()
)

data class OrderExecutionRequest(
    val symbol: String,
    val direction: String, // "LONG" or "SHORT"
    val entryPrice: String,
    val stopLoss: String,
    val tp1: String,
    val tp2: String,
    val tp3: String = "",
    val riskReward: String = "1:2.0",
    val grade: String = "A+ GRADE",
    val defaultLot: Double = 0.10,
    val source: String = "سیگنال هوشمند",
    val entryPriceValue: Double = 0.0,
    val stopLossValue: Double = 0.0,
    val tp1Value: Double = 0.0,
    val tp2Value: Double = 0.0,
    val tp3Value: Double = 0.0,
    val playbook: String = "",
    val suggestedOrderType: String = "MARKET CLOSE",
    val invalidationPrice: String = ""
)

data class StrategyParams(
    val accountBalance: Double = 10000.0,
    val riskPerTradePercent: Float = 1.0f,
    val atrMultiplier: Float = 1.5f,
    val preferredTimeframe: String = "4H",
    val enableEmaCross: Boolean = true,
    val enableOrderBlock: Boolean = true,
    val enableRsiDiv: Boolean = true,
    val enableChoch: Boolean = true,
    val enableVolumeFilter: Boolean = true,
    val groupWeights: ConfluenceGroupWeights = ConfluenceGroupWeights(),
    val goldTimeframePreset: GoldTimeframePreset = GoldTimeframePreset(),
    val goldContractSpecOverride: EditableContractSpec = EditableContractSpec(),
    val brokerServerOffsetMinutes: Int = 0,
    val dailyLossWarningLimitPct: Float = 3.0f,
    val maxOpenRiskWarningPct: Float = 4.0f
)

sealed interface BacktestLabState {
    object Idle : BacktestLabState
    object Loading : BacktestLabState
    data class Success(val report: QuantScannerEngine.DetailedBacktestReport) : BacktestLabState
    data class Error(val message: String) : BacktestLabState
}

data class PositionCalculationResult(
    val accountEquity: Double,
    val riskPercent: Float,
    val totalRiskAmount: Double,
    val entryPrice: Double,
    val stopLossPrice: Double,
    val stopDistancePercent: Double,
    val positionSizeUnits: Double,
    val positionSizeTotalValue: Double,
    val tp1Price: Double,
    val tp1ProfitAmount: Double,
    val tp2Price: Double,
    val tp2ProfitAmount: Double,
    val riskRewardRatio: String,
    val breakevenRule: String
)

data class ScannerOpportunity(
    val id: String,
    val symbol: String,
    val timeframe: String, // "1m", "3m", "5m", "15m", "1h", "4h"
    val direction: String, // "LONG", "SHORT", "NO_TRADE"
    val entryPrice: String,
    val stopLoss: String,
    val tp1: String,
    val tp2: String,
    val tp3: String,
    val riskReward: String,
    val confluenceScore: Int,
    val grade: String, // "A+ GRADE", "B GRADE", "NO_TRADE", "FILTERED"
    val passedConditions: List<String>,
    val scannedAt: String,
    val isDualConfirmed: Boolean = true,
    val divergenceType: String = "",
    val structureBreakType: String = "",
    val breakevenPrice: String = "",
    val dataSource: String = "OHLCV Live",
    val candleCount: Int = 0,
    val rsiValue: Double = 0.0,
    val adxValue: Double = 0.0,
    val atrPercent: Double = 0.0,
    val volumeRatio: Double = 1.0,
    val htfBias: String = "NEUTRAL",
    val backtestWinRate: Double? = null,
    val backtestTrades: Int = 0,
    val backtestProfitFactor: Double? = null,
    val entryPriceValue: Double = 0.0,
    val stopLossValue: Double = 0.0,
    val tp1Value: Double = 0.0,
    val tp2Value: Double = 0.0,
    val tp3Value: Double = 0.0,
    val riskRewardNumeric: Double = 2.0,
    val playbook: String = "TREND_PULLBACK",
    val suggestedOrderType: String = "MARKET CLOSE",
    val invalidationValue: Double = 0.0,
    val expiryBars: Int = 1,
    val backtestExpectancyR: Double? = null,
    val oosWinRate: Double? = null,
    val oosExpectancyR: Double? = null,
    val oosTrades: Int = 0,
    val sessionBadge: String = "",
    val atrSpikeRatio: Double = 1.0,
    val isVolumeAvailable: Boolean = true,
    val signalStatus: SignalStatus = SignalStatus.VALID_SIGNAL,
    val regimeLabel: String = "",
    val isEma50Valid: Boolean = true,
    val isEma200Valid: Boolean = true,
    val isHtfAvailable: Boolean = true,
    val volumeType: VolumeType = VolumeType.REAL_EXCHANGE,
    val volumeDataQuality: VolumeDataQuality = VolumeDataQuality.VALID_REAL,
    val isProxyGold: Boolean = false,
    val marketTypeLabel: String = "",
    val priceBasisLabel: String = "",
    val isLtfHtfCompatible: Boolean = true,
    val compatibilityWarning: String = "",
    val groupBreakdown: ConfluenceGroupBreakdown = ConfluenceGroupBreakdown(),
    val structureEvents: List<MarketStructureEvent> = emptyList(),
    val smcZones: List<SmcZoneDetail> = emptyList(),
    val invalidationReason: String = "",
    val generatedAtTimestampMs: Long = System.currentTimeMillis(),
    val expiresAtTimestampMs: Long = 0L,
    val macroAlertSummary: String = ""
)

fun generateInitialScannerOpportunities(): List<ScannerOpportunity> = emptyList()

data class AuthorProfile(
    val name: String = "موسی خفائی",
    val title: String = "طراح و توسعه‌دهنده سیستم‌های معاملاتی کوانتوم",
    val contact: String = "",
    val notes: String = "توسعه‌یافته برای تحلیل چندتایم‌فریمی، مدیریت ریسک هوشمند و اعتبارسنجی آماری استراتژی‌های ارز دیجیتال."
)

class MarketDataViewModel : ViewModel() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val metaApiClient = MetaApiBridgeClient(client)
    private val _metaTraderBridgeConfig = MutableStateFlow(MetaTraderBridgeConfig())
    val metaTraderBridgeConfig: StateFlow<MetaTraderBridgeConfig> = _metaTraderBridgeConfig.asStateFlow()

    val nobitexRepo = NobitexRepository()
    private val ohlcvRepo = GlobalOhlcvRepository(
        nobitexRepo = nobitexRepo,
        httpClient = client,
        metaApiBridgeClient = metaApiClient,
        metaTraderConfigProvider = { _metaTraderBridgeConfig.value }
    )
    private var journalRepo: JournalRepository? = null

    private val _selectedAsset = MutableStateFlow("BTC")
    val selectedAsset: StateFlow<String> = _selectedAsset.asStateFlow()

    private val _price = MutableStateFlow("--")
    val price: StateFlow<String> = _price.asStateFlow()

    private val _tomanPrice = MutableStateFlow("--")
    val tomanPrice: StateFlow<String> = _tomanPrice.asStateFlow()

    private val _change = MutableStateFlow("--")
    val change: StateFlow<String> = _change.asStateFlow()

    private val _dataSource = MutableStateFlow("در حال اتصال...")
    val dataSource: StateFlow<String> = _dataSource.asStateFlow()

    private val _isLoadingPrice = MutableStateFlow(false)
    val isLoadingPrice: StateFlow<Boolean> = _isLoadingPrice.asStateFlow()

    private val _lastUpdated = MutableStateFlow("--")
    val lastUpdated: StateFlow<String> = _lastUpdated.asStateFlow()

    private val _dataFreshness = MutableStateFlow(DataFreshnessState())
    val dataFreshness: StateFlow<DataFreshnessState> = _dataFreshness.asStateFlow()

    private val _candles = MutableStateFlow<List<Candle>>(emptyList())
    val candles: StateFlow<List<Candle>> = _candles.asStateFlow()

    private val _htfCandles = MutableStateFlow<List<Candle>>(emptyList())
    val htfCandles: StateFlow<List<Candle>> = _htfCandles.asStateFlow()

    private val _isLoadingCandles = MutableStateFlow(false)
    val isLoadingCandles: StateFlow<Boolean> = _isLoadingCandles.asStateFlow()

    private val _chartType = MutableStateFlow("CANDLES")
    val chartType: StateFlow<String> = _chartType.asStateFlow()

    private val _chartTimeframe = MutableStateFlow("4h")
    val chartTimeframe: StateFlow<String> = _chartTimeframe.asStateFlow()

    private val _showEma = MutableStateFlow(true)
    val showEma: StateFlow<Boolean> = _showEma.asStateFlow()

    private val _showOrderBlocks = MutableStateFlow(true)
    val showOrderBlocks: StateFlow<Boolean> = _showOrderBlocks.asStateFlow()

    private val _showVolume = MutableStateFlow(true)
    val showVolume: StateFlow<Boolean> = _showVolume.asStateFlow()

    private val _chartEngineMode = MutableStateFlow("BINANCE_TV_CLOUD")
    val chartEngineMode: StateFlow<String> = _chartEngineMode.asStateFlow()

    private val _currentLanguage = MutableStateFlow("FA")
    val currentLanguage: StateFlow<String> = _currentLanguage.asStateFlow()

    private val _checklist = MutableStateFlow(
        listOf(
            ChecklistCondition("ema_cross", "Price > EMA 50/200 Cross", "Trend structure confirmation", true, 20),
            ChecklistCondition("order_block", "SMC Order Block / FVG Mitigated", "Institutional liquidity reaction zone", true, 25),
            ChecklistCondition("rsi_div", "RSI (14) Pivot Divergence", "Wilder RSI exhaustion reversal check", false, 20),
            ChecklistCondition("choch", "LTF BOS / CHoCH Confirmation", "Confirmed swing structure break", false, 20),
            ChecklistCondition("vol_expansion", "Volume Expansion (> 1.15x)", "Volume expansion above 20-bar MA", false, 15)
        )
    )
    val checklist: StateFlow<List<ChecklistCondition>> = _checklist.asStateFlow()

    private val _advisorSetup = MutableStateFlow<AdvisorSetup?>(null)
    val advisorSetup: StateFlow<AdvisorSetup?> = _advisorSetup.asStateFlow()

    private val _params = MutableStateFlow(StrategyParams())
    val params: StateFlow<StrategyParams> = _params.asStateFlow()

    private val _trades = MutableStateFlow<List<TradeRecord>>(emptyList())
    val trades: StateFlow<List<TradeRecord>> = _trades.asStateFlow()

    private val _nobitexOrderBook = MutableStateFlow<NobitexOrderBook?>(null)
    val nobitexOrderBook: StateFlow<NobitexOrderBook?> = _nobitexOrderBook.asStateFlow()

    private val _isLoadingNobitex = MutableStateFlow(false)
    val isLoadingNobitex: StateFlow<Boolean> = _isLoadingNobitex.asStateFlow()

    private val _themePreset = MutableStateFlow(AppThemePreset.IBKR_OBSIDIAN)
    val themePreset: StateFlow<AppThemePreset> = _themePreset.asStateFlow()

    private val _selectedExchangeSource = MutableStateFlow(ExchangeSource.AUTO)
    val selectedExchangeSource: StateFlow<ExchangeSource> = _selectedExchangeSource.asStateFlow()

    private val _symbolFeedErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val symbolFeedErrors: StateFlow<Map<String, String>> = _symbolFeedErrors.asStateFlow()

    private val _missingTwelveDataKey = MutableStateFlow(false)
    val missingTwelveDataKey: StateFlow<Boolean> = _missingTwelveDataKey.asStateFlow()

    private val _watchlistSymbols = MutableStateFlow(
        listOf("XAU/USD", "BTC", "ETH", "PAXG", "SOL", "USDT/IRT")
    )
    val watchlistSymbols: StateFlow<List<String>> = _watchlistSymbols.asStateFlow()

    private val _nobitexMarkets = MutableStateFlow<List<NobitexMarketItem>>(emptyList())
    val nobitexMarkets: StateFlow<List<NobitexMarketItem>> = _nobitexMarkets.asStateFlow()

    private val _serverPriority = MutableStateFlow("در حال اتصال به صرافی‌ها...")
    val serverPriority: StateFlow<String> = _serverPriority.asStateFlow()

    private val _nobitexConnectionState = MutableStateFlow(
        NobitexConnectionState(
            status = NobitexStatusType.ERROR_CONNECTING,
            lastUpdatedTime = "--",
            lastUpdatedDate = "",
            isLive = false,
            endpointUsed = "apiv2.nobitex.ir",
            statusMessageFa = "در حال اتصال..."
        )
    )
    val nobitexConnectionState: StateFlow<NobitexConnectionState> = _nobitexConnectionState.asStateFlow()

    private val _scannerOpportunities = MutableStateFlow<List<ScannerOpportunity>>(emptyList())
    val scannerOpportunities: StateFlow<List<ScannerOpportunity>> = _scannerOpportunities.asStateFlow()

    private val _scannerAuditStatus = MutableStateFlow("در حال آماده‌سازی اسکن چندتایم‌فریمی OHLCV...")
    val scannerAuditStatus: StateFlow<String> = _scannerAuditStatus.asStateFlow()

    private val _activeChartOpportunity = MutableStateFlow<ScannerOpportunity?>(null)
    val activeChartOpportunity: StateFlow<ScannerOpportunity?> = _activeChartOpportunity.asStateFlow()

    private val _requestOpenFullscreen = MutableStateFlow(false)
    val requestOpenFullscreen: StateFlow<Boolean> = _requestOpenFullscreen.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _selectedScannerTimeframe = MutableStateFlow("ALL")
    val selectedScannerTimeframe: StateFlow<String> = _selectedScannerTimeframe.asStateFlow()

    private val _scannerDirectionFilter = MutableStateFlow("ALL")
    val scannerDirectionFilter: StateFlow<String> = _scannerDirectionFilter.asStateFlow()

    private val _selectedOppForRiskCalc = MutableStateFlow<ScannerOpportunity?>(null)
    val selectedOppForRiskCalc: StateFlow<ScannerOpportunity?> = _selectedOppForRiskCalc.asStateFlow()

    private val _backtestLabState = MutableStateFlow<BacktestLabState>(BacktestLabState.Idle)
    val backtestLabState: StateFlow<BacktestLabState> = _backtestLabState.asStateFlow()

    private val _pendingOrderRequest = MutableStateFlow<OrderExecutionRequest?>(null)
    val pendingOrderRequest: StateFlow<OrderExecutionRequest?> = _pendingOrderRequest.asStateFlow()

    private val _authorProfile = MutableStateFlow(AuthorProfile())
    val authorProfile: StateFlow<AuthorProfile> = _authorProfile.asStateFlow()

    private val _quickExecutionStatus = MutableStateFlow<QuickExecutionStatus>(QuickExecutionStatus.Idle)
    val quickExecutionStatus: StateFlow<QuickExecutionStatus> = _quickExecutionStatus.asStateFlow()

    private val _isVerifyingMetaApi = MutableStateFlow(false)
    val isVerifyingMetaApi: StateFlow<Boolean> = _isVerifyingMetaApi.asStateFlow()

    private val _metaApiVerificationNote = MutableStateFlow<String?>(null)
    val metaApiVerificationNote: StateFlow<String?> = _metaApiVerificationNote.asStateFlow()

    private val _isVerifyingAwsBridge = MutableStateFlow(false)
    val isVerifyingAwsBridge: StateFlow<Boolean> = _isVerifyingAwsBridge.asStateFlow()

    private val _awsVerificationNote = MutableStateFlow<String?>(null)
    val awsVerificationNote: StateFlow<String?> = _awsVerificationNote.asStateFlow()

    private val _goldDiagnostics = MutableStateFlow(GoldDiagnosticsState())
    val goldDiagnostics: StateFlow<GoldDiagnosticsState> = _goldDiagnostics.asStateFlow()

    private val _isTestingGoldConnection = MutableStateFlow(false)
    val isTestingGoldConnection: StateFlow<Boolean> = _isTestingGoldConnection.asStateFlow()

    private val _dukascopyImportMessage = MutableStateFlow<String?>(null)
    val dukascopyImportMessage: StateFlow<String?> = _dukascopyImportMessage.asStateFlow()

    private val _customMacroEvents = MutableStateFlow<List<MacroEventItem>>(emptyList())
    private val _goldMacroAlerts = MutableStateFlow(GoldMacroCalendar.evaluateProximityAlerts())
    val goldMacroAlerts: StateFlow<List<MacroEventAlert>> = _goldMacroAlerts.asStateFlow()

    private val lastQuickExecTimes = ConcurrentHashMap<String, Long>()
    private var contextAttached = false
    private var appContext: Context? = null
    private var backtestJob: Job? = null
    private var candlesJob: Job? = null
    private var scannerJob: Job? = null
    private var realtimeJob: Job? = null
    private var quickExecJob: Job? = null

    init {
        refreshMacroAlerts()
        fetchRealTimeData()
        fetchNobitexData()
        fetchCandles(_selectedAsset.value, _chartTimeframe.value)
        runSmartScanner()
    }

    /**
     * Attaches Android Context for SharedPreferences and Room Trade Journal persistence
     * while preserving 0-arg ViewModel() constructor for pure JVM unit tests.
     */
    fun attachContext(context: Context) {
        if (contextAttached) return
        contextAttached = true
        appContext = context.applicationContext
        loadAuthorProfile(context)
        loadMetaTraderBridgeConfig(context)
        loadStrategyParamsPrefs(context)
        ohlcvRepo.dukascopyStore.preloadFromContext(context)
        try {
            val prefs = context.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
            val savedSrcId = prefs.getString("selected_exchange_source", ExchangeSource.AUTO.id)
            val parsedSource = ExchangeSource.entries.find { it.id == savedSrcId } ?: ExchangeSource.AUTO
            if (parsedSource != _selectedExchangeSource.value) {
                _selectedExchangeSource.value = parsedSource
                fetchRealTimeData()
                fetchCandles(_selectedAsset.value, _chartTimeframe.value)
                runSmartScanner()
            }
        } catch (e: Exception) {
            android.util.Log.w("MarketData", "Exchange source load failed: ${e.message}")
        }
        try {
            val db = TradeJournalDatabase.getDatabase(context)
            val repo = JournalRepository(db.journalDao())
            journalRepo = repo
            viewModelScope.launch {
                repo.observeTrades().collect { persisted ->
                    _trades.value = persisted
                }
            }
        } catch (e: Exception) {
            Log.w("MarketData", "Room journal initialization failed: ${e.message}")
        }
    }

    private fun loadMetaTraderBridgeConfig(context: Context) {
        try {
            val prefs = context.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
            val modeId = prefs.getString("mt_exec_mode", MetaTraderExecutionMode.AUTO.id)
            val mode = MetaTraderExecutionMode.entries.find { it.id == modeId } ?: MetaTraderExecutionMode.AUTO
            val loadedAwsNote = prefs.getString("mt_aws_status_note", "").orEmpty()
            _metaTraderBridgeConfig.value = MetaTraderBridgeConfig(
                executionMode = mode,
                metaApiToken = prefs.getString("mt_metaapi_token", "").orEmpty(),
                metaApiAccountId = prefs.getString("mt_metaapi_account_id", "").orEmpty(),
                metaApiRegion = prefs.getString("mt_metaapi_region", "").orEmpty(),
                metaApiAccountName = prefs.getString("mt_metaapi_account_name", "").orEmpty(),
                metaApiConnectionState = prefs.getString("mt_metaapi_conn_state", "").orEmpty(),
                webhookUrl = prefs.getString("mt_webhook_url", "").orEmpty(),
                bridgeSecret = prefs.getString("mt_bridge_secret", "").orEmpty(),
                awsBridgeStatusNote = loadedAwsNote,
                preferMt5 = prefs.getBoolean("mt_prefer_mt5", true),
                brokerSuffix = prefs.getString("mt_broker_suffix", "").orEmpty(),
                useMarketOrderForQuickEntry = prefs.getBoolean("mt_use_market_quick", true),
                brokerPreset = prefs.getString("mt_broker_preset", "AronMarkets").orEmpty().ifBlank { "AronMarkets" },
                mt5ServerHint = prefs.getString("mt_server_hint", "AronMarkets-MT5").orEmpty().ifBlank { "AronMarkets-MT5" },
                preferMetaApiMarketData = prefs.getBoolean("mt_prefer_metaapi_market_data", true)
            )
            if (loadedAwsNote.isNotBlank()) {
                _awsVerificationNote.value = loadedAwsNote
            }
        } catch (e: Exception) {
            Log.w("MarketData", "Failed loading MT5 bridge config: ${e.message}")
        }
    }

    fun saveMetaTraderBridgeConfig(config: MetaTraderBridgeConfig) {
        val prev = _metaTraderBridgeConfig.value
        val cleaned = config.copy(
            metaApiToken = config.metaApiToken.trim(),
            metaApiAccountId = config.metaApiAccountId.trim(),
            metaApiRegion = config.metaApiRegion.trim(),
            webhookUrl = config.webhookUrl.trim(),
            bridgeSecret = config.bridgeSecret.trim(),
            awsBridgeStatusNote = config.awsBridgeStatusNote.trim(),
            brokerSuffix = config.brokerSuffix.trim(),
            brokerPreset = config.brokerPreset.trim().ifBlank { "AronMarkets" },
            mt5ServerHint = config.mt5ServerHint.trim().ifBlank { "AronMarkets-MT5" }
        )
        _metaTraderBridgeConfig.value = cleaned
        if (cleaned.webhookUrl.isBlank()) {
            _awsVerificationNote.value = null
        }
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("mt_exec_mode", cleaned.executionMode.id)
                    .putString("mt_metaapi_token", cleaned.metaApiToken)
                    .putString("mt_metaapi_account_id", cleaned.metaApiAccountId)
                    .putString("mt_metaapi_region", cleaned.metaApiRegion)
                    .putString("mt_metaapi_account_name", cleaned.metaApiAccountName)
                    .putString("mt_metaapi_conn_state", cleaned.metaApiConnectionState)
                    .putString("mt_webhook_url", cleaned.webhookUrl)
                    .putString("mt_bridge_secret", cleaned.bridgeSecret)
                    .putString("mt_aws_status_note", cleaned.awsBridgeStatusNote)
                    .putBoolean("mt_prefer_mt5", cleaned.preferMt5)
                    .putString("mt_broker_suffix", cleaned.brokerSuffix)
                    .putBoolean("mt_use_market_quick", cleaned.useMarketOrderForQuickEntry)
                    .putString("mt_broker_preset", cleaned.brokerPreset)
                    .putString("mt_server_hint", cleaned.mt5ServerHint)
                    .putBoolean("mt_prefer_metaapi_market_data", cleaned.preferMetaApiMarketData)
                    .apply()
            } catch (e: Exception) {
                Log.w("MarketData", "Failed saving MT5 bridge config: ${e.message}")
            }
        }
        val marketToggleChanged = prev.preferMetaApiMarketData != cleaned.preferMetaApiMarketData
        val selfHostedChanged = cleaned.preferMetaApiMarketData && prev.webhookUrl != cleaned.webhookUrl && cleaned.hasSelfHostedBridge
        if ((cleaned.hasMetaApiCredentials || cleaned.hasSelfHostedBridge) && (marketToggleChanged || selfHostedChanged)) {
            fetchRealTimeData()
            fetchCandles(_selectedAsset.value, _chartTimeframe.value)
            runSmartScanner()
        }
    }

    fun verifyAndSaveAwsBridge(bridgeUrl: String, secret: String) {
        viewModelScope.launch {
            _isVerifyingAwsBridge.value = true
            _awsVerificationNote.value = null
            val normalizedUrl = MetaApiBridgeClient.normalizeBridgeBaseUrl(bridgeUrl)
            val cleanSecret = secret.trim()
            val current = _metaTraderBridgeConfig.value
            val provisional = current.copy(
                webhookUrl = normalizedUrl,
                bridgeSecret = cleanSecret
            )
            saveMetaTraderBridgeConfig(provisional)

            val result = metaApiClient.verifySelfHostedBridge(normalizedUrl, cleanSecret)
            result.fold(
                onSuccess = { statusMsg ->
                    val updated = _metaTraderBridgeConfig.value.copy(
                        webhookUrl = normalizedUrl,
                        bridgeSecret = cleanSecret,
                        awsBridgeStatusNote = statusMsg
                    )
                    saveMetaTraderBridgeConfig(updated)
                    _awsVerificationNote.value = statusMsg
                    if (updated.preferMetaApiMarketData) {
                        fetchRealTimeData()
                        fetchCandles(_selectedAsset.value, _chartTimeframe.value)
                        runSmartScanner()
                    }
                },
                onFailure = { err ->
                    val errMsg = err.message ?: "خطا در اتصال به سرور AWS MT5"
                    saveMetaTraderBridgeConfig(
                        _metaTraderBridgeConfig.value.copy(
                            webhookUrl = normalizedUrl,
                            bridgeSecret = cleanSecret,
                            awsBridgeStatusNote = ""
                        )
                    )
                    _awsVerificationNote.value = errMsg
                }
            )
            _isVerifyingAwsBridge.value = false
        }
    }

    fun verifyAndSaveMetaApiConnection(token: String, accountId: String) {
        viewModelScope.launch {
            _isVerifyingMetaApi.value = true
            _metaApiVerificationNote.value = null
            val current = _metaTraderBridgeConfig.value
            val result = metaApiClient.verifyAccountConnection(token, accountId)
            result.fold(
                onSuccess = { info ->
                    val detectedServer = info.server.ifBlank { current.mt5ServerHint }
                    val updated = current.copy(
                        metaApiToken = token.trim(),
                        metaApiAccountId = info.accountId,
                        metaApiRegion = info.region,
                        metaApiAccountName = info.name,
                        metaApiConnectionState = "${info.platform} • ${info.connectionStatus}",
                        preferMt5 = !info.platform.equals("MT4", ignoreCase = true),
                        mt5ServerHint = detectedServer
                    )
                    saveMetaTraderBridgeConfig(updated)
                    _metaApiVerificationNote.value =
                        "متصل شد: ${info.name} • سرور: $detectedServer (${info.platform} • Region: ${info.region} • ${info.connectionStatus})"
                    if (updated.preferMetaApiMarketData) {
                        fetchRealTimeData()
                        fetchCandles(_selectedAsset.value, _chartTimeframe.value)
                        runSmartScanner()
                    }
                },
                onFailure = { err ->
                    _metaApiVerificationNote.value = err.message ?: "خطا در تایید اتصال MetaApi"
                }
            )
            _isVerifyingMetaApi.value = false
        }
    }

    fun clearQuickExecutionStatus() {
        _quickExecutionStatus.value = QuickExecutionStatus.Idle
    }

    fun setExchangeSource(source: ExchangeSource) {
        val changed = _selectedExchangeSource.value != source
        _selectedExchangeSource.value = source
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("selected_exchange_source", source.id)
                    .apply()
            } catch (_: Exception) {}
        }
        if (changed) {
            _symbolFeedErrors.value = emptyMap()
            _nobitexMarkets.value = emptyList()
            _candles.value = emptyList()
            _scannerOpportunities.value = emptyList()
            fetchRealTimeData()
            fetchCandles(_selectedAsset.value, _chartTimeframe.value)
            runSmartScanner()
        }
    }

    fun loadAuthorProfile(context: Context) {
        try {
            val prefs = context.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
            val savedName = prefs.getString("author_name", null)
            val savedTitle = prefs.getString("author_title", null)
            val savedContact = prefs.getString("author_contact", null)
            val savedNotes = prefs.getString("author_notes", null)
            _authorProfile.value = AuthorProfile(
                name = savedName?.takeIf { it.isNotBlank() } ?: "موسی خفائی",
                title = savedTitle ?: _authorProfile.value.title,
                contact = savedContact ?: "",
                notes = savedNotes ?: _authorProfile.value.notes
            )
        } catch (e: Exception) {
            Log.w("MarketData", "Failed loading author profile: ${e.message}")
        }
    }

    fun updateAuthorProfile(profile: AuthorProfile) {
        _authorProfile.value = profile.copy(
            name = profile.name.trim().ifBlank { "موسی خفائی" }
        )
    }

    fun saveAuthorProfile(context: Context, profile: AuthorProfile) {
        val clean = profile.copy(name = profile.name.trim().ifBlank { "موسی خفائی" })
        _authorProfile.value = clean
        try {
            context.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("author_name", clean.name)
                .putString("author_title", clean.title)
                .putString("author_contact", clean.contact)
                .putString("author_notes", clean.notes)
                .apply()
        } catch (e: Exception) {
            Log.w("MarketData", "Failed saving author profile: ${e.message}")
        }
    }

    private fun currentUsdtTomanRate(): Double {
        return _nobitexMarkets.value.find { it.symbol == "USDT/IRT" }?.priceToman
            ?.takeIf { it > 0.0 }
            ?: _nobitexOrderBook.value
                ?.takeIf { it.symbol.contains("USDT", ignoreCase = true) && it.lastTradePrice > 0.0 }
                ?.lastTradePrice
            ?: 0.0
    }

    private fun parseNumericPrice(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw
            .replace("$", "")
            .replace("تومان", "")
            .replace("ت", "")
            .replace(",", "")
            .trim()
        return cleaned.toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private fun formatAssetPrice(value: Double, isToman: Boolean): String {
        if (value <= 0.0) return "--"
        return if (isToman) {
            String.format(Locale.US, "%,.0f تومان", value)
        } else {
            when {
                value < 0.01 -> String.format(Locale.US, "$%.6f", value)
                value < 1.0 -> String.format(Locale.US, "$%.4f", value)
                else -> String.format(Locale.US, "$%,.2f", value)
            }
        }
    }

    private fun loadStrategyParamsPrefs(context: Context) {
        try {
            val prefs = context.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
            val isCustomSpec = prefs.getBoolean("gold_spec_custom", false)
            val loadedSpec = EditableContractSpec(
                contractSize = prefs.getString("gold_contract_size", "100.0")?.toDoubleOrNull() ?: 100.0,
                tickSize = prefs.getString("gold_tick_size", "0.01")?.toDoubleOrNull() ?: 0.01,
                tickValue = prefs.getString("gold_tick_value", "1.0")?.toDoubleOrNull() ?: 1.0,
                minLot = prefs.getString("gold_min_lot", "0.01")?.toDoubleOrNull() ?: 0.01,
                maxLot = prefs.getString("gold_max_lot", "50.0")?.toDoubleOrNull() ?: 50.0,
                lotStep = prefs.getString("gold_lot_step", "0.01")?.toDoubleOrNull() ?: 0.01,
                profitCurrency = prefs.getString("gold_profit_ccy", "USD").orEmpty().ifBlank { "USD" },
                accountCurrency = prefs.getString("gold_account_ccy", "USD").orEmpty().ifBlank { "USD" },
                conversionRateToAccount = prefs.getString("gold_conv_rate", "1.0")?.toDoubleOrNull() ?: 1.0,
                isCustomOverride = isCustomSpec
            )
            val weights = ConfluenceGroupWeights(
                marketStructure = prefs.getInt("w_structure", 20),
                liquidity = prefs.getInt("w_liquidity", 25),
                trend = prefs.getInt("w_trend", 20),
                momentum = prefs.getInt("w_momentum", 15),
                entryQuality = prefs.getInt("w_entry", 10),
                marketConditions = prefs.getInt("w_cond", 10)
            )
            _params.value = _params.value.copy(
                goldContractSpecOverride = loadedSpec,
                groupWeights = weights,
                brokerServerOffsetMinutes = prefs.getInt("broker_server_offset_min", 0),
                dailyLossWarningLimitPct = prefs.getFloat("daily_loss_warn_pct", 3.0f),
                maxOpenRiskWarningPct = prefs.getFloat("max_open_risk_warn_pct", 4.0f)
            )
        } catch (_: Exception) {}
    }

    fun updateGoldContractSpec(spec: EditableContractSpec) {
        _params.value = _params.value.copy(goldContractSpecOverride = spec)
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("gold_spec_custom", spec.isCustomOverride)
                    .putString("gold_contract_size", spec.contractSize.toString())
                    .putString("gold_tick_size", spec.tickSize.toString())
                    .putString("gold_tick_value", spec.tickValue.toString())
                    .putString("gold_min_lot", spec.minLot.toString())
                    .putString("gold_max_lot", spec.maxLot.toString())
                    .putString("gold_lot_step", spec.lotStep.toString())
                    .putString("gold_profit_ccy", spec.profitCurrency)
                    .putString("gold_account_ccy", spec.accountCurrency)
                    .putString("gold_conv_rate", spec.conversionRateToAccount.toString())
                    .apply()
            } catch (_: Exception) {}
        }
    }

    fun updateConfluenceWeights(weights: ConfluenceGroupWeights) {
        _params.value = _params.value.copy(groupWeights = weights)
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putInt("w_structure", weights.marketStructure)
                    .putInt("w_liquidity", weights.liquidity)
                    .putInt("w_trend", weights.trend)
                    .putInt("w_momentum", weights.momentum)
                    .putInt("w_entry", weights.entryQuality)
                    .putInt("w_cond", weights.marketConditions)
                    .apply()
            } catch (_: Exception) {}
        }
        updateAdvisorSetupFromChecklist()
    }

    fun updateBrokerServerOffsetMinutes(offsetMin: Int) {
        _params.value = _params.value.copy(brokerServerOffsetMinutes = offsetMin)
        appContext?.let { ctx ->
            try {
                ctx.getSharedPreferences("quantpro_author_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putInt("broker_server_offset_min", offsetMin)
                    .apply()
            } catch (_: Exception) {}
        }
    }

    fun refreshMacroAlerts(nowMs: Long = System.currentTimeMillis()) {
        _goldMacroAlerts.value = GoldMacroCalendar.evaluateProximityAlerts(
            nowMs = nowMs,
            customEvents = _customMacroEvents.value
        )
    }

    fun addCustomMacroEvent(title: String, timestampUtcMs: Long) {
        val item = GoldMacroCalendar.buildUserCustomEvent(title, timestampUtcMs)
        _customMacroEvents.value = _customMacroEvents.value + item
        refreshMacroAlerts()
    }

    fun runGoldDataConnectionTest() {
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingGoldConnection.value = true
            try {
                val diag = ohlcvRepo.testGoldDataConnection(_selectedExchangeSource.value, _chartTimeframe.value)
                _goldDiagnostics.value = diag
            } finally {
                _isTestingGoldConnection.value = false
            }
        }
    }

    fun importDukascopyHistoricalFile(uri: Uri, timeframe: String, context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ohlcvRepo.dukascopyStore.preloadFromContext(context)
                val rawText = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: run {
                        _dukascopyImportMessage.value = "امکان خواندن فایل انتخابی وجود ندارد."
                        return@launch
                    }
                val summary = ohlcvRepo.dukascopyStore.importFromString(
                    rawContent = rawText,
                    timeframeHint = timeframe
                )
                if (summary.errorMessage == null && summary.validCandles > 0) {
                    _dukascopyImportMessage.value =
                        "بایگانی Dukascopy ($timeframe) با ${summary.validCandles} کندل معتبر ذخیره شد."
                    fetchCandles("XAU/USD", timeframe)
                    runGoldDataConnectionTest()
                } else {
                    _dukascopyImportMessage.value = summary.errorMessage ?: "خطا در پردازش فایل Dukascopy"
                }
            } catch (e: Exception) {
                _dukascopyImportMessage.value = "خطا در ایمپورت Dukascopy: ${e.message ?: "نامشخص"}"
            }
        }
    }

    private fun computeRecommendedLot(symbol: String, entry: Double, stopLoss: Double): Double {
        val spec = QuantScannerEngine.instrumentSpecFor(symbol, _params.value.goldContractSpecOverride)
        val effectiveRiskPct = if (spec.category == QuantScannerEngine.AssetCategory.FOREX_GOLD) {
            min(_params.value.riskPerTradePercent, spec.beginnerMaxRiskPct)
        } else {
            _params.value.riskPerTradePercent
        }
        val riskUsd = _params.value.accountBalance * (effectiveRiskPct / 100.0)
        return QuantScannerEngine.calculateMtLotSize(riskUsd, entry, stopLoss, spec).clampedLots
    }

    fun openRiskCalculator(opp: ScannerOpportunity?) {
        _selectedOppForRiskCalc.value = opp
    }

    fun closeRiskCalculator() {
        _selectedOppForRiskCalc.value = null
    }

    fun openOrderConfirmation(request: OrderExecutionRequest) {
        _pendingOrderRequest.value = request
    }

    fun closeOrderConfirmation() {
        _pendingOrderRequest.value = null
    }

    fun requestOrderFromOpportunity(opp: ScannerOpportunity) {
        val entryNum = if (opp.entryPriceValue > 0.0) opp.entryPriceValue else parseNumericPrice(opp.entryPrice) ?: 0.0
        val slNum = if (opp.stopLossValue > 0.0) opp.stopLossValue else parseNumericPrice(opp.stopLoss) ?: 0.0
        val tp1Num = if (opp.tp1Value > 0.0) opp.tp1Value else parseNumericPrice(opp.tp1) ?: 0.0
        val tp2Num = if (opp.tp2Value > 0.0) opp.tp2Value else parseNumericPrice(opp.tp2) ?: 0.0
        val tp3Num = if (opp.tp3Value > 0.0) opp.tp3Value else parseNumericPrice(opp.tp3) ?: 0.0
        val lot = computeRecommendedLot(opp.symbol, entryNum, slNum)

        _pendingOrderRequest.value = OrderExecutionRequest(
            symbol = opp.symbol,
            direction = if (opp.direction == "NO_TRADE") "LONG" else opp.direction,
            entryPrice = opp.entryPrice,
            stopLoss = opp.stopLoss,
            tp1 = opp.tp1,
            tp2 = opp.tp2,
            tp3 = opp.tp3,
            riskReward = opp.riskReward,
            grade = opp.grade,
            defaultLot = lot,
            source = "اسکنر کوانتوم (${opp.playbook})",
            entryPriceValue = entryNum,
            stopLossValue = slNum,
            tp1Value = tp1Num,
            tp2Value = tp2Num,
            tp3Value = tp3Num,
            playbook = opp.playbook,
            suggestedOrderType = opp.suggestedOrderType,
            invalidationPrice = if (opp.invalidationValue > 0.0) {
                formatAssetPrice(opp.invalidationValue, opp.symbol.contains("IRT"))
            } else ""
        )
    }

    fun requestOrderFromAdvisor(asset: String, price: String, setup: AdvisorSetup) {
        val entryNum = if (setup.entryPriceValue > 0.0) setup.entryPriceValue else parseNumericPrice(price) ?: 0.0
        val slNum = if (setup.stopLossValue > 0.0) setup.stopLossValue else parseNumericPrice(setup.stopLoss) ?: 0.0
        val lot = computeRecommendedLot(asset, entryNum, slNum)

        _pendingOrderRequest.value = OrderExecutionRequest(
            symbol = asset,
            direction = if (setup.type == "NO_TRADE") "LONG" else setup.type,
            entryPrice = if (setup.entryPriceValue > 0.0) setup.entryPrice else price,
            stopLoss = setup.stopLoss,
            tp1 = setup.tp1,
            tp2 = setup.tp2,
            tp3 = setup.tp3,
            riskReward = setup.riskReward,
            grade = setup.grade,
            defaultLot = lot,
            source = "مشاور پرایس‌اکشن اسمارت‌مانی",
            entryPriceValue = entryNum,
            stopLossValue = slNum,
            tp1Value = setup.tp1Value,
            tp2Value = setup.tp2Value,
            tp3Value = setup.tp3Value,
            playbook = setup.playbook,
            suggestedOrderType = setup.suggestedOrderType,
            invalidationPrice = setup.invalidationPrice
        )
    }

    fun evaluateOrderGuardrails(symbol: String, direction: String): QuantScannerEngine.PortfolioGuardrailResult {
        val currentTrades = _trades.value
        val openTrades = currentTrades.filter { it.status == TradeStatus.OPEN }
        val closedTrades = currentTrades.filter { it.status != TradeStatus.OPEN }
        return QuantScannerEngine.evaluatePortfolioGuardrails(
            openTrades = openTrades,
            closedTrades = closedTrades,
            newSymbol = symbol,
            newDirection = direction,
            accountBalance = _params.value.accountBalance
        )
    }

    fun checkCurrentOrderBookLiquidity(): QuantScannerEngine.LiquidityCheckResult {
        return QuantScannerEngine.checkOrderBookLiquidity(_nobitexOrderBook.value)
    }

    fun calculateRiskParameters(
        equity: Double,
        riskPct: Float,
        entry: Double,
        sl: Double,
        tp1: Double,
        tp2: Double,
        isShort: Boolean
    ): PositionCalculationResult {
        val riskAmount = equity * (riskPct / 100.0)
        val stopDist = abs(entry - sl)
        val stopDistPct = if (entry > 0.0) (stopDist / entry) * 100.0 else 0.0
        val units = if (stopDist > 0.0) riskAmount / stopDist else 0.0
        val totalVal = units * entry
        val tp1Dist = abs(tp1 - entry)
        val tp2Dist = abs(tp2 - entry)
        val tp1Profit = units * tp1Dist
        val tp2Profit = units * tp2Dist
        val rr = if (stopDist > 0.0) String.format(Locale.US, "1:%.1f", tp1Dist / stopDist) else "1:2.0"
        val beRule = "به محض رسیدن قیمت به TP1، حد ضرر را به نقطه ورود (Break-even) منتقل کنید تا ریسک معامله صفر شود."

        return PositionCalculationResult(
            accountEquity = equity,
            riskPercent = riskPct,
            totalRiskAmount = riskAmount,
            entryPrice = entry,
            stopLossPrice = sl,
            stopDistancePercent = stopDistPct,
            positionSizeUnits = units,
            positionSizeTotalValue = totalVal,
            tp1Price = tp1,
            tp1ProfitAmount = tp1Profit,
            tp2Price = tp2,
            tp2ProfitAmount = tp2Profit,
            riskRewardRatio = rr,
            breakevenRule = beRule
        )
    }

    fun setScannerTimeframe(tf: String) {
        val changed = _selectedScannerTimeframe.value != tf
        _selectedScannerTimeframe.value = tf
        val needsScan = when (tf) {
            "ALL" -> false
            "SCALP" -> _scannerOpportunities.value.none { it.timeframe in setOf("1m", "3m", "5m") }
            else -> _scannerOpportunities.value.none { it.timeframe.equals(tf, ignoreCase = true) }
        }
        if (changed && needsScan) {
            runSmartScanner()
        }
    }

    fun setScannerDirectionFilter(dir: String) {
        _scannerDirectionFilter.value = dir
    }

    fun clearFullscreenRequest() {
        _requestOpenFullscreen.value = false
    }

    fun setActiveOpportunity(opp: ScannerOpportunity?) {
        _activeChartOpportunity.value = opp
    }

    fun selectOpportunity(opp: ScannerOpportunity, openFullscreen: Boolean = true) {
        selectAsset(opp.symbol)
        setChartTimeframe(opp.timeframe)
        _activeChartOpportunity.value = opp
        if (openFullscreen) {
            _requestOpenFullscreen.value = true
        }
    }

    fun runSmartScanner() {
        scannerJob?.cancel()
        scannerJob = viewModelScope.launch(Dispatchers.IO) {
            _isScanning.value = true
            val activeSource = _selectedExchangeSource.value
            _scannerAuditStatus.value = "در حال اسکن کندل‌های بسته‌شده (${activeSource.labelFa}) با اولویت اونس طلا (XAU/USD)..."

            val currentParams = _params.value
            val symbolsToScan = (listOf("XAU/USD") + _watchlistSymbols.value).distinct().take(8)
            val selectedTf = _selectedScannerTimeframe.value
            val ltfTargets = when (selectedTf) {
                "ALL" -> listOf("3m", "5m", "15m", "1h", "4h")
                "SCALP" -> listOf("1m", "3m", "5m")
                else -> listOf(selectedTf)
            }
            val usdtTomanRef = currentUsdtTomanRate()

            try {
                val neededPairs = mutableSetOf<Pair<String, String>>()
                for (sym in symbolsToScan) {
                    val isGold = ohlcvRepo.isGoldSymbol(sym)
                    val symTfs = if (isGold && activeSource == ExchangeSource.TWELVE_DATA && selectedTf == "ALL") {
                        listOf("3m", "15m", "1h")
                    } else {
                        ltfTargets
                    }
                    for (tf in symTfs) {
                        neededPairs.add(sym to tf)
                        neededPairs.add(sym to QuantScannerEngine.htfFor(tf))
                    }
                }

                val candleMap = mutableMapOf<Pair<String, String>, com.example.network.OhlcvFetchResult>()
                coroutineScope {
                    val jobs = neededPairs.map { pair ->
                        async {
                            val res = ohlcvRepo.fetchOhlcvCandles(
                                asset = pair.first,
                                interval = pair.second,
                                limit = 300,
                                usdtTomanReference = usdtTomanRef,
                                sourceFilter = activeSource
                            )
                            pair to res
                        }
                    }
                    jobs.forEach { deferred ->
                        val (pair, result) = deferred.await()
                        candleMap[pair] = result
                    }
                }

                val updatedErrors = _symbolFeedErrors.value.toMutableMap()
                val evaluatedList = mutableListOf<ScannerOpportunity>()
                val timeNowLabel = SimpleDateFormat("HH:mm", Locale.US).format(Date())

                for (sym in symbolsToScan) {
                    for (tf in ltfTargets) {
                val ltfRes = candleMap[sym to tf] ?: continue
                if (activeSource == ExchangeSource.TWELVE_DATA && ltfRes.isMissingApiKey) {
                    _missingTwelveDataKey.value = true
                }
                if (ltfRes.candles.size < 40) {
                    ltfRes.errorMessage?.let { msg -> updatedErrors[sym] = msg }
                    continue
                } else {
                    updatedErrors.remove(sym)
                }
                val htfTf = QuantScannerEngine.htfFor(tf)
                val htfRes = candleMap[sym to htfTf]
                val htfCandles = htfRes?.candles ?: emptyList()

                val ltfMeta = ltfRes.metadata
                val compatPair = if (htfRes != null && htfCandles.isNotEmpty()) {
                    CandleValidator.checkLtfHtfCompatibility(
                        ltfMeta = ltfMeta,
                        htfMeta = htfRes.metadata
                    )
                } else {
                    "" to ""
                }
                val isCompat = compatPair.first.isBlank()
                val qualityAttr = DataQualityAttribution(
                    marketType = ltfMeta?.marketType ?: GoldMarketType.UNAVAILABLE,
                    priceBasis = ltfMeta?.priceBasis ?: PriceBasis.UNKNOWN,
                    isProxy = ltfMeta?.isProxy ?: false,
                    isLive = ltfMeta?.isLive ?: !ltfRes.isOffline,
                    isCached = ltfRes.cacheStatus != CacheStateStatus.FRESH_LIVE &&
                        ltfRes.cacheStatus != CacheStateStatus.NONE,
                    isLtfHtfCompatible = isCompat,
                    compatibilityWarning = compatPair.first
                )

                val opp = QuantScannerEngine.analyzeAssetTimeframe(
                    symbol = sym,
                    timeframe = tf,
                    ltfCandles = ltfRes.candles,
                    htfCandles = htfCandles,
                    dataSource = ltfRes.source,
                    params = currentParams,
                    scannedAtLabel = timeNowLabel,
                    qualityAttribution = qualityAttr,
                    macroAlerts = if (ohlcvRepo.isGoldSymbol(sym)) _goldMacroAlerts.value else emptyList()
                )
                if (opp != null) {
                    evaluatedList.add(opp)
                }
            }
        }
        _symbolFeedErrors.value = updatedErrors

        val ranked = evaluatedList.sortedWith(
            compareByDescending<ScannerOpportunity> { opp ->
                val isGold = ohlcvRepo.isGoldSymbol(opp.symbol) || opp.symbol.equals("PAXG", ignoreCase = true)
                when {
                    isGold && opp.direction != "NO_TRADE" -> 3
                    opp.direction != "NO_TRADE" -> 2
                    isGold -> 1
                    else -> 0
                }
            }.thenByDescending { it.confluenceScore + ((it.backtestExpectancyR ?: 0.0) * 15.0) }
        )

        _scannerOpportunities.value = ranked
        val activeCount = ranked.count { it.direction != "NO_TRADE" }
        _scannerAuditStatus.value = if (ranked.isNotEmpty()) {
            val avgExp = ranked.mapNotNull { it.backtestExpectancyR }.takeIf { it.isNotEmpty() }?.average()
            val expText = if (avgExp != null) " • میانگین Expectancy: ${String.format(Locale.US, "%+.2fR", avgExp)}" else ""
            "اسکن ${activeSource.labelFa}: $activeCount موقعیت فعال (${ranked.size} تحلیل روی کندل بسته‌شده)$expText"
        } else {
            "داده کندلی از ${activeSource.labelFa} دریافت نشد — منبع داده یا دسترسی شبکه را بررسی کنید."
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        android.util.Log.w("QuantScanner", "MTF scanner error: ${e.message}")
        _scannerAuditStatus.value = "خطا در اجرای اسکنر چندتایم‌فریمی: ${e.message ?: "نامشخص"}"
    } finally {
        _isScanning.value = false
    }
}
}

fun clearBacktestLabState() {
    backtestJob?.cancel()
    backtestJob = null
    _backtestLabState.value = BacktestLabState.Idle
}

fun runInteractiveBacktest(
    symbol: String,
    timeframe: String,
    candleLimit: Int = 500,
    minScoreThreshold: Int = 58,
    atrMultiplier: Float = _params.value.atrMultiplier,
    targetRr: Double = 2.0,
    directionFilter: String = "ALL",
    costModel: ExecutionCostModel? = null
) {
    backtestJob?.cancel()
    backtestJob = viewModelScope.launch(Dispatchers.IO) {
        _backtestLabState.value = BacktestLabState.Loading
        try {
            val htfTf = QuantScannerEngine.htfFor(timeframe)
            val safeLimit = candleLimit.coerceIn(150, 2000)
            val usdtRef = currentUsdtTomanRate()
            val activeSource = _selectedExchangeSource.value

            val fetchedPair = kotlinx.coroutines.withTimeoutOrNull(25_000L) {
                coroutineScope {
                    val ltfJob = async {
                        ohlcvRepo.fetchOhlcvCandles(
                            asset = symbol,
                            interval = timeframe,
                            limit = safeLimit,
                            usdtTomanReference = usdtRef,
                            sourceFilter = activeSource,
                            allowHistoricalArchive = true
                        )
                    }
                    val htfJob = async {
                        ohlcvRepo.fetchOhlcvCandles(
                            asset = symbol,
                            interval = htfTf,
                            limit = minOf(600, safeLimit),
                            usdtTomanReference = usdtRef,
                            sourceFilter = activeSource,
                            allowHistoricalArchive = true
                        )
                    }
                    ltfJob.await() to htfJob.await()
                }
            }

            if (fetchedPair == null) {
                _backtestLabState.value = BacktestLabState.Error(
                    "زمان دریافت داده‌های تاریخی برای $symbol از ${activeSource.labelFa} به پایان رسید. لطفاً منبع داده یا اتصال شبکه را بررسی کنید."
                )
                return@launch
            }

            val (ltfRes, htfRes) = fetchedPair

            if (ltfRes.isMissingApiKey) {
                _missingTwelveDataKey.value = true
            }

            if (ltfRes.candles.size < 80) {
                val detail = ltfRes.errorMessage?.takeIf { it.isNotBlank() }
                    ?: "داده کندلی کافی برای $symbol ($timeframe) از ${activeSource.labelFa} دریافت نشد (${ltfRes.candles.size} کندل)."
                _backtestLabState.value = BacktestLabState.Error(detail)
                return@launch
            }

            val p = _params.value
            val spec = QuantScannerEngine.instrumentSpecFor(symbol, p.goldContractSpecOverride)
            val report = withContext(Dispatchers.Default) {
                QuantScannerEngine.runDetailedBacktest(
                    symbol = symbol,
                    timeframe = timeframe,
                    ltfCandles = ltfRes.candles,
                    htfCandles = htfRes.candles,
                    dataSource = ltfRes.source,
                    baseParams = p,
                    minScoreThreshold = minScoreThreshold,
                    atrMultiplier = atrMultiplier,
                    targetRr = targetRr,
                    directionFilter = directionFilter,
                    initialEquity = p.accountBalance,
                    riskPerTradePercent = p.riskPerTradePercent,
                    roundTripCostBps = spec.defaultCostBps,
                    costModel = costModel
                )
            }

            if (report == null) {
                _backtestLabState.value = BacktestLabState.Error("امکان اجرای بک‌تست روی تعداد کندل‌های فعلی وجود ندارد.")
            } else {
                _backtestLabState.value = BacktestLabState.Success(report)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            android.util.Log.e("QuantBacktest", "Interactive backtest error", t)
            _backtestLabState.value = BacktestLabState.Error("خطا در اجرای بک‌تست: ${t.message ?: "نامشخص"}")
        }
    }
}

    fun selectAsset(asset: String) {
        if (_selectedAsset.value != asset) {
            _selectedAsset.value = asset
            val marketItem = _nobitexMarkets.value.find { it.symbol == asset }
            if (marketItem != null) {
                if (asset == "USDT/IRT") {
                    _price.value = String.format(Locale.US, "%,.0f تومان", marketItem.priceToman)
                    _tomanPrice.value = _price.value
                } else {
                    _price.value = formatAssetPrice(marketItem.priceUsdt, isToman = false)
                    _tomanPrice.value = if (marketItem.priceToman > 0.0) {
                        String.format(Locale.US, "%,.0f تومان", marketItem.priceToman)
                    } else "--"
                }
                val sign = if (marketItem.dayChange >= 0) "+" else ""
                _change.value = "$sign${String.format(Locale.US, "%.2f", marketItem.dayChange)}%"
            } else {
                _price.value = "--"
                _tomanPrice.value = "--"
                _change.value = "--"
            }
            fetchRealTimeData()
            fetchNobitexData()
            fetchCandles(asset, _chartTimeframe.value)
        }
    }

    fun toggleLanguage() {
        _currentLanguage.value = if (_currentLanguage.value == "FA") "EN" else "FA"
    }

    fun setThemePreset(preset: AppThemePreset) {
        _themePreset.value = preset
        ThemeState.current = paletteFor(preset)
    }

    fun cycleThemePreset() {
        val presets = AppThemePreset.entries
        val nextIndex = (presets.indexOf(_themePreset.value) + 1) % presets.size
        setThemePreset(presets[nextIndex])
    }

    fun addWatchlistSymbol(rawSymbol: String): Boolean {
        val upper = rawSymbol.trim().uppercase()
        val normalized = when {
            ohlcvRepo.isGoldSymbol(upper) -> "XAU/USD"
            upper.contains("IRT") || upper == "USDT" -> "USDT/IRT"
            else -> upper.replace("USDT", "", ignoreCase = true)
                .replace("/IRT", "", ignoreCase = true)
                .replace("/", "")
                .trim()
        }
        if (normalized.isEmpty()) return false

        val currentList = _watchlistSymbols.value
        if (!currentList.contains(normalized)) {
            _watchlistSymbols.value = currentList + normalized
            fetchSingleGlobalMarketIntoWatchlist(normalized)
            fetchRealTimeData()
            return true
        }
        return false
    }

    fun removeWatchlistSymbol(symbol: String) {
        val currentList = _watchlistSymbols.value
        if (currentList.size <= 2) return
        _watchlistSymbols.value = currentList.filter { it != symbol }
        _nobitexMarkets.value = _nobitexMarkets.value.filter { it.symbol != symbol }
        if (_selectedAsset.value == symbol) {
            val fallback = _watchlistSymbols.value.firstOrNull() ?: "BTC"
            selectAsset(fallback)
        }
    }

    private fun catalogMetadata(sym: String): Pair<String, String> {
        val entry = SUPPORTED_CRYPTO_CATALOG.find { it.symbol.equals(sym, ignoreCase = true) }
        return if (entry != null) entry.nameFa to entry.nameEn else sym to sym
    }

    private fun fetchSingleGlobalMarketIntoWatchlist(symbol: String) {
        if (symbol == "USDT/IRT") return
        viewModelScope.launch(Dispatchers.IO) {
            val usdtToman = currentUsdtTomanRate()
            val (faName, enName) = catalogMetadata(symbol)
            val activeSource = _selectedExchangeSource.value
            val ticker = ohlcvRepo.fetchSpotTickerForSource(symbol, activeSource)
            if (ticker != null && ticker.lastUsdt > 0.0) {
                val toman = if (usdtToman > 0.0) ticker.lastUsdt * usdtToman else 0.0
                val item = NobitexMarketItem(
                    symbol = symbol,
                    nameFa = faName,
                    nameEn = enName,
                    priceUsdt = ticker.lastUsdt,
                    priceToman = toman,
                    dayChange = ticker.change24hPct,
                    dayHighToman = if (usdtToman > 0.0) ticker.high24h * usdtToman else 0.0,
                    dayLowToman = if (usdtToman > 0.0) ticker.low24h * usdtToman else 0.0,
                    volume24h = ticker.volume24h
                )
                val existing = _nobitexMarkets.value.filter { it.symbol != symbol }
                _nobitexMarkets.value = existing + item
                runSmartScanner()
            } else if (ticker?.errorMessage != null) {
                _symbolFeedErrors.value = _symbolFeedErrors.value + (symbol to ticker.errorMessage)
            }
        }
    }

    fun setChartType(type: String) {
        _chartType.value = type
    }

    fun setChartEngineMode(mode: String) {
        _chartEngineMode.value = mode
    }

    fun setChartTimeframe(tf: String) {
        _chartTimeframe.value = tf
        fetchCandles(_selectedAsset.value, tf)
    }

    fun toggleEma() {
        _showEma.value = !_showEma.value
    }

    fun toggleOrderBlocks() {
        _showOrderBlocks.value = !_showOrderBlocks.value
    }

    fun toggleVolume() {
        _showVolume.value = !_showVolume.value
    }

    fun toggleChecklistCondition(id: String) {
        _checklist.value = _checklist.value.map { item ->
            if (item.id == id) item.copy(isPassed = !item.isPassed) else item
        }
        updateAdvisorSetupFromChecklist()
    }

    private fun updateAdvisorSetupFromChecklist() {
        val tf = _chartTimeframe.value
        val closedLtf = QuantScannerEngine.dropUnclosedTrailingCandle(_candles.value, tf)
        val htfTf = QuantScannerEngine.htfFor(tf)
        val closedHtf = QuantScannerEngine.dropUnclosedTrailingCandle(_htfCandles.value, htfTf)
        val currentParams = _params.value
        val isToman = _selectedAsset.value == "USDT/IRT" || _price.value.contains("تومان")

        if (closedLtf.size >= 40) {
            val closes = closedLtf.map { it.close }
            val ema20 = QuantScannerEngine.emaSeriesStrict(closes, 20)
            val ema50 = QuantScannerEngine.emaSeriesStrict(closes, 50)
            val ema200 = QuantScannerEngine.emaSeriesStrict(closes, 200)
            val rsi = QuantScannerEngine.wilderRsiSeries(closes, 14)
            val atr = QuantScannerEngine.wilderAtrSeries(closedLtf, 14)
            val adx = QuantScannerEngine.wilderAdxSeries(closedLtf, 14)
            val volRatio = QuantScannerEngine.volumeRatioSeries(closedLtf, 20)
            val swings = QuantScannerEngine.findConfirmedSwings(closedLtf, 3, 3)

            // Strict HTF check: never fall back closedHtf to closedLtf!
            val htfCtx = QuantScannerEngine.evaluateHtfContext(closedHtf, htfTf)
            val isGoldAsset = ohlcvRepo.isGoldSymbol(_selectedAsset.value)
            val volQuality = QuantScannerEngine.classifyVolumeDataQuality(
                closedLtf,
                isSpotFx = isGoldAsset && !_goldDiagnostics.value.isProxy
            ).second

            val eval = QuantScannerEngine.evaluateBarConfluence(
                candles = closedLtf,
                index = closedLtf.lastIndex,
                htfContext = htfCtx,
                ema20 = ema20,
                ema50 = ema50,
                ema200 = ema200,
                rsi = rsi,
                atr = atr,
                adx = adx,
                volRatio = volRatio,
                allSwings = swings,
                params = currentParams,
                volumeQuality = volQuality
            )

            val grade = when {
                eval.direction == "NO_TRADE" -> "NO_TRADE"
                eval.score >= 76 -> "A+ GRADE"
                eval.score >= 56 -> "B GRADE"
                else -> "FILTERED"
            }
            val recommendation = when {
                eval.direction == "NO_TRADE" ->
                    "بدون موقعیت معاملاتی (${eval.signalStatus.labelEn}) — ${eval.regime.labelFa} (${htfCtx.timeframe.uppercase()} Bias: ${htfCtx.bias})"
                eval.score >= 76 ->
                    "ستاپ کوانتومی ${eval.playbook.name} (${eval.direction}) • ${eval.suggestedOrderType} با ATR=${String.format(Locale.US, "%.2f%%", eval.atrPct)}"
                eval.score >= 56 ->
                    "ستاپ مشروط ${eval.playbook.name} (${eval.direction}) • مدیریت حجم محافظه‌کارانه توصیه می‌شود"
                else ->
                    "فیلتر شد — ریسک به ریوارد یا همگرایی تاییدی کافی نیست"
            }

            _advisorSetup.value = AdvisorSetup(
                type = eval.direction,
                entryPrice = formatAssetPrice(eval.suggestedEntryPrice, isToman),
                stopLoss = formatAssetPrice(eval.stopLossPrice, isToman),
                tp1 = formatAssetPrice(eval.tp1Price, isToman),
                tp2 = formatAssetPrice(eval.tp2Price, isToman),
                tp3 = formatAssetPrice(eval.tp3Price, isToman),
                invalidationPrice = formatAssetPrice(eval.invalidationPrice, isToman),
                riskReward = "1:${String.format(Locale.US, "%.1f", eval.riskRewardRatio)}",
                confluenceScore = eval.score,
                grade = grade,
                recommendation = recommendation,
                entryPriceValue = eval.suggestedEntryPrice,
                stopLossValue = eval.stopLossPrice,
                tp1Value = eval.tp1Price,
                tp2Value = eval.tp2Price,
                tp3Value = eval.tp3Price,
                invalidationValue = eval.invalidationPrice,
                playbook = eval.playbook.name,
                suggestedOrderType = eval.suggestedOrderType,
                htfBias = "${htfCtx.timeframe.uppercase()} ${htfCtx.bias}",
                signalStatus = eval.signalStatus,
                indicatorValidity = eval.indicatorValidity,
                regime = eval.regime.labelFa,
                marketStructureEvents = eval.structureEvents,
                smcZones = eval.smcZones,
                isProxyGold = isGoldAsset && _goldDiagnostics.value.isProxy
            )
            return
        }

        // No synthetic prices if OHLCV candles haven't arrived yet
        _advisorSetup.value = null
    }

    fun setAccountRisk(risk: Float) {
        _params.value = _params.value.copy(riskPerTradePercent = risk)
    }

    fun setAccountBalance(balance: Double) {
        _params.value = _params.value.copy(accountBalance = balance)
    }

    fun setAtrMultiplier(multiplier: Float) {
        _params.value = _params.value.copy(atrMultiplier = multiplier)
        updateAdvisorSetupFromChecklist()
    }

    fun setPreferredTimeframe(tf: String) {
        _params.value = _params.value.copy(preferredTimeframe = tf)
        updateAdvisorSetupFromChecklist()
    }

    fun toggleRule(ruleId: String) {
        val current = _params.value
        _params.value = when (ruleId) {
            "ema" -> current.copy(enableEmaCross = !current.enableEmaCross)
            "ob" -> current.copy(enableOrderBlock = !current.enableOrderBlock)
            "rsi" -> current.copy(enableRsiDiv = !current.enableRsiDiv)
            "choch" -> current.copy(enableChoch = !current.enableChoch)
            "vol" -> current.copy(enableVolumeFilter = !current.enableVolumeFilter)
            else -> current
        }
        updateAdvisorSetupFromChecklist()
    }

    fun executeTrade(
        symbol: String,
        direction: String = "LONG",
        entryPrice: String,
        riskPercent: Float = _params.value.riskPerTradePercent,
        balance: Double = _params.value.accountBalance,
        customSl: String? = null,
        customTp: String? = null,
        customRiskReward: String? = null,
        lotSize: Double = -1.0,
        platform: String = "Simulation Paper"
    ): TradeRecord {
        val nowMs = System.currentTimeMillis()
        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        val isToman = symbol.contains("IRT") || entryPrice.contains("تومان")
        val cleanPrice = parseNumericPrice(entryPrice) ?: 0.0
        val spec = QuantScannerEngine.instrumentSpecFor(symbol, _params.value.goldContractSpecOverride)
        val isGold = spec.category == QuantScannerEngine.AssetCategory.FOREX_GOLD
        val effectiveRiskPct = if (isGold) min(riskPercent, spec.beginnerMaxRiskPct) else riskPercent
        val riskAmount = balance * (effectiveRiskPct / 100.0)
        val parsedCustomSl = parseNumericPrice(customSl)
        val parsedCustomTp = parseNumericPrice(customTp)

        val stopPrice = parsedCustomSl ?: run {
            val closed = QuantScannerEngine.dropUnclosedTrailingCandle(_candles.value, _chartTimeframe.value)
            val atrVal = if (closed.size >= 16) {
                QuantScannerEngine.wilderAtrSeries(closed, 14).lastOrNull() ?: (cleanPrice * 0.015)
            } else {
                cleanPrice * 0.015
            }
            val dist = atrVal * _params.value.atrMultiplier
            if (direction.equals("SHORT", ignoreCase = true)) cleanPrice + dist
            else (cleanPrice - dist).coerceAtLeast(cleanPrice * 0.01)
        }

        val riskPerUnit = abs(cleanPrice - stopPrice)
        val targetPriceVal = parsedCustomTp ?: if (direction.equals("SHORT", ignoreCase = true)) {
            cleanPrice - riskPerUnit * 2.0
        } else {
            cleanPrice + riskPerUnit * 2.0
        }

        val resolvedLot = if (lotSize > 0.0) {
            lotSize
        } else {
            QuantScannerEngine.calculateMtLotSize(riskAmount, cleanPrice, stopPrice, spec).clampedLots
        }

        val positionUnits = when {
            isToman && riskPerUnit > 0.0 -> {
                val riskToman = riskAmount * cleanPrice
                riskToman / riskPerUnit
            }
            riskPerUnit > 0.0 -> riskAmount / riskPerUnit
            else -> resolvedLot * spec.contractSize
        }

        val formattedPositionSize = when {
            isToman -> {
                val notionalToman = positionUnits * cleanPrice
                "${String.format(Locale.US, "%,.1f", positionUnits)} USDT (${String.format(Locale.US, "%,.0f تومان", notionalToman)})"
            }
            isGold -> {
                String.format(Locale.US, "%.2f Lot (%.1f oz) • %s", resolvedLot, resolvedLot * spec.contractSize, platform)
            }
            else -> {
                String.format(Locale.US, "%.2f Lot (%s)", resolvedLot, platform)
            }
        }

        val newRecord = TradeRecord(
            id = "SIM-${(nowMs % 100000)}",
            symbol = if (symbol.contains("/")) symbol else "$symbol/USD",
            direction = direction,
            entryPrice = entryPrice,
            targetPrice = customTp ?: formatAssetPrice(targetPriceVal, isToman),
            stopLoss = customSl ?: formatAssetPrice(stopPrice, isToman),
            riskAmount = riskAmount,
            positionSize = formattedPositionSize,
            pnl = 0.0,
            status = TradeStatus.OPEN,
            timestamp = "Today, ${timeFormat.format(Date(nowMs))}",
            riskReward = customRiskReward ?: "1:2.0",
            entryPriceValue = cleanPrice,
            targetPriceValue = targetPriceVal,
            stopLossValue = stopPrice,
            exitPriceValue = null,
            positionUnits = positionUnits,
            lotSize = resolvedLot,
            isTomanMarket = isToman,
            platform = platform,
            timestampMs = nowMs
        )

        _trades.value = listOf(newRecord) + _trades.value
        journalRepo?.let { repo ->
            viewModelScope.launch(Dispatchers.IO) {
                repo.upsert(newRecord)
            }
        }
        return newRecord
    }

    fun closeTrade(id: String, asWin: Boolean, actualExitPrice: Double? = null) {
        val currentList = _trades.value
        var updatedTrade: TradeRecord? = null
        _trades.value = currentList.map { trade ->
            if (trade.id == id && trade.status == TradeStatus.OPEN) {
                val exitVal = actualExitPrice ?: if (asWin) trade.targetPriceValue else trade.stopLossValue
                val computedPnl = computeTradePnlUsd(trade, exitVal, asWin)
                val finalStatus = when {
                    computedPnl > 0.01 -> TradeStatus.WIN
                    computedPnl < -0.01 -> TradeStatus.LOSS
                    else -> TradeStatus.BREAKEVEN
                }
                trade.copy(
                    status = finalStatus,
                    pnl = computedPnl,
                    exitPriceValue = if (exitVal > 0.0) exitVal else null
                ).also { updatedTrade = it }
            } else {
                trade
            }
        }
        updatedTrade?.let { updated ->
            journalRepo?.let { repo ->
                viewModelScope.launch(Dispatchers.IO) {
                    repo.upsert(updated)
                }
            }
        }
    }

    private fun computeTradePnlUsd(trade: TradeRecord, exitPrice: Double, fallbackWin: Boolean): Double {
        if (trade.entryPriceValue > 0.0 && trade.stopLossValue > 0.0 && exitPrice > 0.0) {
            val stopDist = abs(trade.entryPriceValue - trade.stopLossValue)
            if (stopDist > 0.0) {
                val isShort = trade.direction.equals("SHORT", ignoreCase = true)
                val priceDelta = if (isShort) (trade.entryPriceValue - exitPrice) else (exitPrice - trade.entryPriceValue)
                val rMultiple = priceDelta / stopDist
                return trade.riskAmount * rMultiple
            }
        }
        val rrNum = trade.riskReward.substringAfter(":").toDoubleOrNull() ?: 2.0
        return if (fallbackWin) trade.riskAmount * rrNum else -trade.riskAmount
    }

    private fun evaluateOpenTradesAgainstLivePrices(
        usdtPrices: Map<String, Double>,
        usdtToman: Double
    ) {
        val openList = _trades.value.filter { it.status == TradeStatus.OPEN }
        if (openList.isEmpty()) return

        for (trade in openList) {
            if (trade.entryPriceValue <= 0.0 || trade.stopLossValue <= 0.0 || trade.targetPriceValue <= 0.0) continue
            val cleanBase = trade.symbol.substringBefore("/").uppercase()
            val livePrice = if (trade.isTomanMarket || cleanBase == "USDT") {
                usdtToman
            } else {
                usdtPrices[trade.symbol]
                    ?: usdtPrices[trade.symbol.uppercase()]
                    ?: usdtPrices[cleanBase]
                    ?: 0.0
            }
            if (livePrice <= 0.0) continue

            val isShort = trade.direction.equals("SHORT", ignoreCase = true)
            val hitStop = if (isShort) livePrice >= trade.stopLossValue else livePrice <= trade.stopLossValue
            val hitTarget = if (isShort) livePrice <= trade.targetPriceValue else livePrice >= trade.targetPriceValue

            if (hitStop) {
                closeTrade(trade.id, asWin = false, actualExitPrice = trade.stopLossValue)
            } else if (hitTarget) {
                closeTrade(trade.id, asWin = true, actualExitPrice = trade.targetPriceValue)
            }
        }
    }

    fun clearHistory() {
        _trades.value = emptyList()
        journalRepo?.let { repo ->
            viewModelScope.launch(Dispatchers.IO) {
                repo.clearAll()
            }
        }
    }

    /**
     * Unified OHLCV candlestick loader strictly honoring selectedExchangeSource.
     * Never falls back to synthetic/mock candles or silently crosses exchanges when pinned.
     */
    fun fetchCandles(asset: String, interval: String = "4h") {
        candlesJob?.cancel()
        candlesJob = viewModelScope.launch(Dispatchers.IO) {
            _isLoadingCandles.value = true
            val htfTf = QuantScannerEngine.htfFor(interval)
            val usdtRef = currentUsdtTomanRate()
            val activeSource = _selectedExchangeSource.value

            try {
                val (ltfRes, htfRes) = coroutineScope {
                    val ltfJob = async {
                        ohlcvRepo.fetchOhlcvCandles(asset, interval, 500, usdtRef, activeSource)
                    }
                    val htfJob = async {
                        ohlcvRepo.fetchOhlcvCandles(asset, htfTf, 260, usdtRef, activeSource)
                    }
                    ltfJob.await() to htfJob.await()
                }

                _missingTwelveDataKey.value =
                    (activeSource == ExchangeSource.TWELVE_DATA && ltfRes.isMissingApiKey)

                _candles.value = ltfRes.candles
                _htfCandles.value = htfRes.candles

                if (ohlcvRepo.isGoldSymbol(asset)) {
                    val (compatFa, _) = CandleValidator.checkLtfHtfCompatibility(ltfRes.metadata, htfRes.metadata)
                    _goldDiagnostics.value = ohlcvRepo.buildDiagnosticsFromFetchResult(
                        requestedSymbol = asset,
                        res = ltfRes,
                        ltfHtfMismatch = compatFa
                    )
                }

                if (!ltfRes.isOffline && ltfRes.candles.isNotEmpty()) {
                    _symbolFeedErrors.value = _symbolFeedErrors.value - asset
                    val timeLabel = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ltfRes.fetchedAtMs))
                    _dataFreshness.value = DataFreshnessState(
                        status = FreshnessStatus.LIVE,
                        lastUpdatedMs = ltfRes.fetchedAtMs,
                        lastUpdatedLabel = timeLabel,
                        source = ltfRes.source
                    )
                } else if (ltfRes.candles.isEmpty()) {
                    val err = ltfRes.errorMessage ?: "داده کندلی از ${activeSource.labelFa} در دسترس نیست."
                    _symbolFeedErrors.value = _symbolFeedErrors.value + (asset to err)
                    _dataFreshness.value = _dataFreshness.value.copy(
                        status = if (_dataFreshness.value.lastUpdatedMs > 0L) FreshnessStatus.STALE else FreshnessStatus.OFFLINE,
                        source = activeSource.labelFa,
                        errorDetail = err
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                android.util.Log.w("MarketData", "Candle load error: ${e.message}")
                _candles.value = emptyList()
            } finally {
                _isLoadingCandles.value = false
                updateAdvisorSetupFromChecklist()
            }
        }
    }

    fun updateLiveTickingCandle(latestPrice: Double) {
        val current = _candles.value
        if (current.isEmpty() || latestPrice <= 0.0) return

        val interval = _chartTimeframe.value
        val stepMs = QuantScannerEngine.timeframeStepMs(interval)
        val last = current.last()
        val ratio = latestPrice / last.close.coerceAtLeast(1e-9)
        if (ratio > 5.0 || ratio < 0.2) return

        val now = System.currentTimeMillis()
        if (now >= last.timestamp + stepMs) {
            val newCandleTimestamp = (now / stepMs) * stepMs
            val newCandle = Candle(
                timestamp = newCandleTimestamp,
                open = latestPrice,
                high = latestPrice,
                low = latestPrice,
                close = latestPrice,
                volume = 0.0
            )
            _candles.value = current + newCandle
        } else {
            val updatedLast = last.copy(
                close = latestPrice,
                high = max(last.high, latestPrice),
                low = min(last.low, latestPrice)
            )
            _candles.value = current.dropLast(1) + updatedLast
        }
    }

    suspend fun executeViaMetaApiOrder(
        symbol: String,
        direction: String,
        volumeLots: Double,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double,
        isLimitOrder: Boolean,
        comment: String
    ): Result<MetaApiTradeResult> {
        val cfg = _metaTraderBridgeConfig.value
        val mtSymbol = formatMtBrokerSymbol(symbol, cfg.brokerSuffix)
        val useAwsBridge = cfg.hasSelfHostedBridge &&
            (cfg.executionMode != MetaTraderExecutionMode.METAAPI || !cfg.hasMetaApiCredentials)
        return if (useAwsBridge) {
            metaApiClient.placeSelfHostedOrder(
                config = cfg,
                brokerSymbol = mtSymbol,
                direction = direction,
                volumeLots = volumeLots,
                entryPrice = entryPrice,
                stopLoss = stopLoss,
                takeProfit = takeProfit,
                isLimitOrder = isLimitOrder,
                timeframe = _chartTimeframe.value,
                comment = comment
            )
        } else {
            metaApiClient.placeTradeOrder(
                config = cfg,
                brokerSymbol = mtSymbol,
                direction = direction,
                volumeLots = volumeLots,
                entryPrice = entryPrice,
                stopLoss = stopLoss,
                takeProfit = takeProfit,
                isLimitOrder = isLimitOrder,
                comment = comment
            )
        }
    }

    /**
     * Immediate 1-tap execution path optimized for 1m/3m/5m scalping:
     * Uses MetaApi Cloud REST when configured, falls back to saved EA Webhook,
     * or copies formatted MT5 parameters & launches MetaTrader directly.
     */
    fun quickExecuteOpportunity(opp: ScannerOpportunity, context: Context) {
        if (opp.direction == "NO_TRADE") {
            _quickExecutionStatus.value = QuickExecutionStatus.Error(
                "این تحلیل در وضعیت خنثی (NO_TRADE) است و نقطه ورود فعالی ندارد."
            )
            return
        }
        val nowMs = System.currentTimeMillis()
        val prevExec = lastQuickExecTimes[opp.id] ?: 0L
        if (nowMs - prevExec < 1_500L || _quickExecutionStatus.value is QuickExecutionStatus.Sending) {
            return
        }
        lastQuickExecTimes[opp.id] = nowMs

        val entryVal = if (opp.entryPriceValue > 0.0) opp.entryPriceValue else parseNumericPrice(opp.entryPrice) ?: 0.0
        val slVal = if (opp.stopLossValue > 0.0) opp.stopLossValue else parseNumericPrice(opp.stopLoss) ?: 0.0
        val tp1Val = if (opp.tp1Value > 0.0) opp.tp1Value else parseNumericPrice(opp.tp1) ?: 0.0
        if (entryVal <= 0.0 || slVal <= 0.0 || tp1Val <= 0.0) {
            _quickExecutionStatus.value = QuickExecutionStatus.Error(
                "مقادیر قیمت ورود یا حد ضرر/سود برای اجرای سریع معتبر نیستند."
            )
            return
        }

        val cfg = _metaTraderBridgeConfig.value
        val lotSize = computeRecommendedLot(opp.symbol, entryVal, slVal)
        val mtSymbol = formatMtBrokerSymbol(opp.symbol, cfg.brokerSuffix)
        val isIrt = opp.symbol.contains("IRT", ignoreCase = true)
        val isLimit = !cfg.useMarketOrderForQuickEntry && opp.suggestedOrderType.contains("LIMIT", ignoreCase = true)
        val orderType = when {
            isLimit && opp.direction == "SHORT" -> "SELL_LIMIT"
            isLimit -> "BUY_LIMIT"
            opp.direction == "SHORT" -> "SELL"
            else -> "BUY"
        }

        fun fmtOut(v: Double): String = when {
            isIrt -> String.format(Locale.US, "%,.0f تومان", v)
            v < 1.0 -> String.format(Locale.US, "$%.4f", v)
            else -> String.format(Locale.US, "$%,.2f", v)
        }

        val effectiveMode = when {
            isIrt -> MetaTraderExecutionMode.LAUNCH_ONLY
            cfg.executionMode == MetaTraderExecutionMode.METAAPI -> MetaTraderExecutionMode.METAAPI
            cfg.executionMode == MetaTraderExecutionMode.WEBHOOK -> MetaTraderExecutionMode.WEBHOOK
            cfg.executionMode == MetaTraderExecutionMode.LAUNCH_ONLY -> MetaTraderExecutionMode.LAUNCH_ONLY
            cfg.hasSelfHostedBridge -> MetaTraderExecutionMode.WEBHOOK
            cfg.hasMetaApiCredentials -> MetaTraderExecutionMode.METAAPI
            cfg.hasWebhookUrl -> MetaTraderExecutionMode.WEBHOOK
            else -> MetaTraderExecutionMode.LAUNCH_ONLY
        }

        quickExecJob?.cancel()
        quickExecJob = viewModelScope.launch {
            when (effectiveMode) {
                MetaTraderExecutionMode.METAAPI -> {
                    if (!cfg.hasMetaApiCredentials) {
                        _quickExecutionStatus.value = QuickExecutionStatus.Error(
                            message = "ابتدا آدرس سرور شخصی AWS MT5 یا توکن MetaApi را در تنظیمات (بیشتر > پل متاتریدر) وارد کنید.",
                            needsBridgeSetup = true
                        )
                        return@launch
                    }
                    _quickExecutionStatus.value = QuickExecutionStatus.Sending(
                        symbol = mtSymbol,
                        direction = opp.direction,
                        channelLabel = "MetaApi Cloud (${opp.timeframe})"
                    )
                    val res = metaApiClient.placeTradeOrder(
                        config = cfg,
                        brokerSymbol = mtSymbol,
                        direction = opp.direction,
                        volumeLots = lotSize,
                        entryPrice = entryVal,
                        stopLoss = slVal,
                        takeProfit = tp1Val,
                        isLimitOrder = isLimit,
                        comment = "QS ${opp.timeframe} ${opp.symbol}"
                    )
                    res.fold(
                        onSuccess = { tradeRes ->
                            val ticketTag = tradeRes.orderId ?: "OK"
                            executeTrade(
                                symbol = opp.symbol,
                                direction = opp.direction,
                                entryPrice = fmtOut(entryVal),
                                customSl = fmtOut(slVal),
                                customTp = fmtOut(tp1Val),
                                customRiskReward = opp.riskReward,
                                lotSize = lotSize,
                                platform = "MetaApi #$ticketTag ($orderType)"
                            )
                            _quickExecutionStatus.value = QuickExecutionStatus.Success(
                                method = "MetaApi",
                                message = "سفارش فوری $mtSymbol ($orderType • ${String.format(Locale.US, "%.2f", lotSize)} Lot) مستقیم در متاتریدر ثبت شد (#$ticketTag).",
                                brokerOrderId = tradeRes.orderId
                            )
                        },
                        onFailure = { err ->
                            _quickExecutionStatus.value = QuickExecutionStatus.Error(
                                message = err.message ?: "خطا در ارسال سفارش MetaApi",
                                needsBridgeSetup = true
                            )
                        }
                    )
                }

                MetaTraderExecutionMode.WEBHOOK -> {
                    if (!cfg.hasWebhookUrl) {
                        _quickExecutionStatus.value = QuickExecutionStatus.Error(
                            message = "ابتدا آدرس سرور شخصی AWS MT5 یا وب‌هوک را در تنظیمات (بیشتر > پل متاتریدر) وارد کنید.",
                            needsBridgeSetup = true
                        )
                        return@launch
                    }
                    _quickExecutionStatus.value = QuickExecutionStatus.Sending(
                        symbol = mtSymbol,
                        direction = opp.direction,
                        channelLabel = "AWS MT5 (${opp.timeframe})"
                    )
                    val lotStr = String.format(Locale.US, "%.2f", lotSize)
                    val res = metaApiClient.placeSelfHostedOrder(
                        config = cfg,
                        brokerSymbol = mtSymbol,
                        direction = opp.direction,
                        volumeLots = lotSize,
                        entryPrice = entryVal,
                        stopLoss = slVal,
                        takeProfit = tp1Val,
                        isLimitOrder = isLimit,
                        timeframe = opp.timeframe,
                        comment = "QS ${opp.timeframe} ${opp.symbol}"
                    )
                    res.fold(
                        onSuccess = { tradeRes ->
                            val ticketTag = tradeRes.orderId ?: "OK"
                            executeTrade(
                                symbol = opp.symbol,
                                direction = opp.direction,
                                entryPrice = fmtOut(entryVal),
                                customSl = fmtOut(slVal),
                                customTp = fmtOut(tp1Val),
                                customRiskReward = opp.riskReward,
                                lotSize = lotSize,
                                platform = "AWS MT5 #$ticketTag ($orderType)"
                            )
                            _quickExecutionStatus.value = QuickExecutionStatus.Success(
                                method = "AWS MT5",
                                message = "سفارش فوری $mtSymbol ($orderType • $lotStr Lot) مستقیم در متاتریدر AWS ثبت شد (#$ticketTag).",
                                brokerOrderId = tradeRes.orderId
                            )
                        },
                        onFailure = { err ->
                            _quickExecutionStatus.value = QuickExecutionStatus.Error(
                                message = err.message ?: "خطا در ارسال سفارش به سرور AWS MT5",
                                needsBridgeSetup = true
                            )
                        }
                    )
                }

                MetaTraderExecutionMode.LAUNCH_ONLY, MetaTraderExecutionMode.AUTO -> {
                    val req = OrderExecutionRequest(
                        symbol = opp.symbol,
                        direction = opp.direction,
                        entryPrice = fmtOut(entryVal),
                        stopLoss = fmtOut(slVal),
                        tp1 = fmtOut(tp1Val),
                        tp2 = opp.tp2,
                        tp3 = opp.tp3,
                        riskReward = opp.riskReward,
                        grade = opp.grade,
                        defaultLot = lotSize,
                        source = "ورود سریع ${opp.timeframe}",
                        entryPriceValue = entryVal,
                        stopLossValue = slVal,
                        tp1Value = tp1Val,
                        tp2Value = opp.tp2Value,
                        tp3Value = opp.tp3Value,
                        playbook = opp.playbook,
                        suggestedOrderType = orderType
                    )
                    val opened = launchMetaTraderOrder(
                        context = context,
                        request = req,
                        lotSize = lotSize,
                        preferMt5 = cfg.preferMt5,
                        symbolSuffix = cfg.brokerSuffix,
                        onlyIfInstalled = true
                    )
                    executeTrade(
                        symbol = opp.symbol,
                        direction = opp.direction,
                        entryPrice = fmtOut(entryVal),
                        customSl = fmtOut(slVal),
                        customTp = fmtOut(tp1Val),
                        customRiskReward = opp.riskReward,
                        lotSize = lotSize,
                        platform = if (isIrt) "Simulation (IRT)" else "MT${if (cfg.preferMt5) "5" else "4"} Quick Launch"
                    )
                    val lotStr = String.format(Locale.US, "%.2f", lotSize)
                    _quickExecutionStatus.value = QuickExecutionStatus.Success(
                        method = "MT${if (cfg.preferMt5) "5" else "4"}",
                        message = if (opened) {
                            "اطلاعات $mtSymbol ($lotStr Lot • SL/TP) کپی و متاتریدر باز شد. برای ثبت خودکار، MetaApi رایگان را در تنظیمات وصل کنید."
                        } else {
                            "اطلاعات $mtSymbol ($lotStr Lot • SL/TP) در حافظه کپی شد و در ژورنال ثبت گردید (MT5 نصب نیست)."
                        }
                    )
                }
            }
        }
    }

    suspend fun dispatchMql5Webhook(webhookUrl: String, jsonPayload: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val trimmed = webhookUrl.trim()
                if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                    return@withContext Result.failure(IllegalArgumentException("آدرس سرور AWS / وب‌هوک باید با https:// یا http:// شروع شود."))
                }
                val targetUrl = if (trimmed.endsWith("/order", ignoreCase = true) || trimmed.contains("/webhook", ignoreCase = true)) {
                    trimmed
                } else {
                    "${MetaApiBridgeClient.normalizeBridgeBaseUrl(trimmed)}/order"
                }
                val body = jsonPayload.toRequestBody("application/json; charset=utf-8".toMediaType())
                val reqBuilder = Request.Builder().url(targetUrl).post(body)
                val secret = _metaTraderBridgeConfig.value.bridgeSecret.trim()
                if (secret.isNotBlank()) {
                    reqBuilder.header("X-Bridge-Key", secret)
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        Result.success("HTTP ${resp.code}")
                    } else {
                        Result.failure(RuntimeException("خطای سرور وب‌هوک / AWS: HTTP ${resp.code}"))
                    }
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /**
     * Fetches real-time prices strictly according to `_selectedExchangeSource`.
     * In explicit exchange mode, unavailable symbols produce explicit per-symbol error warnings
     * without silently falling back to another exchange.
     */
    fun fetchRealTimeData() {
        realtimeJob?.cancel()
        realtimeJob = viewModelScope.launch(Dispatchers.IO) {
            _isLoadingPrice.value = true
            val asset = _selectedAsset.value
            val nowMs = System.currentTimeMillis()
            val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            val activeSource = _selectedExchangeSource.value
            val watchlist = _watchlistSymbols.value

            try {
                if (activeSource != ExchangeSource.AUTO) {
                    fetchStrictExchangeMarkets(asset, activeSource, watchlist, nowMs, timeFormat)
                    return@launch
                }

                // AUTO CASCADE MODE: Nobitex (+ TwelveData for XAU/USD + Global spot fill for non-Nobitex coins) -> Wallex -> Global
                val errors = mutableMapOf<String, String>()
                val (statsResp, connState) = nobitexRepo.getMarketStats()
                _nobitexConnectionState.value = connState
                _serverPriority.value = connState.statusMessageFa

                if (statsResp != null && !statsResp.stats.isNullOrEmpty()) {
                    val stats = statsResp.stats
                    val (usdtKeyUsed, usdtStats) = when {
                        stats.containsKey("usdt-irt") -> "usdt-irt" to stats["usdt-irt"]
                        else -> "usdt-rls" to stats["usdt-rls"]
                    }
                    val usdtToman = ohlcvRepo.normalizeNobitexMarketPrice(
                        usdtStats?.latest?.toDoubleOrNull() ?: 0.0,
                        usdtKeyUsed
                    )
                    val usdtDayChange = usdtStats?.dayChange?.toDoubleOrNull() ?: 0.0
                    val usdtHigh = ohlcvRepo.normalizeNobitexMarketPrice(usdtStats?.dayHigh?.toDoubleOrNull() ?: 0.0, usdtKeyUsed)
                    val usdtLow = ohlcvRepo.normalizeNobitexMarketPrice(usdtStats?.dayLow?.toDoubleOrNull() ?: 0.0, usdtKeyUsed)
                    val usdtVol = usdtStats?.volumeSrc?.toDoubleOrNull() ?: 0.0

                    val updatedMarkets = mutableListOf<NobitexMarketItem>()
                    val usdtPricesMap = mutableMapOf<String, Double>()

                    if (usdtToman > 0.0) {
                        updatedMarkets.add(
                            NobitexMarketItem(
                                symbol = "USDT/IRT",
                                nameFa = "تتر (دلار)",
                                nameEn = "Tether",
                                priceUsdt = 1.0,
                                priceToman = usdtToman,
                                dayChange = usdtDayChange,
                                dayHighToman = usdtHigh.takeIf { it > 0.0 } ?: usdtToman,
                                dayLowToman = usdtLow.takeIf { it > 0.0 } ?: usdtToman,
                                volume24h = usdtVol
                            )
                        )
                    }

                    var goldFeedSourceLabel = if (ohlcvRepo.hasMetaApiMarketDataActive()) {
                        "AronMarkets MT5 (XAUUSD)"
                    } else {
                        "OKX / Binance Gold (XAUT/PAXG)"
                    }
                    for (sym in watchlist.filter { it != "USDT/IRT" }) {
                        val (faName, enName) = catalogMetadata(sym)
                        if (ohlcvRepo.isGoldSymbol(sym)) {
                            val td = ohlcvRepo.fetchGlobalSpotTicker("XAU/USD")
                            if (td != null && td.lastUsdt > 0.0) {
                                _missingTwelveDataKey.value = false
                                goldFeedSourceLabel = td.source
                                usdtPricesMap[sym] = td.lastUsdt
                                updatedMarkets.add(
                                    NobitexMarketItem(
                                        symbol = sym,
                                        nameFa = faName,
                                        nameEn = enName,
                                        priceUsdt = td.lastUsdt,
                                        priceToman = if (usdtToman > 0.0) td.lastUsdt * usdtToman else 0.0,
                                        dayChange = td.change24hPct,
                                        dayHighToman = if (usdtToman > 0.0) td.high24h * usdtToman else 0.0,
                                        dayLowToman = if (usdtToman > 0.0) td.low24h * usdtToman else 0.0,
                                        volume24h = td.volume24h
                                    )
                                )
                            } else {
                                errors[sym] = td?.errorMessage ?: "داده اونس جهانی طلا دریافت نشد."
                            }
                            continue
                        }

                        val key = sym.lowercase()
                        val (rlsKeyUsed, rlsObj) = when {
                            stats.containsKey("$key-irt") -> "$key-irt" to stats["$key-irt"]
                            else -> "$key-rls" to stats["$key-rls"]
                        }
                        val usdtObj = stats["$key-usdt"]

                        val rawRls = rlsObj?.latest?.toDoubleOrNull() ?: 0.0
                        val cryptoToman = ohlcvRepo.normalizeNobitexMarketPrice(rawRls, rlsKeyUsed)
                        var cryptoUsdt = usdtObj?.latest?.toDoubleOrNull() ?: 0.0

                        if (cryptoUsdt <= 0.0 && cryptoToman > 0.0 && usdtToman > 0.0) {
                            cryptoUsdt = cryptoToman / usdtToman
                        }
                        var finalToman = when {
                            cryptoToman > 0.0 -> cryptoToman
                            cryptoUsdt > 0.0 && usdtToman > 0.0 -> cryptoUsdt * usdtToman
                            else -> 0.0
                        }
                        var dayChange = usdtObj?.dayChange?.toDoubleOrNull() ?: rlsObj?.dayChange?.toDoubleOrNull() ?: 0.0
                        var highToman = ohlcvRepo.normalizeNobitexMarketPrice(rlsObj?.dayHigh?.toDoubleOrNull() ?: 0.0, rlsKeyUsed)
                        var lowToman = ohlcvRepo.normalizeNobitexMarketPrice(rlsObj?.dayLow?.toDoubleOrNull() ?: 0.0, rlsKeyUsed)
                        var vol = usdtObj?.volumeSrc?.toDoubleOrNull() ?: rlsObj?.volumeSrc?.toDoubleOrNull() ?: 0.0

                        if (cryptoUsdt <= 0.0) {
                            val global = ohlcvRepo.fetchGlobalSpotTicker(sym)
                            if (global != null && global.lastUsdt > 0.0) {
                                cryptoUsdt = global.lastUsdt
                                dayChange = global.change24hPct
                                vol = global.volume24h
                                finalToman = if (usdtToman > 0.0) cryptoUsdt * usdtToman else 0.0
                                highToman = if (usdtToman > 0.0) global.high24h * usdtToman else 0.0
                                lowToman = if (usdtToman > 0.0) global.low24h * usdtToman else 0.0
                            }
                        }

                        if (cryptoUsdt > 0.0) {
                            usdtPricesMap[sym] = cryptoUsdt
                            updatedMarkets.add(
                                NobitexMarketItem(
                                    symbol = sym,
                                    nameFa = faName,
                                    nameEn = enName,
                                    priceUsdt = cryptoUsdt,
                                    priceToman = finalToman,
                                    dayChange = dayChange,
                                    dayHighToman = highToman.takeIf { it > 0.0 } ?: finalToman,
                                    dayLowToman = lowToman.takeIf { it > 0.0 } ?: finalToman,
                                    volume24h = vol
                                )
                            )
                        } else {
                            errors[sym] = "قیمت زنده $sym در نوبیتکس و صرافی‌های جهانی در دسترس نیست."
                        }
                    }

                    _symbolFeedErrors.value = errors
                    if (updatedMarkets.isNotEmpty()) {
                        _nobitexMarkets.value = updatedMarkets
                        evaluateOpenTradesAgainstLivePrices(usdtPricesMap, usdtToman)

                        val freshStatus = if (connState.isLive) FreshnessStatus.LIVE else FreshnessStatus.STALE
                        val timeLabel = connState.lastUpdatedTime.ifBlank { timeFormat.format(Date(nowMs)) }
                        _dataFreshness.value = DataFreshnessState(
                            status = freshStatus,
                            lastUpdatedMs = nowMs,
                            lastUpdatedLabel = timeLabel,
                            source = if (connState.isLive) "خودکار (نوبیتکس + جهانی)" else "نوبیتکس (کش)"
                        )

                        if (asset == "USDT/IRT" && usdtToman > 0.0) {
                            val sign = if (usdtDayChange >= 0) "+" else ""
                            _price.value = formatAssetPrice(usdtToman, isToman = true)
                            _tomanPrice.value = _price.value
                            _change.value = "$sign${String.format(Locale.US, "%.2f", usdtDayChange)}%"
                            _dataSource.value = if (connState.isLive) "نوبیتکس زنده (Retrofit)" else "نوبیتکس (کش)"
                            _lastUpdated.value = timeLabel
                            _isLoadingPrice.value = false
                            updateLiveTickingCandle(usdtToman)
                            updateAdvisorSetupFromChecklist()
                            fetchNobitexData()
                            return@launch
                        } else {
                            val sel = updatedMarkets.find { it.symbol == asset }
                            if (sel != null) {
                                _price.value = formatAssetPrice(sel.priceUsdt, isToman = false)
                                _tomanPrice.value = if (sel.priceToman > 0.0) formatAssetPrice(sel.priceToman, isToman = true) else "--"
                                val sign = if (sel.dayChange >= 0) "+" else ""
                                _change.value = "$sign${String.format(Locale.US, "%.2f", sel.dayChange)}%"
                                _dataSource.value = if (ohlcvRepo.isGoldSymbol(asset)) goldFeedSourceLabel else if (connState.isLive) "خودکار (نوبیتکس + جهانی)" else "نوبیتکس (کش)"
                                _lastUpdated.value = timeLabel
                                _isLoadingPrice.value = false
                                updateLiveTickingCandle(sel.priceUsdt)
                                updateAdvisorSetupFromChecklist()
                                fetchNobitexData()
                                return@launch
                            } else {
                                _price.value = "--"
                                _tomanPrice.value = "--"
                                _change.value = "--"
                            }
                        }
                    }
                }

                // 2. WALLEX + TwelveData FALLBACK in AUTO mode
                try {
                    val request = Request.Builder()
                        .url("https://api.wallex.ir/v1/markets")
                        .header("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val symbols = JSONObject(response.body?.string() ?: "{}")
                                .optJSONObject("result")?.optJSONObject("symbols")
                            if (symbols != null) {
                                val usdtObj = symbols.optJSONObject("USDTTMN")?.optJSONObject("stats")
                                val usdtToman = usdtObj?.optString("lastPrice")?.toDoubleOrNull() ?: 0.0
                                val usdtChange = usdtObj?.optDouble("24h_ch", 0.0) ?: 0.0

                                val updatedMarkets = mutableListOf<NobitexMarketItem>()
                                val usdtPricesMap = mutableMapOf<String, Double>()
                                if (usdtToman > 0.0) {
                                    updatedMarkets.add(
                                        NobitexMarketItem(
                                            symbol = "USDT/IRT",
                                            nameFa = "تتر (دلار)",
                                            nameEn = "Tether",
                                            priceUsdt = 1.0,
                                            priceToman = usdtToman,
                                            dayChange = usdtChange,
                                            dayHighToman = usdtToman,
                                            dayLowToman = usdtToman,
                                            volume24h = 0.0
                                        )
                                    )
                                }

                                for (sym in watchlist.filter { it != "USDT/IRT" }) {
                                    val (fa, en) = catalogMetadata(sym)
                                    if (ohlcvRepo.isGoldSymbol(sym)) {
                                        val td = ohlcvRepo.fetchGlobalSpotTicker("XAU/USD")
                                        if (td != null && td.lastUsdt > 0.0) {
                                            _missingTwelveDataKey.value = false
                                            usdtPricesMap[sym] = td.lastUsdt
                                            updatedMarkets.add(
                                                NobitexMarketItem(
                                                    symbol = sym,
                                                    nameFa = fa,
                                                    nameEn = en,
                                                    priceUsdt = td.lastUsdt,
                                                    priceToman = if (usdtToman > 0.0) td.lastUsdt * usdtToman else 0.0,
                                                    dayChange = td.change24hPct,
                                                    dayHighToman = if (usdtToman > 0.0) td.high24h * usdtToman else 0.0,
                                                    dayLowToman = if (usdtToman > 0.0) td.low24h * usdtToman else 0.0,
                                                    volume24h = td.volume24h
                                                )
                                            )
                                        } else {
                                            errors[sym] = td?.errorMessage ?: "داده اونس جهانی طلا دریافت نشد."
                                        }
                                        continue
                                    }

                                    val tmnStats = symbols.optJSONObject("${sym}TMN")?.optJSONObject("stats")
                                    val usdtStats = symbols.optJSONObject("${sym}USDT")?.optJSONObject("stats")
                                    val tmnPrice = tmnStats?.optString("lastPrice")?.toDoubleOrNull() ?: 0.0
                                    var usdtPrice = usdtStats?.optString("lastPrice")?.toDoubleOrNull() ?: 0.0
                                    if (usdtPrice <= 0.0 && tmnPrice > 0.0 && usdtToman > 0.0) {
                                        usdtPrice = tmnPrice / usdtToman
                                    }
                                    val finalToman = if (tmnPrice > 0.0) tmnPrice else if (usdtToman > 0.0) usdtPrice * usdtToman else 0.0
                                    val ch = usdtStats?.optDouble("24h_ch", 0.0) ?: tmnStats?.optDouble("24h_ch", 0.0) ?: 0.0
                                    if (usdtPrice > 0.0) {
                                        usdtPricesMap[sym] = usdtPrice
                                        updatedMarkets.add(
                                            NobitexMarketItem(
                                                symbol = sym,
                                                nameFa = fa,
                                                nameEn = en,
                                                priceUsdt = usdtPrice,
                                                priceToman = finalToman,
                                                dayChange = ch,
                                                dayHighToman = finalToman,
                                                dayLowToman = finalToman,
                                                volume24h = 0.0
                                            )
                                        )
                                    }
                                }

                                _symbolFeedErrors.value = errors
                                if (updatedMarkets.isNotEmpty()) {
                                    _nobitexMarkets.value = updatedMarkets
                                    evaluateOpenTradesAgainstLivePrices(usdtPricesMap, usdtToman)
                                    val timeLabel = timeFormat.format(Date(nowMs))
                                    _dataFreshness.value = DataFreshnessState(
                                        status = FreshnessStatus.LIVE,
                                        lastUpdatedMs = nowMs,
                                        lastUpdatedLabel = timeLabel,
                                        source = "Wallex + Global Live"
                                    )
                                    val sel = updatedMarkets.find { it.symbol == asset }
                                    if (sel != null) {
                                        if (asset == "USDT/IRT") {
                                            _price.value = formatAssetPrice(sel.priceToman, isToman = true)
                                            _tomanPrice.value = _price.value
                                        } else {
                                            _price.value = formatAssetPrice(sel.priceUsdt, isToman = false)
                                            _tomanPrice.value = if (sel.priceToman > 0.0) formatAssetPrice(sel.priceToman, isToman = true) else "--"
                                        }
                                        val sign = if (sel.dayChange >= 0) "+" else ""
                                        _change.value = "$sign${String.format(Locale.US, "%.2f", sel.dayChange)}%"
                                        _dataSource.value = "صرافی والکس + جهانی"
                                        _serverPriority.value = "والکس + فید جهانی (زنده)"
                                        _lastUpdated.value = timeLabel
                                        _isLoadingPrice.value = false
                                        updateLiveTickingCandle(if (asset == "USDT/IRT") sel.priceToman else sel.priceUsdt)
                                        updateAdvisorSetupFromChecklist()
                                        return@launch
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("MarketData", "Wallex fallback error: ${e.message}")
                }

                // 3. GLOBAL SPOT FALLBACK FOR ENTIRE WATCHLIST (AUTO mode when domestic APIs fail)
                val globalMarkets = mutableListOf<NobitexMarketItem>()
                val usdtPricesMap = mutableMapOf<String, Double>()
                coroutineScope {
                    watchlist.filter { it != "USDT/IRT" }.map { sym ->
                        async { sym to ohlcvRepo.fetchGlobalSpotTicker(sym) }
                    }.forEach { deferred ->
                        val (sym, snap) = deferred.await()
                        if (snap != null && snap.lastUsdt > 0.0) {
                            val (fa, en) = catalogMetadata(sym)
                            usdtPricesMap[sym] = snap.lastUsdt
                            globalMarkets.add(
                                NobitexMarketItem(
                                    symbol = sym,
                                    nameFa = fa,
                                    nameEn = en,
                                    priceUsdt = snap.lastUsdt,
                                    priceToman = 0.0,
                                    dayChange = snap.change24hPct,
                                    dayHighToman = 0.0,
                                    dayLowToman = 0.0,
                                    volume24h = snap.volume24h
                                )
                            )
                            errors.remove(sym)
                        } else {
                            errors[sym] = snap?.errorMessage ?: "داده زنده $sym دریافت نشد."
                        }
                    }
                }
                _symbolFeedErrors.value = errors

                if (globalMarkets.isNotEmpty()) {
                    _nobitexMarkets.value = globalMarkets
                    evaluateOpenTradesAgainstLivePrices(usdtPricesMap, 0.0)
                    val sel = globalMarkets.find { it.symbol == asset }
                    val timeLabel = timeFormat.format(Date(nowMs))
                    if (sel != null) {
                        _price.value = formatAssetPrice(sel.priceUsdt, isToman = false)
                        _tomanPrice.value = "-- (نرخ تتر آفلاین)"
                        val sign = if (sel.dayChange >= 0) "+" else ""
                        _change.value = "$sign${String.format(Locale.US, "%.2f", sel.dayChange)}%"
                        _dataSource.value = "صرافی‌های جهانی"
                        _serverPriority.value = "OKX / Binance / Bybit / KuCoin (24/7)"
                        _lastUpdated.value = timeLabel
                        _dataFreshness.value = DataFreshnessState(
                            status = FreshnessStatus.LIVE,
                            lastUpdatedMs = nowMs,
                            lastUpdatedLabel = timeLabel,
                            source = "Global Spot"
                        )
                        updateLiveTickingCandle(sel.priceUsdt)
                        updateAdvisorSetupFromChecklist()
                        _isLoadingPrice.value = false
                        return@launch
                    }
                }

                // 4. HONEST OFFLINE / STALE STATE
                val prevMs = _dataFreshness.value.lastUpdatedMs
                _dataFreshness.value = _dataFreshness.value.copy(
                    status = if (prevMs > 0L) FreshnessStatus.STALE else FreshnessStatus.OFFLINE,
                    errorDetail = errors[asset] ?: "سرورهای نوبیتکس و صرافی‌های جهانی در دسترس نیستند"
                )
                _dataSource.value = if (prevMs > 0L) "آفلاین (داده‌های قبلی منقضی)" else "آفلاین (بدون اتصال)"
                _serverPriority.value = "🔴 بدون اتصال به فید قیمت زنده"
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isLoadingPrice.value = false
            }
        }
    }

    private suspend fun fetchStrictExchangeMarkets(
        asset: String,
        activeSource: ExchangeSource,
        watchlist: List<String>,
        nowMs: Long,
        timeFormat: SimpleDateFormat
    ) {
        val errors = mutableMapOf<String, String>()
        val updatedMarkets = mutableListOf<NobitexMarketItem>()
        val usdtPricesMap = mutableMapOf<String, Double>()
        var usdtTomanRate = 0.0

        if (activeSource == ExchangeSource.NOBITEX) {
            val (statsResp, connState) = nobitexRepo.getMarketStats()
            _nobitexConnectionState.value = connState
            _serverPriority.value = "منبع قفل‌شده: نوبیتکس (${connState.statusMessageFa})"

            if (statsResp != null && !statsResp.stats.isNullOrEmpty()) {
                val stats = statsResp.stats
                val (usdtKeyUsed, usdtStats) = when {
                    stats.containsKey("usdt-irt") -> "usdt-irt" to stats["usdt-irt"]
                    else -> "usdt-rls" to stats["usdt-rls"]
                }
                usdtTomanRate = ohlcvRepo.normalizeNobitexMarketPrice(usdtStats?.latest?.toDoubleOrNull() ?: 0.0, usdtKeyUsed)
                if (usdtTomanRate > 0.0) {
                    val usdtCh = usdtStats?.dayChange?.toDoubleOrNull() ?: 0.0
                    updatedMarkets.add(
                        NobitexMarketItem(
                            symbol = "USDT/IRT",
                            nameFa = "تتر (دلار)",
                            nameEn = "Tether",
                            priceUsdt = 1.0,
                            priceToman = usdtTomanRate,
                            dayChange = usdtCh,
                            dayHighToman = ohlcvRepo.normalizeNobitexMarketPrice(usdtStats?.dayHigh?.toDoubleOrNull() ?: 0.0, usdtKeyUsed).takeIf { it > 0.0 } ?: usdtTomanRate,
                            dayLowToman = ohlcvRepo.normalizeNobitexMarketPrice(usdtStats?.dayLow?.toDoubleOrNull() ?: 0.0, usdtKeyUsed).takeIf { it > 0.0 } ?: usdtTomanRate,
                            volume24h = usdtStats?.volumeSrc?.toDoubleOrNull() ?: 0.0
                        )
                    )
                } else {
                    errors["USDT/IRT"] = "نرخ USDT/IRT از نوبیتکس دریافت نشد."
                }

                for (sym in watchlist.filter { it != "USDT/IRT" }) {
                    val (fa, en) = catalogMetadata(sym)
                    if (ohlcvRepo.isGoldSymbol(sym)) {
                        errors[sym] = "نماد اونس جهانی طلا (XAU/USD) در صرافی نوبیتکس پشتیبانی نمی‌شود."
                        continue
                    }
                    val key = sym.lowercase()
                    val (rlsKey, rlsObj) = if (stats.containsKey("$key-irt")) "$key-irt" to stats["$key-irt"] else "$key-rls" to stats["$key-rls"]
                    val usdtObj = stats["$key-usdt"]
                    val cryptoToman = ohlcvRepo.normalizeNobitexMarketPrice(rlsObj?.latest?.toDoubleOrNull() ?: 0.0, rlsKey)
                    var cryptoUsdt = usdtObj?.latest?.toDoubleOrNull() ?: 0.0
                    if (cryptoUsdt <= 0.0 && cryptoToman > 0.0 && usdtTomanRate > 0.0) cryptoUsdt = cryptoToman / usdtTomanRate
                    val finalToman = if (cryptoToman > 0.0) cryptoToman else if (cryptoUsdt > 0.0 && usdtTomanRate > 0.0) cryptoUsdt * usdtTomanRate else 0.0

                    if (cryptoUsdt > 0.0) {
                        usdtPricesMap[sym] = cryptoUsdt
                        updatedMarkets.add(
                            NobitexMarketItem(
                                symbol = sym,
                                nameFa = fa,
                                nameEn = en,
                                priceUsdt = cryptoUsdt,
                                priceToman = finalToman,
                                dayChange = usdtObj?.dayChange?.toDoubleOrNull() ?: rlsObj?.dayChange?.toDoubleOrNull() ?: 0.0,
                                dayHighToman = ohlcvRepo.normalizeNobitexMarketPrice(rlsObj?.dayHigh?.toDoubleOrNull() ?: 0.0, rlsKey).takeIf { it > 0.0 } ?: finalToman,
                                dayLowToman = ohlcvRepo.normalizeNobitexMarketPrice(rlsObj?.dayLow?.toDoubleOrNull() ?: 0.0, rlsKey).takeIf { it > 0.0 } ?: finalToman,
                                volume24h = usdtObj?.volumeSrc?.toDoubleOrNull() ?: rlsObj?.volumeSrc?.toDoubleOrNull() ?: 0.0
                            )
                        )
                    } else {
                        errors[sym] = "نماد $sym در بازارهای نوبیتکس یافت نشد یا غیرفعال است."
                    }
                }
            } else {
                watchlist.forEach { sym ->
                    errors[sym] = "اتصال به صرافی انتخابی (نوبیتکس) برقرار نشد."
                }
            }
        } else {
            // Strict global exchange mode (BYBIT / OKX / KUCOIN / BINANCE / TWELVE_DATA)
            _serverPriority.value = "منبع انتخابی: ${activeSource.labelFa}"
            coroutineScope {
                watchlist.map { sym ->
                    async { sym to ohlcvRepo.fetchSpotTickerForSource(sym, activeSource) }
                }.forEach { deferred ->
                    val (sym, snap) = deferred.await()
                    if (activeSource == ExchangeSource.TWELVE_DATA && snap?.isMissingApiKey == true) {
                        _missingTwelveDataKey.value = true
                    } else {
                        _missingTwelveDataKey.value = false
                    }
                    if (snap != null && snap.lastUsdt > 0.0) {
                        val (fa, en) = catalogMetadata(sym)
                        usdtPricesMap[sym] = snap.lastUsdt
                        updatedMarkets.add(
                            NobitexMarketItem(
                                symbol = sym,
                                nameFa = fa,
                                nameEn = en,
                                priceUsdt = snap.lastUsdt,
                                priceToman = 0.0,
                                dayChange = snap.change24hPct,
                                dayHighToman = 0.0,
                                dayLowToman = 0.0,
                                volume24h = snap.volume24h
                            )
                        )
                    } else {
                        errors[sym] = snap?.errorMessage
                            ?: "نماد $sym در صرافی ${activeSource.labelFa} پشتیبانی نمی‌شود یا در دسترس نیست."
                    }
                }
            }
        }

        _symbolFeedErrors.value = errors
        _nobitexMarkets.value = updatedMarkets
        if (updatedMarkets.isNotEmpty()) {
            evaluateOpenTradesAgainstLivePrices(usdtPricesMap, usdtTomanRate)
        }

        val timeLabel = timeFormat.format(Date(nowMs))
        val sel = updatedMarkets.find { it.symbol == asset }
        if (sel != null) {
            if (asset == "USDT/IRT") {
                _price.value = formatAssetPrice(sel.priceToman, isToman = true)
                _tomanPrice.value = _price.value
            } else {
                _price.value = formatAssetPrice(sel.priceUsdt, isToman = false)
                _tomanPrice.value = if (sel.priceToman > 0.0) formatAssetPrice(sel.priceToman, isToman = true) else "--"
            }
            val sign = if (sel.dayChange >= 0) "+" else ""
            _change.value = "$sign${String.format(Locale.US, "%.2f", sel.dayChange)}%"
            _dataSource.value = activeSource.labelFa
            _lastUpdated.value = timeLabel
            _dataFreshness.value = DataFreshnessState(
                status = FreshnessStatus.LIVE,
                lastUpdatedMs = nowMs,
                lastUpdatedLabel = timeLabel,
                source = activeSource.labelFa
            )
            updateLiveTickingCandle(if (asset == "USDT/IRT") sel.priceToman else sel.priceUsdt)
            updateAdvisorSetupFromChecklist()
        } else {
            _price.value = "--"
            _tomanPrice.value = "--"
            _change.value = "--"
            val errMsg = errors[asset] ?: "داده‌ای برای $asset از ${activeSource.labelFa} دریافت نشد."
            _dataSource.value = "${activeSource.labelFa} (ناموجود)"
            _dataFreshness.value = DataFreshnessState(
                status = FreshnessStatus.OFFLINE,
                lastUpdatedMs = 0L,
                lastUpdatedLabel = "--",
                source = activeSource.labelFa,
                errorDetail = errMsg
            )
        }
        if (activeSource == ExchangeSource.NOBITEX) {
            fetchNobitexData()
        }
    }

    /**
     * Fetches live Order Book depth from Nobitex without synthesizing fake levels or fallback numbers.
     */
    fun fetchNobitexData() {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingNobitex.value = true
            val currentAsset = _selectedAsset.value
            val obSymbol = when (currentAsset) {
                "USDT/IRT" -> "USDTIRT"
                else -> "${currentAsset}IRT"
            }

            val (obResp, connState) = nobitexRepo.getOrderBook(obSymbol)
            _nobitexConnectionState.value = connState

            if (obResp != null && obResp.status == "ok") {
                val rawBids = obResp.bids ?: emptyList()
                val rawAsks = obResp.asks ?: emptyList()

                val marketRefToman = _nobitexMarkets.value.find { it.symbol == currentAsset }?.priceToman ?: 0.0
                val normalizeObPrice: (Double) -> Double = { raw ->
                    when {
                        raw <= 0.0 -> 0.0
                        marketRefToman > 0.0 -> {
                            val ratio = raw / marketRefToman
                            when {
                                ratio in 5.0..15.0 -> raw / 10.0
                                ratio in 0.2..5.0 -> raw
                                else -> raw / 10.0
                            }
                        }
                        else -> raw / 10.0
                    }
                }

                val parsedBids = rawBids.take(8).mapNotNull { item ->
                    val p = normalizeObPrice(item.getOrNull(0)?.toDoubleOrNull() ?: 0.0)
                    val vol = item.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    if (p > 0.0) p to vol else null
                }
                val parsedAsks = rawAsks.take(8).mapNotNull { item ->
                    val p = normalizeObPrice(item.getOrNull(0)?.toDoubleOrNull() ?: 0.0)
                    val vol = item.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    if (p > 0.0) p to vol else null
                }

                if (parsedBids.isNotEmpty() && parsedAsks.isNotEmpty()) {
                    val maxVol = maxOf(
                        parsedBids.maxOfOrNull { it.second } ?: 1.0,
                        parsedAsks.maxOfOrNull { it.second } ?: 1.0,
                        1.0
                    )
                    val bidsList = parsedBids.map { (p, v) ->
                        OrderBookEntry(p, v, (v / maxVol).toFloat().coerceIn(0.15f, 1f))
                    }
                    val asksList = parsedAsks.map { (p, v) ->
                        OrderBookEntry(p, v, (v / maxVol).toFloat().coerceIn(0.15f, 1f))
                    }
                    val bestBid = bidsList.first().price
                    val bestAsk = asksList.first().price
                    val mid = (bestBid + bestAsk) / 2.0
                    val marketItem = _nobitexMarkets.value.find { it.symbol == currentAsset }

                    _nobitexOrderBook.value = NobitexOrderBook(
                        symbol = if (currentAsset == "USDT/IRT") "USDT/IRT" else "$currentAsset/IRT",
                        lastTradePrice = mid,
                        bestBid = bestBid,
                        bestAsk = bestAsk,
                        spread = abs(bestAsk - bestBid),
                        dayChangePercent = marketItem?.dayChange ?: 0.0,
                        dayHigh = marketItem?.dayHighToman ?: mid,
                        dayLow = marketItem?.dayLowToman ?: mid,
                        volume24h = marketItem?.volume24h ?: 0.0,
                        bids = bidsList,
                        asks = asksList,
                        lastUpdated = connState.lastUpdatedTime.ifEmpty { "هم‌اکنون" }
                    )
                    _isLoadingNobitex.value = false
                    return@launch
                }
            }

            _isLoadingNobitex.value = false
        }
    }
}
