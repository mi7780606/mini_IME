package io.github.miniime.keyboard.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miniime.keyboard.MiniImeApplication
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.RecommendedAiModel
import io.github.miniime.keyboard.data.RecommendedAiModelCatalog
import io.github.miniime.keyboard.data.ZenzaiPromptFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private class OpenGgufFromDownloadsContract : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // Open directly inside the device's Downloads folder so freshly downloaded .gguf files appear immediately
            putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload")
            )
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiConversionSettingsScreen(
    app: MiniImeApplication,
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zenzaiStatus by app.zenzaiAiEngine.status.collectAsState()

    var isImporting by remember { mutableStateOf(false) }
    var importFeedback by remember { mutableStateOf<String?>(null) }
    var pendingDownloadModel by remember { mutableStateOf<RecommendedAiModel?>(null) }

    // Live on-device conversion tester state
    var testContext by remember { mutableStateOf("今日は天気がいいので") }
    var testReading by remember { mutableStateOf("こうえんにさんぽにいきたい") }
    var testOutput by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    val ggufPicker = rememberLauncherForActivityResult(
        contract = OpenGgufFromDownloadsContract()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Run copy + verification in app.appScope so navigating Back mid-import never corrupts the model state
        isImporting = true
        importFeedback = "GGUF モデルをコピー・検証中..."
        pendingDownloadModel = null
        app.appScope.launch {
            val fileName = resolveDisplayName(context, uri)
            val result = app.zenzaiAiEngine.importModelFromUri(uri, fileName)
            result.onSuccess { imported ->
                app.settingsRepository.update {
                    it.copy(
                        aiConversionEnabled = true,
                        aiModelPath = imported.filePath,
                        aiModelDisplayName = imported.displayName,
                        aiPromptFormat = imported.detectedFormat
                    )
                }
                // Force reload even when re-importing a GGUF file with the exact same filename
                app.notifyAiModelFileReplaced()
                val sizeMb = imported.sizeBytes / (1024.0 * 1024.0)
                withContext(Dispatchers.Main) {
                    isImporting = false
                    importFeedback = "インポート完了: ${imported.displayName} (${String.format(Locale.US, "%.1f", sizeMb)} MB)"
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    isImporting = false
                    importFeedback = "インポート失敗: ${err.message ?: "不明なエラー"}"
                }
            }
        }
    }

    val openBrowserUrl: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(context, "ブラウザを開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    SettingsSubScaffold(title = "AI・ライブ変換", onBack = onBack) { modifier ->
        LazyColumn(modifier = modifier) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (zenzaiStatus.modelLoaded && settings.aiConversionEnabled) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = when {
                                    zenzaiStatus.isLoadingModel -> "AI モデル読込中..."
                                    zenzaiStatus.modelLoaded && settings.aiConversionEnabled -> "端末内 AI 変換: 稼働中"
                                    zenzaiStatus.modelLoaded -> "端末内 AI 変換: オフ（モデル読込済み）"
                                    !zenzaiStatus.libraryLoaded -> "AI 推論エンジン未配置"
                                    settings.aiModelPath == null -> "AI モデル未設定"
                                    else -> "待機中"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (zenzaiStatus.isLoadingModel || isImporting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }

                        if (!settings.aiModelDisplayName.isNullOrBlank()) {
                            val sizeMb = zenzaiStatus.modelSizeBytes / (1024.0 * 1024.0)
                            val sizeText = if (zenzaiStatus.modelSizeBytes > 0L) {
                                " (${String.format(Locale.US, "%.1f", sizeMb)} MB)"
                            } else {
                                ""
                            }
                            Text(
                                text = "モデル: ${settings.aiModelDisplayName}$sizeText",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (!zenzaiStatus.lastError.isNullOrBlank()) {
                            Text(
                                text = zenzaiStatus.lastError!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (!importFeedback.isNullOrBlank()) {
                            Text(
                                text = importFeedback!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            item {
                SwitchSettingRow(
                    title = "AI 変換を有効化",
                    subtitle = "入力中の読みと前の文脈から、端末内でリアルタイムに自然な変換候補を提案します（パスワード欄では自動停止）",
                    checked = settings.aiConversionEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(aiConversionEnabled = v) } }
                )
            }

            item {
                SwitchSettingRow(
                    title = "ライブ変換（リアルタイム変換）",
                    subtitle = "入力欄はひらがなのまま上段バーでリアルタイム変換し、確定やキーボード終了時に変換結果を反映します（ツールバーからも切替可能）",
                    checked = settings.liveConversionEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(liveConversionEnabled = v) } }
                )
            }

            if (settings.liveConversionEnabled) {
                item {
                    SwitchSettingRow(
                        title = "入力欄へリアルタイムに事前反映",
                        subtitle = "アプリ側の送信ボタンでそのまま送信したいときに便利です（入力停止後に落ち着いて反映・ツールバーからも切替可能）",
                        checked = settings.liveConversionMirrorToEditor,
                        onCheckedChange = { v -> onUpdate { it.copy(liveConversionMirrorToEditor = v) } }
                    )
                }
                item {
                    SwitchSettingRow(
                        title = "AI 変換を専用の上段バーに表示（2段表示）",
                        subtitle = if (settings.aiConversionEnabled) {
                            "ライブ変換オン時に AI 変換結果（事前反映オン時はひらがな）を専用の上段バーへ表示します"
                        } else {
                            "※「AI 変換を有効化」をオンにすると利用できます"
                        },
                        checked = settings.aiDedicatedTopRowEnabled,
                        enabled = settings.aiConversionEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(aiDedicatedTopRowEnabled = v) } }
                    )
                }
                item {
                    SwitchSettingRow(
                        title = "ライブ変換に学習内容を反映",
                        subtitle = if (settings.learningEnabled) {
                            "繰り返し選んだ短い単語や修正した変換を、ライブ変換の結果にも優先反映します"
                        } else {
                            "※「変換学習・プライバシー」で学習を有効にすると利用できます"
                        },
                        checked = settings.liveConversionLearningEnabled,
                        enabled = settings.learningEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(liveConversionLearningEnabled = v) } }
                    )
                }
            }

            item { HorizontalDivider(); SectionHeader("AI モデル管理（完全オフライン）") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Mini IME は通信権限を持たない完全オフライン設計です。\n① 下のおすすめモデルをブラウザでダウンロード → ②「ダウンロードした GGUF を選択」から取り込むだけで使えます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    RecommendedAiModelCatalog.models.forEach { preset ->
                        val isCurrent = (zenzaiStatus.modelSizeBytes > 0L && zenzaiStatus.modelSizeBytes == preset.exactSizeBytes) ||
                            settings.aiModelDisplayName == preset.displayName
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                            border = BorderStroke(
                                width = if (isCurrent) 1.5.dp else 1.dp,
                                color = if (isCurrent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = preset.badge,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = preset.sizeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.weight(1f))
                                    if (isCurrent) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "使用中",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "使用中",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = preset.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            pendingDownloadModel = preset
                                            openBrowserUrl(preset.downloadUrl)
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("ブラウザでダウンロード")
                                    }
                                    TextButton(onClick = { openBrowserUrl(preset.repoUrl) }) {
                                        Text("配布ページ")
                                    }
                                }
                            }
                        }
                    }

                    pendingDownloadModel?.let { pending ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "「${pending.displayName}」のダウンロードをブラウザで開始しました。完了したら下のボタンからダウンロードした ggml-model-Q8_0.gguf を選択してください。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = !isImporting,
                            onClick = { ggufPicker.launch(Unit) }
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("ダウンロードした GGUF を選択")
                        }
                        if (!settings.aiModelPath.isNullOrBlank()) {
                            OutlinedButton(
                                enabled = !isImporting,
                                onClick = {
                                    scope.launch {
                                        app.zenzaiAiEngine.deleteImportedModel(settings.aiModelPath)
                                        onUpdate {
                                            it.copy(
                                                aiConversionEnabled = false,
                                                aiModelPath = null,
                                                aiModelDisplayName = null
                                            )
                                        }
                                        importFeedback = "インポート済みモデルを削除しました"
                                    }
                                }
                            ) {
                                Text("モデルを削除")
                            }
                        }
                    }
                }
            }

            item {
                HorizontalDivider()
                ExpandableSettingsSection(
                    title = "詳細設定・表示カスタマイズ・テスト",
                    subtitle = "文字色・待機時間・モデル形式・動作テスト"
                ) {
                    val twoTierActive = settings.aiConversionEnabled && settings.liveConversionEnabled && settings.aiDedicatedTopRowEnabled
                    if (!twoTierActive) {
                        SwitchSettingRow(
                            title = "AI 候補を予測バーの先頭に表示",
                            subtitle = "オフにすると通常変換の最優先候補のすぐ右（2番目）に表示します",
                            checked = settings.aiCandidateInsertTop,
                            onCheckedChange = { v -> onUpdate { it.copy(aiCandidateInsertTop = v) } }
                        )
                    }

                    SwitchSettingRow(
                        title = "AI 候補の文字色を変える",
                        subtitle = "オンにすると AI 変換候補のテキストを好みの色で表示します",
                        checked = settings.aiHighlightColorEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(aiHighlightColorEnabled = v) } }
                    )

                    val activeAiColor = if (!settings.aiHighlightColorEnabled) {
                        Color(0xFFF3F3F7)
                    } else if (settings.aiHighlightColorArgb != 0L) {
                        Color(settings.aiHighlightColorArgb.toInt())
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        if (settings.aiDedicatedTopRowEnabled && settings.liveConversionEnabled) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1F1F24))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (settings.liveConversionMirrorToEditor) "こうえんにさんぽにいきたい" else "公園に散歩に行きたい",
                                        color = activeAiColor,
                                        fontSize = 15.5.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        fontWeight = FontWeight.Normal
                                    )
                                }
                                HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(text = "公園", color = Color(0xFFF3F3F7), fontSize = 15.5.sp, maxLines = 1, softWrap = false)
                                    Box(modifier = Modifier.width(1.dp).height(18.dp).background(Color.White.copy(alpha = 0.22f)))
                                    Text(text = "講演", color = Color(0xFFF3F3F7), fontSize = 15.5.sp, maxLines = 1, softWrap = false)
                                    Box(modifier = Modifier.width(1.dp).height(18.dp).background(Color.White.copy(alpha = 0.22f)))
                                    Text(text = "こうえん", color = Color(0xFFF3F3F7), fontSize = 15.5.sp, maxLines = 1, softWrap = false)
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1F1F24))
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "公園に散歩に行きたい",
                                    color = activeAiColor,
                                    fontSize = 15.5.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    fontWeight = FontWeight.Normal
                                )
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(18.dp)
                                        .background(Color.White.copy(alpha = 0.22f))
                                )
                                Text(
                                    text = "公園",
                                    color = Color(0xFFF3F3F7),
                                    fontSize = 15.5.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(18.dp)
                                        .background(Color.White.copy(alpha = 0.22f))
                                )
                                Text(
                                    text = "講演",
                                    color = Color(0xFFF3F3F7),
                                    fontSize = 15.5.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    if (settings.aiHighlightColorEnabled) {
                        var hexInput by remember(settings.aiHighlightColorArgb) {
                            mutableStateOf(
                                if (settings.aiHighlightColorArgb == 0L) ""
                                else String.format(Locale.US, "#%06X", settings.aiHighlightColorArgb.toInt() and 0xFFFFFF)
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val swatches = listOf(
                                0xFF60A5FAL to Color(0xFF60A5FA),
                                0xFF38BDF8L to Color(0xFF38BDF8),
                                0L to MaterialTheme.colorScheme.primary,
                                0xFFA78BFAL to Color(0xFFA78BFA),
                                0xFFFF70A6L to Color(0xFFFF70A6),
                                0xFF34D399L to Color(0xFF34D399),
                                0xFFFBBF24L to Color(0xFFFBBF24),
                                0xFFFB923CL to Color(0xFFFB923C),
                                0xFFFB7185L to Color(0xFFFB7185)
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                swatches.forEach { (argb, swatchColor) ->
                                    val isSelected = settings.aiHighlightColorArgb == argb
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(swatchColor)
                                            .border(
                                                width = if (isSelected) 2.5.dp else 1.dp,
                                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Gray.copy(alpha = 0.45f),
                                                shape = CircleShape
                                            )
                                            .clickable { onUpdate { it.copy(aiHighlightColorArgb = argb) } },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "選択中",
                                                tint = if (argb == 0xFFFBBF24L) Color.Black else Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = hexInput,
                                onValueChange = { raw ->
                                    hexInput = raw
                                    val cleaned = raw.trim().removePrefix("#")
                                    if (cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                        cleaned.toLongOrNull(16)?.let { rgb ->
                                            onUpdate { it.copy(aiHighlightColorArgb = 0xFF000000L or rgb) }
                                        }
                                    } else if (cleaned.isEmpty()) {
                                        onUpdate { it.copy(aiHighlightColorArgb = 0L) }
                                    }
                                },
                                label = { Text("カスタムHEXカラー（例: #60A5FA、空欄でテーマ自動）") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "モデル形式（通常は自動判定されます）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ZenzaiPromptFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = settings.aiPromptFormat == fmt,
                                    onClick = { onUpdate { it.copy(aiPromptFormat = fmt) } },
                                    label = { Text(fmt.label) }
                                )
                            }
                        }
                    }

                    SliderSettingRow(
                        title = "AI 変換の待ち時間",
                        valueLabel = "${settings.aiDebounceMs} ms",
                        value = settings.aiDebounceMs.toFloat(),
                        valueRange = 50f..400f,
                        formatLabel = { "${it.roundToInt()} ms" },
                        onValueChange = { v -> onUpdate { it.copy(aiDebounceMs = v.roundToInt()) } }
                    )
                    if (settings.liveConversionEnabled && settings.liveConversionMirrorToEditor) {
                        SliderSettingRow(
                            title = "事前反映の落ち着き待ち（ちらつき防止）",
                            valueLabel = "${settings.liveMirrorSettleDelayMs} ms",
                            value = settings.liveMirrorSettleDelayMs.toFloat(),
                            valueRange = 0f..500f,
                            formatLabel = { "${it.roundToInt()} ms" },
                            onValueChange = { v -> onUpdate { it.copy(liveMirrorSettleDelayMs = v.roundToInt()) } }
                        )
                    }
                    SliderSettingRow(
                        title = "処理スレッド数",
                        valueLabel = "${settings.aiThreads} スレッド",
                        value = settings.aiThreads.toFloat(),
                        valueRange = 1f..8f,
                        formatLabel = { "${it.roundToInt()} スレッド" },
                        onValueChange = { v -> onUpdate { it.copy(aiThreads = v.roundToInt()) } }
                    )
                    SliderSettingRow(
                        title = "文脈の参照文字数",
                        valueLabel = "${settings.aiContextMaxChars} 文字",
                        value = settings.aiContextMaxChars.toFloat(),
                        valueRange = 0f..80f,
                        formatLabel = { "${it.roundToInt()} 文字" },
                        onValueChange = { v -> onUpdate { it.copy(aiContextMaxChars = v.roundToInt()) } }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    SectionHeader("変換テスト")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = testContext,
                            onValueChange = { testContext = it },
                            label = { Text("前の文脈（任意）") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = testReading,
                            onValueChange = { testReading = it },
                            label = { Text("ひらがな読み") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                enabled = zenzaiStatus.modelLoaded && !isTesting && testReading.trim().length >= 2,
                                onClick = {
                                    scope.launch {
                                        isTesting = true
                                        val t0 = System.currentTimeMillis()
                                        val (res, diag) = app.zenzaiAiEngine.runDiagnosticTest(
                                            preedit = testReading.trim(),
                                            leftContext = testContext,
                                            format = settings.aiPromptFormat,
                                            maxContextChars = settings.aiContextMaxChars
                                        )
                                        val elapsed = System.currentTimeMillis() - t0
                                        testOutput = if (res != null) {
                                            "変換結果: $res  (${elapsed} ms)"
                                        } else {
                                            val diagSuffix = if (diag.isNotBlank()) "\n診断: $diag" else ""
                                            "変換候補を取得できませんでした (${elapsed} ms)$diagSuffix"
                                        }
                                        isTesting = false
                                    }
                                }
                            ) {
                                Text("変換テストを実行")
                            }
                            if (isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                        if (!testOutput.isNullOrBlank()) {
                            Text(
                                text = testOutput!!,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                val name = cursor.getString(idx)
                if (!name.isNullOrBlank()) return name
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "zenzai_model.gguf"
}
