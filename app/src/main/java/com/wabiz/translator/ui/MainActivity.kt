package com.wabiz.translator.ui

import android.Manifest
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wabiz.translator.BuildConfig
import com.wabiz.translator.TranslatorApplication
import com.wabiz.translator.data.SupportedLanguages
import com.wabiz.translator.data.TranslatorSettings
import com.wabiz.translator.license.LicenseState
import com.wabiz.translator.service.KeepAliveService
import com.wabiz.translator.service.WhatsAppTranslatorService
import com.wabiz.translator.ui.theme.WABizTranslatorTheme
import com.wabiz.translator.ui.theme.WhatsAppDeepGreen
import com.wabiz.translator.util.AppUpdater
import com.wabiz.translator.util.PermissionUtils
import com.wabiz.translator.util.ReleaseUpdateInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as TranslatorApplication

        setContent {
            WABizTranslatorTheme {
                MainScreen(app = app)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(app: TranslatorApplication) {
    val licenseState by app.licenseManager.state.collectAsState()
    val settings by app.settingsRepository.settings.collectAsState()
    val serviceRunning by WhatsAppTranslatorService.isRunning.collectAsState()

    // Immediately verify active license on app launch so kicked/expired devices lock promptly
    LaunchedEffect(licenseState.sessionToken) {
        if (licenseState.isUsable) {
            app.licenseManager.verifyHeartbeat(force = true)
        }
    }

    LaunchedEffect(licenseState.expiresAt, licenseState.status) {
        val expiry = licenseState.expiresAt ?: return@LaunchedEffect
        if (licenseState.isUsable) {
            kotlinx.coroutines.delay((expiry - System.currentTimeMillis()).coerceAtLeast(1L))
            // Re-evaluate the current license, including any renewal received while waiting.
            app.licenseManager.isUsableNow
        }
    }

    if (!licenseState.isUsable) {
        LicenseActivationScreen(app = app, licenseState = licenseState)
        return
    }

    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "WA 商务实时翻译",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} · ${settings.engineType.displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = WhatsAppDeepGreen,
                    titleContentColor = Color.White
                )
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Dashboard, contentDescription = null) },
                    label = { Text("控制台") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                    label = { Text("翻译引擎") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Palette, contentDescription = null) },
                    label = { Text("外观与偏好") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> DashboardTab(
                    app = app,
                    settings = settings,
                    licenseState = licenseState,
                    serviceRunning = serviceRunning
                )
                1 -> EngineSettingsTab(app = app, settings = settings)
                2 -> AppearanceTab(app = app, settings = settings)
            }
        }
    }
}

