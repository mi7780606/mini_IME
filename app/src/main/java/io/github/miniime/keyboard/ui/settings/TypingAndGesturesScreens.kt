package io.github.miniime.keyboard.ui.settings

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.miniime.keyboard.data.ConvertKeyBehavior
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.JapaneseKeyboardLayout
import io.github.miniime.keyboard.data.LongPressDakutenMode
import io.github.miniime.keyboard.data.PostFlickDakutenMode
import io.github.miniime.keyboard.data.SearchEnginePreset
import io.github.miniime.keyboard.data.SettingsRepository
import io.github.miniime.keyboard.data.ToolbarActionId
import io.github.miniime.keyboard.data.TouchCalibrationProfile
import io.github.miniime.keyboard.data.TouchCalibrationStore
import io.github.miniime.keyboard.engine.FlickAndRomajiTables
import io.github.miniime.keyboard.engine.FlickDirection
import io.github.miniime.keyboard.engine.KanaVoicingModifier
import io.github.miniime.keyboard.ime.FlickDakutenGesturePhysics
import io.github.miniime.keyboard.ime.PostFlickDakutenTracker
import io.github.miniime.keyboard.ime.TouchFlickPhysics
import io.github.miniime.keyboard.ime.TouchSample
import io.github.miniime.keyboard.ime.view.ToolbarOrderHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TypingSettingsScreen(
    settings: ImeSettings,
    calibrationStore: TouchCalibrationStore,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val calProfile by calibrationStore.profileFlow.collectAsState()
    var liveFlickSensitivityDp by remember(settings.flickSensitivityDp) {
        mutableFloatStateOf(settings.flickSensitivityDp)
    }
    val anyTypoAssistEnabled = settings.spatialTypoCorrectionEnabled ||
        settings.liftoffDriftFilterEnabled ||
        settings.autoFlickAngleCalibrationEnabled ||
        settings.autoHitboxCalibrationEnabled

    SettingsSubScaffold(title = "入力・変換", onBack = onBack) { modifier ->
        LazyColumn(modifier = modifier) {
            item { SectionHeader("日本語入力") }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "縦画面のキーボード配列",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        JapaneseKeyboardLayout.entries.forEach { layout ->
                            FilterChip(
                                selected = settings.jaPortraitLayout == layout,
                                onClick = { onUpdate { it.copy(jaPortraitLayout = layout) } },
                                label = { Text(layout.label) }
                            )
                        }
                    }

                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "横画面のキーボード配列",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        JapaneseKeyboardLayout.entries.forEach { layout ->
                            FilterChip(
                                selected = settings.jaLandscapeLayout == layout,
                                onClick = { onUpdate { it.copy(jaLandscapeLayout = layout) } },
                                label = { Text(layout.label) }
                            )
                        }
                    }
                    Text(
                        text = "※ ツールバーの「配列切替」ボタンからも現在の画面向きに合わせていつでも切り替えられます",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                SwitchSettingRow(
                    title = "フリック入力のみ（トグル無効）",
                    subtitle = "同じキーを連続タップしても文字が切り替わらず、高速に連打できます",
                    checked = settings.jaFlickOnly,
                    onCheckedChange = { v -> onUpdate { it.copy(jaFlickOnly = v) } }
                )
            }
            item {
                SliderSettingRow(
                    title = "フリック感度",
                    valueLabel = "${settings.flickSensitivityDp.roundToInt()} dp",
                    value = settings.flickSensitivityDp,
                    valueRange = 12f..40f,
                    formatLabel = { "${it.roundToInt()} dp" },
                    onLiveValueChange = { liveFlickSensitivityDp = it },
                    onValueChange = { v ->
                        liveFlickSensitivityDp = v
                        onUpdate { it.copy(flickSensitivityDp = v) }
                    }
                )
            }
            item {
                FlickSensitivityTestPad(
                    sensitivityDp = liveFlickSensitivityDp,
                    settings = settings,
                    calibrationProfile = calProfile,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "変換キーの動作",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ConvertKeyBehavior.entries.forEach { behavior ->
                            FilterChip(
                                selected = settings.convertKeyBehavior == behavior,
                                onClick = { onUpdate { it.copy(convertKeyBehavior = behavior) } },
                                label = { Text(behavior.label) }
                            )
                        }
                    }
                    Text(
                        text = "※ 変換欄2段目右端の変換ボタンは設定に関わらず常に文字種切替（ひらがな→カタカナ→英字→半角カナ）として動作します",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                SwitchSettingRow(
                    title = "日本語入力時も半角スペースを入力",
                    subtitle = "空白キーで半角スペースを入力します（上フリックで全角スペース）",
                    checked = settings.jaHalfWidthSpace,
                    onCheckedChange = { v -> onUpdate { it.copy(jaHalfWidthSpace = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "カッコ入力時にカーソルを中へ移動",
                    subtitle = "()・（）・「」・『』・【】を入力した直後に自動で中央へカーソル移動します",
                    checked = settings.autoCursorInsideBrackets,
                    onCheckedChange = { v -> onUpdate { it.copy(autoCursorInsideBrackets = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("予測候補") }
            item {
                SwitchSettingRow(
                    title = "予測候補に絵文字を表示",
                    subtitle = "「わらう→😃」「ありがとう→🙇」「ねこ→🐈️」などの読みから絵文字を提案します",
                    checked = settings.emojiCandidatesEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(emojiCandidatesEnabled = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "日本語入力から英語・固有名詞を提案",
                    subtitle = "カタカナ英語・フレーズ・ブランド名や地名などを予測候補に表示します",
                    checked = settings.jaEnglishCandidatesEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(jaEnglishCandidatesEnabled = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("誤入力防止アシスト") }
            item {
                SwitchSettingRow(
                    title = "誤入力防止アシスト",
                    subtitle = "押しズレ・離し際のブレ・親指のクセを自動で補正します",
                    checked = anyTypoAssistEnabled,
                    onCheckedChange = { v ->
                        onUpdate {
                            it.copy(
                                spatialTypoCorrectionEnabled = v,
                                liftoffDriftFilterEnabled = v,
                                autoFlickAngleCalibrationEnabled = v,
                                autoHitboxCalibrationEnabled = v
                            )
                        }
                    }
                )
            }
            item {
                ExpandableSettingsSection(
                    title = "誤入力防止の詳細設定",
                    subtitle = "各補正機能の個別設定と学習データのリセット"
                ) {
                    SwitchSettingRow(
                        title = "タップ・フリックの位置補正",
                        subtitle = "キーの境界寄りタップや斜めフリックの意図を読み取って候補を補正します",
                        checked = settings.spatialTypoCorrectionEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(spatialTypoCorrectionEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "指を離す瞬間のブレを抑制",
                        subtitle = "12キーで指を離す直前の急なズレを抑え、タップの誤フリックを防ぎます",
                        checked = settings.liftoffDriftFilterEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(liftoffDriftFilterEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "フリック角度の自動学習",
                        subtitle = "親指の動きに合わせたフリックの傾きをキーごとに自動学習します",
                        checked = settings.autoFlickAngleCalibrationEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(autoFlickAngleCalibrationEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "タッチ位置（押しグセ）の自動学習",
                        subtitle = "キーごとの押しやすい位置を自動学習して当たり判定を調整します（プライベート時は非学習）",
                        checked = settings.autoHitboxCalibrationEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(autoHitboxCalibrationEnabled = v) } }
                    )

                    val avgAngleStr = String.format(Locale.US, "%+.1f°", calProfile.averageFlickAngleDeg)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "学習データ：タッチ位置 ${calProfile.totalTapSamples} 回 ／ フリック角度 ${calProfile.totalFlickSamples} 回（平均傾き $avgAngleStr）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            enabled = calProfile.totalTapSamples > 0 || calProfile.totalFlickSamples > 0,
                            onClick = {
                                calibrationStore.resetAll()
                                Toast.makeText(context, "押しグセ・フリック角度の学習をリセットしました", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("押しグセ・角度学習をリセット")
                        }
                    }
                }
            }

            item { HorizontalDivider(); SectionHeader("英語入力") }
            item {
                EnBottomCustomKeysCard(
                    key1 = settings.enBottomCustomKey1,
                    key2 = settings.enBottomCustomKey2,
                    onUpdateKeys = { next1, next2 ->
                        onUpdate {
                            it.copy(
                                enBottomCustomKey1 = next1,
                                enBottomCustomKey2 = next2
                            )
                        }
                    }
                )
            }
            item {
                SwitchSettingRow(
                    title = "最上段（Q〜P）の上フリックで数字を入力",
                    subtitle = "英字モードで一番上の段を上フリックすると 1〜0 を素早く入力できます",
                    checked = settings.enTopRowUpFlickNumber,
                    onCheckedChange = { v -> onUpdate { it.copy(enTopRowUpFlickNumber = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "英語の自動修正",
                    subtitle = "スペース・記号入力時にタイプミスをオフライン辞書で自動修正します",
                    checked = settings.englishAutoCorrect,
                    onCheckedChange = { v -> onUpdate { it.copy(englishAutoCorrect = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "文頭の自動大文字化",
                    checked = settings.englishAutoCapitalize,
                    onCheckedChange = { v -> onUpdate { it.copy(englishAutoCapitalize = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "候補選択後に自動で空白を挿入",
                    subtitle = "英字入力で予測候補をタップしたとき、単語の後ろに半角スペースを自動挿入します",
                    checked = settings.englishAutoSpaceAfterWord,
                    onCheckedChange = { v -> onUpdate { it.copy(englishAutoSpaceAfterWord = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("フィードバック") }
            item {
                SwitchSettingRow(
                    title = "キー押下バイブレーション",
                    checked = settings.hapticFeedbackEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(hapticFeedbackEnabled = v) } }
                )
            }
            if (settings.hapticFeedbackEnabled) {
                item {
                    SliderSettingRow(
                        title = "バイブレーション強度",
                        valueLabel = "${settings.hapticStrengthMs} ms",
                        value = settings.hapticStrengthMs.toFloat(),
                        valueRange = 6f..40f,
                        formatLabel = { "${it.roundToInt()} ms" },
                        onValueChange = { v -> onUpdate { it.copy(hapticStrengthMs = v.roundToInt()) } }
                    )
                }
            }
            item {
                SwitchSettingRow(
                    title = "キー操作音",
                    checked = settings.soundFeedbackEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(soundFeedbackEnabled = v) } }
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GboardWuGesturesScreen(
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubScaffold(title = "ジェスチャー・ショートカット", onBack = onBack) { modifier ->
        LazyColumn(modifier = modifier) {
            item { SectionHeader("カーソル移動（二段目バー）") }
            item {
                SliderSettingRow(
                    title = "二段目バーのカーソル移動感度（1文字あたりの距離）",
                    valueLabel = "${settings.aiRowTrackpadSensitivityDp.roundToInt()} dp",
                    value = settings.aiRowTrackpadSensitivityDp,
                    valueRange = 6f..30f,
                    formatLabel = { "${it.roundToInt()} dp" },
                    onValueChange = { v -> onUpdate { it.copy(aiRowTrackpadSensitivityDp = v) } }
                )
            }
            item {
                Text(
                    text = "値が小さいほど少ないスライド量で素早く移動します。二段目バーをダブルタップしてからスライドすると文字を範囲選択できます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            item { HorizontalDivider(); SectionHeader("カーソル移動（スペースバー）") }
            item {
                SwitchSettingRow(
                    title = "左右カーソル移動",
                    subtitle = "スペースキーを左右にスライドしてカーソルを移動します",
                    checked = settings.spacebarTrackpadHorizontal,
                    onCheckedChange = { v -> onUpdate { it.copy(spacebarTrackpadHorizontal = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "上下カーソル移動",
                    subtitle = "スペースキーを上下にもスライドして行移動できます",
                    checked = settings.spacebarTrackpadVertical,
                    onCheckedChange = { v -> onUpdate { it.copy(spacebarTrackpadVertical = v) } }
                )
            }
            item {
                SliderSettingRow(
                    title = "カーソル移動の感度（1文字あたりの距離）",
                    valueLabel = "${settings.trackpadSensitivityDp.roundToInt()} dp",
                    value = settings.trackpadSensitivityDp,
                    valueRange = 8f..28f,
                    formatLabel = { "${it.roundToInt()} dp" },
                    onValueChange = { v -> onUpdate { it.copy(trackpadSensitivityDp = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("削除ジェスチャー") }
            item {
                SwitchSettingRow(
                    title = "Backspace 左スワイプで単語削除",
                    subtitle = "Backspace から左スライドで削除範囲をリアルタイム選択し、指を離すと削除します（右へ戻すと縮小・キャンセル）",
                    checked = settings.backspaceSwipeDeleteWord,
                    onCheckedChange = { v -> onUpdate { it.copy(backspaceSwipeDeleteWord = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "Backspace 右スワイプで削除を復元",
                    subtitle = "スワイプ削除直後に Backspace を右スワイプすると元の文字を復元します",
                    checked = settings.backspaceRightSwipeRestore,
                    onCheckedChange = { v -> onUpdate { it.copy(backspaceRightSwipeRestore = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "Shift + Backspace でカーソル右を削除",
                    subtitle = "Shift 有効時に Backspace を押すとカーソル右側の文字を削除します",
                    checked = settings.shiftBackspaceForwardDelete,
                    onCheckedChange = { v -> onUpdate { it.copy(shiftBackspaceForwardDelete = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("編集ショートカット・その他") }
            item {
                SwitchSettingRow(
                    title = "長押し編集ショートカット（QWERTY）",
                    subtitle = "A: 全選択 / Z: 元に戻す / Y: やり直し / X: 切り取り / C: コピー / V: 貼り付け",
                    checked = settings.longPressEditShortcuts,
                    onCheckedChange = { v -> onUpdate { it.copy(longPressEditShortcuts = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "候補バーの下スワイプでキーボードを閉じる",
                    subtitle = "候補バー・ツールバー領域を下にスワイプすると即座に閉じます",
                    checked = settings.candidateBarSwipeDownDismiss,
                    onCheckedChange = { v -> onUpdate { it.copy(candidateBarSwipeDownDismiss = v) } }
                )
            }

            item { HorizontalDivider(); SectionHeader("実験的機能（12キー濁音・半濁音・小文字）") }
            item {
                val activeLongPressMode = settings.effectiveLongPressDakutenMode()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "長押し（ホールド）で濁音・半濁音・小文字",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LongPressDakutenMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activeLongPressMode == mode,
                                onClick = {
                                    onUpdate {
                                        it.copy(
                                            experimentalLongPressDakutenMode = mode,
                                            experimentalLongPressDakutenEnabled = (mode == LongPressDakutenMode.AUTO_CYCLE)
                                        )
                                    }
                                },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text(
                        text = when (activeLongPressMode) {
                            LongPressDakutenMode.OFF ->
                                "タップ・フリック後の長押しによる濁音・半濁音・小文字入力は無効です。"
                            LongPressDakutenMode.AUTO_CYCLE ->
                                "タップ・フリック後に押し続けると濁音／小文字へ自動切替し、は行・う・つはさらに押し続けると半濁音／小文字（ゔ→ぅ、づ→っ）へ進みます。"
                            LongPressDakutenMode.HOLD_SLIDE ->
                                "タップ・フリック後に少し押し続けると方向ガイドが表示され、右スライド＝濁音・上スライド＝半濁音・左スライド＝小文字を直接選べます（元の位置または下で解除）。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (activeLongPressMode != LongPressDakutenMode.OFF) {
                    SwitchSettingRow(
                        title = "フリック時は長押し判定を無効にする",
                        subtitle = "タップ（中央の文字）のみ長押しを有効にし、フリック先での長押し誤発動を防ぎます",
                        checked = settings.experimentalLongPressDisableOnFlick,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalLongPressDisableOnFlick = v) } }
                    )
                }
            }
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "フリック後のジェスチャーで濁音・半濁音・小文字",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PostFlickDakutenMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.experimentalPostFlickDakutenMode == mode,
                                onClick = { onUpdate { it.copy(experimentalPostFlickDakutenMode = mode) } },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text(
                        text = when (settings.experimentalPostFlickDakutenMode) {
                            PostFlickDakutenMode.OFF ->
                                "12キーでフリックした直後に指を離さず追加ジェスチャーを行うことで、゛゜小キーを押さずに濁音・半濁音・小文字を入力できる実験的機能です。"
                            PostFlickDakutenMode.CIRCULAR_TURN ->
                                "フリック後に指を右回り（時計回り）で濁音／小文字、左回り（反時計回り）では行は半濁音・う／つは小文字（ぅ・っ）を入力します（1段階のみの文字は左右どちらでも変化）。"
                            PostFlickDakutenMode.PERPENDICULAR_SLIDE ->
                                "上下フリック後は左右に、左右フリック後は上下に1往復スライドすると濁音／小文字（ぁぃゃ等）、2往復スライドでは行は半濁音・う／つは小文字（ゔ→ぅ、づ→っ）を入力します。"
                            PostFlickDakutenMode.DEEP_FLICK ->
                                "通常フリックより同じ方向へもう1段階深く伸ばすと濁音／小文字、さらに深く伸ばすとは行は半濁音・う／つは小文字（ゔ→ぅ、づ→っ）を入力します。"
                            PostFlickDakutenMode.RETURN_FLICK ->
                                "フリック後に指を離さず元のキー中央へ戻すと濁音／小文字、もう一度同じ方向へ突き出して中央へ戻すとは行は半濁音・う／つは小文字（ゔ→ぅ、づ→っ）を入力します。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                SwitchSettingRow(
                    title = "濁音・半濁音・小文字を同一操作にして AI で自動判断",
                    subtitle = "1段階目の操作だけで濁音・半濁音・小文字をまとめて入力し、ば/ぱ・っ/づ・ぅ/ゔ の区別をオンデバイス AI（Zenzai）と辞書で自動判断します（ホールド→スライド切替時は指定方向を優先）",
                    checked = settings.experimentalUnifiedModifierAiJudgeEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(experimentalUnifiedModifierAiJudgeEnabled = v) } }
                )
            }
            item {
                val disabledLabels = buildList {
                    if (!settings.experimentalGestureSmallVowelRowEnabled) add("あ行小文字")
                    if (!settings.experimentalGestureVuDakutenEnabled) add("ゔ")
                    if (!settings.experimentalGestureSmallWaEnabled) add("ゎ")
                    if (!settings.experimentalGestureSmallYaRowEnabled) add("ゃゅょ")
                    if (!settings.experimentalGestureSmallTsuEnabled) add("っ")
                }
                val detailSubtitle = if (disabledLabels.isEmpty()) {
                    "すべて有効（あ行・ゔ・ゎ など使用頻度の低い文字を個別にオフ可能）"
                } else {
                    "オフ中：${disabledLabels.joinToString("・")}"
                }
                ExpandableSettingsSection(
                    title = "対象文字の詳細設定",
                    subtitle = detailSubtitle
                ) {
                    SwitchSettingRow(
                        title = "あ行の小文字（ぁ・ぃ・ぅ・ぇ・ぉ）",
                        subtitle = "使用頻度が低い場合はオフにすると、あ行での誤反応や方向ロックを防げます",
                        checked = settings.experimentalGestureSmallVowelRowEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalGestureSmallVowelRowEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "「う」の濁音（ゔ）",
                        subtitle = "オフにすると「う」が濁音にならず、あ行の小文字がオンのときは1段階目で「ぅ」になります",
                        checked = settings.experimentalGestureVuDakutenEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalGestureVuDakutenEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "「わ」の小文字（ゎ）",
                        subtitle = "使用頻度が低い「ゎ」の変換をオン／オフします",
                        checked = settings.experimentalGestureSmallWaEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalGestureSmallWaEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "や行の小文字（ゃ・ゅ・ょ）",
                        subtitle = "や・ゆ・よを小文字に変換します",
                        checked = settings.experimentalGestureSmallYaRowEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalGestureSmallYaRowEnabled = v) } }
                    )
                    SwitchSettingRow(
                        title = "「つ」の小文字（っ）",
                        subtitle = "「つ」の2段階目（づ→っ）での小文字変換をオン／オフします",
                        checked = settings.experimentalGestureSmallTsuEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(experimentalGestureSmallTsuEnabled = v) } }
                    )
                }
            }
            item {
                val activeLp = settings.effectiveLongPressDakutenMode()
                val activePost = settings.experimentalPostFlickDakutenMode
                val isDefaultTuning = settings.experimentalLongPressDelayMs == 300 &&
                    settings.experimentalHoldSlideDistanceDp == 16f &&
                    settings.experimentalCircularTurnAngleDeg == 46f &&
                    settings.experimentalSlideRoundTripDistanceDp == 14f &&
                    settings.experimentalDeepFlickExtraDistanceDp == 24f &&
                    settings.experimentalReturnFlickPullbackDp == 12f
                val tuningSubtitle = buildString {
                    append("長押し ${settings.experimentalLongPressDelayMs}ms")
                    when (activePost) {
                        PostFlickDakutenMode.CIRCULAR_TURN ->
                            append(" ・ 回転 ${settings.experimentalCircularTurnAngleDeg.roundToInt()}°")
                        PostFlickDakutenMode.PERPENDICULAR_SLIDE ->
                            append(" ・ 往復 ${settings.experimentalSlideRoundTripDistanceDp.roundToInt()}dp")
                        PostFlickDakutenMode.DEEP_FLICK ->
                            append(" ・ 2段階 +${settings.experimentalDeepFlickExtraDistanceDp.roundToInt()}dp")
                        PostFlickDakutenMode.RETURN_FLICK ->
                            append(" ・ 戻し ${settings.experimentalReturnFlickPullbackDp.roundToInt()}dp")
                        PostFlickDakutenMode.OFF -> {
                            if (activeLp == LongPressDakutenMode.HOLD_SLIDE) {
                                append(" ・ スライド ${settings.experimentalHoldSlideDistanceDp.roundToInt()}dp")
                            }
                        }
                    }
                }
                ExpandableSettingsSection(
                    title = "感度の詳細設定（時間・角度・距離）",
                    subtitle = tuningSubtitle
                ) {
                    SliderSettingRow(
                        title = if (activeLp != LongPressDakutenMode.OFF) {
                            "長押し（ホールド）の発動時間（使用中）"
                        } else {
                            "長押し（ホールド）の発動時間"
                        },
                        valueLabel = "${settings.experimentalLongPressDelayMs} ms",
                        value = settings.experimentalLongPressDelayMs.toFloat(),
                        valueRange = 150f..600f,
                        formatLabel = { "${(it / 10f).roundToInt() * 10} ms" },
                        onValueChange = { v ->
                            val snapped = ((v / 10f).roundToInt() * 10).coerceIn(150, 600)
                            onUpdate { it.copy(experimentalLongPressDelayMs = snapped) }
                        }
                    )
                    SliderSettingRow(
                        title = if (activeLp == LongPressDakutenMode.HOLD_SLIDE) {
                            "ホールド→スライドの判定距離（使用中）"
                        } else {
                            "ホールド→スライドの判定距離"
                        },
                        valueLabel = "${settings.experimentalHoldSlideDistanceDp.roundToInt()} dp",
                        value = settings.experimentalHoldSlideDistanceDp,
                        valueRange = 8f..36f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(experimentalHoldSlideDistanceDp = v.roundToInt().toFloat()) } }
                    )
                    SliderSettingRow(
                        title = if (activePost == PostFlickDakutenMode.CIRCULAR_TURN) {
                            "指を回す：回転の判定角度（使用中）"
                        } else {
                            "指を回す：回転の判定角度"
                        },
                        valueLabel = "${settings.experimentalCircularTurnAngleDeg.roundToInt()}°",
                        value = settings.experimentalCircularTurnAngleDeg,
                        valueRange = 25f..90f,
                        formatLabel = { "${it.roundToInt()}°" },
                        onValueChange = { v -> onUpdate { it.copy(experimentalCircularTurnAngleDeg = v.roundToInt().toFloat()) } }
                    )
                    SliderSettingRow(
                        title = if (activePost == PostFlickDakutenMode.PERPENDICULAR_SLIDE) {
                            "往復スライド：1片道の判定距離（使用中）"
                        } else {
                            "往復スライド：1片道の判定距離"
                        },
                        valueLabel = "${settings.experimentalSlideRoundTripDistanceDp.roundToInt()} dp",
                        value = settings.experimentalSlideRoundTripDistanceDp,
                        valueRange = 8f..32f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(experimentalSlideRoundTripDistanceDp = v.roundToInt().toFloat()) } }
                    )
                    SliderSettingRow(
                        title = if (activePost == PostFlickDakutenMode.DEEP_FLICK) {
                            "2段階フリック：追加の伸ばし距離（使用中）"
                        } else {
                            "2段階フリック：追加の伸ばし距離"
                        },
                        valueLabel = "+${settings.experimentalDeepFlickExtraDistanceDp.roundToInt()} dp",
                        value = settings.experimentalDeepFlickExtraDistanceDp,
                        valueRange = 12f..48f,
                        formatLabel = { "+${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(experimentalDeepFlickExtraDistanceDp = v.roundToInt().toFloat()) } }
                    )
                    SliderSettingRow(
                        title = if (activePost == PostFlickDakutenMode.RETURN_FLICK) {
                            "フリック戻し：引き戻しの判定距離（使用中）"
                        } else {
                            "フリック戻し：引き戻しの判定距離"
                        },
                        valueLabel = "${settings.experimentalReturnFlickPullbackDp.roundToInt()} dp",
                        value = settings.experimentalReturnFlickPullbackDp,
                        valueRange = 6f..28f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(experimentalReturnFlickPullbackDp = v.roundToInt().toFloat()) } }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OutlinedButton(
                            enabled = !isDefaultTuning,
                            onClick = {
                                onUpdate {
                                    it.copy(
                                        experimentalLongPressDelayMs = 300,
                                        experimentalHoldSlideDistanceDp = 16f,
                                        experimentalCircularTurnAngleDeg = 46f,
                                        experimentalSlideRoundTripDistanceDp = 14f,
                                        experimentalDeepFlickExtraDistanceDp = 24f,
                                        experimentalReturnFlickPullbackDp = 12f
                                    )
                                }
                            }
                        ) {
                            Text("感度をデフォルトに戻す")
                        }
                    }
                }
            }
            item {
                ExperimentalDakutenTestPad(
                    settings = settings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolbarAndUtilitiesScreen(
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    var customSearchUrl by remember(settings.customSearchUrlTemplate) {
        mutableStateOf(settings.customSearchUrlTemplate)
    }

    val visibleItems = remember(settings) { settings.visibleToolbarItems() }
    val hiddenItems = remember(settings) { settings.hiddenToolbarItemsList() }
    val row1Preview = visibleItems.take(ToolbarOrderHelper.TOP_ROW_SLOTS)

    val listState = rememberLazyListState()
    var listTopInRoot by remember { mutableFloatStateOf(0f) }
    var listBottomInRoot by remember { mutableFloatStateOf(0f) }

    SettingsSubScaffold(title = "ツールバー・便利機能", onBack = onBack) { modifier ->
        LazyColumn(
            state = listState,
            modifier = modifier.onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                listTopInRoot = pos.y
                listBottomInRoot = pos.y + coords.size.height
            }
        ) {
            item { SectionHeader("ツールバー プレビュー") }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "ツールバー（常時表示・最大6個）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (row1Preview.isEmpty()) {
                                Text("表示ボタンなし", style = MaterialTheme.typography.bodySmall)
                            } else {
                                row1Preview.forEach { action ->
                                    Icon(
                                        painter = painterResource(action.iconRes),
                                        contentDescription = action.label,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(onClick = {
                                onUpdate { s ->
                                    val rest = s.normalizedToolbarItems().filterNot { it == ToolbarActionId.LIVE_CONVERSION }
                                    s.copy(
                                        toolbarItems = listOf(ToolbarActionId.LIVE_CONVERSION) + rest,
                                        hiddenToolbarItems = s.hiddenToolbarItems - ToolbarActionId.LIVE_CONVERSION
                                    )
                                }
                            }) {
                                Text("ライブ変換を先頭へ")
                            }
                            OutlinedButton(onClick = {
                                onUpdate { s ->
                                    val editTop = listOf(
                                        ToolbarActionId.SELECT_ALL,
                                        ToolbarActionId.CUT,
                                        ToolbarActionId.COPY,
                                        ToolbarActionId.PASTE,
                                        ToolbarActionId.UNDO,
                                        ToolbarActionId.CLIPBOARD
                                    )
                                    val rest = s.normalizedToolbarItems().filterNot { it in editTop }
                                    s.copy(
                                        toolbarItems = editTop + rest,
                                        hiddenToolbarItems = s.hiddenToolbarItems - editTop.toSet()
                                    )
                                }
                            }) {
                                Text("編集キーを先頭へ")
                            }
                            OutlinedButton(onClick = {
                                onUpdate { s ->
                                    val navKeys = ToolbarActionId.entries.filter { it.isNavigationEditKey }.toSet()
                                    val showNav = !s.toolbarEditKeysEnabled
                                    val nextHidden = if (showNav) s.hiddenToolbarItems - navKeys else s.hiddenToolbarItems + navKeys
                                    s.copy(toolbarEditKeysEnabled = showNav, hiddenToolbarItems = nextHidden)
                                }
                            }) {
                                Text(if (settings.toolbarEditKeysEnabled) "ナビキーを非表示" else "ナビキーを一括追加")
                            }
                            OutlinedButton(onClick = {
                                onUpdate {
                                    it.copy(
                                        toolbarItems = ImeSettings.defaultToolbarItems(),
                                        hiddenToolbarItems = ImeSettings.defaultHiddenToolbarItems(),
                                        toolbarEditKeysEnabled = false
                                    )
                                }
                            }) {
                                Text("初期配置に戻す")
                            }
                        }
                    }
                }
            }

            item {
                HorizontalDivider()
                SectionHeader("表示中のツール（${visibleItems.size}件）")
                Text(
                    text = "項目を長押しして上下にドラッグすると順番の移動・間への挿入ができます（上位6個がツールバーに表示）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }
            item {
                if (visibleItems.isEmpty()) {
                    Text(
                        text = "表示中のツールがありません。下の「非表示のツール」から追加してください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                } else {
                    ReorderableVisibleToolbarList(
                        items = visibleItems,
                        listState = listState,
                        listTopInRoot = listTopInRoot,
                        listBottomInRoot = listBottomInRoot,
                        onMove = { fromIdx, toIdx ->
                            onUpdate { s ->
                                ToolbarOrderHelper.moveVisibleItem(s, fromIdx, toIdx)
                            }
                        },
                        onHide = { action ->
                            onUpdate { s ->
                                ToolbarOrderHelper.setItemVisible(s, action, visible = false)
                            }
                        }
                    )
                }
            }

            item {
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                ExpandableSettingsSection(
                    title = "非表示のツール（${hiddenItems.size}件）",
                    subtitle = "「追加」を押すと表示中のツールへ加わります",
                    initiallyExpanded = true
                ) {
                    if (hiddenItems.isEmpty()) {
                        Text(
                            text = "すべてのツールが表示中です。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            hiddenItems.forEach { action ->
                                val utilityOffHint = when {
                                    action == ToolbarActionId.CLIPBOARD && !settings.clipboardEnabled -> "クリップボード機能オフ"
                                    action == ToolbarActionId.WEB_SEARCH && !settings.floatingWebSearchEnabled -> "Web 検索機能オフ"
                                    else -> null
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            painter = painterResource(action.iconRes),
                                            contentDescription = action.label,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = action.label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (utilityOffHint != null) {
                                                Text(
                                                    text = utilityOffHint,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                onUpdate { s ->
                                                    val shown = ToolbarOrderHelper.setItemVisible(s, action, visible = true)
                                                    when (action) {
                                                        ToolbarActionId.CLIPBOARD -> shown.copy(clipboardEnabled = true)
                                                        ToolbarActionId.WEB_SEARCH -> shown.copy(floatingWebSearchEnabled = true)
                                                        else -> shown
                                                    }
                                                }
                                            }
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("追加")
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }

            item { HorizontalDivider(); SectionHeader("クリップボード") }
            item {
                SwitchSettingRow(
                    title = "クリップボード履歴を有効化",
                    subtitle = "機密・パスワードのコピー内容は自動で除外されます",
                    checked = settings.clipboardEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(clipboardEnabled = v) } }
                )
            }
            if (settings.clipboardEnabled) {
                item {
                    SliderSettingRow(
                        title = "最大保持件数（未ピン）",
                        valueLabel = "${settings.clipboardMaxItems} 件",
                        value = settings.clipboardMaxItems.toFloat(),
                        valueRange = 10f..500f,
                        formatLabel = { "${it.roundToInt()} 件" },
                        onValueChange = { v -> onUpdate { it.copy(clipboardMaxItems = v.roundToInt()) } }
                    )
                }
                item {
                    Text(
                        "保持期間",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            1 to "1時間",
                            24 to "24時間",
                            168 to "7日",
                            720 to "30日",
                            -1 to "無制限"
                        ).forEach { (hours, label) ->
                            FilterChip(
                                selected = settings.clipboardRetentionHours == hours,
                                onClick = { onUpdate { it.copy(clipboardRetentionHours = hours) } },
                                label = { Text(label) }
                            )
                        }
                    }
                }
                item {
                    ExpandableSettingsSection(
                        title = "クリップボードの詳細設定",
                        subtitle = "1件あたりの文字数上限・プレビュー行数"
                    ) {
                        SliderSettingRow(
                            title = "1件あたりの最大文字数",
                            valueLabel = "${settings.clipboardMaxCharsPerItem} 文字",
                            value = settings.clipboardMaxCharsPerItem.toFloat(),
                            valueRange = 200f..10000f,
                            formatLabel = { "${it.roundToInt()} 文字" },
                            onValueChange = { v -> onUpdate { it.copy(clipboardMaxCharsPerItem = v.roundToInt()) } }
                        )
                        SliderSettingRow(
                            title = "プレビュー表示行数",
                            valueLabel = "${settings.clipboardPreviewLines} 行",
                            value = settings.clipboardPreviewLines.toFloat(),
                            valueRange = 1f..5f,
                            formatLabel = { "${it.roundToInt()} 行" },
                            onValueChange = { v -> onUpdate { it.copy(clipboardPreviewLines = v.roundToInt()) } }
                        )
                    }
                }
            }

            item { HorizontalDivider(); SectionHeader("Web 検索") }
            item {
                SwitchSettingRow(
                    title = "Web 検索バーを有効化",
                    subtitle = "キーボード本体はオフラインのまま、端末のブラウザで検索を開きます",
                    checked = settings.floatingWebSearchEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(floatingWebSearchEnabled = v) } }
                )
            }
            if (settings.floatingWebSearchEnabled) {
                item {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SearchEnginePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = settings.searchEnginePreset == preset,
                                onClick = { onUpdate { it.copy(searchEnginePreset = preset) } },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                }
                if (settings.searchEnginePreset == SearchEnginePreset.CUSTOM) {
                    item {
                        val isUrlValid = io.github.miniime.keyboard.data.SettingsRepository.isValidSearchUrlTemplate(customSearchUrl)
                        OutlinedTextField(
                            value = customSearchUrl,
                            onValueChange = { next ->
                                customSearchUrl = next
                                if (io.github.miniime.keyboard.data.SettingsRepository.isValidSearchUrlTemplate(next)) {
                                    onUpdate { s -> s.copy(customSearchUrlTemplate = next.trim()) }
                                }
                            },
                            label = { Text("検索URLテンプレート（%s に検索語が入ります）") },
                            isError = customSearchUrl.isNotBlank() && !isUrlValid,
                            supportingText = if (customSearchUrl.isNotBlank() && !isUrlValid) {
                                { Text("https:// または http:// で始まる有効なURLを入力してください") }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            singleLine = true
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ReorderableVisibleToolbarList(
    items: List<ToolbarActionId>,
    listState: LazyListState,
    listTopInRoot: Float,
    listBottomInRoot: Float,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onHide: (ToolbarActionId) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val latestItems by rememberUpdatedState(items)
    val latestOnMove by rememberUpdatedState(onMove)
    val latestListTop by rememberUpdatedState(listTopInRoot)
    val latestListBottom by rememberUpdatedState(listBottomInRoot)

    val itemTops = remember { mutableStateMapOf<Int, Float>() }
    val itemHeights = remember { mutableStateMapOf<Int, Float>() }

    var columnTopInRoot by remember { mutableFloatStateOf(0f) }
    var draggedIndex by remember { mutableStateOf<Int?>(null) }
    var dragStartPointerY by remember { mutableFloatStateOf(0f) }
    var currentPointerY by remember { mutableFloatStateOf(0f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var targetGap by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(items.size) {
        itemTops.keys.removeAll { it >= items.size }
        itemHeights.keys.removeAll { it >= items.size }
    }

    // Gentle auto-scroll when dragging near the top or bottom edge of the Settings list
    LaunchedEffect(draggedIndex) {
        if (draggedIndex == null) return@LaunchedEffect
        val edgeThresholdPx = with(density) { 84.dp.toPx() }
        val stepPx = with(density) { 9.dp.toPx() }
        while (draggedIndex != null) {
            val topBound = latestListTop + edgeThresholdPx
            val bottomBound = latestListBottom - edgeThresholdPx
            val pointerRootY = columnTopInRoot + currentPointerY
            val delta = when {
                topBound < bottomBound && pointerRootY < topBound -> -stepPx
                topBound < bottomBound && pointerRootY > bottomBound -> stepPx
                else -> 0f
            }
            if (delta != 0f) {
                val consumed = listState.scrollBy(delta)
                if (consumed != 0f) {
                    currentPointerY += consumed
                    dragOffsetY = currentPointerY - dragStartPointerY
                    val nextGap = computeToolbarInsertGap(currentPointerY, latestItems.size, itemTops, itemHeights)
                    if (nextGap != targetGap) {
                        targetGap = nextGap
                    }
                }
            }
            delay(16L)
        }
    }

    val activeInsertGap = targetGap?.takeIf { gap ->
        val from = draggedIndex ?: return@takeIf false
        gap != from && gap != from + 1
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .onGloballyPositioned { coords ->
                columnTopInRoot = coords.positionInRoot().y
            }
            .pointerInput(items) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { startOffset ->
                        val cur = latestItems
                        val hit = (0 until cur.size).firstOrNull { idx ->
                            val top = itemTops[idx] ?: return@firstOrNull false
                            val h = itemHeights[idx] ?: return@firstOrNull false
                            startOffset.y in top..(top + h)
                        }
                        if (hit != null) {
                            draggedIndex = hit
                            dragStartPointerY = startOffset.y
                            currentPointerY = startOffset.y
                            dragOffsetY = 0f
                            targetGap = computeToolbarInsertGap(startOffset.y, cur.size, itemTops, itemHeights)
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    },
                    onDrag = { change, _ ->
                        val from = draggedIndex ?: return@detectDragGesturesAfterLongPress
                        change.consume()
                        currentPointerY = change.position.y
                        dragOffsetY = currentPointerY - dragStartPointerY
                        val nextGap = computeToolbarInsertGap(currentPointerY, latestItems.size, itemTops, itemHeights)
                        if (nextGap != targetGap) {
                            targetGap = nextGap
                            if (nextGap != from && nextGap != from + 1) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                    onDragEnd = {
                        val from = draggedIndex
                        val gap = targetGap
                        draggedIndex = null
                        dragOffsetY = 0f
                        targetGap = null
                        if (from != null && gap != null && latestItems.isNotEmpty()) {
                            val to = (if (gap > from) gap - 1 else gap).coerceIn(0, latestItems.lastIndex)
                            if (to != from) {
                                latestOnMove(from, to)
                            }
                        }
                    },
                    onDragCancel = {
                        draggedIndex = null
                        dragOffsetY = 0f
                        targetGap = null
                    }
                )
            }
    ) {
        items.forEachIndexed { index, action ->
            if (index == ToolbarOrderHelper.TOP_ROW_SLOTS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f))
                    Text(
                        text = "ここからすべてのツール内（≡ ボタン）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f))
                }
            }

            ToolbarInsertionIndicatorSlot(visible = activeInsertGap == index)

            val isDragged = draggedIndex == index
            val isRow1 = index < ToolbarOrderHelper.TOP_ROW_SLOTS
            val slotTag = if (isRow1) "ツールバー #${index + 1}" else "ツール一覧 #${index - ToolbarOrderHelper.TOP_ROW_SLOTS + 1}"

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isDragged) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                border = BorderStroke(
                    width = if (isDragged) 2.dp else 1.dp,
                    color = if (isDragged) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                tonalElevation = if (isDragged) 6.dp else 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(if (isDragged) 4f else 0f)
                    .onGloballyPositioned { coords ->
                        itemTops[index] = coords.positionInParent().y
                        itemHeights[index] = coords.size.height.toFloat()
                    }
                    .graphicsLayer {
                        translationY = if (isDragged) dragOffsetY else 0f
                        scaleX = if (isDragged) 1.02f else 1f
                        scaleY = if (isDragged) 1.02f else 1f
                        shadowElevation = if (isDragged) 14f else 0f
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = "長押しして並び替え",
                        tint = if (isDragged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Icon(
                        painter = painterResource(action.iconRes),
                        contentDescription = action.label,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Surface(
                            color = if (isRow1) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = slotTag,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                    IconButton(onClick = { onHide(action) }) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = "非表示にする",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        ToolbarInsertionIndicatorSlot(visible = activeInsertGap == items.size)
    }
}

@Composable
private fun ToolbarInsertionIndicatorSlot(visible: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (visible) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

private fun computeToolbarInsertGap(
    pointerY: Float,
    itemCount: Int,
    itemTops: Map<Int, Float>,
    itemHeights: Map<Int, Float>
): Int {
    var gap = 0
    for (i in 0 until itemCount) {
        val top = itemTops[i] ?: continue
        val h = itemHeights[i] ?: continue
        val midY = top + h * 0.5f
        if (pointerY >= midY) {
            gap = i + 1
        }
    }
    return gap.coerceIn(0, itemCount)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EnBottomCustomKeysCard(
    key1: String,
    key2: String,
    onUpdateKeys: (String, String) -> Unit
) {
    var customInput1 by remember(key1) { mutableStateOf(key1) }
    var customInput2 by remember(key2) { mutableStateOf(key2) }

    val presets = remember {
        listOf(
            Triple("!", "?", "!  ?（標準）"),
            Triple("@", "/", "@  /"),
            Triple("-", "_", "-  _"),
            Triple("'", "\"", "'  \""),
            Triple(":", "/", ":  /")
        )
    }
    val singleKeyChoices = remember {
        listOf("!", "?", "@", "/", "-", "_", "'", "\"", ":", ";", "#", "&")
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "下段のカスタムキー",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            // Live mini-preview of EN QWERTY Row 3: あa | 123 | , | Space | . | [key1] | [key2] | ↵
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val previewSlots = listOf(
                    Triple("あa", 1.2f, false),
                    Triple("123", 1.0f, false),
                    Triple(",", 0.75f, false),
                    Triple("English", 2.95f, false),
                    Triple(".", 0.8f, false),
                    Triple(key1, 0.8f, true),
                    Triple(key2, 0.8f, true),
                    Triple("↵", 1.7f, false)
                )
                previewSlots.forEach { (label, w, highlighted) ->
                    Box(
                        modifier = Modifier
                            .weight(w)
                            .height(30.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(
                                if (highlighted) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = if (highlighted) 13.sp else 10.sp,
                            fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Normal,
                            color = if (highlighted) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1
                        )
                    }
                }
            }

            // 1-tap preset pairs + swap button
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                presets.forEach { (p1, p2, label) ->
                    FilterChip(
                        selected = key1 == p1 && key2 == p2,
                        onClick = { onUpdateKeys(p1, p2) },
                        label = { Text(label) }
                    )
                }
            }

            OutlinedButton(onClick = { onUpdateKeys(key2, key1) }) {
                Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("左右入れ替え（$key1 ⇄ $key2）")
            }

            ExpandableSettingsSection(
                title = "左・右キーを個別に設定",
                subtitle = "左: $key1 ／ 右: $key2"
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "左キー",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        singleKeyChoices.forEach { ch ->
                            FilterChip(
                                selected = key1 == ch,
                                onClick = { onUpdateKeys(ch, key2) },
                                label = { Text(ch) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customInput1,
                        onValueChange = { raw ->
                            customInput1 = raw
                            val sanitized = SettingsRepository.sanitizeEnBottomKey(raw, "")
                            if (sanitized.isNotEmpty()) {
                                onUpdateKeys(sanitized, key2)
                            }
                        },
                        label = { Text("左キーに任意の記号を入力") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    Text(
                        text = "右キー",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        singleKeyChoices.forEach { ch ->
                            FilterChip(
                                selected = key2 == ch,
                                onClick = { onUpdateKeys(key1, ch) },
                                label = { Text(ch) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customInput2,
                        onValueChange = { raw ->
                            customInput2 = raw
                            val sanitized = SettingsRepository.sanitizeEnBottomKey(raw, "")
                            if (sanitized.isNotEmpty()) {
                                onUpdateKeys(key1, sanitized)
                            }
                        },
                        label = { Text("右キーに任意の記号を入力") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun FlickSensitivityTestPad(
    sensitivityDp: Float,
    settings: ImeSettings,
    calibrationProfile: TouchCalibrationProfile,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val group = remember { FlickAndRomajiTables.twelveKeyGroups[0] } // あ / い / う / え / お

    var isTouching by remember { mutableStateOf(false) }
    var downPos by remember { mutableStateOf<Offset?>(null) }
    var currentPos by remember { mutableStateOf<Offset?>(null) }
    var activeDirection by remember { mutableStateOf(FlickDirection.CENTER) }
    var lastConfirmedDirection by remember { mutableStateOf<FlickDirection?>(null) }
    var lastDistanceDp by remember { mutableFloatStateOf(0f) }
    var recentChars by remember { mutableStateOf<List<String>>(emptyList()) }

    val latestSensitivityDp by rememberUpdatedState(sensitivityDp)
    val latestLiftoffEnabled by rememberUpdatedState(settings.liftoffDriftFilterEnabled)
    val latestAngleCalEnabled by rememberUpdatedState(settings.autoFlickAngleCalibrationEnabled)
    val latestCalProfile by rememberUpdatedState(calibrationProfile)

    val displayedDir = if (isTouching) activeDirection else lastConfirmedDirection
    val isFlickTriggered = displayedDir != null && displayedDir != FlickDirection.CENTER
    val displayedChar = displayedDir?.let { group.charFor(it) } ?: "あ"
    val directionLabel = when (displayedDir) {
        null -> "キーを触って試せます"
        FlickDirection.CENTER -> "判定：あ"
        FlickDirection.LEFT -> "判定：い（左フリック）"
        FlickDirection.UP -> "判定：う（上フリック）"
        FlickDirection.RIGHT -> "判定：え（右フリック）"
        FlickDirection.DOWN -> "判定：お（下フリック）"
    }
    val stateBadge = when {
        isTouching && isFlickTriggered -> "フリック発動"
        isTouching -> "タップ範囲"
        displayedDir != null -> "確定"
        else -> "待機中"
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline
    val edgeBarColor = if (settings.flickIndicatorColorArgb != 0L) {
        Color(settings.flickIndicatorColorArgb.toInt())
    } else {
        primaryColor
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
        border = BorderStroke(
            width = 1.dp,
            color = if (isFlickTriggered) primaryColor.copy(alpha = 0.65f) else outlineColor.copy(alpha = 0.28f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Top live detection readout
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isFlickTriggered -> primaryColor
                                displayedDir != null -> MaterialTheme.colorScheme.secondaryContainer
                                else -> surfaceVariantColor
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = displayedChar,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isFlickTriggered -> onPrimaryColor
                            displayedDir != null -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> onSurfaceVariantColor
                        }
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = directionLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isFlickTriggered) primaryColor else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "$stateBadge ・ 移動 ${String.format(Locale.US, "%.1f", lastDistanceDp)} dp / 発動 ${sensitivityDp.roundToInt()} dp",
                        style = MaterialTheme.typography.bodySmall,
                        color = onSurfaceVariantColor
                    )
                }
            }

            // Interactive single-key test arena (consumes vertical drag so LazyColumn never scrolls during test!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(176.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val downTimeMs = down.uptimeMillis
                            val startPos = down.position
                            downPos = startPos
                            currentPos = startPos
                            isTouching = true
                            activeDirection = FlickDirection.CENTER
                            lastDistanceDp = 0f

                            var curDir = FlickDirection.CENTER
                            val samples = ArrayList<TouchSample>(8)
                            samples.add(TouchSample(startPos.x, startPos.y, downTimeMs))

                            val angleComp = TouchFlickPhysics.effectiveFlickAngleDeg(
                                calibration = latestCalProfile.twelveKey[0],
                                autoAngleEnabled = latestAngleCalEnabled
                            )

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val threshold = latestSensitivityDp
                                if (!change.pressed) {
                                    change.consume()
                                    val (effX, effY) = if (latestLiftoffEnabled) {
                                        TouchFlickPhysics.filterLiftoffPoint(
                                            downX = startPos.x,
                                            downY = startPos.y,
                                            downTimeMs = downTimeMs,
                                            upX = change.position.x,
                                            upY = change.position.y,
                                            upTimeMs = change.uptimeMillis,
                                            recentSamples = samples,
                                            baseThresholdDp = threshold,
                                            density = density.density
                                        )
                                    } else {
                                        change.position.x to change.position.y
                                    }
                                    val dx = effX - startPos.x
                                    val dy = effY - startPos.y
                                    val distDp = hypot(dx.toDouble(), dy.toDouble()).toFloat() / density.density.coerceAtLeast(1f)
                                    val finalDir = TouchFlickPhysics.evaluateFlickDirection(
                                        dxPx = dx,
                                        dyPx = dy,
                                        elapsedMs = (change.uptimeMillis - downTimeMs).coerceAtLeast(1L),
                                        currentDirection = curDir,
                                        baseThresholdDp = threshold,
                                        density = density.density,
                                        groupIndex = 0,
                                        angleCompensationDeg = angleComp
                                    )
                                    activeDirection = finalDir
                                    lastConfirmedDirection = finalDir
                                    lastDistanceDp = distDp
                                    isTouching = false
                                    downPos = null
                                    currentPos = null
                                    recentChars = (recentChars + group.charFor(finalDir)).takeLast(8)
                                    break
                                } else {
                                    change.consume()
                                    if (samples.size >= 8) samples.removeAt(0)
                                    samples.add(TouchSample(change.position.x, change.position.y, change.uptimeMillis))
                                    currentPos = change.position
                                    val dx = change.position.x - startPos.x
                                    val dy = change.position.y - startPos.y
                                    lastDistanceDp = hypot(dx.toDouble(), dy.toDouble()).toFloat() / density.density.coerceAtLeast(1f)
                                    val nextDir = TouchFlickPhysics.evaluateFlickDirection(
                                        dxPx = dx,
                                        dyPx = dy,
                                        elapsedMs = (change.uptimeMillis - downTimeMs).coerceAtLeast(1L),
                                        currentDirection = curDir,
                                        baseThresholdDp = threshold,
                                        density = density.density,
                                        groupIndex = 0,
                                        angleCompensationDeg = angleComp
                                    )
                                    if (nextDir != curDir) {
                                        curDir = nextDir
                                        activeDirection = nextDir
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // Directional reference badges around the key
                FlickDirectionGuideChip(
                    label = "↑ う",
                    active = displayedDir == FlickDirection.UP,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                )
                FlickDirectionGuideChip(
                    label = "↓ お",
                    active = displayedDir == FlickDirection.DOWN,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                )
                FlickDirectionGuideChip(
                    label = "← い",
                    active = displayedDir == FlickDirection.LEFT,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp)
                )
                FlickDirectionGuideChip(
                    label = "え →",
                    active = displayedDir == FlickDirection.RIGHT,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)
                )

                // Real-sized single 12-key button ("あ") matching actual 58dp key height
                Surface(
                    modifier = Modifier.size(width = 78.dp, height = 58.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (isTouching) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    shadowElevation = if (isTouching) 1.dp else 3.dp,
                    border = BorderStroke(
                        width = if (isTouching) 1.5.dp else 1.dp,
                        color = if (isTouching) primaryColor else outlineColor.copy(alpha = 0.35f)
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Directional flick hints positioned around center (top/bottom/left/right)
                        Text(
                            text = "う",
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            color = if (isTouching && activeDirection == FlickDirection.UP) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp)
                        )
                        Text(
                            text = "お",
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            color = if (isTouching && activeDirection == FlickDirection.DOWN) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp)
                        )
                        Text(
                            text = "い",
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            color = if (isTouching && activeDirection == FlickDirection.LEFT) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 7.dp)
                        )
                        Text(
                            text = "え",
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            color = if (isTouching && activeDirection == FlickDirection.RIGHT) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 7.dp)
                        )
                        Text(
                            text = if (isTouching) group.charFor(activeDirection) else "あ",
                            fontSize = 20.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isTouching && activeDirection != FlickDirection.CENTER) {
                                primaryColor
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.align(Alignment.Center)
                        )

                        // Active flick edge bar directly on the key
                        if (isTouching && activeDirection != FlickDirection.CENTER) {
                            when (activeDirection) {
                                FlickDirection.LEFT -> Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(start = 4.dp)
                                        .width(4.dp)
                                        .height(32.dp)
                                        .clip(CircleShape)
                                        .background(edgeBarColor)
                                )
                                FlickDirection.RIGHT -> Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 4.dp)
                                        .width(4.dp)
                                        .height(32.dp)
                                        .clip(CircleShape)
                                        .background(edgeBarColor)
                                )
                                FlickDirection.UP -> Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 4.dp)
                                        .width(42.dp)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(edgeBarColor)
                                )
                                FlickDirection.DOWN -> Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 4.dp)
                                        .width(42.dp)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(edgeBarColor)
                                )
                                FlickDirection.CENTER -> Unit
                            }
                        }
                    }
                }

                // Visual threshold ring & live drag vector overlay
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val thresholdPx = sensitivityDp * density.density
                    val dashed = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    val activeDown = downPos
                    val activeCur = currentPos

                    if (isTouching && activeDown != null && activeCur != null) {
                        val triggered = activeDirection != FlickDirection.CENTER
                        // Fill tap-zone circle
                        drawCircle(
                            color = (if (triggered) primaryColor else outlineColor).copy(alpha = 0.10f),
                            radius = thresholdPx,
                            center = activeDown
                        )
                        // Threshold boundary ring
                        drawCircle(
                            color = if (triggered) primaryColor else outlineColor.copy(alpha = 0.75f),
                            radius = thresholdPx,
                            center = activeDown,
                            style = Stroke(
                                width = if (triggered) 2.5.dp.toPx() else 1.5.dp.toPx(),
                                pathEffect = if (triggered) null else dashed
                            )
                        )
                        // Drag vector line from touch-down to current finger
                        drawLine(
                            color = if (triggered) primaryColor else onSurfaceVariantColor,
                            start = activeDown,
                            end = activeCur,
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawCircle(
                            color = if (triggered) primaryColor else onSurfaceVariantColor,
                            radius = 5.dp.toPx(),
                            center = activeCur
                        )
                    } else {
                        // Idle reference ring around key center showing exact physical activation radius
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.40f),
                            radius = thresholdPx,
                            center = center,
                            style = Stroke(width = 1.5.dp.toPx(), pathEffect = dashed)
                        )
                    }
                }
            }

            // Progress bar visualizing distance vs flick threshold
            val progress = (lastDistanceDp / sensitivityDp.coerceAtLeast(1f)).coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    color = if (isFlickTriggered) primaryColor else outlineColor,
                    trackColor = surfaceVariantColor
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (recentChars.isEmpty()) {
                            "点線の円を越えるとフリック判定になります"
                        } else {
                            "テスト履歴：${recentChars.joinToString(" ")}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = onSurfaceVariantColor,
                        modifier = Modifier.weight(1f)
                    )
                    if (recentChars.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                recentChars = emptyList()
                                lastConfirmedDirection = null
                                lastDistanceDp = 0f
                            }
                        ) {
                            Text("クリア", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FlickDirectionGuideChip(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        border = BorderStroke(
            width = 1.dp,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
        )
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExperimentalDakutenTestPad(
    settings: ImeSettings,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    // Curated 12-key rows covering every modifier archetype: は(濁/半), た(つ:づ/っ), あ(ぁぃぅぇぉ/ゔ), か(濁), や(ゃゅょ)
    val testableGroups = remember { listOf(5, 3, 0, 1, 7) }
    var selectedGroupIndex by remember { mutableIntStateOf(5) } // Default to は row
    val group = FlickAndRomajiTables.twelveKeyGroups[selectedGroupIndex]

    var isTouching by remember { mutableStateOf(false) }
    var downPos by remember { mutableStateOf<Offset?>(null) }
    var currentPos by remember { mutableStateOf<Offset?>(null) }
    var trailPoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var activeDirection by remember { mutableStateOf(FlickDirection.CENTER) }
    var activeModifier by remember { mutableStateOf(KanaVoicingModifier.NONE) }
    var holdSlideActive by remember { mutableStateOf(false) }
    var triggerSource by remember { mutableStateOf("待機中") }

    var lastConfirmedChar by remember { mutableStateOf<String?>(null) }
    var lastConfirmedDetail by remember { mutableStateOf("仮想キーを触って各ジェスチャーの判定を試せます") }
    var recentChars by remember { mutableStateOf<List<String>>(emptyList()) }

    val latestSettings by rememberUpdatedState(settings)
    val latestGroupIndex by rememberUpdatedState(selectedGroupIndex)

    val filter = settings.experimentalKanaModifierFilter()
    val unifiedAi = settings.experimentalUnifiedModifierAiJudgeEnabled
    val lpMode = settings.effectiveLongPressDakutenMode()
    val postMode = settings.experimentalPostFlickDakutenMode
    val anyFeatureOn = lpMode != LongPressDakutenMode.OFF || postMode != PostFlickDakutenMode.OFF

    fun resolveDisplayChar(
        base: String,
        mod: KanaVoicingModifier,
        wasHoldSlide: Boolean,
        curSettings: ImeSettings
    ): String {
        if (base.isEmpty() || mod == KanaVoicingModifier.NONE) return base
        val f = curSettings.experimentalKanaModifierFilter()
        return if (curSettings.experimentalUnifiedModifierAiJudgeEnabled && !wasHoldSlide) {
            FlickAndRomajiTables.unifiedPreviewLabel(base, f)
        } else {
            FlickAndRomajiTables.applyVoicing(base, mod, f)
        }
    }

    fun modifierKindLabel(
        base: String,
        mod: KanaVoicingModifier,
        wasHoldSlide: Boolean,
        curSettings: ImeSettings
    ): String {
        if (mod == KanaVoicingModifier.NONE) return "清音"
        val f = curSettings.experimentalKanaModifierFilter()
        if (curSettings.experimentalUnifiedModifierAiJudgeEnabled &&
            !wasHoldSlide &&
            FlickAndRomajiTables.unifiedAmbiguousPair(base, f) != null
        ) {
            return "AI自動判断"
        }
        val out = FlickAndRomajiTables.applyVoicing(base, mod, f)
        return when {
            out == FlickAndRomajiTables.toHandakuten(base) -> "半濁音"
            out == FlickAndRomajiTables.toSmallKana(base, f) -> "小文字"
            out == FlickAndRomajiTables.toDakuten(base, f) -> "濁音"
            else -> "清音"
        }
    }

    fun directionName(dir: FlickDirection): String = when (dir) {
        FlickDirection.CENTER -> "タップ"
        FlickDirection.LEFT -> "左フリック"
        FlickDirection.UP -> "上フリック"
        FlickDirection.RIGHT -> "右フリック"
        FlickDirection.DOWN -> "下フリック"
    }

    val liveBaseChar = group.charFor(activeDirection)
    val liveDisplayChar = resolveDisplayChar(liveBaseChar, activeModifier, holdSlideActive, settings)
    val headerChar = if (isTouching) liveDisplayChar else (lastConfirmedChar ?: group.center)
    val isModifiedActive = if (isTouching) {
        activeModifier != KanaVoicingModifier.NONE || holdSlideActive
    } else {
        lastConfirmedChar != null && lastConfirmedChar != group.center
    }
    val headerLine1 = if (isTouching) {
        val kind = modifierKindLabel(liveBaseChar, activeModifier, holdSlideActive, settings)
        "判定：$liveDisplayChar（$kind・${directionName(activeDirection)}）"
    } else {
        lastConfirmedDetail
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline
    val edgeBarColor = if (settings.flickIndicatorColorArgb != 0L) {
        Color(settings.flickIndicatorColorArgb.toInt())
    } else {
        primaryColor
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
        border = BorderStroke(
            width = 1.dp,
            color = if (isModifiedActive) primaryColor.copy(alpha = 0.65f) else outlineColor.copy(alpha = 0.28f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header & test key switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "判定テスト（仮想キー）",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryColor
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    testableGroups.forEach { gIdx ->
                        val gLabel = FlickAndRomajiTables.twelveKeyGroups[gIdx].center
                        val selected = selectedGroupIndex == gIdx
                        Surface(
                            onClick = {
                                selectedGroupIndex = gIdx
                                lastConfirmedChar = null
                                lastConfirmedDetail = "「$gLabel」キーで判定を試せます"
                                triggerSource = "待機中"
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) primaryColor else surfaceVariantColor
                        ) {
                            Text(
                                text = gLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) onPrimaryColor else onSurfaceVariantColor,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Live detection readout
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(width = if (headerChar.length > 1) 56.dp else 44.dp, height = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isTouching && activeModifier != KanaVoicingModifier.NONE -> primaryColor
                                isTouching && holdSlideActive -> tertiaryColor
                                lastConfirmedChar != null -> MaterialTheme.colorScheme.secondaryContainer
                                else -> surfaceVariantColor
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = headerChar,
                        fontSize = if (headerChar.length > 1) 15.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isTouching && activeModifier != KanaVoicingModifier.NONE -> onPrimaryColor
                            isTouching && holdSlideActive -> MaterialTheme.colorScheme.onTertiary
                            lastConfirmedChar != null -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> onSurfaceVariantColor
                        }
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headerLine1,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isTouching && activeModifier != KanaVoicingModifier.NONE) {
                            primaryColor
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    Text(
                        text = if (!anyFeatureOn) {
                            "上の長押しまたはフリック後ジェスチャーをオンにして試してください"
                        } else {
                            "状態：$triggerSource"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = onSurfaceVariantColor
                    )
                }
            }

            // Spacious interactive 12-key virtual test arena (consumes gestures so LazyColumn never scrolls)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(216.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val downTimeMs = down.uptimeMillis
                            val startPos = down.position
                            val grpIdx = latestGroupIndex
                            val grp = FlickAndRomajiTables.twelveKeyGroups[grpIdx]

                            downPos = startPos
                            currentPos = startPos
                            trailPoints = listOf(startPos)
                            isTouching = true
                            activeDirection = FlickDirection.CENTER
                            activeModifier = KanaVoicingModifier.NONE
                            holdSlideActive = false
                            triggerSource = "押下中"

                            var curDir = FlickDirection.CENTER
                            var curMod = KanaVoicingModifier.NONE
                            var isHoldSlide = false
                            var holdAnchor = startPos
                            var settlePos = startPos
                            var lastPos = startPos
                            val postTracker = PostFlickDakutenTracker()
                            val samples = ArrayList<TouchSample>(8)
                            samples.add(TouchSample(startPos.x, startPos.y, downTimeMs))
                            var lpJob: Job? = null

                            fun cancelLp() {
                                lpJob?.cancel()
                                lpJob = null
                            }

                            fun scheduleLp(forDir: FlickDirection) {
                                cancelLp()
                                val s = latestSettings
                                val mode = s.effectiveLongPressDakutenMode()
                                if (!s.isLongPressModifierAllowedForDirection(forDir) || isHoldSlide) return
                                val baseCh = grp.charFor(forDir)
                                val f = s.experimentalKanaModifierFilter()
                                if (!FlickAndRomajiTables.hasPrimaryKanaModifier(baseCh, f)) return
                                lpJob = coroutineScope.launch {
                                    val delayMs = s.experimentalLongPressDelayMs.coerceIn(150, 600).toLong()
                                    if (mode == LongPressDakutenMode.HOLD_SLIDE) {
                                        delay(delayMs)
                                        isHoldSlide = true
                                        holdAnchor = lastPos
                                        curMod = KanaVoicingModifier.NONE
                                        postTracker.reset()
                                        holdSlideActive = true
                                        activeModifier = KanaVoicingModifier.NONE
                                        triggerSource = "ホールド完了（→濁 / ↑半 / ←小 へスライド）"
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else {
                                        delay(delayMs)
                                        if (curMod == KanaVoicingModifier.NONE) {
                                            curMod = KanaVoicingModifier.DAKUTEN
                                            activeModifier = curMod
                                            triggerSource = "長押し（1段階目）"
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (!s.experimentalUnifiedModifierAiJudgeEnabled &&
                                                FlickAndRomajiTables.hasSecondaryKanaModifier(baseCh, f)
                                            ) {
                                                val stage2Ms = (s.experimentalLongPressDelayMs + 40).coerceIn(180, 640).toLong()
                                                delay(stage2Ms)
                                                if (curMod == KanaVoicingModifier.DAKUTEN) {
                                                    curMod = KanaVoicingModifier.HANDAKUTEN
                                                    activeModifier = curMod
                                                    triggerSource = "長押し（2段階目）"
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            scheduleLp(FlickDirection.CENTER)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    val s = latestSettings
                                    val f = s.experimentalKanaModifierFilter()
                                    val curPostMode = s.experimentalPostFlickDakutenMode
                                    val curLpMode = s.effectiveLongPressDakutenMode()
                                    val threshold = s.flickSensitivityDp

                                    if (!change.pressed) {
                                        change.consume()
                                        cancelLp()
                                        val skipLiftoff = isHoldSlide || postTracker.isLocked || curMod != KanaVoicingModifier.NONE
                                        val (effX, effY) = if (!skipLiftoff && s.liftoffDriftFilterEnabled) {
                                            TouchFlickPhysics.filterLiftoffPoint(
                                                downX = startPos.x,
                                                downY = startPos.y,
                                                downTimeMs = downTimeMs,
                                                upX = change.position.x,
                                                upY = change.position.y,
                                                upTimeMs = change.uptimeMillis,
                                                recentSamples = samples,
                                                baseThresholdDp = threshold,
                                                density = density.density
                                            )
                                        } else {
                                            change.position.x to change.position.y
                                        }
                                        val dx = effX - startPos.x
                                        val dy = effY - startPos.y
                                        if (isHoldSlide) {
                                            val baseCh = grp.charFor(curDir)
                                            curMod = FlickDakutenGesturePhysics.evaluateHoldSlideModifier(
                                                dxPx = effX - holdAnchor.x,
                                                dyPx = effY - holdAnchor.y,
                                                current = curMod,
                                                baseChar = baseCh,
                                                filter = f,
                                                density = density.density,
                                                enterDistanceDp = s.experimentalHoldSlideDistanceDp
                                            )
                                        } else if (curPostMode != PostFlickDakutenMode.OFF && postTracker.isLocked) {
                                            val res = postTracker.update(
                                                mode = curPostMode,
                                                rotDxPx = dx,
                                                rotDyPx = dy,
                                                density = density.density,
                                                baseThresholdDp = threshold,
                                                tuning = s.experimentalDakutenTuning()
                                            )
                                            if (res.unlockedToCenter) {
                                                curDir = FlickDirection.CENTER
                                                curMod = KanaVoicingModifier.NONE
                                            } else if (res.voicingChanged) {
                                                curMod = if (s.experimentalUnifiedModifierAiJudgeEnabled && res.voicing != KanaVoicingModifier.NONE) {
                                                    KanaVoicingModifier.DAKUTEN
                                                } else {
                                                    res.voicing
                                                }
                                            }
                                        } else {
                                            val finalDir = TouchFlickPhysics.evaluateFlickDirection(
                                                dxPx = dx,
                                                dyPx = dy,
                                                elapsedMs = (change.uptimeMillis - downTimeMs).coerceAtLeast(1L),
                                                currentDirection = curDir,
                                                baseThresholdDp = threshold,
                                                density = density.density,
                                                groupIndex = grpIdx
                                            )
                                            if (finalDir != curDir) {
                                                curDir = finalDir
                                                curMod = KanaVoicingModifier.NONE
                                            }
                                        }
                                        val baseCh = grp.charFor(curDir)
                                        val finalOut = resolveDisplayChar(baseCh, curMod, isHoldSlide, s)
                                        val kind = modifierKindLabel(baseCh, curMod, isHoldSlide, s)
                                        lastConfirmedChar = finalOut
                                        lastConfirmedDetail = "確定：$finalOut（$kind・${directionName(curDir)}）"
                                        if (curMod == KanaVoicingModifier.NONE) {
                                            triggerSource = if (curDir == FlickDirection.CENTER) "タップ確定" else "通常フリック確定"
                                        }
                                        recentChars = (recentChars + finalOut).takeLast(10)
                                        isTouching = false
                                        holdSlideActive = false
                                        activeDirection = curDir
                                        activeModifier = curMod
                                        downPos = null
                                        currentPos = null
                                        trailPoints = emptyList()
                                        break
                                    } else {
                                        change.consume()
                                        val pos = change.position
                                        lastPos = pos
                                        currentPos = pos
                                        if (samples.size >= 8) samples.removeAt(0)
                                        samples.add(TouchSample(pos.x, pos.y, change.uptimeMillis))
                                        if (trailPoints.isEmpty() ||
                                            hypot((pos.x - trailPoints.last().x).toDouble(), (pos.y - trailPoints.last().y).toDouble()) >= 4.0
                                        ) {
                                            trailPoints = (trailPoints + pos).takeLast(64)
                                        }
                                        val dx = pos.x - startPos.x
                                        val dy = pos.y - startPos.y

                                        if (isHoldSlide) {
                                            val baseCh = grp.charFor(curDir)
                                            val nextMod = FlickDakutenGesturePhysics.evaluateHoldSlideModifier(
                                                dxPx = pos.x - holdAnchor.x,
                                                dyPx = pos.y - holdAnchor.y,
                                                current = curMod,
                                                baseChar = baseCh,
                                                filter = f,
                                                density = density.density,
                                                enterDistanceDp = s.experimentalHoldSlideDistanceDp
                                            )
                                            if (nextMod != curMod) {
                                                curMod = nextMod
                                                activeModifier = nextMod
                                                triggerSource = when (nextMod) {
                                                    KanaVoicingModifier.DAKUTEN -> "ホールド→右スライド（濁音）"
                                                    KanaVoicingModifier.HANDAKUTEN -> "ホールド→上スライド（半濁音）"
                                                    KanaVoicingModifier.SMALL_KANA -> "ホールド→左スライド（小文字）"
                                                    KanaVoicingModifier.NONE -> "ホールド中（中央＝元の文字）"
                                                }
                                                haptic.performHapticFeedback(
                                                    if (nextMod == KanaVoicingModifier.HANDAKUTEN) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove
                                                )
                                            }
                                        } else if (curPostMode != PostFlickDakutenMode.OFF && postTracker.isLocked) {
                                            val res = postTracker.update(
                                                mode = curPostMode,
                                                rotDxPx = dx,
                                                rotDyPx = dy,
                                                density = density.density,
                                                baseThresholdDp = threshold,
                                                tuning = s.experimentalDakutenTuning()
                                            )
                                            if (res.unlockedToCenter) {
                                                curDir = FlickDirection.CENTER
                                                curMod = KanaVoicingModifier.NONE
                                                activeDirection = curDir
                                                activeModifier = curMod
                                                settlePos = pos
                                                triggerSource = "中央へ戻して解除"
                                                scheduleLp(curDir)
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (res.voicingChanged) {
                                                val eff = if (s.experimentalUnifiedModifierAiJudgeEnabled && res.voicing != KanaVoicingModifier.NONE) {
                                                    KanaVoicingModifier.DAKUTEN
                                                } else {
                                                    res.voicing
                                                }
                                                val baseCh = grp.charFor(curDir)
                                                val prevDisp = resolveDisplayChar(baseCh, curMod, false, s)
                                                val nextDisp = resolveDisplayChar(baseCh, eff, false, s)
                                                curMod = eff
                                                activeModifier = eff
                                                if (eff != KanaVoicingModifier.NONE) {
                                                    cancelLp()
                                                    triggerSource = when (curPostMode) {
                                                        PostFlickDakutenMode.CIRCULAR_TURN -> "指回し発動"
                                                        PostFlickDakutenMode.PERPENDICULAR_SLIDE -> if (eff == KanaVoicingModifier.HANDAKUTEN) "往復スライド（2往復）" else "往復スライド（1往復）"
                                                        PostFlickDakutenMode.DEEP_FLICK -> if (eff == KanaVoicingModifier.HANDAKUTEN) "2段階フリック（奥）" else "2段階フリック（1段階）"
                                                        PostFlickDakutenMode.RETURN_FLICK -> if (eff == KanaVoicingModifier.HANDAKUTEN) "フリック戻し（2回目）" else "フリック戻し（1回目）"
                                                        PostFlickDakutenMode.OFF -> "発動"
                                                    }
                                                } else {
                                                    settlePos = pos
                                                    triggerSource = "フリック中（${directionName(curDir)}）"
                                                    scheduleLp(curDir)
                                                }
                                                if (nextDisp != prevDisp) {
                                                    val strong = !s.experimentalUnifiedModifierAiJudgeEnabled &&
                                                        eff == KanaVoicingModifier.HANDAKUTEN &&
                                                        FlickAndRomajiTables.hasSecondaryKanaModifier(baseCh, f)
                                                    haptic.performHapticFeedback(if (strong) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
                                                }
                                            } else if (s.isLongPressModifierAllowedForDirection(curDir) && curMod == KanaVoicingModifier.NONE) {
                                                val drift = hypot((pos.x - settlePos.x).toDouble(), (pos.y - settlePos.y).toDouble()).toFloat()
                                                if (drift > FlickDakutenGesturePhysics.LONG_PRESS_STILL_TOLERANCE_DP * density.density) {
                                                    settlePos = pos
                                                    scheduleLp(curDir)
                                                }
                                            }
                                        } else {
                                            val nextDir = TouchFlickPhysics.evaluateFlickDirection(
                                                dxPx = dx,
                                                dyPx = dy,
                                                elapsedMs = (change.uptimeMillis - downTimeMs).coerceAtLeast(1L),
                                                currentDirection = curDir,
                                                baseThresholdDp = threshold,
                                                density = density.density,
                                                groupIndex = grpIdx
                                            )
                                            if (nextDir != curDir) {
                                                curDir = nextDir
                                                curMod = KanaVoicingModifier.NONE
                                                activeDirection = curDir
                                                activeModifier = curMod
                                                settlePos = pos
                                                val targetCh = grp.charFor(nextDir)
                                                if (nextDir != FlickDirection.CENTER &&
                                                    curPostMode != PostFlickDakutenMode.OFF &&
                                                    FlickAndRomajiTables.hasPrimaryKanaModifier(targetCh, f)
                                                ) {
                                                    postTracker.lock(nextDir, dx, dy)
                                                    triggerSource = "フリック固定（${directionName(nextDir)}）"
                                                } else {
                                                    postTracker.reset()
                                                    triggerSource = if (nextDir == FlickDirection.CENTER) "タップ範囲" else "通常フリック（${directionName(nextDir)}）"
                                                }
                                                scheduleLp(curDir)
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (s.isLongPressModifierAllowedForDirection(curDir) && curMod == KanaVoicingModifier.NONE) {
                                                val drift = hypot((pos.x - settlePos.x).toDouble(), (pos.y - settlePos.y).toDouble()).toFloat()
                                                if (drift > FlickDakutenGesturePhysics.LONG_PRESS_STILL_TOLERANCE_DP * density.density) {
                                                    settlePos = pos
                                                    scheduleLp(curDir)
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally {
                                cancelLp()
                                isTouching = false
                                holdSlideActive = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                // Surrounding petal direction labels for the selected key
                if (group.up.isNotEmpty()) {
                    FlickDirectionGuideChip(
                        label = "↑ ${group.up}",
                        active = isTouching && activeDirection == FlickDirection.UP,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                    )
                }
                if (group.down.isNotEmpty()) {
                    FlickDirectionGuideChip(
                        label = "↓ ${group.down}",
                        active = isTouching && activeDirection == FlickDirection.DOWN,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    )
                }
                if (group.left.isNotEmpty()) {
                    FlickDirectionGuideChip(
                        label = "← ${group.left}",
                        active = isTouching && activeDirection == FlickDirection.LEFT,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp)
                    )
                }
                if (group.right.isNotEmpty()) {
                    FlickDirectionGuideChip(
                        label = "${group.right} →",
                        active = isTouching && activeDirection == FlickDirection.RIGHT,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)
                    )
                }

                // Real-sized 12-key virtual button
                Surface(
                    modifier = Modifier.size(width = 78.dp, height = 58.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = if (isTouching) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    shadowElevation = if (isTouching) 1.dp else 3.dp,
                    border = BorderStroke(
                        width = if (isTouching) 1.5.dp else 1.dp,
                        color = if (isTouching) primaryColor else outlineColor.copy(alpha = 0.35f)
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (group.up.isNotEmpty()) {
                            Text(
                                text = group.up,
                                fontSize = 9.sp,
                                lineHeight = 10.sp,
                                color = if (isTouching && activeDirection == FlickDirection.UP) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp)
                            )
                        }
                        if (group.down.isNotEmpty()) {
                            Text(
                                text = group.down,
                                fontSize = 9.sp,
                                lineHeight = 10.sp,
                                color = if (isTouching && activeDirection == FlickDirection.DOWN) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp)
                            )
                        }
                        if (group.left.isNotEmpty()) {
                            Text(
                                text = group.left,
                                fontSize = 9.sp,
                                lineHeight = 10.sp,
                                color = if (isTouching && activeDirection == FlickDirection.LEFT) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                                modifier = Modifier.align(Alignment.CenterStart).padding(start = 7.dp)
                            )
                        }
                        if (group.right.isNotEmpty()) {
                            Text(
                                text = group.right,
                                fontSize = 9.sp,
                                lineHeight = 10.sp,
                                color = if (isTouching && activeDirection == FlickDirection.RIGHT) primaryColor else onSurfaceVariantColor.copy(alpha = 0.72f),
                                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 7.dp)
                            )
                        }
                        val centerKeyText = if (isTouching) liveDisplayChar else group.center
                        Text(
                            text = centerKeyText,
                            fontSize = if (centerKeyText.length > 1) 14.sp else 20.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (isTouching && (activeModifier != KanaVoicingModifier.NONE || activeDirection != FlickDirection.CENTER)) {
                                primaryColor
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }

                // Live touch trail & threshold visualization
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val start = downPos
                    val cur = currentPos
                    if (isTouching && start != null && cur != null) {
                        val baseRadPx = settings.flickSensitivityDp * density.density
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.28f),
                            radius = baseRadPx,
                            center = start,
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                            )
                        )
                        if (postMode == PostFlickDakutenMode.DEEP_FLICK) {
                            val deep1Px = (settings.flickSensitivityDp + settings.experimentalDeepFlickExtraDistanceDp)
                                .coerceIn(26f, 84f) * density.density
                            drawCircle(
                                color = tertiaryColor.copy(alpha = 0.25f),
                                radius = deep1Px,
                                center = start,
                                style = Stroke(
                                    width = 1.2.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                                )
                            )
                        }
                        if (trailPoints.size >= 2) {
                            val path = Path().apply {
                                moveTo(trailPoints.first().x, trailPoints.first().y)
                                for (idx in 1 until trailPoints.size) {
                                    lineTo(trailPoints[idx].x, trailPoints[idx].y)
                                }
                            }
                            drawPath(
                                path = path,
                                color = if (activeModifier != KanaVoicingModifier.NONE) primaryColor.copy(alpha = 0.78f) else edgeBarColor.copy(alpha = 0.65f),
                                style = Stroke(
                                    width = 3.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                        }
                        drawCircle(
                            color = primaryColor.copy(alpha = 0.6f),
                            radius = 4.dp.toPx(),
                            center = start
                        )
                        drawCircle(
                            color = if (activeModifier != KanaVoicingModifier.NONE) primaryColor else edgeBarColor,
                            radius = 6.dp.toPx(),
                            center = cur
                        )
                    }
                }

                // Hold-to-slide directional cross preview badge while active
                if (isTouching && holdSlideActive) {
                    val dCh = FlickAndRomajiTables.toDakuten(liveBaseChar, filter)
                    val hCh = FlickAndRomajiTables.toHandakuten(liveBaseChar)
                    val sCh = FlickAndRomajiTables.toSmallKana(liveBaseChar, filter)
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shadowElevation = 4.dp,
                        border = BorderStroke(1.5.dp, tertiaryColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (sCh != null) {
                                FlickDirectionGuideChip(
                                    label = "←小 $sCh",
                                    active = activeModifier == KanaVoicingModifier.SMALL_KANA
                                )
                            }
                            if (hCh != null) {
                                FlickDirectionGuideChip(
                                    label = "↑半 $hCh",
                                    active = activeModifier == KanaVoicingModifier.HANDAKUTEN
                                )
                            }
                            FlickDirectionGuideChip(
                                label = liveBaseChar,
                                active = activeModifier == KanaVoicingModifier.NONE
                            )
                            if (dCh != null) {
                                FlickDirectionGuideChip(
                                    label = "→濁 $dCh",
                                    active = activeModifier == KanaVoicingModifier.DAKUTEN
                                )
                            }
                        }
                    }
                } else if (isTouching && activeModifier != KanaVoicingModifier.NONE) {
                    // Prominent accented floating pill preview matching actual keyboard behavior
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = primaryColor,
                        shadowElevation = 4.dp
                    ) {
                        Text(
                            text = liveDisplayChar,
                            fontSize = if (liveDisplayChar.length > 1) 16.sp else 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = onPrimaryColor,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Recent confirmed output history
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (recentChars.isEmpty()) {
                        if (unifiedAi) {
                            "AI自動判断 ON：ば/ぱ・っ/づ は入力後に AI が文脈から確定します"
                        } else {
                            "キーを押したまま回す・往復・深く伸ばす・戻す・長押し等を試せます"
                        }
                    } else {
                        "テスト履歴：${recentChars.joinToString(" ")}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = onSurfaceVariantColor,
                    modifier = Modifier.weight(1f)
                )
                if (recentChars.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            recentChars = emptyList()
                            lastConfirmedChar = null
                            lastConfirmedDetail = "仮想キーを触って各ジェスチャーの判定を試せます"
                            triggerSource = "待機中"
                        }
                    ) {
                        Text("クリア", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
