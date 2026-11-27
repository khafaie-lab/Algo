package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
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
import com.example.network.MetaTraderBridgeConfig
import com.example.network.MetaTraderExecutionMode
import com.example.ui.theme.*

@Composable
fun MetaTraderBridgeCard(
    config: MetaTraderBridgeConfig,
    isVerifying: Boolean,
    verificationNote: String?,
    isFa: Boolean,
    onSaveConfig: (MetaTraderBridgeConfig) -> Unit,
    onVerifyMetaApi: (token: String, accountId: String) -> Unit,
    isVerifyingAws: Boolean = false,
    awsVerificationNote: String? = null,
    onVerifyAwsBridge: (bridgeUrl: String, secret: String) -> Unit = { _, _ -> }
) {
    var tokenInput by remember(config.metaApiToken) { mutableStateOf(config.metaApiToken) }
    var accountIdInput by remember(config.metaApiAccountId) { mutableStateOf(config.metaApiAccountId) }
    var webhookInput by remember(config.webhookUrl) { mutableStateOf(config.webhookUrl) }
    var secretInput by remember(config.bridgeSecret) { mutableStateOf(config.bridgeSecret) }
    var showAwsGuide by remember { mutableStateOf(false) }
    var showMetaApiGuide by remember { mutableStateOf(false) }

    val isAwsConnected = config.hasSelfHostedBridge
    val isMetaApiConnected = config.hasMetaApiCredentials && config.metaApiRegion.isNotBlank()
    val isConnected = isAwsConnected || isMetaApiConnected

    FrostedGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("metatrader_bridge_card"),
        accentGlow = if (isConnected) Emerald500 else Blue600
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                    Icon(
                        imageVector = if (isConnected) Icons.Filled.CloudDone else Icons.Filled.Bolt,
                        contentDescription = if (isFa) "پل اتصال مستقیم متاتریدر" else "MetaTrader Direct Bridge",
                        tint = if (isConnected) Emerald400 else Cyan400,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = if (isFa) "پل اتصال مستقیم متاتریدر (اجرای یک‌لمسی)" else "DIRECT METATRADER BRIDGE (1-TAP)",
                            color = Slate100,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                        Text(
                            text = when {
                                isAwsConnected -> if (isFa) {
                                    "متصل به سرور شخصی AWS MT5 (${config.mt5ServerHint.ifBlank { "AronMarkets-MT5" }})"
                                } else {
                                    "Connected: AWS Self-Hosted MT5 (${config.mt5ServerHint.ifBlank { "AronMarkets-MT5" }})"
                                }
                                isMetaApiConnected -> if (isFa) {
                                    "متصل به MetaApi: ${config.metaApiAccountName} (${config.metaApiRegion})"
                                } else {
                                    "Connected: ${config.metaApiAccountName}"
                                }
                                else -> if (isFa) {
                                    "ارسال مستقیم معامله و دریافت کندل زنده از سرور AWS Free Tier یا MetaApi"
                                } else {
                                    "Live candles & 1-tap orders via AWS Free Tier MT5 or MetaApi"
                                }
                            },
                            color = if (isConnected) Emerald300 else Slate400,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) Emerald400 else Amber400)
                )
            }

            // AronMarkets Broker Preset Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Emerald500.copy(alpha = 0.08f))
                    .border(1.dp, Emerald500.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isFa) "بروکر پیش‌فرض: AronMarkets MT5 (دمو / پراپ)" else "Broker Preset: AronMarkets MT5 (Demo / Prop)",
                        color = Emerald300,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                    Text(
                        text = if (isFa) {
                            "سرور: ${config.mt5ServerHint.ifBlank { "AronMarkets-MT5" }} • نماد طلا: XAUUSD${config.brokerSuffix}"
                        } else {
                            "Server: ${config.mt5ServerHint.ifBlank { "AronMarkets-MT5" }} • Gold: XAUUSD${config.brokerSuffix}"
                        },
                        color = Slate300,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                val isAronDefault = config.preferMt5 && config.brokerSuffix.isEmpty() && config.preferMetaApiMarketData
                if (!isAronDefault) {
                    OutlinedButton(
                        onClick = {
                            onSaveConfig(
                                config.copy(
                                    brokerPreset = "AronMarkets",
                                    mt5ServerHint = "AronMarkets-MT5",
                                    preferMt5 = true,
                                    brokerSuffix = "",
                                    preferMetaApiMarketData = true
                                )
                            )
                        },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("apply_aron_preset_button")
                    ) {
                        Text(
                            text = if (isFa) "تنظیم خودکار Aron" else "Apply Aron",
                            color = Emerald300,
                            fontSize = 10.5.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }

            // Execution Mode Selector
            Text(
                text = if (isFa) "مسیر دکمه «ورود سریع MT5»:" else "1-TAP EXECUTION ROUTE",
                color = Slate400,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = VazirmatnFontFamily
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MetaTraderExecutionMode.entries.forEach { mode ->
                    val isSel = config.executionMode == mode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSel) Blue600.copy(alpha = 0.42f) else FrostedGlassSurface)
                            .border(1.dp, if (isSel) Cyan400 else FrostedBorderBottom, RoundedCornerShape(10.dp))
                            .clickable { onSaveConfig(config.copy(executionMode = mode)) }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                            .testTag("mt_mode_${mode.id.lowercase()}")
                    ) {
                        Text(
                            text = if (isFa) mode.labelFa else mode.labelEn,
                            color = if (isSel) Color.White else Slate300,
                            fontSize = 11.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // Primary Recommended Section: AWS Free Tier / Self-Hosted VPS MT5 Bridge (No Sanctions)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Emerald500.copy(alpha = 0.06f))
                    .border(1.dp, Emerald500.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isFa) {
                            "سرور شخصی AWS Free Tier / VPS (بدون تحریم — رایگان)"
                        } else {
                            "AWS Free Tier / Self-Hosted MT5 Bridge (Recommended)"
                        },
                        color = Emerald300,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily,
                        modifier = Modifier.weight(1f)
                    )
                    if (isAwsConnected) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Emerald500.copy(alpha = 0.2f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (isFa) "فعال" else "ACTIVE",
                                color = Emerald300,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = VazirmatnFontFamily
                            )
                        }
                    }
                }

                BridgeInputBox(
                    label = if (isFa) "آدرس سرور AWS MT5 (تونل Cloudflare یا VPS):" else "AWS MT5 Bridge URL (Cloudflare Tunnel / VPS):",
                    value = webhookInput,
                    placeholder = "https://your-aws-tunnel.trycloudflare.com",
                    testTag = "persistent_webhook_url_input",
                    onValueChange = {
                        webhookInput = it
                        onSaveConfig(config.copy(webhookUrl = it))
                    }
                )

                BridgeInputBox(
                    label = if (isFa) "کلید امنیتی سرور X-Bridge-Key (اختیاری):" else "X-Bridge-Key Secret Header (Optional):",
                    value = secretInput,
                    placeholder = "aron-secret-2026",
                    testTag = "aws_bridge_secret_input",
                    onValueChange = {
                        secretInput = it
                        onSaveConfig(config.copy(bridgeSecret = it))
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onVerifyAwsBridge(webhookInput, secretInput) },
                        enabled = !isVerifyingAws && webhookInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Emerald600),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .minimumInteractiveComponentSize()
                            .testTag("verify_aws_bridge_button")
                    ) {
                        if (isVerifyingAws) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        } else {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        Text(
                            text = if (isFa) "تست و ذخیره اتصال سرور AWS MT5" else "Test & Save AWS MT5 Bridge",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                    }

                    if (config.hasSelfHostedBridge) {
                        OutlinedButton(
                            onClick = {
                                webhookInput = ""
                                secretInput = ""
                                onSaveConfig(
                                    config.copy(
                                        webhookUrl = "",
                                        bridgeSecret = "",
                                        awsBridgeStatusNote = ""
                                    )
                                )
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Rose500.copy(alpha = 0.5f)),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text(
                                text = if (isFa) "پاک کردن" else "Clear",
                                color = Rose400,
                                fontSize = 11.sp,
                                fontFamily = VazirmatnFontFamily
                            )
                        }
                    }
                }

                val displayAwsNote = awsVerificationNote?.takeIf { it.isNotBlank() } ?: config.awsBridgeStatusNote.takeIf { it.isNotBlank() }
                if (!displayAwsNote.isNullOrBlank()) {
                    Text(
                        text = displayAwsNote,
                        color = if (displayAwsNote.contains("متصل شد") || displayAwsNote.contains("Connected")) Emerald300 else Amber300,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }

                // Step-by-step AWS Free Tier guide
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x1410B981))
                        .clickable { showAwsGuide = !showAwsGuide }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("aws_setup_guide_toggle"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = Emerald300, modifier = Modifier.size(15.dp))
                        Text(
                            text = if (isFa) "راهنمای گام‌به‌گام نصب روی AWS Free Tier (بدون محدودیت)" else "Step-by-step AWS Free Tier Setup Guide",
                            color = Emerald300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                    Icon(
                        imageVector = if (showAwsGuide) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Emerald300,
                        modifier = Modifier.size(16.dp)
                    )
                }

                AnimatedVisibility(visible = showAwsGuide) {
                    Text(
                        text = if (isFa) {
                            "۱) در AWS یک سرور Windows Server 2022 رایگان (t2.micro یا t3.micro با ۱ گیگ رم) بسازید و حافظه مجازی (Pagefile) ویندوز را روی ۴۰۹۶ مگابایت بگذارید تا MT5 روان بماند.\n" +
                                "۲) روی سرور، متاتریدر ۵ بروکر AronMarkets را نصب و با حساب دمو/پراپ لاگین کنید و دکمه Algo Trading را روشن نمایید.\n" +
                                "۳) اسکریپت پایتون mt5_bridge.py را اجرا کنید (پورت ۸۰۰۰) و با دستور cloudflared tunnel --url http://127.0.0.1:8000 آدرس https://...trycloudflare.com را گرفته و در کادر بالا وارد و تست کنید. دیگر نه نیاز به MetaApi است و نه محدودیت TwelveData!"
                        } else {
                            "1) Launch an AWS Free Tier Windows Server 2022 EC2 (t2.micro/t3.micro) and set a 4096 MB Windows Pagefile.\n" +
                                "2) Install AronMarkets MT5, sign into your Demo/Prop account (AronMarkets-MT5), and enable Algo Trading.\n" +
                                "3) Run mt5_bridge.py (port 8000) + 'cloudflared tunnel --url http://127.0.0.1:8000', then paste the https://...trycloudflare.com URL above and tap Test & Save."
                        },
                        color = Slate300,
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        fontFamily = VazirmatnFontFamily
                    )
                }
            }

            // Broker Suffix + Platform + Quick Order Type + Market Data Bypass
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(true to "MT5", false to "MT4").forEach { (m5, lbl) ->
                    val isSel = config.preferMt5 == m5
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) Blue600.copy(alpha = 0.42f) else FrostedGlassSurface)
                            .border(1.dp, if (isSel) Blue400 else FrostedBorderBottom, RoundedCornerShape(8.dp))
                            .clickable { onSaveConfig(config.copy(preferMt5 = m5)) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(lbl, color = if (isSel) Color.White else Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }
                listOf("" to "Std", "m" to "m", ".a" to ".a", "-ECN" to "-ECN").forEach { (sfx, lbl) ->
                    val isSel = config.brokerSuffix == sfx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) Cyan500.copy(alpha = 0.28f) else FrostedGlassSurface)
                            .border(1.dp, if (isSel) Cyan400 else FrostedBorderBottom, RoundedCornerShape(8.dp))
                            .clickable { onSaveConfig(config.copy(brokerSuffix = sfx)) }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Text(lbl, color = if (isSel) Cyan300 else Slate300, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isFa) "استفاده از کندل و قیمت زنده سرور AWS / AronMarkets برای طلا (جایگزین رایگان TwelveData)" else "Use AWS MT5 / MetaApi for Live Gold Candles & Price (Bypass TwelveData)",
                    color = Emerald300,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = VazirmatnFontFamily,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = config.preferMetaApiMarketData,
                    onCheckedChange = { onSaveConfig(config.copy(preferMetaApiMarketData = it)) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Emerald400, checkedTrackColor = Emerald600.copy(alpha = 0.45f)),
                    modifier = Modifier.testTag("toggle_metaapi_market_data")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isFa) "ورود یک‌لمسی با سفارش لحظه‌ای (Market) برای ۱ و ۳ دقیقه" else "1-Tap uses instant Market order (best for 1m/3m)",
                    color = Slate300,
                    fontSize = 11.sp,
                    fontFamily = VazirmatnFontFamily,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = config.useMarketOrderForQuickEntry,
                    onCheckedChange = { onSaveConfig(config.copy(useMarketOrderForQuickEntry = it)) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Cyan400, checkedTrackColor = Blue600.copy(alpha = 0.4f))
                )
            }

            HorizontalDivider(color = Color(0x14FFFFFF))

            // Secondary Alternative: MetaApi Cloud Credentials (for non-restricted regions)
            Text(
                text = if (isFa) "روش جایگزین: MetaApi Cloud (در صورت محدودیت منطقه‌ای، از سرور AWS بالا استفاده کنید):" else "Alternative: MetaApi Cloud Credentials (use AWS bridge above if region-restricted):",
                color = Cyan300,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = VazirmatnFontFamily
            )

            BridgeInputBox(
                label = if (isFa) "شناسه حساب (Account ID):" else "MetaApi Account ID:",
                value = accountIdInput,
                placeholder = "865d3a4d-3803-486d-bdf3-a85679d9fad2",
                testTag = "metaapi_account_id_input",
                onValueChange = { accountIdInput = it }
            )

            BridgeInputBox(
                label = if (isFa) "توکن دسترسی (Auth Token):" else "MetaApi Auth Token:",
                value = tokenInput,
                placeholder = "eyJhbGciOiJSUzI1NiIs...",
                testTag = "metaapi_token_input",
                onValueChange = { tokenInput = it }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onVerifyMetaApi(tokenInput, accountIdInput) },
                    enabled = !isVerifying && tokenInput.isNotBlank() && accountIdInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Blue600),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1.4f)
                        .minimumInteractiveComponentSize()
                        .testTag("verify_metaapi_button")
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    } else {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                    }
                    Text(
                        text = if (isFa) "تست و ذخیره اتصال MetaApi" else "Verify & Save MetaApi",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                }

                if (config.hasMetaApiCredentials) {
                    OutlinedButton(
                        onClick = {
                            tokenInput = ""
                            accountIdInput = ""
                            onSaveConfig(
                                config.copy(
                                    metaApiToken = "",
                                    metaApiAccountId = "",
                                    metaApiRegion = "",
                                    metaApiAccountName = "",
                                    metaApiConnectionState = ""
                                )
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Rose500.copy(alpha = 0.5f)),
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(
                            text = if (isFa) "پاک کردن" else "Clear",
                            color = Rose400,
                            fontSize = 11.sp,
                            fontFamily = VazirmatnFontFamily
                        )
                    }
                }
            }

            if (!verificationNote.isNullOrBlank()) {
                Text(
                    text = verificationNote,
                    color = if (verificationNote.contains("متصل شد") || verificationNote.contains("Connected")) Emerald300 else Amber300,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = VazirmatnFontFamily
                )
            }

            // MetaApi guide toggle (kept concise)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x143B82F6))
                    .clickable { showMetaApiGuide = !showMetaApiGuide }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = Blue300, modifier = Modifier.size(15.dp))
                    Text(
                        text = if (isFa) "راهنمای اتصال حساب AronMarkets با MetaApi" else "AronMarkets MetaApi Cloud Guide",
                        color = Blue300,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = VazirmatnFontFamily
                    )
                }
                Icon(
                    imageVector = if (showMetaApiGuide) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Blue300,
                    modifier = Modifier.size(16.dp)
                )
            }

            AnimatedVisibility(visible = showMetaApiGuide) {
                Text(
                    text = if (isFa) {
                        "در صورتی که سایت app.metaapi.cloud برای کشور شما محدودیت دارد، از بخش «سرور شخصی AWS Free Tier» در بالای همین کارت استفاده کنید. در غیر این صورت Account ID و Auth Token را از MetaApi کپی و تست کنید."
                    } else {
                        "If app.metaapi.cloud restricts your region, use the Self-Hosted AWS Free Tier MT5 Bridge section above. Otherwise copy your MetaApi Account ID and Auth Token here."
                    },
                    color = Slate300,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    fontFamily = VazirmatnFontFamily
                )
            }
        }
    }
}

@Composable
private fun BridgeInputBox(
    label: String,
    value: String,
    placeholder: String,
    testTag: String,
    onValueChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            color = Slate400,
            fontSize = 11.sp,
            fontFamily = VazirmatnFontFamily
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = TextStyle(color = Slate100, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace),
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 9.dp)
                .testTag(testTag),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(placeholder, color = Slate500, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                inner()
            }
        )
    }
}
