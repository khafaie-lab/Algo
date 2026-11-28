package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.example.quant.QuantScannerEngine
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BacktestLabUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleCandles(count: Int, startPrice: Double, step: Double): List<Candle> {
        val baseTs = 1_700_000_000_000L
        var price = startPrice
        return (0 until count).map { i ->
            val wave = if (i % 10 in 7..9) -step * 0.8 else step * 1.2
            val open = price
            val close = (price + wave).coerceAtLeast(1.0)
            val high = maxOf(open, close) * 1.006
            val low = minOf(open, close) * 0.994
            price = close
            Candle(baseTs + i * 3_600_000L, open, high, low, close, 0.0)
        }
    }

    @Test
    fun `backtest lab handles loading cancel, error retry, and paginated trades safely in RTL Persian`() {
        val report = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = sampleCandles(480, 2500.0, 4.5),
            htfCandles = sampleCandles(160, 2400.0, 8.0),
            dataSource = "TwelveData (XAU/USD)",
            baseParams = StrategyParams(),
            minScoreThreshold = 40,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )!!

        // Ensure > 15 trades so pagination footer appears and can be exercised
        val extraTrades = if (report.trades.size > 15) {
            report.trades
        } else {
            val seed = report.trades.ifEmpty {
                listOf(
                    QuantScannerEngine.BacktestTradeRecord(
                        tradeNumber = 1,
                        direction = "LONG",
                        entryTimestamp = 1_700_000_000_000L,
                        exitTimestamp = 1_700_007_200_000L,
                        entryPrice = 2500.0,
                        stopLoss = 2480.0,
                        takeProfit = 2540.0,
                        exitPrice = 2540.0,
                        confluenceScore = 70,
                        pnlR = 1.8,
                        pnlUsd = 180.0,
                        outcome = "WIN",
                        durationBars = 4,
                        reasons = listOf("Trend pullback")
                    )
                )
            }
            (1..22).map { num ->
                val base = seed[(num - 1) % seed.size]
                base.copy(
                    tradeNumber = num,
                    pnlUsd = if (num % 2 == 0) 125.5 else -75.2
                )
            }
        }
        val paginatedReport = report.copy(trades = extraTrades, totalTrades = extraTrades.size)

        var labState by mutableStateOf<BacktestLabState>(BacktestLabState.Loading)
        var cancelled = false
        var retried = false

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    BacktestLabDialog(
                        initialSymbol = "XAU/USD",
                        initialTimeframe = "1h",
                        watchlistSymbols = listOf("XAU/USD", "BTC", "ETH", "PAXG"),
                        currentParams = StrategyParams(),
                        backtestState = labState,
                        isFa = true,
                        onRunBacktest = { _, _, _, _, _, _, _, _ -> retried = true },
                        onCancelBacktest = { cancelled = true },
                        onApplyParams = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("backtest_lab_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("backtest_mode_simple").assertIsDisplayed()
        composeRule.onNodeWithTag("backtest_mode_advanced").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backtest_mode_simple").performClick()
        composeRule.waitForIdle()

        // Verify loading handler & cancel button inside LazyColumn
        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("cancel_backtest_button"))
        composeRule.onNodeWithTag("cancel_backtest_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Cancel button must cancel active loading job", cancelled)

        // Transition Loading -> Error & verify Retry button
        retried = false
        labState = BacktestLabState.Error("کلید API سایت TwelveData در پنل Secrets تنظیم نشده است.")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("retry_backtest_button"))
        composeRule.onNodeWithTag("retry_backtest_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Retry button must re-trigger backtest", retried)

        // Transition Error -> Success with >15 trades & verify paginated loading
        labState = BacktestLabState.Success(paginatedReport)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("backtest_load_more_button"))
        composeRule.onNodeWithTag("backtest_load_more_button").performClick()
        composeRule.waitForIdle()

        // Scroll back up to preset chips cleanly
        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("backtest_preset_conservative"))
        composeRule.onNodeWithTag("backtest_preset_conservative").performClick()
        composeRule.onNodeWithTag("backtest_preset_gold").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `order ticket shows daily risk advisory cause while keeping submit button enabled`() {
        val now = System.currentTimeMillis()
        val heavyLoss = TradeRecord(
            id = "T-LOSS",
            symbol = "XAU/USD",
            direction = "LONG",
            entryPrice = "$2,600.00",
            targetPrice = "$2,640.00",
            stopLoss = "$2,580.00",
            riskAmount = 400.0,
            positionSize = "0.02 Lot",
            pnl = -400.0,
            status = TradeStatus.LOSS,
            timestamp = "Today",
            riskReward = "1:2.0",
            timestampMs = now - 120_000L
        )
        val guardrail = QuantScannerEngine.evaluatePortfolioGuardrails(
            openTrades = emptyList(),
            closedTrades = listOf(heavyLoss),
            newSymbol = "XAU/USD",
            newDirection = "LONG",
            accountBalance = 10_000.0,
            nowMs = now
        )
        assertTrue(guardrail.allowed)

        val req = OrderExecutionRequest(
            symbol = "XAU/USD",
            direction = "LONG",
            entryPrice = "$2,620.00",
            stopLoss = "$2,605.00",
            tp1 = "$2,650.00",
            tp2 = "$2,680.00",
            riskReward = "1:2.0",
            grade = "B GRADE",
            entryPriceValue = 2620.0,
            stopLossValue = 2605.0,
            tp1Value = 2650.0,
            tp2Value = 2680.0,
            defaultLot = 0.01
        )

        var submitted = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    MetaTraderOrderConfirmationDialog(
                        request = req,
                        isFa = true,
                        accountBalance = 10_000.0,
                        riskPercent = 0.5f,
                        guardrailResult = guardrail,
                        liquidityResult = null,
                        onDismiss = {},
                        onConfirmAndSend = { _, _, _, _, _, _, _, _, _ -> submitted = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("⚠️ هشدار مدیریت ریسک (صرفاً جهت اطلاع — ثبت معامله باز است):").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_and_send_metatrader_button").assertIsEnabled()
        composeRule.onNodeWithTag("confirm_and_send_metatrader_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Submit must proceed even when daily risk advisory warning is shown", submitted)
    }

    @Test
    fun `backtest lab handles zero-trade report cleanly and dismiss callback works`() {
        val zeroTradeReport = QuantScannerEngine.runDetailedBacktest(
            symbol = "XAU/USD",
            timeframe = "1h",
            ltfCandles = sampleCandles(120, 2500.0, 0.0),
            htfCandles = sampleCandles(40, 2500.0, 0.0),
            dataSource = "TwelveData (XAU/USD)",
            baseParams = StrategyParams(),
            minScoreThreshold = 99,
            atrMultiplier = 1.5f,
            targetRr = 2.0,
            directionFilter = "ALL"
        )!!

        var dismissed = false
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplicationTheme {
                    BacktestLabDialog(
                        initialSymbol = "XAU/USD",
                        initialTimeframe = "1h",
                        watchlistSymbols = listOf("XAU/USD", "BTC"),
                        currentParams = StrategyParams(),
                        backtestState = BacktestLabState.Success(zeroTradeReport),
                        isFa = true,
                        onRunBacktest = { _, _, _, _, _, _, _, _ -> },
                        onApplyParams = { _, _ -> },
                        onDismiss = { dismissed = true }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("backtest_lab_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("backtest_lab_list")
            .performScrollToNode(hasTestTag("run_backtest_button"))
        composeRule.onNodeWithTag("run_backtest_button").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("بستن آزمایشگاه بک‌تست").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }
}
