package io.github.miniime.keyboard.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.miniime.keyboard.BuildConfig
import io.github.miniime.keyboard.MiniImeApplication
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.engine.ZenzaiStatus
import kotlinx.coroutines.launch

enum class AiRecommendationBannerState {
    HIDDEN,
    SETUP_MODEL,
    ENABLE_TOGGLE
}

fun resolveAiRecommendationState(
    settingsLoaded: Boolean,
    settings: ImeSettings,
    zenzaiStatus: ZenzaiStatus
): AiRecommendationBannerState {
    if (!settingsLoaded) return AiRecommendationBannerState.HIDDEN
    if (zenzaiStatus.isLoadingModel) return AiRecommendationBannerState.HIDDEN
    if (settings.aiConversionEnabled && zenzaiStatus.modelLoaded) {
        return AiRecommendationBannerState.HIDDEN
    }
    val hasConfiguredModel = !settings.aiModelPath.isNullOrBlank()
    // Avoid startup flicker while a configured model is queued to load on first open
    if (settings.aiConversionEnabled && hasConfiguredModel && zenzaiStatus.lastError == null) {
        return AiRecommendationBannerState.HIDDEN
    }
    return if (!settings.aiConversionEnabled &&
        (hasConfiguredModel || zenzaiStatus.modelLoaded) &&
        zenzaiStatus.lastError == null
    ) {
        AiRecommendationBannerState.ENABLE_TOGGLE
    } else {
        AiRecommendationBannerState.SETUP_MODEL
    }
}

class SettingsActivity : ComponentActivity() {

    companion object {
        const val EXTRA_INITIAL_ROUTE = "initial_route"
        const val EXTRA_PREFILL_DICT_READING = "prefill_dict_reading"
        const val EXTRA_PREFILL_DICT_WORD = "prefill_dict_word"
        const val EXTRA_CLOSE_ON_DICT_SAVE = "close_on_dict_save"
        const val FEEDBACK_FORM_URL =
            "https://docs.google.com/forms/d/e/1FAIpQLSfvdNNL2WTGU_RJIADFw6EIv3bsNA6kSZFKKI2jfEaJNu-GPA/viewform"
        const val RELEASES_URL =
            "https://github.com/mi7780606/mini_IME/releases"
        internal const val MAX_PREFILL_READING_CHARS = 64
        internal const val MAX_PREFILL_WORD_CHARS = 128
        private val VALID_ROUTES = setOf(
            "home", "typing", "ai", "learning", "gestures",
            "toolbar", "theme", "snippets", "dictionary", "backup"
        )

        internal fun sanitizeIntentPrefill(raw: String?, maxLength: Int): String {
            if (raw.isNullOrEmpty() || maxLength <= 0) return ""
            val cleaned = raw.filter { !it.isISOControl() }.trim()
            if (cleaned.length <= maxLength) return cleaned
            var end = maxLength
            if (end > 0 && Character.isHighSurrogate(cleaned[end - 1])) end--
            return cleaned.substring(0, end)
        }
    }

    private var requestedRoute by mutableStateOf("home")
    private var routeRequestNonce by mutableIntStateOf(0)
    private var prefillDictReading by mutableStateOf("")
    private var prefillDictWord by mutableStateOf("")
    private var closeOnDictSave by mutableStateOf(false)
    private var dictPrefillNonce by mutableIntStateOf(0)

