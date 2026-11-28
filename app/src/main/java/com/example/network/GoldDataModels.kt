package com.example.network

/**
 * Rich market-data provenance and quality metadata to guarantee strict separation
 * between Spot Gold (XAU/USD), Broker CFDs (MT5), Crypto Proxies (XAUT/PAXG),
 * and Historical Archives (Dukascopy CSV/JSON).
 */
enum class GoldMarketType(val labelFa: String, val labelEn: String) {
    SPOT_FX("اسپات فارکس (XAU/USD)", "Spot FX (XAU/USD)"),
    CFD_BROKER("CFD بروکر (MT5)", "Broker CFD (MT5)"),
    CRYPTO_PROXY("توکن جانشین کریپتو (Proxy)", "Crypto Proxy Token"),
    HISTORICAL_ARCHIVE("آرشیو تاریخی (Historical)", "Historical Archive"),
    UNAVAILABLE("ناموجود", "Unavailable")
}

enum class PriceBasis(val labelFa: String, val labelEn: String) {
    BID("Bid (قیمت فروش بروکر)", "BID"),
    ASK("Ask (قیمت خرید بروکر)", "ASK"),
    MID("Mid (میانگین Bid/Ask - غیراجرایی)", "MID (Non-Executable)"),
    LAST("Last (آخرین معامله صرافی)", "LAST"),
    BID_ASK("Bid / Ask", "BID / ASK"),
    UNKNOWN("نامشخص", "UNKNOWN")
}

enum class VolumeType(val labelFa: String, val labelEn: String) {
    REAL_EXCHANGE("حجم واقعی معاملات صرافی", "Real Exchange Volume"),
    TICK_VOLUME("تیک‌حجم (Tick Volume)", "Tick Volume"),
    UNAVAILABLE("بدون حجم معتبر (Zero/Missing)", "Volume Unavailable")
}

enum class VolumeDataQuality {
    VALID_REAL,
    TICK_ONLY,
    MISSING_OR_ZERO
}

enum class DataQualityLevel(val labelFa: String, val labelEn: String) {
    VERIFIED_SPOT("اسپات تأییدشده", "Verified Spot"),
    BROKER_LIVE("فید زنده بروکر", "Broker Live"),
    PROXY_TOKEN("داده جانشین (Proxy)", "Proxy Token"),
    ARCHIVE_ONLY("فقط آرشیو تاریخی", "Historical Archive Only"),
    STALE_CACHE("کش قدیمی (منقضی)", "Stale Cache"),
    INCOMPLETE("داده ناقص / گپ‌دار", "Incomplete / Gapped"),
    UNAVAILABLE("ناموجود", "Unavailable")
}

enum class ApiKeyStatus(val labelFa: String, val labelEn: String) {
    VALID("کلید معتبر", "Valid Key"),
    MISSING_OR_DEFAULT("کلید تنظیم نشده", "Not Configured"),
    INVALID_401_403("کلید نامعتبر (401/403)", "Invalid Key (401/403)"),
    RATE_LIMITED_429("محدودیت نرخ (429)", "Rate Limited (429)"),
    PLAN_RESTRICTED("محدودیت پلن اشتراک", "Plan Restricted"),
    NOT_REQUIRED("بدون نیاز به کلید", "Keyless"),
    UNVERIFIED("بررسی‌نشده", "Unverified")
}

enum class CacheStateStatus(val labelFa: String, val labelEn: String) {
    FRESH_LIVE("دریافت مستقیم زنده", "Fresh Network Hit"),
    CACHE_HIT("کش معتبر داخل TTL", "Valid TTL Cache"),
    STALE_ON_ERROR("کش منقضی (پس از خطا)", "Stale Cache Fallback"),
    NONE("بدون کش", "No Cache")
}

data class CandleValidationReport(
    val receivedCount: Int = 0,
    val validCount: Int = 0,
    val droppedIncompleteCount: Int = 0,
    val duplicateTimestampCount: Int = 0,
    val gapCount: Int = 0,
    val invalidOhlcCount: Int = 0,
    val staleAgeMs: Long = 0L,
    val isChronological: Boolean = true,
    val isStale: Boolean = false,
    val isValid: Boolean = false,
    val errors: List<String> = emptyList()
)

data class MarketDataMetadata(
    val requestedSymbol: String,
    val actualSourceSymbol: String,
    val sourceProvider: String,
    val exchangeOrBroker: String,
    val marketType: GoldMarketType,
    val priceBasis: PriceBasis,
    val quoteCurrency: String,
    val volumeType: VolumeType,
    val volumeQuality: VolumeDataQuality,
    val candleTimestampUtcMs: Long,
    val fetchedAtUtcMs: Long,
    val isLive: Boolean,
    val isStale: Boolean,
    val isProxy: Boolean,
    val dataQuality: DataQualityLevel,
    val bidPrice: Double = 0.0,
    val askPrice: Double = 0.0,
    val spreadPrice: Double = 0.0,
    val priceBasisWarningFa: String = "",
    val priceBasisWarningEn: String = "",
    val proxyNoticeFa: String = "",
    val proxyNoticeEn: String = "",
    val ltfHtfCompatibilityWarningFa: String = "",
    val ltfHtfCompatibilityWarningEn: String = ""
)

data class GoldDiagnosticsState(
    val requestedSymbol: String = "XAU/USD",
    val actualSourceSymbol: String = "--",
    val sourceProvider: String = "--",
    val marketType: GoldMarketType = GoldMarketType.UNAVAILABLE,
    val priceBasis: PriceBasis = PriceBasis.UNKNOWN,
    val lastCandleTimestampUtcMs: Long = 0L,
    val lastFetchedUtcMs: Long = 0L,
    val dataLatencyMs: Long = 0L,
    val receivedCandleCount: Int = 0,
    val validCandleCount: Int = 0,
    val gapCount: Int = 0,
    val apiKeyStatus: ApiKeyStatus = ApiKeyStatus.UNVERIFIED,
    val connectionStatus: String = "بررسی‌نشده",
    val cacheStatus: CacheStateStatus = CacheStateStatus.NONE,
    val freshnessStatus: FreshnessStatus = FreshnessStatus.OFFLINE,
    val lastErrorMessage: String = "",
    val isProxy: Boolean = false,
    val proxyNoticeFa: String = "",
    val proxyNoticeEn: String = "",
    val ltfHtfMismatchNotice: String = "",
    val dukascopyLoadedCount: Int = 0,
    val dukascopyTimeframe: String = "",
    val testInProgress: Boolean = false,
    val lastTestResultMessage: String = "",
    val lastTestSucceeded: Boolean? = null
)
