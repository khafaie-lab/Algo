package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.FrostedGlassCard
import com.example.NobitexMarketItem
import com.example.StrategyParams
import com.example.TradeRecord
import com.example.TradeStatus
import com.example.ui.theme.*
import java.util.Locale
import kotlin.math.abs

/**
 * Portfolio & Persistent Trade Journal View.
 * Computes Unrealized PnL strictly from live market feeds vs numeric entry prices
 * (no synthetic drift) and persists all trades locally via Room.
 */
@Composable
fun HistoryView(
    trades: List<TradeRecord>,
    params: StrategyParams,
    liveMarkets: List<NobitexMarketItem> = emptyList(),
    isFa: Boolean,
    onCloseTrade: (String, Boolean) -> Unit,
    onClearHistory: () -> Unit
) {
    var selectedTab by remember { mutableStateOf("Positions") }

    val openTrades = remember(trades) { trades.filter { it.status == TradeStatus.OPEN } }
    val closedTrades = remember(trades) { trades.filter { it.status != TradeStatus.OPEN } }
    val totalRealizedPnl = remember(closedTrades) { closedTrades.sumOf { it.pnl } }

    fun livePnlForOpenTrade(trade: TradeRecord): Double {
        if (trade.entryPriceValue <= 0.0 || trade.stopLossValue <= 0.0) return 0.0
        val cleanBase = trade.symbol.substringBefore("/").uppercase()
        val livePrice = if (trade.isTomanMarket || cleanBase == "USDT") {
            liveMarkets.find { it.symbol == "USDT/IRT" }?.priceToman ?: 0.0
        } else {
            liveMarkets.find {
                it.symbol.equals(trade.symbol, ignoreCase = true) ||
                    it.symbol.equals(cleanBase, ignoreCase = true)
            }?.priceUsdt ?: 0.0
        }
        if (livePrice <= 0.0) return 0.0
        val stopDist = abs(trade.entryPriceValue - trade.stopLossValue)
        if (stopDist <= 0.0) return 0.0
        val delta = if (trade.direction.equals("SHORT", ignoreCase = true)) {
            trade.entryPriceValue - livePrice
        } else {
            livePrice - trade.entryPriceValue
        }
        return trade.riskAmount * (delta / stopDist)
    }

    val totalUnrealizedPnl = remember(openTrades, liveMarkets) {
        openTrades.sumOf { livePnlForOpenTrade(it) }
    }

    val netLiquidationValue = params.accountBalance + totalRealizedPnl + totalUnrealizedPnl
    val usedMargin = remember(openTrades) { openTrades.sumOf { it.riskAmount * 4.0 } }
    val buyingPower = (netLiquidationValue - usedMargin).coerceAtLeast(0.0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(modifier = Modifier.height(2.dp))

        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = IbkrBid
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column {
                        Text(
                            text = if (isFa) "ارزش خالص حساب آزمایشی (Net Liq)" else "Paper Net Liquidation Value",
                            color = IbkrTextSecondary,
                            fontSize = 11.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = String.format(Locale.US, "$%,.2f", netLiquidationValue),
                            color = IbkrTextPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = if (isFa) "سود/زیان تحقق‌یافته" else "Realized P&L",
                            color = IbkrTextSecondary,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val isPos = totalRealizedPnl >= 0
                        val retPct = if (params.accountBalance > 0) (totalRealizedPnl / params.accountBalance) * 100.0 else 0.0
                        Text(
                            text = "${if (isPos) "+" else ""}${String.format(Locale.US, "$%,.2f", totalRealizedPnl)} (${String.format(Locale.US, "%+.2f%%", retPct)})",
                            color = if (isPos) IbkrGreen else IbkrRed,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                HorizontalDivider(color = IbkrBorder, thickness = 0.8.dp)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        IbkrMetricCell(
                            label = if (isFa) "سود/زیان شناور واقعی" else "LIVE UNREALIZED P&L",
                            value = "${if (totalUnrealizedPnl >= 0) "+" else ""}${String.format(Locale.US, "$%,.2f", totalUnrealizedPnl)}",
                            color = if (totalUnrealizedPnl >= 0) IbkrGreen else IbkrRed,
                            modifier = Modifier.weight(1f)
                        )
                        IbkrMetricCell(
                            label = if (isFa) "تعداد باز" else "OPEN TRADES",
                            value = "${openTrades.size}",
                            color = IbkrTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IbkrMetricCell(
                            label = if (isFa) "قدرت آزاد" else "FREE EQUITY",
                            value = String.format(Locale.US, "$%,.0f", buyingPower),
                            color = IbkrBid,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        IbkrMetricCell(
                            label = if (isFa) "سود/زیان بسته‌شده" else "REALIZED P&L",
                            value = "${if (totalRealizedPnl >= 0) "+" else ""}${String.format(Locale.US, "$%,.2f", totalRealizedPnl)}",
                            color = if (totalRealizedPnl >= 0) IbkrGreen else IbkrRed,
                            modifier = Modifier.weight(1f)
                        )
                        IbkrMetricCell(
                            label = if (isFa) "تعداد بسته‌شده" else "CLOSED TRADES",
                            value = "${closedTrades.size}",
                            color = IbkrTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IbkrMetricCell(
                            label = if (isFa) "موجودی پایه" else "CASH BALANCE",
                            value = String.format(Locale.US, "$%,.2f", params.accountBalance),
                            color = IbkrTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Sub-Tabs (Positions, Transactions, Balances)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(IbkrSurface)
                .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("Positions", "Transactions", "Balances").forEach { tab ->
                val isSel = selectedTab == tab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSel) IbkrBid.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { selectedTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (tab) {
                            "Positions" -> if (isFa) "موقعیت‌های باز (${openTrades.size})" else "Positions (${openTrades.size})"
                            "Transactions" -> if (isFa) "تراکنش‌ها (${closedTrades.size})" else "Trades (${closedTrades.size})"
                            else -> if (isFa) "تراز حساب" else "Balances"
                        },
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSel) IbkrTextPrimary else IbkrTextSecondary,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }
        }

        when (selectedTab) {
            "Positions" -> {
                if (openTrades.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(IbkrSurface)
                            .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.Inbox, contentDescription = null, tint = IbkrTextSecondary, modifier = Modifier.size(32.dp))
                            Text(
                                if (isFa) "هیچ موقعیت معاملاتی بازی وجود ندارد" else "No open positions",
                                color = IbkrTextSecondary,
                                fontSize = 12.sp,
                                fontFamily = VazirmatnFontFamily
                            )
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        openTrades.forEach { trade ->
                            val liveOpenPnl = livePnlForOpenTrade(trade)
                            val openPnlPos = liveOpenPnl >= 0.0
                            FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            val isLong = trade.direction == "LONG"
                                            val dirColor = if (isLong) IbkrGreen else IbkrRed
                                            Box(
                                                modifier = Modifier
                                                    .background(dirColor.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(trade.direction, color = dirColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                            }
                                            Text(trade.symbol, color = IbkrTextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }

                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(
                                                text = "${if (openPnlPos) "+" else ""}${String.format(Locale.US, "$%,.2f", liveOpenPnl)}",
                                                color = if (openPnlPos) IbkrGreen else IbkrRed,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Text(
                                                text = trade.positionSize,
                                                color = IbkrTextSecondary,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Entry: ${trade.entryPrice}", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text("TP: ${trade.targetPrice}", color = IbkrGreen, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text("SL: ${trade.stopLoss}", color = IbkrRed, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Button(
                                            onClick = { onCloseTrade(trade.id, true) },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(6.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = IbkrGreen),
                                            contentPadding = PaddingValues(vertical = 8.dp)
                                        ) {
                                            Text(if (isFa) "بستن با سود (WIN)" else "Close (WIN)", fontSize = 11.sp, color = Color.White, fontFamily = VazirmatnFontFamily)
                                        }

                                        Button(
                                            onClick = { onCloseTrade(trade.id, false) },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(6.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = IbkrRed),
                                            contentPadding = PaddingValues(vertical = 8.dp)
                                        ) {
                                            Text(if (isFa) "بستن با ضرر (LOSS)" else "Close (LOSS)", fontSize = 11.sp, color = Color.White, fontFamily = VazirmatnFontFamily)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            "Transactions" -> {
                if (closedTrades.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(IbkrSurface)
                            .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (isFa) "هیچ معامله بسته‌شده‌ای ثبت نشده است" else "No completed trades yet",
                            color = IbkrTextSecondary,
                            fontSize = 12.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        closedTrades.forEach { trade ->
                            val isWin = trade.status == TradeStatus.WIN
                            val isBe = trade.status == TradeStatus.BREAKEVEN
                            val pnlColor = when {
                                isWin -> IbkrGreen
                                isBe -> Amber400
                                else -> IbkrRed
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(IbkrSurface)
                                    .border(1.dp, IbkrBorder, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(trade.symbol, color = IbkrTextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                            Text(trade.direction, color = if (trade.direction == "LONG") IbkrGreen else IbkrRed, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                        Text("${trade.timestamp} • ${trade.positionSize}", color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }

                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "${if (trade.pnl >= 0) "+" else ""}${String.format(Locale.US, "$%,.2f", trade.pnl)}",
                                            color = pnlColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        Text(trade.status.name, color = pnlColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onClearHistory,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = IbkrRed),
                            border = ButtonDefaults.outlinedButtonBorder.copy(brush = androidx.compose.ui.graphics.SolidColor(IbkrRed.copy(alpha = 0.5f)))
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, tint = IbkrRed, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isFa) "پاکسازی کامل ژورنال (Room DB)" else "Clear Trade Journal", fontSize = 11.5.sp, fontFamily = VazirmatnFontFamily)
                        }
                    }
                }
            }

            "Balances" -> {
                FrostedGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (isFa) "تراز حساب آزمایشی (USD Paper Ledger)" else "Paper Simulation Ledger (USD)",
                                color = IbkrTextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = VazirmatnFontFamily
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(IbkrBidBg)
                                    .border(1.dp, IbkrBid, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    if (isFa) "ذخیره دائمی Room" else "Room Synced",
                                    color = IbkrBid,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = VazirmatnFontFamily
                                )
                            }
                        }

                        HorizontalDivider(color = IbkrBorder, thickness = 0.8.dp)

                        IbkrBalanceRow(label = if (isFa) "ارزش خالص حساب" else "Net Liquidation Value", value = String.format(Locale.US, "$%,.2f", netLiquidationValue))
                        IbkrBalanceRow(label = if (isFa) "سرمایه اولیه تنظیم‌شده" else "Initial Cash Balance", value = String.format(Locale.US, "$%,.2f", params.accountBalance))
                        IbkrBalanceRow(label = if (isFa) "سود/زیان تحقق‌یافته" else "Realized PnL", value = String.format(Locale.US, "%+,.2f USD", totalRealizedPnl))
                        IbkrBalanceRow(label = if (isFa) "قدرت آزاد پوزیشن" else "Available Equity", value = String.format(Locale.US, "$%,.2f", buyingPower))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(80.dp))
    }
}

@Composable
private fun IbkrMetricCell(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(text = label, color = IbkrTextSecondary, fontSize = 11.sp, fontFamily = VazirmatnFontFamily)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun IbkrBalanceRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = IbkrTextSecondary, fontSize = 11.5.sp, fontFamily = VazirmatnFontFamily)
        Text(text = value, color = IbkrTextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
    }
}
