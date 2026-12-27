package io.github.miniime.keyboard.ui.settings

import android.widget.Toast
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.miniime.keyboard.MiniImeApplication
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.engine.LearningEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LearningAndPrivacyScreen(
    app: MiniImeApplication,
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val learnedItems by app.database.learnedConversionDao().observeUnigrams().collectAsState(initial = emptyList())
    var searchQuery by remember { mutableStateOf("") }
    var showConfirmClearAll by remember { mutableStateOf(false) }
    val dateFormatter = remember { SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN) }

    val filteredItems = remember(learnedItems, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            learnedItems
        } else {
            learnedItems.filter {
                it.reading.lowercase().contains(q) || it.value.lowercase().contains(q)
            }
        }
    }

    SettingsSubScaffold(title = "変換学習・プライバシー", onBack = onBack) { modifier ->
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Spacer(Modifier.height(4.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "端末内ローカル学習（完全オフライン）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "確定した変換や英語を端末内のみで学習し、外部へ送信することはありません。予測候補を長押しすると、その場で辞書登録や学習からの削除ができます。",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column {
                        SwitchSettingRow(
                            title = "変換候補の学習を有効化",
                            subtitle = "オフにすると既存の学習履歴を残したまま、新しい学習を停止します",
                            checked = settings.learningEnabled,
                            onCheckedChange = { v -> onUpdate { it.copy(learningEnabled = v) } }
                        )
                        HorizontalDivider()
                        SwitchSettingRow(
                            title = "修正学習（選んだ変換を優先）",
                            subtitle = "AI 変換の提案を別の候補に選び直したとき、次回から選んだ表記を優先します",
                            checked = settings.correctionLearningEnabled,
                            onCheckedChange = { v -> onUpdate { it.copy(correctionLearningEnabled = v) } }
                        )
                        HorizontalDivider()
                        SwitchSettingRow(
                            title = "プライベートモード",
                            subtitle = "学習・個人履歴・AI 変換・クリップボード収集を一時停止します（ツールバーからも切替可能）",
                            checked = settings.privateModeEnabled,
                            onCheckedChange = { v -> onUpdate { it.copy(privateModeEnabled = v) } }
                        )
                        if (settings.learningEnabled) {
                            HorizontalDivider()
                            ExpandableSettingsSection(
                                title = "学習の詳細設定",
                                subtitle = "長文を除外する文字数の上限"
                            ) {
                                SliderSettingRow(
                                    title = "学習する最大読み文字数",
                                    valueLabel = "${settings.learningMaxReadingChars} 文字まで",
                                    value = settings.learningMaxReadingChars.toFloat(),
                                    valueRange = 4f..20f,
                                    formatLabel = { "${it.roundToInt()} 文字まで" },
                                    onValueChange = { v ->
                                        onUpdate { it.copy(learningMaxReadingChars = v.roundToInt()) }
                                    }
                                )
                                Text(
                                    "この文字数を超える長文や複数文節の文章は学習から除外し、短い単語の変換を優先して学習します。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                                )
                            }
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "学習履歴をクリア",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "「この1時間」「今日」は直近の変換学習履歴を削除、「すべてクリア」は変換エンジン内部の履歴も含めすべて消去します。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val since = System.currentTimeMillis() - 3_600_000L
                                    app.engineManager.clearUserHistorySince(since)
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, "直近1時間の学習履歴を削除しました", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) {
                                Text("この1時間")
                            }
                            OutlinedButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val cal = Calendar.getInstance().apply {
                                        set(Calendar.HOUR_OF_DAY, 0)
                                        set(Calendar.MINUTE, 0)
                                        set(Calendar.SECOND, 0)
                                        set(Calendar.MILLISECOND, 0)
                                    }
                                    app.engineManager.clearUserHistorySince(cal.timeInMillis)
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, "今日の学習履歴を削除しました", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) {
                                Text("今日")
                            }
                            OutlinedButton(onClick = { showConfirmClearAll = true }) {
                                Text("すべてクリア")
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    "学習した語句一覧（${learnedItems.size}件）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp)
                )
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    label = { Text("読み・変換結果で絞り込み") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                )
            }

            if (filteredItems.isEmpty()) {
                item {
                    Text(
                        if (learnedItems.isEmpty()) {
                            "まだ学習された語句はありません。文字を変換・確定するとここに記録されます。"
                        } else {
                            "該当する学習語句がありません。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            } else {
                items(filteredItems, key = { it.id }) { entry ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (entry.language == LearningEngine.LANG_EN) {
                                        entry.value
                                    } else {
                                        "${entry.reading}  →  ${entry.value}"
                                    },
                                    fontWeight = FontWeight.Medium
                                )
                                val langTag = if (entry.language == LearningEngine.LANG_EN) "英語" else "日本語"
                                val corrTag = if (entry.correctionCount > 0) " / 修正学習×${entry.correctionCount}" else ""
                                val timeStr = dateFormatter.format(Date(entry.lastUsedAt))
                                Text(
                                    text = "$langTag ・ ${entry.useCount}回$corrTag ・ $timeStr",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    app.engineManager.deleteLearnedById(
                                        id = entry.id,
                                        reading = entry.reading,
                                        value = entry.value,
                                        language = entry.language
                                    )
                                }
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "学習から削除")
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(32.dp)) }
        }
    }

    if (showConfirmClearAll) {
        AlertDialog(
            onDismissRequest = { showConfirmClearAll = false },
            title = { Text("すべての学習履歴をクリア") },
            text = { Text("Mozc 内部履歴およびアプリの変換学習履歴・英語学習履歴をすべて削除します。この操作は取り消せません。") },
            confirmButton = {
                Button(onClick = {
                    showConfirmClearAll = false
                    scope.launch(Dispatchers.IO) {
                        app.engineManager.clearAllUserHistory()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "すべての学習履歴をクリアしました", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) {
                    Text("すべて削除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmClearAll = false }) { Text("キャンセル") }
            }
        )
    }
}
