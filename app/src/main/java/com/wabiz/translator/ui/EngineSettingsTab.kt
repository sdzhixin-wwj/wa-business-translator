package com.wabiz.translator.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OfflineBolt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.data.EngineType
import com.wabiz.translator.data.LlmPresets
import com.wabiz.translator.data.ReplyTone
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EngineSettingsTab(
    app: TranslatorApplication,
    settings: TranslatorSettings
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var showApiKey by remember { mutableStateOf(false) }
    var isTestingLlm by remember { mutableStateOf(false) }
    var llmTestMessage by remember { mutableStateOf<String?>(null) }
    var llmTestSuccess by remember { mutableStateOf(false) }

    var downloadedModels by remember { mutableStateOf<Set<String>>(emptySet()) }
    val downloadingState = remember { mutableStateMapOf<String, Boolean>() }
    var modelActionFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        downloadedModels = app.mlKitEngine.getDownloadedLanguageCodes()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "选择翻译引擎",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            EngineChoiceCard(
                modifier = Modifier.weight(1f),
                title = "免费离线翻译",
                subtitle = "Google ML Kit\n无需 Key · 零费用",
                icon = Icons.Rounded.OfflineBolt,
                selected = settings.engineType == EngineType.ML_KIT,
                onClick = {
                    app.settingsRepository.update { it.copy(engineType = EngineType.ML_KIT) }
                }
            )
            EngineChoiceCard(
                modifier = Modifier.weight(1f),
                title = "大模型 API",
                subtitle = "DeepSeek / OpenAI\n商务外贸最自然",
                icon = Icons.Rounded.AutoAwesome,
                selected = settings.engineType == EngineType.LLM_API,
                onClick = {
                    app.settingsRepository.update { it.copy(engineType = EngineType.LLM_API) }
                }
            )
        }

        // LLM API configuration card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "大模型 API 配置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (settings.engineType == EngineType.LLM_API) {
                        Text(
                            text = "当前使用中",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Text(
                    text = "快速选择服务商预设：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LlmPresets.list.forEach { preset ->
                        FilterChip(
                            selected = settings.llmPresetId == preset.id,
                            onClick = {
                                app.settingsRepository.update { s ->
                                    if (preset.id == "custom") {
                                        s.copy(llmPresetId = preset.id)
                                    } else {
                                        s.copy(
                                            llmPresetId = preset.id,
                                            llmBaseUrl = preset.baseUrl,
                                            llmModel = preset.defaultModel
                                        )
                                    }
                                }
                            },
                            label = { Text(preset.name) }
                        )
                    }
                }

                val currentPreset = LlmPresets.list.firstOrNull { it.id == settings.llmPresetId }
                if (currentPreset != null) {
                    Text(
                        text = currentPreset.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = settings.llmBaseUrl,
                    onValueChange = { url ->
                        app.settingsRepository.update { it.copy(llmBaseUrl = url) }
                    },
                    label = { Text("Base URL (OpenAI 兼容端点)") },
                    placeholder = { Text("https://api.deepseek.com/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = settings.llmModel,
                    onValueChange = { model ->
                        app.settingsRepository.update { it.copy(llmModel = model) }
                    },
                    label = { Text("模型名称 (Model)") },
                    placeholder = { Text("deepseek-chat / gpt-4o-mini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = settings.llmApiKey,
                    onValueChange = { key ->
                        app.settingsRepository.update { it.copy(llmApiKey = key) }
                    },
                    label = { Text("API Key") },
                    placeholder = { Text("sk-...") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = "显示或隐藏 Key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "回复客户的商务语气风格：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ReplyTone.entries.forEach { tone ->
                        FilterChip(
                            selected = settings.replyTone == tone,
                            onClick = {
                                app.settingsRepository.update { it.copy(replyTone = tone) }
                            },
                            label = { Text(tone.displayName) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "API 失败时自动回退离线引擎",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "断网或额度不足时自动改用 ML Kit 兜底",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.fallbackToOfflineOnLlmError,
                        onCheckedChange = { checked ->
                            app.settingsRepository.update {
                                it.copy(fallbackToOfflineOnLlmError = checked)
                            }
                        }
                    )
                }

                Button(
                    onClick = {
                        scope.launch {
                            isTestingLlm = true
                            llmTestMessage = null
                            val res = app.llmEngine.testConnection(settings)
                            isTestingLlm = false
                            res.fold(
                                onSuccess = {
                                    llmTestSuccess = true
                                    llmTestMessage = it
                                },
                                onFailure = {
                                    llmTestSuccess = false
                                    llmTestMessage = "测试失败：${it.message}"
                                }
                            )
                        }
                    },
                    enabled = !isTestingLlm,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTestingLlm) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在测试连接...")
                    } else {
                        Text("测试大模型 API 连接")
                    }
                }

                llmTestMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (llmTestSuccess) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }
        }

        // Offline ML Kit language packs manager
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
                    text = "免费离线语言包管理 (ML Kit)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "离线引擎首次翻译会自动下载所需语言包（每个约 30MB）。建议提前下载「中文」和常用客户语种，对话时即可毫秒级离线翻译。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "允许使用移动流量下载语言包",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = settings.allowMobileDataModelDownload,
                        onCheckedChange = { checked ->
                            app.settingsRepository.update {
                                it.copy(allowMobileDataModelDownload = checked)
                            }
                        }
                    )
                }

                modelActionFeedback?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                HorizontalDivider()

                val packLanguages = remember {
                    listOf(SupportedLanguages.nativeLanguages.first()) +
                        SupportedLanguages.foreignLanguages.take(14)
                }

                packLanguages.forEach { lang ->
                    val mlCode = lang.mlKitCode ?: return@forEach
                    val isDownloaded = downloadedModels.contains(mlCode)
                    val isBusy = downloadingState[mlCode] == true

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = lang.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isDownloaded) FontWeight.SemiBold else FontWeight.Normal
                            )
                            Text(
                                text = if (isDownloaded) "已下载（支持离线秒翻）" else "未下载",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDownloaded) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }

                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp
                            )
                        } else if (isDownloaded) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "已下载",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            downloadingState[mlCode] = true
                                            val res = app.mlKitEngine.deleteLanguageModel(lang.code)
                                            downloadingState[mlCode] = false
                                            downloadedModels = app.mlKitEngine.getDownloadedLanguageCodes()
                                            modelActionFeedback = if (res.isSuccess) {
                                                "已删除 ${lang.displayName} 离线包"
                                            } else {
                                                "删除失败：${res.exceptionOrNull()?.message}"
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除语言包"
                                    )
                                }
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        downloadingState[mlCode] = true
                                        modelActionFeedback = "正在下载 ${lang.displayName} 离线包..."
                                        val res = app.mlKitEngine.downloadLanguageModel(
                                            langCode = lang.code,
                                            allowMobileData = settings.allowMobileDataModelDownload
                                        )
                                        downloadingState[mlCode] = false
                                        downloadedModels = app.mlKitEngine.getDownloadedLanguageCodes()
                                        modelActionFeedback = if (res.isSuccess) {
                                            "${lang.displayName} 离线包下载完成！"
                                        } else {
                                            "下载失败：${res.exceptionOrNull()?.message ?: "请检查网络（需可访问 Google 模型服务）"}"
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("下载")
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun EngineChoiceCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier,
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