@Composable
private fun DashboardTab(
    app: TranslatorApplication,
    settings: TranslatorSettings,
    licenseState: LicenseState,
    serviceRunning: Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var accessibilityGranted by remember {
        mutableStateOf(PermissionUtils.isAccessibilityServiceEnabled(context))
    }
    var overlayGranted by remember {
        mutableStateOf(PermissionUtils.canDrawOverlays(context))
    }
    var batteryIgnored by remember {
        mutableStateOf(PermissionUtils.isIgnoringBatteryOptimizations(context))
    }
    var micGranted by remember {
        mutableStateOf(PermissionUtils.hasRecordAudioPermission(context))
    }
    var cacheCount by remember { mutableIntStateOf(0) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        if (!granted) {
            Toast.makeText(context, "未授予录音权限，请在系统应用权限中开启麦克风", Toast.LENGTH_SHORT).show()
        }
    }

    // Sandbox test state
    var sampleInput by remember {
        mutableStateOf("Hello, what is your best FOB price and lead time for 500 pcs?")
    }
    var sampleResult by remember { mutableStateOf<String?>(null) }
    var isTestingSample by remember { mutableStateOf(false) }

    // Online OTA update state
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    var updateStatusMessage by remember { mutableStateOf<String?>(null) }
    var isDownloadingApk by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadProgressLabel by remember { mutableStateOf("") }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }

    // Silently check GitHub Releases once on app start
    LaunchedEffect(Unit) {
        val silentRes = AppUpdater.checkForUpdate()
        silentRes.onSuccess { info ->
            if (info.hasUpdate) {
                updateInfo = info
                updateStatusMessage = "发现新版本 v${info.versionName}，可点击下方按钮在线更新"
            }
        }
    }

    // Refresh permissions & cache count whenever returning to the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityGranted = PermissionUtils.isAccessibilityServiceEnabled(context)
                overlayGranted = PermissionUtils.canDrawOverlays(context)
                batteryIgnored = PermissionUtils.isIgnoringBatteryOptimizations(context)
                micGranted = PermissionUtils.hasRecordAudioPermission(context)
                if (WhatsAppTranslatorService.isRunning.value) {
                    KeepAliveService.start(context)
                }
                scope.launch {
                    app.licenseManager.verifyHeartbeat(force = false)
                    cacheCount = withContext(Dispatchers.IO) { app.translationCache.count() }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isAccessibilityZombie = accessibilityGranted && !serviceRunning
    val isReady = serviceRunning && overlayGranted

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Master status card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (isReady && settings.enabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                }
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isReady && settings.enabled -> Color(0xFF25D366)
                                        isAccessibilityZombie -> Color(0xFFFF9800)
                                        isReady -> Color(0xFFFFB300)
                                        else -> Color(0xFFE53935)
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = when {
                                    isReady && settings.enabled -> "实时翻译运行中"
                                    isAccessibilityZombie -> "无障碍进程被系统断开"
                                    isReady -> "实时翻译已暂停"
                                    else -> "请先完成下方权限开启"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    isAccessibilityZombie -> "系统开关虽亮但后台已休眠，请点下方「去重开」关闭再打开一次"
                                    else -> "打开 WhatsApp Business 聊天或通话即自动生效"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isAccessibilityZombie) Color(0xFFE65100) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = { enabled ->
                            app.settingsRepository.update { it.copy(enabled = enabled) }
                        }
                    )
                }

                Button(
                    onClick = {
                        val launched = PermissionUtils.openWhatsAppBusiness(context)
                        if (!launched) {
                            Toast.makeText(
                                context,
                                "未检测到 WhatsApp Business，请先在手机安装",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Launch,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("启动 WhatsApp Business")
                }

                OutlinedButton(
                    onClick = {
                        if (!micGranted) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            return@OutlinedButton
                        }
                        val opened = WhatsAppTranslatorService.openCallTranslator()
                        if (!opened) {
                            Toast.makeText(
                                context,
                                "请先开启下方的「无障碍服务权限」和「悬浮窗权限」",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhoneInTalk,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("打开实时通话翻译浮窗（免提同传）")
                }
            }
        }

        // Permissions checklist card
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
                    text = "必需权限配置（免 Root）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                PermissionRow(
                    icon = Icons.Rounded.Translate,
                    title = "1. 无障碍服务权限（核心）",
                    description = if (isAccessibilityZombie) {
                        "⚠ 系统开关已开但服务被清理，请关闭再重新开启一次（新版已加入后台防杀守护）"
                    } else {
                        "检测 WhatsApp Business 聊天气泡与输入框文本"
                    },
                    granted = serviceRunning,
                    grantedLabel = "运行中",
                    actionLabel = if (isAccessibilityZombie) "去重开" else "去开启",
                    onClick = { PermissionUtils.openAccessibilitySettings(context) }
                )

                HorizontalDivider()

                PermissionRow(
                    icon = Icons.Rounded.Layers,
                    title = "2. 悬浮窗显示权限（核心）",
                    description = "在气泡下方贴合展示译文与快捷回复翻译按钮",
                    granted = overlayGranted,
                    actionLabel = "去授权",
                    onClick = { PermissionUtils.openOverlaySettings(context) }
                )

                HorizontalDivider()

                PermissionRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "3. 忽略电池优化（推荐）",
                    description = "防止小米/华为/OPPO/vivo 等系统后台清理插件",
                    granted = batteryIgnored,
                    actionLabel = "去设置",
                    onClick = { PermissionUtils.openBatteryOptimizationSettings(context) }
                )

                HorizontalDivider()

                PermissionRow(
                    icon = Icons.Rounded.Mic,
                    title = "4. 麦克风录音权限（通话翻译）",
                    description = "用于免提通话实时听译对方声音与语音说中文回复",
                    granted = micGranted,
                    actionLabel = "去授权",
                    onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
            }
        }

        // Quick translation sandbox test card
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
                    text = "翻译效果快速试测",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                OutlinedTextField(
                    value = sampleInput,
                    onValueChange = { sampleInput = it },
                    label = { Text("输入外语或中文测试当前引擎") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                isTestingSample = true
                                sampleResult = null
                                val res = app.translationManager.translateIncoming(sampleInput)
                                isTestingSample = false
                                sampleResult = res.fold(
                                    onSuccess = { tr ->
                                        if (tr == null) {
                                            "无需翻译（已是您的母语或不含有效文字）"
                                        } else {
                                            val tag = if (tr.fromCache) "缓存" else tr.engineUsed.shortLabel
                                            "[${SupportedLanguages.shortLabelFor(tr.detectedSourceLang)}→中 · $tag]\n${tr.translatedText}"
                                        }
                                    },
                                    onFailure = { "翻译失败：${it.message}" }
                                )
                                cacheCount = withContext(Dispatchers.IO) { app.translationCache.count() }
                            }
                        },
                        enabled = !isTestingSample && sampleInput.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("收消息→译中文", maxLines = 1)
                    }

                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                isTestingSample = true
                                sampleResult = null
                                val target = if (settings.replyTargetLanguage == SupportedLanguages.AUTO_FOLLOW_CONTACT) {
                                    settings.fallbackReplyLanguage
                                } else {
                                    settings.replyTargetLanguage
                                }
                                val res = app.translationManager.translateOutgoing(sampleInput, target)
                                isTestingSample = false
                                sampleResult = res.fold(
                                    onSuccess = { tr ->
                                        val tag = if (tr.fromCache) "缓存" else tr.engineUsed.shortLabel
                                        "[回复→${SupportedLanguages.shortLabelFor(target)} · $tag]\n${tr.translatedText}"
                                    },
                                    onFailure = { "翻译失败：${it.message}" }
                                )
                                cacheCount = withContext(Dispatchers.IO) { app.translationCache.count() }
                            }
                        },
                        enabled = !isTestingSample && sampleInput.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("发消息→译外语", maxLines = 1)
                    }
                }

                if (isTestingSample) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在翻译（离线模式首次会自动下载语言包）...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                sampleResult?.let { result ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp)
                    ) {
                        Text(text = result, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        // Usage tip & cache card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    ) {
                        Text(
                            text = "本地译文缓存",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "已缓存 $cacheCount 条译文（相同对话不再重复请求 API）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { app.translationCache.clear() }
                                cacheCount = 0
                                Toast.makeText(context, "已清空本地翻译缓存", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("清空", maxLines = 1)
                    }
                }

                HorizontalDivider()

                Text(
                    text = "使用小贴士：\n" +
                        "• 收消息：进入聊天界面自动原位翻译外语气泡，不遮挡相邻消息；点右下角浮条「原文」可随时切换看原文。\n" +
                        "• 发消息：在输入框打中文后点「译→EN」一键翻外语回填（支持「撤回」中文，点「⚙」可切引擎/语言/打开通话翻译）。\n" +
                        "• 防断连：已内置静默前台保活守护，建议同时在多任务列表锁定本应用并忽略电池优化。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // License status card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "已激活 · 单设备在线保护中",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "密钥：${licenseState.maskedKey()}" +
                                    if (licenseState.note.isNotBlank()) "（${licenseState.note}）" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val expiryText = licenseState.expiresAt?.let { ts ->
                                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                "到期时间：${fmt.format(Date(ts))}"
                            } ?: "有效期：永久有效"
                            Text(
                                text = expiryText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    OutlinedButton(
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        onClick = {
                            scope.launch {
                                app.licenseManager.logout()
                                Toast.makeText(context, "已退出本机授权", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("退出", maxLines = 1)
                    }
                }
            }
        }

        // Online App Update card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (updateInfo?.hasUpdate == true) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surface
                }
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    ) {
                        Text(
                            text = "在线检查更新",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "当前版本：v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    OutlinedButton(
                        enabled = !isCheckingUpdate && !isDownloadingApk,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        onClick = {
                            scope.launch {
                                isCheckingUpdate = true
                                updateStatusMessage = "正在连接 GitHub 检查最新版本..."
                                val res = AppUpdater.checkForUpdate()
                                isCheckingUpdate = false
                                res.fold(
                                    onSuccess = { info ->
                                        updateInfo = info
                                        updateStatusMessage = if (info.hasUpdate) {
                                            "发现新版本 v${info.versionName}（约 ${"%.1f".format(info.apkSizeBytes / 1024f / 1024f)} MB）"
                                        } else {
                                            "当前已是最新版本 (v${BuildConfig.VERSION_NAME})"
                                        }
                                    },
                                    onFailure = { err ->
                                        updateStatusMessage = err.message ?: "检查更新失败，请确认网络/代理可用"
                                    }
                                )
                            }
                        }
                    ) {
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (isCheckingUpdate) "检查中" else "检查更新", maxLines = 1)
                    }
                }

                updateStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (updateInfo?.hasUpdate == true) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (updateInfo?.hasUpdate == true) FontWeight.SemiBold else FontWeight.Normal
                    )
                }

                val available = updateInfo
                if (available != null && available.hasUpdate) {
                    if (available.releaseNotes.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = available.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (isDownloadingApk) {
                        LinearProgressIndicator(
                            progress = { downloadProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = downloadProgressLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (downloadedApkFile != null && downloadedApkFile!!.exists()) {
                        Button(
                            onClick = {
                                if (!AppUpdater.canRequestPackageInstalls(context)) {
                                    Toast.makeText(
                                        context,
                                        "请先开启「允许安装未知应用」，开启后返回再点一次即可安装",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    AppUpdater.openUnknownAppSourcesSettings(context)
                                } else {
                                    AppUpdater.launchApkInstaller(context, downloadedApkFile!!)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("立即安装已下载的 v${available.versionName}")
                        }
                    } else {
                        Button(
                            onClick = {
                                scope.launch {
                                    isDownloadingApk = true
                                    downloadProgress = 0f
                                    downloadProgressLabel = "正在连接下载服务器..."
                                    val dlRes = AppUpdater.downloadApk(
                                        context = context,
                                        release = available,
                                        onProgress = { done, total ->
                                            scope.launch {
                                                val denom = if (total > 0L) total else available.apkSizeBytes
                                                if (denom > 0L) {
                                                    val p = (done.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                                                    downloadProgress = p
                                                    downloadProgressLabel = "正在下载：${(p * 100).toInt()}% (${"%.1f".format(done / 1024f / 1024f)} / ${"%.1f".format(denom / 1024f / 1024f)} MB)"
                                                } else {
                                                    downloadProgressLabel = "已下载 ${"%.1f".format(done / 1024f / 1024f)} MB..."
                                                }
                                            }
                                        }
                                    )
                                    isDownloadingApk = false
                                    dlRes.fold(
                                        onSuccess = { apkFile ->
                                            downloadedApkFile = apkFile
                                            updateStatusMessage = "下载完成！正在拉起安装界面..."
                                            if (!AppUpdater.canRequestPackageInstalls(context)) {
                                                Toast.makeText(
                                                    context,
                                                    "请开启「允许安装未知应用」后返回点击安装",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                                AppUpdater.openUnknownAppSourcesSettings(context)
                                            } else {
                                                AppUpdater.launchApkInstaller(context, apkFile)
                                            }
                                        },
                                        onFailure = { err ->
                                            updateStatusMessage = "下载失败：${err.message}"
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("下载并更新至 v${available.versionName}")
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    grantedLabel: String = "已开启",
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (granted) {
            Text(
                text = grantedLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        } else {
            FilledTonalButton(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(actionLabel, maxLines = 1)
            }
        }
    }
}
