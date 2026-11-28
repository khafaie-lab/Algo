package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.FrostedGlassCard
import com.example.StrategyParams
import com.example.network.MetaTraderBridgeConfig
import com.example.quant.ConfluenceGroupWeights
import com.example.quant.EditableContractSpec
import com.example.ui.components.MetaTraderBridgeCard
import com.example.ui.theme.*
import java.util.Locale

@Composable
fun ParamsView(
    params: StrategyParams,
    isFa: Boolean,
    bridgeConfig: MetaTraderBridgeConfig = MetaTraderBridgeConfig(),
    isVerifyingMetaApi: Boolean = false,
    metaApiVerificationNote: String? = null,
    isVerifyingAwsBridge: Boolean = false,
    awsVerificationNote: String? = null,
    onSaveBridgeConfig: (MetaTraderBridgeConfig) -> Unit = {},
    onVerifyMetaApi: (token: String, accountId: String) -> Unit = { _, _ -> },
    onVerifyAwsBridge: (bridgeUrl: String, secret: String) -> Unit = { _, _ -> },
    onUpdateRisk: (Float) -> Unit,
    onUpdateBalance: (Double) -> Unit,
    onUpdateAtr: (Float) -> Unit,
    onUpdateTimeframe: (String) -> Unit,
    onToggleRule: (String) -> Unit,
    onUpdateGoldContractSpec: (EditableContractSpec) -> Unit = {},
    onUpdateConfluenceWeights: (ConfluenceGroupWeights) -> Unit = {},
    onUpdateBrokerOffset: (Int) -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(2.dp))

        MetaTraderBridgeCard(
            config = bridgeConfig,
            isVerifying = isVerifyingMetaApi,
            verificationNote = metaApiVerificationNote,
            isFa = isFa,
            onSaveConfig = onSaveBridgeConfig,
            onVerifyMetaApi = onVerifyMetaApi,
            isVerifyingAws = isVerifyingAwsBridge,
            awsVerificationNote = awsVerificationNote,
            onVerifyAwsBridge = onVerifyAwsBridge
        )

        // Capital & Risk Settings Card
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Indigo600
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (isFa) "تنظیمات سرمایه و مدیریت ریسک" else "CAPITAL & RISK CONFIGURATION",
                        color = Slate300,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily,
                        letterSpacing = 1.sp
                    )
                    Icon(Icons.Filled.Security, contentDescription = null, tint = Indigo400, modifier = Modifier.size(18.dp))
                }

                Text(if (isFa) "سرمایه کل حساب ($)" else "ACCOUNT CAPITAL ($)", color = Slate400, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(5000.0, 10000.0, 25000.0, 50000.0).forEach { bal ->
                        val isSelected = params.accountBalance == bal
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Blue600.copy(alpha = 0.4f) else FrostedGlassSurface)
                                .border(1.dp, if (isSelected) Cyan400 else FrostedBorderBottom, RoundedCornerShape(12.dp))
                                .clickable { onUpdateBalance(bal) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("$${bal.toInt() / 1000}K", color = if (isSelected) Slate50 else Slate400, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                HorizontalDivider(color = Color(0x10FFFFFF))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (isFa) "درصد ریسک هر معامله" else "RISK PER TRADE", color = Slate400, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
                    val dollarRisk = params.accountBalance * (params.riskPerTradePercent / 100.0)
                    Text("${String.format(Locale.US, "%.1f", params.riskPerTradePercent)}% ($${dollarRisk.toInt()})", color = Cyan400, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0.5f, 1.0f, 1.5f, 2.0f).forEach { risk ->
                        val isSelected = params.riskPerTradePercent == risk
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Blue600.copy(alpha = 0.4f) else FrostedGlassSurface)
                                .border(1.dp, if (isSelected) Cyan400 else FrostedBorderBottom, RoundedCornerShape(12.dp))
                                .clickable { onUpdateRisk(risk) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${risk}%", color = if (isSelected) Slate50 else Slate400, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Execution Engine Parameters
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Blue600
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    if (isFa) "پارامترهای موتور محاسباتی" else "EXECUTION ENGINE PARAMETERS",
                    color = Slate300,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily
                )

                Text(if (isFa) "تایم‌فریم مبنای استراتژی" else "STRATEGY BASE TIMEFRAME", color = Slate400, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("1m", "3m", "5m", "15m", "1h", "4h", "1d").forEach { tf ->
                        val isSelected = params.preferredTimeframe.equals(tf, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) Blue600.copy(alpha = 0.4f) else FrostedGlassSurface)
                                .border(1.dp, if (isSelected) Cyan400 else FrostedBorderBottom, RoundedCornerShape(10.dp))
                                .clickable { onUpdateTimeframe(tf) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(tf, color = if (isSelected) Slate50 else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                HorizontalDivider(color = Color(0x10FFFFFF))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (isFa) "ضریب حد ضرر ATR داینامیک" else "ATR STOP MULTIPLIER", color = Slate400, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
                    Text("${params.atrMultiplier}x", color = Indigo400, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(1.0f, 1.5f, 2.0f, 2.5f).forEach { mult ->
                        val isSelected = params.atrMultiplier == mult
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) Indigo600.copy(alpha = 0.4f) else FrostedGlassSurface)
                                .border(1.dp, if (isSelected) Cyan400 else FrostedBorderBottom, RoundedCornerShape(12.dp))
                                .clickable { onUpdateAtr(mult) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${mult}x", color = if (isSelected) Slate50 else Slate400, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Strategy Rules Toggles
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Emerald500
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isFa) "شروط الگوریتمی ورود به پوزیشن" else "STRATEGY CONFLUENCE RULES",
                    color = Slate300,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily
                )

                ParamRuleToggleRow(
                    title = if (isFa) "فیلتر ترند EMA 50/200" else "EMA 50/200 Trend Bias",
                    subtitle = if (isFa) "تایید کراس طلایی/مرگ در تایم بالا" else "Golden/Death cross filter on higher timeframe",
                    isEnabled = params.enableEmaCross
                ) { onToggleRule("ema") }

                ParamRuleToggleRow(
                    title = if (isFa) "برخورد به اردر بلاک (Order Block)" else "Order Block Mitigation",
                    subtitle = if (isFa) "اعتبارسنجی نواحی عرضه و تقاضای سازمانی" else "Validate institutional supply & demand POIs",
                    isEnabled = params.enableOrderBlock
                ) { onToggleRule("ob") }

                ParamRuleToggleRow(
                    title = if (isFa) "واگرایی در اسیلاتور RSI" else "RSI Oscillator Divergence",
                    subtitle = if (isFa) "شناسایی واگرایی‌های صعودی و نزولی" else "Detect regular bullish/bearish divergences",
                    isEnabled = params.enableRsiDiv
                ) { onToggleRule("rsi") }

                ParamRuleToggleRow(
                    title = if (isFa) "تغییر ساختار روند (ChoCH)" else "Change of Character (ChoCH)",
                    subtitle = if (isFa) "شکست آخرین سقف/کف تایم‌فریم پایین" else "Require lower timeframe structure shift",
                    isEnabled = params.enableChoch
                ) { onToggleRule("choch") }

                ParamRuleToggleRow(
                    title = if (isFa) "تاییدیه حجم معاملات (Volume)" else "Volume Spike Confirmation",
                    subtitle = if (isFa) "افزایش حجم بیش از ۱.۵ برابر میانگین ۲۰ روزه" else "Volume expansion > 1.5x 20-period MA",
                    isEnabled = params.enableVolumeFilter
                ) { onToggleRule("vol") }
            }
        }

        // Broker Server Time Offset & Gold Contract Specification Card
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Amber400
        ) {
            val curSpec = params.goldContractSpecOverride
            var contractSizeText by remember(curSpec) { mutableStateOf(curSpec.contractSize.toString()) }
            var tickSizeText by remember(curSpec) { mutableStateOf(curSpec.tickSize.toString()) }
            var tickValueText by remember(curSpec) { mutableStateOf(curSpec.tickValue.toString()) }
            var minLotText by remember(curSpec) { mutableStateOf(curSpec.minLot.toString()) }
            var maxLotText by remember(curSpec) { mutableStateOf(curSpec.maxLot.toString()) }
            var lotStepText by remember(curSpec) { mutableStateOf(curSpec.lotStep.toString()) }
            var accountCcyText by remember(curSpec) { mutableStateOf(curSpec.accountCurrency) }
            var convRateText by remember(curSpec) { mutableStateOf(curSpec.conversionRateToAccount.toString()) }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (isFa) "مشخصات قرارداد طلا (MT4/MT5) و ساعت سرور بروکر" else "GOLD CONTRACT SPEC & BROKER OFFSET",
                    color = Amber400,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = VazirmatnFontFamily
                )

                Text(
                    if (isFa) "آفست ساعت سرور بروکر (دقیقه نسبت به UTC):" else "Broker Server Time Offset (mins vs UTC):",
                    color = Slate400,
                    fontSize = 11.sp,
                    fontFamily = VazirmatnFontFamily
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "UTC+0", 120 to "EET +2", 180 to "EEST +3", -240 to "NY -4").forEach { (offMin, lbl) ->
                        val isSel = params.brokerServerOffsetMinutes == offMin
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSel) Amber400.copy(alpha = 0.25f) else FrostedGlassSurface)
                                .border(1.dp, if (isSel) Amber400 else FrostedBorderBottom, RoundedCornerShape(8.dp))
                                .clickable { onUpdateBrokerOffset(offMin) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(lbl, color = if (isSel) Amber300 else Slate400, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                HorizontalDivider(color = Color(0x10FFFFFF))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpecMiniField(if (isFa) "Contract Size" else "Contract Size", contractSizeText, { contractSizeText = it }, Modifier.weight(1f))
                    SpecMiniField(if (isFa) "Tick Size" else "Tick Size", tickSizeText, { tickSizeText = it }, Modifier.weight(1f))
                    SpecMiniField(if (isFa) "Tick Value" else "Tick Value", tickValueText, { tickValueText = it }, Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpecMiniField("Min Lot", minLotText, { minLotText = it }, Modifier.weight(1f))
                    SpecMiniField("Max Lot", maxLotText, { maxLotText = it }, Modifier.weight(1f))
                    SpecMiniField("Lot Step", lotStepText, { lotStepText = it }, Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpecMiniField("Acct Ccy", accountCcyText, { accountCcyText = it.uppercase() }, Modifier.weight(1f))
                    SpecMiniField("Conv Rate", convRateText, { convRateText = it }, Modifier.weight(1f))
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onUpdateGoldContractSpec(EditableContractSpec()) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(if (isFa) "پیش‌فرض ۱۰۰ انس" else "Reset 100oz", fontSize = 11.sp, color = Slate300, fontFamily = VazirmatnFontFamily)
                    }
                    Button(
                        onClick = {
                            onUpdateGoldContractSpec(
                                EditableContractSpec(
                                    contractSize = contractSizeText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 100.0,
                                    tickSize = tickSizeText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                                    tickValue = tickValueText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0,
                                    minLot = minLotText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                                    maxLot = maxLotText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 50.0,
                                    lotStep = lotStepText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.01,
                                    profitCurrency = "USD",
                                    accountCurrency = accountCcyText.ifBlank { "USD" },
                                    conversionRateToAccount = convRateText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 1.0,
                                    isCustomOverride = true
                                )
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Amber500),
                        modifier = Modifier
                            .weight(1.2f)
                            .testTag("save_gold_contract_spec_button"),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(if (isFa) "ذخیره مشخصات طلا" else "Save Gold Spec", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Black, fontFamily = VazirmatnFontFamily)
                    }
                }
            }
        }

        // 6-Group Confluence Weight Customization Card
        FrostedGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentGlow = Cyan500
        ) {
            val gw = params.groupWeights
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (isFa) "وزن‌دهی ۶ گروه همگرایی (امتیاز ۰ تا ۱۰۰)" else "6-GROUP CONFLUENCE WEIGHTS",
                        color = Cyan300,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                    Text(
                        text = "${if (isFa) "جمع" else "Sum"}: ${gw.totalWeight}",
                        color = Slate300,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                WeightControlRow(if (isFa) "ساختار بازار (BOS/CHoCH)" else "Market Structure", gw.marketStructure) { v ->
                    onUpdateConfluenceWeights(gw.copy(marketStructure = v))
                }
                WeightControlRow(if (isFa) "نقدینگی / SMC" else "Liquidity / SMC", gw.liquidity) { v ->
                    onUpdateConfluenceWeights(gw.copy(liquidity = v))
                }
                WeightControlRow(if (isFa) "روند (HTF/EMA)" else "Trend Alignment", gw.trend) { v ->
                    onUpdateConfluenceWeights(gw.copy(trend = v))
                }
                WeightControlRow(if (isFa) "مومنتوم (RSI)" else "Momentum", gw.momentum) { v ->
                    onUpdateConfluenceWeights(gw.copy(momentum = v))
                }
                WeightControlRow(if (isFa) "کیفیت ورود و R:R" else "Entry Quality", gw.entryQuality) { v ->
                    onUpdateConfluenceWeights(gw.copy(entryQuality = v))
                }
                WeightControlRow(if (isFa) "شرایط بازار و سشن" else "Market Conditions", gw.marketConditions) { v ->
                    onUpdateConfluenceWeights(gw.copy(marketConditions = v))
                }

                OutlinedButton(
                    onClick = { onUpdateConfluenceWeights(ConfluenceGroupWeights()) },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isFa) "بازگشت به وزن استاندارد (20/25/20/15/10/10)" else "Reset Default Weights (20/25/20/15/10/10)", fontSize = 10.5.sp, color = Slate300, fontFamily = VazirmatnFontFamily)
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun SpecMiniField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = Slate400, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = Slate100, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun WeightControlRow(
    label: String,
    weight: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Slate200, fontSize = 11.sp, fontFamily = VazirmatnFontFamily, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(FrostedGlassSurface)
                    .border(1.dp, FrostedBorderBottom, RoundedCornerShape(6.dp))
                    .clickable { onChange((weight - 5).coerceAtLeast(0)) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("-", color = Slate200, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Text("$weight", color = Cyan300, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(FrostedGlassSurface)
                    .border(1.dp, FrostedBorderBottom, RoundedCornerShape(6.dp))
                    .clickable { onChange((weight + 5).coerceAtMost(50)) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("+", color = Slate200, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun ParamRuleToggleRow(
    title: String,
    subtitle: String,
    isEnabled: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isEnabled) Emerald500.copy(alpha = 0.08f) else FrostedGlassSurface)
            .border(1.dp, if (isEnabled) Emerald500.copy(alpha = 0.3f) else FrostedBorderBottom, RoundedCornerShape(14.dp))
            .clickable { onToggle() }
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = if (isEnabled) Slate100 else Slate400, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = VazirmatnFontFamily)
            Spacer(modifier = Modifier.height(2.dp))
            Text(subtitle, color = Slate500, fontSize = 10.sp, fontFamily = VazirmatnFontFamily)
        }
        Switch(
            checked = isEnabled,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Emerald600,
                uncheckedThumbColor = Slate400,
                uncheckedTrackColor = Slate800
            )
        )
    }
}