    private fun applyDictionaryPrefillFromIntent(src: Intent?) {
        val word = sanitizeIntentPrefill(src?.getStringExtra(EXTRA_PREFILL_DICT_WORD), MAX_PREFILL_WORD_CHARS)
        val reading = sanitizeIntentPrefill(src?.getStringExtra(EXTRA_PREFILL_DICT_READING), MAX_PREFILL_READING_CHARS)
        val closeOnSave = src?.getBooleanExtra(EXTRA_CLOSE_ON_DICT_SAVE, false) ?: false
        if (word.isNotEmpty() || reading.isNotEmpty()) {
            prefillDictReading = reading
            prefillDictWord = word
            closeOnDictSave = closeOnSave
            dictPrefillNonce++
        } else {
            closeOnDictSave = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = intent?.getStringExtra(EXTRA_INITIAL_ROUTE)?.takeIf { it in VALID_ROUTES } ?: "home"
        requestedRoute = initial
        applyDictionaryPrefillFromIntent(intent)
        val app = application as MiniImeApplication

        setContent {
            val isDark = isSystemInDarkTheme()
            val colorScheme = if (isDark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = colorScheme) {
                MiniImeSettingsRoot(
                    app = app,
                    startRoute = initial,
                    pendingRoute = requestedRoute,
                    routeNonce = routeRequestNonce,
                    prefillDictReading = prefillDictReading,
                    prefillDictWord = prefillDictWord,
                    closeOnDictSave = closeOnDictSave,
                    dictPrefillNonce = dictPrefillNonce,
                    onExitActivity = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val route = intent.getStringExtra(EXTRA_INITIAL_ROUTE)?.takeIf { it in VALID_ROUTES } ?: "home"
        requestedRoute = route
        applyDictionaryPrefillFromIntent(intent)
        routeRequestNonce++
    }
}

@Composable
private fun MiniImeSettingsRoot(
    app: MiniImeApplication,
    startRoute: String,
    pendingRoute: String,
    routeNonce: Int,
    prefillDictReading: String,
    prefillDictWord: String,
    closeOnDictSave: Boolean,
    dictPrefillNonce: Int,
    onExitActivity: () -> Unit
) {
    val navController = rememberNavController()
    val settings by app.settingsRepository.settingsFlow.collectAsState()
    val scope = rememberCoroutineScope()

    val updateSettings: ((ImeSettings) -> ImeSettings) -> Unit = { transform ->
        scope.launch { app.settingsRepository.update(transform) }
    }
    val navigateBackOrExit: () -> Unit = {
        if (!navController.popBackStack()) {
            onExitActivity()
        }
    }

    LaunchedEffect(routeNonce) {
        if (routeNonce > 0) {
            navController.navigate(pendingRoute) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startRoute
    ) {
        composable("home") {
            SettingsHomeScreen(
                app = app,
                onEnableAi = { updateSettings { it.copy(aiConversionEnabled = true) } },
                onNavigate = { navController.navigate(it) }
            )
        }
        composable("typing") {
            TypingSettingsScreen(
                settings = settings,
                calibrationStore = app.touchCalibrationStore,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("ai") {
            AiConversionSettingsScreen(
                app = app,
                settings = settings,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("learning") {
            LearningAndPrivacyScreen(
                app = app,
                settings = settings,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("gestures") {
            GboardWuGesturesScreen(
                settings = settings,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("toolbar") {
            ToolbarAndUtilitiesScreen(
                settings = settings,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("theme") {
            ThemeCustomizationScreen(
                app = app,
                settings = settings,
                onUpdate = updateSettings,
                onBack = navigateBackOrExit
            )
        }
        composable("snippets") {
            SnippetsManagerScreen(
                app = app,
                onBack = navigateBackOrExit
            )
        }
        composable("dictionary") {
            UserDictionaryScreen(
                app = app,
                settings = settings,
                onUpdate = updateSettings,
                prefillReading = prefillDictReading,
                prefillWord = prefillDictWord,
                closeOnQuickSave = closeOnDictSave,
                prefillNonce = dictPrefillNonce,
                onQuickSavedExit = onExitActivity,
                onBack = navigateBackOrExit
            )
        }
        composable("backup") {
            BackupAndResetScreen(
                app = app,
                onBack = navigateBackOrExit
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHomeScreen(
    app: MiniImeApplication,
    onEnableAi: () -> Unit,
    onNavigate: (String) -> Unit
) {
    val context = LocalContext.current
    val engineStatus by app.engineManager.statusFlow.collectAsState()
    val zenzaiStatus by app.zenzaiAiEngine.status.collectAsState()
    val settings by app.settingsRepository.settingsFlow.collectAsState()
    var settingsLoaded by remember { mutableStateOf(app.settingsRepository.isLoaded()) }
    var testInputText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (!settingsLoaded) {
            app.settingsRepository.awaitLoaded()
            settingsLoaded = true
        }
    }

    val aiRecommendationState = resolveAiRecommendationState(
        settingsLoaded = settingsLoaded,
        settings = settings,
        zenzaiStatus = zenzaiStatus
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${stringResource(R.string.app_name)} 設定", fontWeight = FontWeight.Bold) }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "キーボードを有効化・切替",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "完全オフライン（通信権限なし）で動作する日本語・英語キーボードです。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                            }) {
                                Text("IME設定を開く")
                            }
                            OutlinedButton(onClick = {
                                val imm = context.getSystemService(InputMethodManager::class.java)
                                imm?.showInputMethodPicker()
                            }) {
                                Text("キーボード切替")
                            }
                        }
                    }
                }
            }

            if (aiRecommendationState != AiRecommendationBannerState.HIDDEN) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        ),
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = when (aiRecommendationState) {
                                        AiRecommendationBannerState.ENABLE_TOGGLE -> "AI 変換がオフになっています"
                                        else -> "AI 変換の適用をおすすめします"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                            Text(
                                text = when (aiRecommendationState) {
                                    AiRecommendationBannerState.ENABLE_TOGGLE ->
                                        "AI モデルは読み込み済みです。AI 変換をオンにすると、文脈に合わせた自然な変換や高精度なライブ変換が有効になります。"
                                    else ->
                                        "現在は通常変換（Mozc）のみで動作しています。完全オフラインの AI モデル（GGUF）を適用すると、文脈に沿った自然な変換や高精度なライブ変換が使えます。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                when (aiRecommendationState) {
                                    AiRecommendationBannerState.ENABLE_TOGGLE -> {
                                        Button(onClick = onEnableAi) {
                                            Text("AI 変換をオンにする")
                                        }
                                        OutlinedButton(onClick = { onNavigate("ai") }) {
                                            Text("設定を開く")
                                        }
                                    }
                                    else -> {
                                        Button(onClick = { onNavigate("ai") }) {
                                            Text("AI モデルを設定する")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (engineStatus.isNativeMozcActive) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (engineStatus.isNativeMozcActive) {
                                "日本語変換エンジン: Mozc 稼働中"
                            } else {
                                "日本語変換エンジン: 内蔵エンジン稼働中"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = when {
                                zenzaiStatus.isLoadingModel ->
                                    "AI 変換: モデル読込中..."
                                zenzaiStatus.modelLoaded && settings.aiConversionEnabled ->
                                    "AI 変換: 稼働中（${zenzaiStatus.modelDisplayName ?: "GGUF"}）"
                                zenzaiStatus.modelLoaded || !settings.aiModelPath.isNullOrBlank() ->
                                    "AI 変換: オフ（モデル設定済み）"
                                else ->
                                    "AI 変換: 未設定（AI・ライブ変換からモデルを選択）"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = testInputText,
                    onValueChange = { testInputText = it },
                    label = { Text("試し打ちエリア") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )
            }

            item {
                HomeCategoryLabel("入力と変換")
                Card {
                    Column {
                        NavMenuRow(
                            icon = Icons.Default.Keyboard,
                            title = "入力・変換",
                            subtitle = "配列設定（12キー / QWERTY）・フリック感度・予測候補・誤入力防止・英語入力",
                            onClick = { onNavigate("typing") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.AutoAwesome,
                            title = "AI・ライブ変換",
                            subtitle = "端末内 AI 変換・ライブ変換・モデル管理・表示カスタマイズ",
                            onClick = { onNavigate("ai") }
                        )
                    }
                }
            }

            item {
                HomeCategoryLabel("操作と外観")
                Card {
                    Column {
                        NavMenuRow(
                            icon = Icons.Default.Gesture,
                            title = "ジェスチャー・ショートカット",
                            subtitle = "スペースバーカーソル移動・スワイプ削除・長押し編集・フリック濁音（実験的）",
                            onClick = { onNavigate("gestures") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.Build,
                            title = "ツールバー・便利機能",
                            subtitle = "表示ツールの並び替え・クリップボード・Web 検索",
                            onClick = { onNavigate("toolbar") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.Palette,
                            title = "外観・レイアウト",
                            subtitle = "テーマ・高さ・キー枠線・フリック表示・背景画像",
                            onClick = { onNavigate("theme") }
                        )
                    }
                }
            }

            item {
                HomeCategoryLabel("辞書・学習・データ")
                Card {
                    Column {
                        NavMenuRow(
                            icon = Icons.Default.Book,
                            title = "ユーザー辞書",
                            subtitle = "単語登録・TSV / ZIP 辞書のインポートとエクスポート",
                            onClick = { onNavigate("dictionary") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.AutoMirrored.Filled.Notes,
                            title = "定型文・スニペット",
                            subtitle = "よく使うフレーズの登録・編集・削除",
                            onClick = { onNavigate("snippets") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.History,
                            title = "変換学習・プライバシー",
                            subtitle = "変換履歴の学習・修正学習・プライベートモード・履歴クリア",
                            onClick = { onNavigate("learning") }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.Backup,
                            title = "バックアップ・初期化",
                            subtitle = "全設定・定型文・辞書・学習履歴の一括バックアップと復元",
                            onClick = { onNavigate("backup") }
                        )
                    }
                }
            }

            item {
                HomeCategoryLabel("サポート・アップデート")
                Card {
                    Column {
                        NavMenuRow(
                            icon = Icons.Default.SystemUpdate,
                            title = "アップデート情報を確認",
                            subtitle = "現在 v${BuildConfig.VERSION_NAME} ・ GitHub Releases で最新バージョンや更新内容を確認（外部ブラウザ）",
                            trailingExternal = true,
                            onClick = { openExternalUrl(context, SettingsActivity.RELEASES_URL) }
                        )
                        HorizontalDivider()
                        NavMenuRow(
                            icon = Icons.Default.Feedback,
                            title = "匿名フィードバック / 感想を送る",
                            subtitle = "不具合報告や要望・感想を匿名フォームから送信（外部ブラウザ・自動送信なし）",
                            trailingExternal = true,
                            onClick = { openExternalUrl(context, SettingsActivity.FEEDBACK_FORM_URL) }
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

private fun openExternalUrl(context: Context, url: String) {
    val opened = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    if (!opened) {
        Toast.makeText(context, "外部ブラウザを開けませんでした", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun HomeCategoryLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp)
    )
}

@Composable
private fun NavMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingExternal: Boolean = false,
    onClick: () -> Unit
) {
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null) },
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall) },
        trailingContent = if (trailingExternal) {
            {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "外部ブラウザで開く",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            null
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSubScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                }
            )
        }
    ) { padding ->
        content(Modifier.fillMaxSize().padding(padding))
    }
}

@Composable
fun SwitchSettingRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
                )
            }
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun SliderSettingRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    formatLabel: ((Float) -> String)? = null,
    onLiveValueChange: ((Float) -> Unit)? = null,
    onValueChange: (Float) -> Unit
) {
    var localValue by remember(value) { mutableFloatStateOf(value) }
    var lastCommitMs by remember { mutableLongStateOf(0L) }
    val displayLabel = if (formatLabel != null) formatLabel(localValue) else valueLabel

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f).padding(end = 12.dp)
            )
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = localValue,
            onValueChange = { next ->
                localValue = next
                onLiveValueChange?.invoke(next)
                // When formatLabel renders live values locally, defer DataStore writes until drag finishes
                // (eliminates per-frame DataStore I/O and full-screen recomposition stutter!).
                if (formatLabel == null) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastCommitMs >= 240L) {
                        lastCommitMs = now
                        onValueChange(next)
                    }
                }
            },
            onValueChangeFinished = {
                lastCommitMs = android.os.SystemClock.uptimeMillis()
                onValueChange(localValue)
            },
            valueRange = valueRange
        )
    }
}

@Composable
fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)
    )
}

@Composable
fun ExpandableSettingsSection(
    title: String,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "閉じる" else "開く",
                tint = MaterialTheme.colorScheme.primary
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}
