package com.wabiz.translator.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.data.OverlayDisplayMode
import com.wabiz.translator.data.OverlayTheme
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AppearanceTab(
    app: TranslatorApplication,
    settings: TranslatorSettings
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Live Bubble Overlay Preview Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "译文浮层实时预览",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                val isInPlace = settings.overlayDisplayMode == OverlayDisplayMode.IN_PLACE_COVER
                val isDarkPreview = settings.overlayTheme == OverlayTheme.DARK_GLASS
                val chatBg = if (isDarkPreview) Color(0xFF0B141A) else Color(0xFFEFEAE2)
                val waBubbleBg = if (isDarkPreview) Color(0xFF202C33) else Color.White
                val waBubbleText = if (isDarkPreview) Color(0xFFE9EDEF) else Color(0xFF111B21)

                val badgeBg = (if (isDarkPreview) Color(0xFF1C2B33) else if (isInPlace) Color(0xFFF7FCF8) else Color(0xFFEDF9F0))
                    .copy(alpha = if (isInPlace) settings.overlayAlpha.coerceAtLeast(0.95f) else settings.overlayAlpha)
                val badgeBorder = if (isDarkPreview) Color(0xFF2E5348) else Color(0xFFBCE6CA)
                val badgeAccent = if (isDarkPreview) Color(0xFF25D366) else Color(0xFF128C7E)
                val badgeText = if (isDarkPreview) Color(0xFFF1F7F4) else Color(0xFF111B21)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(chatBg)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (!isInPlace) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 12.dp, bottomEnd = 12.dp, bottomStart = 12.dp))
                                .background(waBubbleBg)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "Hi, can you quote FOB Shenzhen price for 500 pcs?",
                                color = waBubbleText,
                                fontSize = 14.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeBg)
                            .border(1.dp, badgeBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(18.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(badgeAccent)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "[EN] 您好，请问 500 件的深圳 FOB 报价是多少？",
                            color = badgeText,
                            fontSize = settings.overlayFontSizeSp.sp,
                            lineHeight = (settings.overlayFontSizeSp * 1.25f).sp
                        )
                    }
                }

                Text(
                    text = "译文显示模式：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OverlayDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.overlayDisplayMode == mode,
                            onClick = {
                                app.settingsRepository.update { it.copy(overlayDisplayMode = mode) }
                            },
                            label = { Text(mode.displayName) }
                        )
                    }
                }

                Text(
                    text = "浮层配色风格：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OverlayTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = settings.overlayTheme == theme,
                            onClick = {
                                app.settingsRepository.update { it.copy(overlayTheme = theme) }
                            },
                            label = { Text(theme.displayName) }
                        )
                    }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("译文字体大小", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${settings.overlayFontSizeSp.roundToInt()} sp",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.overlayFontSizeSp,
                        onValueChange = { size ->
                            app.settingsRepository.update { it.copy(overlayFontSizeSp = size) }
                        },
                        valueRange = 10f..18f
                    )
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("浮层不透明度", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${(settings.overlayAlpha * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.overlayAlpha,
                        onValueChange = { alpha ->
                            app.settingsRepository.update { it.copy(overlayAlpha = alpha) }
                        },
                        valueRange = 0.65f..1.0f
                    )
                }
            }
        }

        // Language & behavior preferences
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "语言与监听偏好",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "我的母语（收到的外语消息将翻译为此语言）：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SupportedLanguages.nativeLanguages.forEach { lang ->
                        FilterChip(
                            selected = settings.nativeLanguage == lang.code,
                            onClick = {
                                app.settingsRepository.update { it.copy(nativeLanguage = lang.code) }
                            },
                            label = { Text(lang.displayName) }
                        )
                    }
                }

                HorizontalDivider()

                Text(
                    text = "回复消息时的目标翻译语言：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = settings.replyTargetLanguage == SupportedLanguages.AUTO_FOLLOW_CONTACT,
                        onClick = {
                            app.settingsRepository.update {
                                it.copy(replyTargetLanguage = SupportedLanguages.AUTO_FOLLOW_CONTACT)
                            }
                        },
                        label = { Text("自动跟随客户语言（推荐）") }
                    )
                    SupportedLanguages.foreignLanguages.take(10).forEach { lang ->
                        FilterChip(
                            selected = settings.replyTargetLanguage == lang.code,
                            onClick = {
                                app.settingsRepository.update {
                                    it.copy(replyTargetLanguage = lang.code)
                                }
                            },
                            label = { Text("${lang.shortCode} ${lang.displayName.substringBefore(" ")}") }
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("仅翻译对方发来的消息", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "关闭后也会为你自己发出的外语气泡显示中文回译",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.onlyTranslateIncoming,
                        onCheckedChange = { checked ->
                            app.settingsRepository.update { it.copy(onlyTranslateIncoming = checked) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("同时支持普通版 WhatsApp", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "默认监听 WhatsApp Business，开启后也兼容个人版",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.supportRegularWhatsApp,
                        onCheckedChange = { checked ->
                            app.settingsRepository.update { it.copy(supportRegularWhatsApp = checked) }
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
