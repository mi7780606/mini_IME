package io.github.miniime.keyboard.ui.settings

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.room.withTransaction
import io.github.miniime.keyboard.MiniImeApplication
import io.github.miniime.keyboard.R
import io.github.miniime.keyboard.data.DarkModePolicy
import io.github.miniime.keyboard.data.FlickIndicatorStyle
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.SnippetEntity
import io.github.miniime.keyboard.data.ThemeMode
import io.github.miniime.keyboard.data.TsvDictionaryCodec
import io.github.miniime.keyboard.data.UserDictionaryEntity
import io.github.miniime.keyboard.engine.UserDictWord
import io.github.miniime.keyboard.ime.KeyboardLayouts
import io.github.miniime.keyboard.ime.MiniImeService
import io.github.miniime.keyboard.ime.ShiftState
import io.github.miniime.keyboard.ime.view.KeyboardCanvasView
import io.github.miniime.keyboard.theme.BitmapDecodeHelper
import io.github.miniime.keyboard.theme.CustomThemeSpec
import io.github.miniime.keyboard.theme.InstalledCustomTheme
import io.github.miniime.keyboard.theme.ResolvedTheme
import io.github.miniime.keyboard.theme.ThemeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeCustomizationScreen(
    app: MiniImeApplication,
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installedThemes by remember { mutableStateOf<List<InstalledCustomTheme>>(emptyList()) }
    LaunchedEffect(Unit) {
        installedThemes = withContext(Dispatchers.IO) {
            app.themeRepository.listInstalledThemes()
        }
    }
    var spacebarLabel by remember(settings.spacebarCustomLabel) { mutableStateOf(settings.spacebarCustomLabel) }
    var showVisualHeightAdjuster by remember { mutableStateOf(false) }

    val activeCustom = remember(settings.activeCustomThemeId, installedThemes) {
        installedThemes.firstOrNull { it.spec.id == settings.activeCustomThemeId }
    }
    val liveResolved = remember(settings, activeCustom) {
        ThemeResolver.resolve(
            context = context,
            settings = settings,
            customTheme = activeCustom?.spec,
            customThemeImagePath = activeCustom?.imageFile?.absolutePath
        )
    }

    val builtInVisualModes = remember {
        listOf(
            ThemeMode.MATERIAL_YOU,
            ThemeMode.LIGHT_GBOARD,
            ThemeMode.DARK_GBOARD,
            ThemeMode.AMOLED_DARK,
            ThemeMode.OCEAN_BLUE,
            ThemeMode.SAKURA_PINK,
            ThemeMode.FOREST_GREEN,
            ThemeMode.LAVENDER_MIST,
            ThemeMode.FROSTED_GLASS_LIGHT,
            ThemeMode.FROSTED_GLASS_DARK
        )
    }

    val pickBgImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val copied = app.themeRepository.copyBackgroundImageFromUri(uri)
                if (copied != null) {
                    app.settingsRepository.update { it.copy(backgroundImagePath = copied.absolutePath) }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "背景画像を設定しました", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "背景画像の読み込みに失敗しました（16MB以下・有効な画像を選択してください）", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val importThemeZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val imported = context.contentResolver.openInputStream(uri)?.use { stream ->
                        app.themeRepository.importThemeZip(stream)
                    }
                    if (imported != null) {
                        app.settingsRepository.update {
                            it.copy(
                                themeMode = ThemeMode.CUSTOM,
                                activeCustomThemeId = imported.spec.id,
                                backgroundImagePath = if (imported.imageFile != null) null else it.backgroundImagePath,
                                frostedGlassEnabled = imported.spec.frostedGlassDefault,
                                backgroundOpacity = imported.spec.backgroundOpacityDefault
                            )
                        }
                        val refreshed = app.themeRepository.listInstalledThemes()
                        withContext(Dispatchers.Main) {
                            installedThemes = refreshed
                            Toast.makeText(context, "テーマ「${imported.spec.name}」を読み込みました", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "テーマ読込エラー: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val exportThemeZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    // Use un-multiplied base palette so re-importing never compounds opacity alpha
                    val base = ThemeResolver.resolveBasePalette(context, settings, activeCustom?.spec)
                    val spec = CustomThemeSpec(
                        id = "mini_ime_export_${System.currentTimeMillis()}",
                        name = "Mini IME Export Theme",
                        keyboardBgArgb = base.keyboardBg.toLong() and 0xFFFFFFFFL,
                        keyBgArgb = base.keyBg.toLong() and 0xFFFFFFFFL,
                        keyPressedBgArgb = base.keyPressedBg.toLong() and 0xFFFFFFFFL,
                        specialKeyBgArgb = base.specialKeyBg.toLong() and 0xFFFFFFFFL,
                        accentKeyBgArgb = base.accentKeyBg.toLong() and 0xFFFFFFFFL,
                        accentKeyTextArgb = base.accentKeyText.toLong() and 0xFFFFFFFFL,
                        keyTextArgb = base.keyText.toLong() and 0xFFFFFFFFL,
                        keyHintTextArgb = base.keyHintText.toLong() and 0xFFFFFFFFL,
                        keyBorderArgb = base.keyBorder.toLong() and 0xFFFFFFFFL,
                        candidateBarBgArgb = base.candidateBarBg.toLong() and 0xFFFFFFFFL,
                        candidateTextArgb = base.candidateText.toLong() and 0xFFFFFFFFL,
                        popupBgArgb = base.popupBg.toLong() and 0xFFFFFFFFL,
                        popupTextArgb = base.popupText.toLong() and 0xFFFFFFFFL,
                        frostedGlassDefault = settings.frostedGlassEnabled,
                        backgroundOpacityDefault = settings.backgroundOpacity,
                        backgroundImageDimAlpha = settings.backgroundImageDimAlpha
                    )
                    val bgFile = app.themeRepository.resolveSafeBackgroundFile(settings.backgroundImagePath)
                        ?: activeCustom?.imageFile?.takeIf { it.exists() }
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        app.themeRepository.exportThemeZip(spec, bgFile, out)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "テーマZIPをエクスポートしました", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "エクスポートエラー: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    SettingsSubScaffold(title = "外観・レイアウト", onBack = onBack) { modifier ->
        LazyColumn(modifier = modifier) {
            // 1. Live Interactive Keyboard Preview
            item {
                SectionHeader("ライブプレビュー")
                LiveKeyboardPreviewBanner(
                    settings = settings,
                    resolved = liveResolved,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
                SwitchSettingRow(
                    title = "キーの枠線・縁を表示",
                    subtitle = "オフにするとキーの枠と背景をなくしたフラットな外観になります",
                    checked = settings.keyBorderEnabled,
                    onCheckedChange = { v -> onUpdate { it.copy(keyBorderEnabled = v) } }
                )
                if (!settings.keyBorderEnabled) {
                    SwitchSettingRow(
                        title = "12キー左右の仕切り線を表示",
                        subtitle = "縁なしモード時に中央の仮名キー列と左右機能列の境界へ極細ラインを表示します",
                        checked = settings.show12KeySideDividers,
                        onCheckedChange = { v -> onUpdate { it.copy(show12KeySideDividers = v) } }
                    )
                }
            }

            // 2. Visual 2-column Theme Gallery
            item {
                SectionHeader("テーマギャラリー（タップして切り替え）")
            }
            items(builtInVisualModes.chunked(2)) { rowModes ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowModes.forEach { mode ->
                        val preview = remember(mode, settings.darkModePolicy) {
                            ThemeResolver.resolveModePreview(context, mode, settings.darkModePolicy)
                        }
                        val selected = settings.themeMode == mode
                        VisualThemeThumbnailCard(
                            title = mode.displayName,
                            preview = preview,
                            selected = selected,
                            keyBorders = settings.keyBorderEnabled,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val isFrosted = mode == ThemeMode.FROSTED_GLASS_LIGHT || mode == ThemeMode.FROSTED_GLASS_DARK
                                onUpdate {
                                    it.copy(
                                        themeMode = mode,
                                        backgroundImagePath = if (isFrosted) null else it.backgroundImagePath,
                                        frostedGlassEnabled = isFrosted,
                                        backgroundOpacity = if (isFrosted) 0.68f else 1.0f
                                    )
                                }
                            }
                        )
                    }
                    if (rowModes.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }

            // Installed Custom ZIP themes as visual cards
            if (installedThemes.isNotEmpty()) {
                item { SectionHeader("インポート済みカスタムテーマ") }
                items(installedThemes.chunked(2)) { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { installed ->
                            val preview = remember(installed) {
                                ThemeResolver.resolveModePreview(
                                    context = context,
                                    mode = ThemeMode.CUSTOM,
                                    customTheme = installed.spec,
                                    customThemeImagePath = installed.imageFile?.absolutePath
                                )
                            }
                            val selected = settings.themeMode == ThemeMode.CUSTOM && settings.activeCustomThemeId == installed.spec.id
                            VisualThemeThumbnailCard(
                                title = installed.spec.name,
                                preview = preview,
                                selected = selected,
                                keyBorders = settings.keyBorderEnabled,
                                modifier = Modifier.weight(1f),
                                onDelete = {
                                    val targetId = installed.spec.id
                                    val wasSelected = selected
                                    scope.launch(Dispatchers.IO) {
                                        app.themeRepository.deleteTheme(targetId)
                                        val refreshed = app.themeRepository.listInstalledThemes()
                                        if (wasSelected) {
                                            app.settingsRepository.update {
                                                if (it.activeCustomThemeId == targetId) {
                                                    it.copy(
                                                        themeMode = ThemeMode.MATERIAL_YOU,
                                                        activeCustomThemeId = null
                                                    )
                                                } else {
                                                    it
                                                }
                                            }
                                        }
                                        withContext(Dispatchers.Main) {
                                            installedThemes = refreshed
                                        }
                                    }
                                },
                                onClick = {
                                    onUpdate {
                                        it.copy(
                                            themeMode = ThemeMode.CUSTOM,
                                            activeCustomThemeId = installed.spec.id,
                                            backgroundImagePath = if (installed.imageFile != null) null else it.backgroundImagePath,
                                            frostedGlassEnabled = installed.spec.frostedGlassDefault,
                                            backgroundOpacity = installed.spec.backgroundOpacityDefault
                                        )
                                    }
                                }
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            item {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        DarkModePolicy.SYSTEM to "システム追従",
                        DarkModePolicy.LIGHT to "ライト固定",
                        DarkModePolicy.DARK to "ダーク固定"
                    ).forEach { (policy, label) ->
                        FilterChip(
                            selected = settings.darkModePolicy == policy,
                            onClick = { onUpdate { it.copy(darkModePolicy = policy) } },
                            label = { Text(label) }
                        )
                    }
                }
            }

            item {
                KeyboardHeightSettingSection(
                    heightScale = settings.keyboardHeightScale,
                    onHeightScaleChange = { v -> onUpdate { it.copy(keyboardHeightScale = v) } },
                    onOpenVisualAdjuster = { showVisualHeightAdjuster = true }
                )
            }

            item { HorizontalDivider(); SectionHeader("フリック表示") }
            item {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FlickIndicatorStyle.entries.forEach { style ->
                        FilterChip(
                            selected = settings.flickIndicatorStyle == style,
                            onClick = { onUpdate { it.copy(flickIndicatorStyle = style) } },
                            label = { Text(style.label) }
                        )
                    }
                }
            }
            if (settings.flickIndicatorStyle == FlickIndicatorStyle.EDGE_BAR ||
                settings.flickIndicatorStyle == FlickIndicatorStyle.EDGE_BAR_AND_POPUP
            ) {
                item {
                    val activeBarColor = if (settings.flickIndicatorColorArgb != 0L) {
                        Color(settings.flickIndicatorColorArgb.toInt())
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                    var hexInput by remember(settings.flickIndicatorColorArgb) {
                        mutableStateOf(
                            if (settings.flickIndicatorColorArgb == 0L) ""
                            else String.format(Locale.US, "#%06X", settings.flickIndicatorColorArgb.toInt() and 0xFFFFFF)
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF141317))
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 96.dp, height = 66.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF4F4657))
                            ) {
                                Text(
                                    text = "あ",
                                    color = Color(0xFFF3EDF7),
                                    fontSize = 26.sp,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 6.dp)
                                        .width(settings.flickIndicatorThicknessDp.coerceIn(2f, 10f).dp)
                                        .height((66f * settings.flickIndicatorLengthRatio.coerceIn(0.25f, 0.88f)).dp)
                                        .clip(CircleShape)
                                        .background(activeBarColor)
                                )
                            }
                        }

                        val swatches = listOf(
                            0xFFFF70A6L to Color(0xFFFF70A6),
                            0L to MaterialTheme.colorScheme.primary,
                            0xFF38BDF8L to Color(0xFF38BDF8),
                            0xFF3B82F6L to Color(0xFF3B82F6),
                            0xFFA855F7L to Color(0xFFA855F7),
                            0xFF34D399L to Color(0xFF34D399),
                            0xFFFB923CL to Color(0xFFFB923C),
                            0xFFF43F5EL to Color(0xFFF43F5E),
                            0xFFFFFFFFL to Color(0xFFFFFFFF)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            swatches.forEach { (argb, swatchColor) ->
                                val isSelected = settings.flickIndicatorColorArgb == argb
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
                                        .clickable { onUpdate { it.copy(flickIndicatorColorArgb = argb) } },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "選択中",
                                            tint = if (argb == 0xFFFFFFFFL) Color.Black else Color.White,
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
                                        onUpdate { it.copy(flickIndicatorColorArgb = 0xFF000000L or rgb) }
                                    }
                                } else if (cleaned.isEmpty()) {
                                    onUpdate { it.copy(flickIndicatorColorArgb = 0L) }
                                }
                            },
                            label = { Text("カスタムHEXカラー（例: #FF70A6、空欄でテーマ自動）") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }
                item {
                    SliderSettingRow(
                        title = "フリックバーの太さ",
                        valueLabel = "${String.format(Locale.US, "%.1f", settings.flickIndicatorThicknessDp)} dp",
                        value = settings.flickIndicatorThicknessDp,
                        valueRange = 2f..9f,
                        formatLabel = { "${String.format(Locale.US, "%.1f", it)} dp" },
                        onValueChange = { v -> onUpdate { it.copy(flickIndicatorThicknessDp = v) } }
                    )
                }
                item {
                    SliderSettingRow(
                        title = "フリックバーの長さ比率",
                        valueLabel = "${(settings.flickIndicatorLengthRatio * 100).roundToInt()}%",
                        value = settings.flickIndicatorLengthRatio,
                        valueRange = 0.25f..0.85f,
                        formatLabel = { "${(it * 100).roundToInt()}%" },
                        onValueChange = { v -> onUpdate { it.copy(flickIndicatorLengthRatio = v) } }
                    )
                }
            }

            item { HorizontalDivider(); SectionHeader("キーの視覚効果") }
            item {
                SwitchSettingRow(
                    title = "12キーの上下左右にフリック文字ヒントを表示",
                    subtitle = "キーの中央文字のまわりにフリック方向の文字（い・う・え・お等）を配置します",
                    checked = settings.show12KeyFlickHints,
                    onCheckedChange = { v -> onUpdate { it.copy(show12KeyFlickHints = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "キー押下時のハイライトを表示",
                    subtitle = "オフにすると日本語・英字キーボードでキーを押したときに背景が光らなくなります",
                    checked = settings.showKeyPressHighlight,
                    onCheckedChange = { v -> onUpdate { it.copy(showKeyPressHighlight = v) } }
                )
            }
            item {
                SwitchSettingRow(
                    title = "英字・QWERTY のキーポップアップを表示",
                    subtitle = "オフにすると英字キーボードで文字を打ったときの吹き出しポップアップを表示しません",
                    checked = settings.showCharKeyPopup,
                    onCheckedChange = { v -> onUpdate { it.copy(showCharKeyPopup = v) } }
                )
            }

            item {
                HorizontalDivider()
                ExpandableSettingsSection(
                    title = "詳細デザイン設定",
                    subtitle = "背面ブラー・余白・角丸・文字サイズ・スペースバー・背景画像・テーマZIP"
                ) {
                    SectionHeader("背面ブラー・透過")
                    SwitchSettingRow(
                        title = "背面ブラー",
                        subtitle = "Android 14+ のシステムブラーでキーボード背面を透過ぼかしします",
                        checked = settings.frostedGlassEnabled,
                        onCheckedChange = { v ->
                            onUpdate {
                                it.copy(
                                    frostedGlassEnabled = v,
                                    backgroundOpacity = if (v && it.backgroundOpacity > 0.78f) 0.68f else it.backgroundOpacity
                                )
                            }
                        }
                    )
                    if (settings.frostedGlassEnabled) {
                        SliderSettingRow(
                            title = "ブラー強度",
                            valueLabel = "${settings.frostedGlassBlurRadius} px",
                            value = settings.frostedGlassBlurRadius.toFloat(),
                            valueRange = 12f..100f,
                            formatLabel = { "${it.roundToInt()} px" },
                            onValueChange = { v -> onUpdate { it.copy(frostedGlassBlurRadius = v.roundToInt()) } }
                        )
                    }
                    SliderSettingRow(
                        title = "背景の不透明度",
                        valueLabel = "${(settings.backgroundOpacity * 100).roundToInt()}%",
                        value = settings.backgroundOpacity,
                        valueRange = 0.25f..1.0f,
                        formatLabel = { "${(it * 100).roundToInt()}%" },
                        onValueChange = { v -> onUpdate { it.copy(backgroundOpacity = v) } }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    SectionHeader("余白・角丸・文字サイズ")
                    SliderSettingRow(
                        title = "左右余白",
                        valueLabel = "${settings.horizontalMarginDp.roundToInt()} dp",
                        value = settings.horizontalMarginDp,
                        valueRange = 0f..20f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(horizontalMarginDp = v) } }
                    )
                    SliderSettingRow(
                        title = "下部余白",
                        valueLabel = "${settings.bottomMarginDp.roundToInt()} dp",
                        value = settings.bottomMarginDp,
                        valueRange = 0f..24f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(bottomMarginDp = v) } }
                    )
                    SliderSettingRow(
                        title = "パネル角丸半径",
                        valueLabel = "${settings.panelCornerRadiusDp.roundToInt()} dp",
                        value = settings.panelCornerRadiusDp,
                        valueRange = 0f..28f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(panelCornerRadiusDp = v) } }
                    )
                    SliderSettingRow(
                        title = "キー角丸半径（枠線オン時）",
                        valueLabel = "${settings.keyCornerRadiusDp.roundToInt()} dp",
                        value = settings.keyCornerRadiusDp,
                        valueRange = 2f..18f,
                        formatLabel = { "${it.roundToInt()} dp" },
                        onValueChange = { v -> onUpdate { it.copy(keyCornerRadiusDp = v) } }
                    )
                    SliderSettingRow(
                        title = "キー文字サイズ倍率",
                        valueLabel = "${(settings.keyFontScale * 100).roundToInt()}%",
                        value = settings.keyFontScale,
                        valueRange = 0.80f..1.30f,
                        formatLabel = { "${(it * 100).roundToInt()}%" },
                        onValueChange = { v -> onUpdate { it.copy(keyFontScale = v) } }
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    SectionHeader("スペースバーのカスタマイズ")
                    SwitchSettingRow(
                        title = "スペースバーの表示・色をカスタマイズ",
                        checked = settings.spacebarCustomEnabled,
                        onCheckedChange = { v -> onUpdate { it.copy(spacebarCustomEnabled = v) } }
                    )
                    if (settings.spacebarCustomEnabled) {
                        OutlinedTextField(
                            value = spacebarLabel,
                            onValueChange = {
                                spacebarLabel = it
                                onUpdate { s -> s.copy(spacebarCustomLabel = it) }
                            },
                            label = { Text("スペースバー表示テキスト / ロゴ") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            singleLine = true
                        )
                        var spaceHexInput by remember(settings.spacebarCustomBgArgb) {
                            mutableStateOf(
                                if (settings.spacebarCustomBgArgb == 0L) ""
                                else String.format(Locale.US, "#%06X", settings.spacebarCustomBgArgb.toInt() and 0xFFFFFF)
                            )
                        }
                        val swatches = listOf(
                            0L to Color(0xFF9AA0A6),
                            0xFF1A73E8L to Color(0xFF1A73E8),
                            0xFF00897BL to Color(0xFF00897B),
                            0xFF7B1FA2L to Color(0xFF7B1FA2),
                            0xFFD81B60L to Color(0xFFD81B60),
                            0xFFEF6C00L to Color(0xFFEF6C00),
                            0xFFFBBF24L to Color(0xFFFBBF24),
                            0xFFF3F4F6L to Color(0xFFF3F4F6),
                            0xFF212121L to Color(0xFF212121)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                swatches.forEach { (argb, color) ->
                                    val isSelected = settings.spacebarCustomBgArgb == argb
                                    val isDarkSwatch = argb == 0L || ThemeResolver.isColorDark(argb.toInt())
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(color)
                                            .border(
                                                width = if (isSelected) 2.5.dp else 1.dp,
                                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.4f),
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                val autoText = when {
                                                    argb == 0L -> 0L
                                                    ThemeResolver.isColorDark(argb.toInt()) -> 0xFFFFFFFFL
                                                    else -> 0xFF1F1F1FL
                                                }
                                                onUpdate {
                                                    it.copy(
                                                        spacebarCustomBgArgb = argb,
                                                        spacebarCustomTextArgb = autoText
                                                    )
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "選択中",
                                                tint = if (isDarkSwatch) Color.White else Color.Black,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = spaceHexInput,
                                onValueChange = { raw ->
                                    spaceHexInput = raw
                                    val cleaned = raw.trim().removePrefix("#")
                                    if (cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                        cleaned.toLongOrNull(16)?.let { rgb ->
                                            val argb = 0xFF000000L or rgb
                                            val autoText = if (ThemeResolver.isColorDark(argb.toInt())) 0xFFFFFFFFL else 0xFF1F1F1FL
                                            onUpdate {
                                                it.copy(
                                                    spacebarCustomBgArgb = argb,
                                                    spacebarCustomTextArgb = autoText
                                                )
                                            }
                                        }
                                    } else if (cleaned.isEmpty()) {
                                        onUpdate {
                                            it.copy(
                                                spacebarCustomBgArgb = 0L,
                                                spacebarCustomTextArgb = 0L
                                            )
                                        }
                                    }
                                },
                                label = { Text("カスタムHEXカラー（例: #1A73E8、空欄でテーマ標準）") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    SectionHeader("背景画像・カスタムテーマ ZIP")
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = { pickBgImageLauncher.launch("image/*") }) {
                            Text("背景画像を選択")
                        }
                        if (!settings.backgroundImagePath.isNullOrBlank()) {
                            OutlinedButton(onClick = {
                                val oldPath = settings.backgroundImagePath
                                onUpdate { it.copy(backgroundImagePath = null) }
                                scope.launch(Dispatchers.IO) {
                                    app.themeRepository.deleteBackgroundImage(oldPath)
                                }
                            }) {
                                Text("背景解除")
                            }
                        }
                    }
                    val hasEffectiveBgImage = !settings.backgroundImagePath.isNullOrBlank() ||
                        (settings.themeMode == ThemeMode.CUSTOM && activeCustom?.imageFile != null)
                    if (hasEffectiveBgImage) {
                        SliderSettingRow(
                            title = "背景画像の暗さフィルター",
                            valueLabel = "${(settings.backgroundImageDimAlpha * 100).roundToInt()}%",
                            value = settings.backgroundImageDimAlpha,
                            valueRange = 0f..0.85f,
                            formatLabel = { "${(it * 100).roundToInt()}%" },
                            onValueChange = { v -> onUpdate { it.copy(backgroundImageDimAlpha = v) } }
                        )
                    }
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { importThemeZipLauncher.launch(arrayOf("application/zip", "*/*")) }) {
                            Text("テーマZIPインポート")
                        }
                        OutlinedButton(onClick = { exportThemeZipLauncher.launch("mini_ime_theme.zip") }) {
                            Text("現在設定をZIP書出")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showVisualHeightAdjuster) {
        VisualKeyboardHeightOverlay(
            settings = settings,
            resolved = liveResolved,
            onConfirm = { newScale ->
                onUpdate { it.copy(keyboardHeightScale = newScale) }
                showVisualHeightAdjuster = false
            },
            onDismiss = { showVisualHeightAdjuster = false }
        )
    }
    }
}

@Composable
private fun LiveKeyboardPreviewBanner(
    settings: ImeSettings,
    resolved: ResolvedTheme,
    modifier: Modifier = Modifier
) {
    var bgBitmap by remember(resolved.backgroundImagePath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(resolved.backgroundImagePath) {
        bgBitmap = withContext(Dispatchers.IO) {
            BitmapDecodeHelper.decodeSampledRotated(resolved.backgroundImagePath, 960, 480)?.asImageBitmap()
        }
    }

    val panelCorner = settings.panelCornerRadiusDp.coerceIn(0f, 24f).dp
    val keyCorner = settings.keyCornerRadiusDp.coerceIn(2f, 14f).dp
    val toolbarPreview = remember(settings) { settings.visibleToolbarItems().take(6) }
    val spaceText = if (settings.spacebarCustomEnabled) settings.spacebarCustomLabel.ifBlank { "Mini IME" } else "空白"

    // Colorful wallpaper backdrop behind the preview so Frosted Glass & transparency are immediately visible
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF4F46E5), Color(0xFF06B6D4), Color(0xFFEC4899))
                )
            )
            .padding(
                horizontal = (settings.horizontalMarginDp * 0.5f + 6f).dp,
                vertical = 8.dp
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(panelCorner))
        ) {
            val currentBg = bgBitmap
            if (currentBg != null) {
                Image(
                    bitmap = currentBg,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = resolved.backgroundImageDimAlpha))
                )
            } else {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color(resolved.keyboardBg))
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                // Toolbar strip preview with real monochrome icons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(resolved.candidateBarBg))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    toolbarPreview.forEach { action ->
                        Icon(
                            painter = painterResource(action.iconRes),
                            contentDescription = null,
                            tint = Color(resolved.candidateText),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // 4 representative rows matching the authentic 12-key layout (borderless or bordered)
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PreviewKeyRow(
                            labels = listOf("↶", "あ", "か", "さ", "⌫"),
                            specialIndices = setOf(0, 4),
                            pillSpecialIndex = -1,
                            accentIndex = -1,
                            spaceIndex = -1,
                            resolved = resolved,
                            keyBorder = settings.keyBorderEnabled,
                            keyCorner = keyCorner
                        )
                        PreviewKeyRow(
                            labels = listOf("◀", "た", "な", "は", "▶"),
                            specialIndices = setOf(0, 4),
                            pillSpecialIndex = -1,
                            accentIndex = -1,
                            spaceIndex = -1,
                            resolved = resolved,
                            keyBorder = settings.keyBorderEnabled,
                            keyCorner = keyCorner
                        )
                        PreviewKeyRow(
                            labels = listOf("123", "ま", "や", "ら", if (settings.spacebarCustomEnabled) spaceText else "⎵"),
                            specialIndices = setOf(0),
                            pillSpecialIndex = -1,
                            accentIndex = -1,
                            spaceIndex = 4,
                            resolved = resolved,
                            keyBorder = settings.keyBorderEnabled,
                            keyCorner = keyCorner,
                            customSpacebarFilled = settings.spacebarCustomEnabled && settings.spacebarCustomBgArgb != 0L
                        )
                        PreviewKeyRow(
                            labels = listOf("あa", "゛゜", "わ", "、。", "↵"),
                            specialIndices = emptySet(),
                            pillSpecialIndex = 0,
                            accentIndex = 4,
                            spaceIndex = -1,
                            resolved = resolved,
                            keyBorder = settings.keyBorderEnabled,
                            keyCorner = keyCorner
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewKeyRow(
    labels: List<String>,
    specialIndices: Set<Int>,
    pillSpecialIndex: Int,
    accentIndex: Int,
    spaceIndex: Int,
    resolved: ResolvedTheme,
    keyBorder: Boolean,
    keyCorner: androidx.compose.ui.unit.Dp,
    customSpacebarFilled: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val isPill = idx == accentIndex || idx == pillSpecialIndex
            val shape = if (!keyBorder && isPill) RoundedCornerShape(50) else RoundedCornerShape(keyCorner)
            val bg = when {
                idx == accentIndex -> Color(resolved.accentKeyBg)
                idx == pillSpecialIndex -> Color(resolved.pillSpecialKeyBg)
                !keyBorder && !(idx == spaceIndex && customSpacebarFilled) -> Color.Transparent
                idx == spaceIndex -> Color(resolved.spacebarBg)
                idx in specialIndices -> Color(resolved.specialKeyBg)
                else -> Color(resolved.keyBg)
            }
            val fg = when {
                idx == accentIndex -> Color(resolved.accentKeyText)
                idx == spaceIndex -> Color(resolved.spacebarText)
                !keyBorder && idx in specialIndices -> Color(resolved.keyHintText)
                else -> Color(resolved.keyText)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp)
                    .clip(shape)
                    .background(bg)
                    .then(
                        if (keyBorder) Modifier.border(0.75.dp, Color(resolved.keyBorder), shape)
                        else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                when (label) {
                    "⌫" -> Icon(painterResource(R.drawable.ic_ime_backspace), null, tint = fg, modifier = Modifier.size(14.dp))
                    "↶" -> Icon(painterResource(R.drawable.ic_ime_undo), null, tint = fg, modifier = Modifier.size(14.dp))
                    "◀" -> Icon(painterResource(R.drawable.ic_ime_triangle_left), null, tint = fg, modifier = Modifier.size(13.dp))
                    "▶" -> Icon(painterResource(R.drawable.ic_ime_triangle_right), null, tint = fg, modifier = Modifier.size(13.dp))
                    "⎵" -> Icon(painterResource(R.drawable.ic_ime_spacebar), null, tint = fg, modifier = Modifier.size(15.dp))
                    "↵" -> Icon(painterResource(R.drawable.ic_ime_enter), null, tint = fg, modifier = Modifier.size(14.dp))
                    else -> Text(
                        text = label,
                        color = fg,
                        style = TextStyle(
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun VisualThemeThumbnailCard(
    title: String,
    preview: ResolvedTheme,
    selected: Boolean,
    keyBorders: Boolean,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    var thumbBgBitmap by remember(preview.backgroundImagePath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(preview.backgroundImagePath) {
        thumbBgBitmap = withContext(Dispatchers.IO) {
            BitmapDecodeHelper.decodeSampledRotated(preview.backgroundImagePath, 360, 200)?.asImageBitmap()
        }
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        tonalElevation = if (selected) 4.dp else 1.dp,
        border = BorderStroke(
            width = if (selected) 2.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column {
            // Mini visual keyboard canvas (full 4-row 12-key layout with crisp non-clipped labels & icons)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(98.dp)
                    .background(
                        if (preview.frostedGlassEnabled) {
                            Brush.linearGradient(listOf(Color(0xFF6366F1), Color(0xFF14B8A6), Color(0xFFF43F5E)))
                        } else {
                            Brush.linearGradient(listOf(Color(preview.keyboardBg), Color(preview.keyboardBg)))
                        }
                    )
            ) {
                val currentThumbBg = thumbBgBitmap
                if (currentThumbBg != null) {
                    Image(
                        bitmap = currentThumbBg,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            if (currentThumbBg != null) Color.Black.copy(alpha = preview.backgroundImageDimAlpha)
                            else Color(preview.keyboardBg)
                        )
                        .padding(horizontal = 6.dp, vertical = 5.dp)
                ) {
                    val miniTextStyle = remember {
                        TextStyle(
                            fontSize = 8.5.sp,
                            lineHeight = 10.sp,
                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                        )
                    }
                    val miniSmallTextStyle = remember {
                        TextStyle(
                            fontSize = 7.sp,
                            lineHeight = 9.sp,
                            platformStyle = PlatformTextStyle(includeFontPadding = false)
                        )
                    }
                    val keyShape = RoundedCornerShape(3.dp)
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(2.5.dp)
                    ) {
                        // Mini top strip
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color(preview.candidateBarBg))
                        )
                        // Mini rows 1..3
                        val rows = remember {
                            listOf(
                                listOf("↶", "あ", "か", "さ", "⌫"),
                                listOf("◀", "た", "な", "は", "▶"),
                                listOf("123", "ま", "や", "ら", "⎵")
                            )
                        }
                        rows.forEach { rowItems ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                            ) {
                                rowItems.forEachIndexed { idx, ch ->
                                    val isSpecial = idx == 0 || idx == 4
                                    val fg = Color(if (isSpecial && !keyBorders) preview.keyHintText else preview.keyText)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxSize()
                                            .clip(keyShape)
                                            .background(
                                                if (keyBorders) Color(if (isSpecial) preview.specialKeyBg else preview.keyBg)
                                                else Color.Transparent
                                            )
                                            .then(
                                                if (keyBorders) Modifier.border(0.5.dp, Color(preview.keyBorder), keyShape)
                                                else Modifier
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        when (ch) {
                                            "↶" -> Icon(painterResource(R.drawable.ic_ime_undo), null, tint = fg, modifier = Modifier.size(9.dp))
                                            "⌫" -> Icon(painterResource(R.drawable.ic_ime_backspace), null, tint = fg, modifier = Modifier.size(9.dp))
                                            "◀" -> Icon(painterResource(R.drawable.ic_ime_triangle_left), null, tint = fg, modifier = Modifier.size(8.dp))
                                            "▶" -> Icon(painterResource(R.drawable.ic_ime_triangle_right), null, tint = fg, modifier = Modifier.size(8.dp))
                                            "⎵" -> Icon(painterResource(R.drawable.ic_ime_spacebar), null, tint = fg, modifier = Modifier.size(10.dp))
                                            else -> Text(
                                                text = ch,
                                                style = if (ch.length > 1) miniSmallTextStyle else miniTextStyle,
                                                color = fg,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        // Mini row 4: あa pill | ゛゜ | わ | 、。 | Enter accent pill
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                        ) {
                            val pillShape = RoundedCornerShape(if (keyBorders) 3.dp else 9.dp)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(pillShape)
                                    .background(Color(preview.pillSpecialKeyBg)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "あa",
                                    style = miniSmallTextStyle,
                                    color = Color(preview.keyText),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            listOf("゛゜", "わ", "、。").forEach { ch ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxSize()
                                        .clip(keyShape)
                                        .background(if (keyBorders) Color(preview.keyBg) else Color.Transparent)
                                        .then(
                                            if (keyBorders) Modifier.border(0.5.dp, Color(preview.keyBorder), keyShape)
                                            else Modifier
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = ch,
                                        style = if (ch.length > 1) miniSmallTextStyle else miniTextStyle,
                                        color = Color(preview.keyText),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(pillShape)
                                    .background(Color(preview.accentKeyBg)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_ime_enter),
                                    contentDescription = null,
                                    tint = Color(preview.accentKeyText),
                                    modifier = Modifier.size(9.dp)
                                )
                            }
                        }
                    }
                }

                if (selected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "選択中",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(20.dp)
                            .background(Color.White, CircleShape)
                    )
                }
            }

            // Label footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "削除", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetsManagerScreen(
    app: MiniImeApplication,
    onBack: () -> Unit
) {
    val snippets by app.database.snippetDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var editingSnippet by remember { mutableStateOf<SnippetEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("定型文・スニペット", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                editingSnippet = null
                showAddDialog = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "定型文を追加")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (snippets.isEmpty()) {
                item {
                    Text(
                        "右下の＋ボタンからよく使う定型文（署名・住所・挨拶など）を登録できます。",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 24.dp)
                    )
                }
            }
            items(snippets, key = { it.id }) { snippet ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            editingSnippet = snippet
                            showAddDialog = true
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${snippet.title} [${snippet.category}]",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(snippet.body, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onClick = {
                            editingSnippet = snippet
                            showAddDialog = true
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "編集")
                        }
                        IconButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                app.database.snippetDao().deleteById(snippet.id)
                            }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "削除")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
    }

    if (showAddDialog) {
        val target = editingSnippet
        var title by remember(target?.id) { mutableStateOf(target?.title ?: "") }
        var category by remember(target?.id) { mutableStateOf(target?.category ?: "一般") }
        var body by remember(target?.id) { mutableStateOf(target?.body ?: "") }

        AlertDialog(
            onDismissRequest = {
                showAddDialog = false
                editingSnippet = null
            },
            title = { Text(if (target == null) "定型文を追加" else "定型文を編集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("タイトル") }, singleLine = true)
                    OutlinedTextField(value = category, onValueChange = { category = it }, label = { Text("カテゴリ") }, singleLine = true)
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("挿入する本文") }, maxLines = 5)
                }
            },
            confirmButton = {
                Button(
                    enabled = title.isNotBlank() && body.isNotBlank(),
                    onClick = {
                        val trimmedTitle = title.trim()
                        val safeCategory = category.trim().ifBlank { "一般" }
                        scope.launch(Dispatchers.IO) {
                            if (target == null) {
                                app.database.snippetDao().insert(
                                    SnippetEntity(title = trimmedTitle, body = body, category = safeCategory)
                                )
                            } else {
                                app.database.snippetDao().update(
                                    target.copy(title = trimmedTitle, body = body, category = safeCategory)
                                )
                            }
                        }
                        showAddDialog = false
                        editingSnippet = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddDialog = false
                    editingSnippet = null
                }) { Text("キャンセル") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun UserDictionaryScreen(
    app: MiniImeApplication,
    settings: ImeSettings,
    onUpdate: ((ImeSettings) -> ImeSettings) -> Unit,
    prefillReading: String = "",
    prefillWord: String = "",
    closeOnQuickSave: Boolean = false,
    prefillNonce: Int = 0,
    onQuickSavedExit: () -> Unit = {},
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val entries by app.database.userDictionaryDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<UserDictionaryEntity?>(null) }
    var dialogInitialReading by remember { mutableStateOf("") }
    var dialogInitialWord by remember { mutableStateOf("") }
    var dialogSessionKey by remember { mutableIntStateOf(0) }
    var isQuickRegisterSession by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    LaunchedEffect(prefillNonce) {
        if (prefillNonce > 0 && (prefillWord.isNotBlank() || prefillReading.isNotBlank())) {
            editingEntry = null
            dialogInitialReading = prefillReading
            dialogInitialWord = prefillWord
            isQuickRegisterSession = closeOnQuickSave
            dialogSessionKey++
            showAddDialog = true
        }
    }

    val filteredEntries = remember(entries, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            entries
        } else {
            val normQ = TsvDictionaryCodec.normalizeReading(q)
            entries.filter { e ->
                e.reading.contains(q, ignoreCase = true) ||
                    (normQ.isNotEmpty() && e.reading.contains(normQ, ignoreCase = true)) ||
                    e.word.contains(q, ignoreCase = true) ||
                    e.comment.contains(q, ignoreCase = true) ||
                    e.pos.contains(q, ignoreCase = true)
            }
        }
    }

    val importTsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val parsed = context.contentResolver.openInputStream(uri)?.use {
                        TsvDictionaryCodec.parseTsv(it)
                    }.orEmpty()
                    val dao = app.database.userDictionaryDao()
                    var added = 0
                    app.database.withTransaction {
                        val existingPairs = dao.getAll().mapTo(HashSet()) { it.reading to it.word }
                        val toInsert = ArrayList<UserDictionaryEntity>()
                        for (item in parsed) {
                            val pair = item.reading to item.word
                            if (existingPairs.add(pair)) {
                                toInsert.add(
                                    UserDictionaryEntity(
                                        reading = item.reading,
                                        word = item.word,
                                        pos = item.pos,
                                        comment = item.comment
                                    )
                                )
                            }
                        }
                        if (toInsert.isNotEmpty()) {
                            dao.insertAll(toInsert)
                            added = toInsert.size
                        }
                    }
                    app.syncUserDictionaryToEngine()
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "${added}件の単語をインポートしました", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "TSV読込エラー: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val exportTsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/tab-separated-values")
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val all = app.database.userDictionaryDao().getAll().map {
                        UserDictWord(it.reading, it.word, it.pos, it.comment)
                    }
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        TsvDictionaryCodec.writeTsv(all, out)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "${all.size}件をTSVエクスポートしました", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "TSV書出エラー: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ユーザー辞書", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                editingEntry = null
                dialogInitialReading = ""
                dialogInitialWord = ""
                isQuickRegisterSession = false
                dialogSessionKey++
                showAddDialog = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "単語登録")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    Button(onClick = { importTsvLauncher.launch(arrayOf("text/*", "application/zip", "*/*")) }) {
                        Text("TSV / Gboard ZIP インポート")
                    }
                    OutlinedButton(onClick = { exportTsvLauncher.launch("mini_ime_dictionary.txt") }) {
                        Text("TSVエクスポート")
                    }
                }
                Text(
                    "Gboard（.zip / .txt）・Google日本語入力形式の辞書データに対応（登録件数: ${entries.size}件）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchSettingRow(
                        title = "ユーザー辞書をライブ変換に反映",
                        subtitle = if (settings.liveConversionEnabled) {
                            "オンにすると全登録語をライブ変換に反映します。オフのときも下の単語ごとに個別でオン／オフできます"
                        } else {
                            "※「AI・ライブ変換」でライブ変換をオンにすると利用できます"
                        },
                        checked = settings.liveConversionUserDictionaryEnabled,
                        enabled = settings.liveConversionEnabled,
                        onCheckedChange = { v ->
                            onUpdate { it.copy(liveConversionUserDictionaryEnabled = v) }
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("よみ・単語・コメントで検索") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "検索クリア")
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            items(filteredEntries, key = { it.id }) { entry ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            editingEntry = entry
                            dialogInitialReading = entry.reading
                            dialogInitialWord = entry.word
                            isQuickRegisterSession = false
                            dialogSessionKey++
                            showAddDialog = true
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${entry.reading}  →  ${entry.word}", fontWeight = FontWeight.Bold)
                            Text(
                                "${entry.pos}${if (entry.comment.isNotBlank()) " / ${entry.comment}" else ""}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (entry.reading.length >= 2) {
                            FilterChip(
                                selected = entry.applyToLiveConversion,
                                onClick = {
                                    val nextLive = !entry.applyToLiveConversion
                                    scope.launch(Dispatchers.IO) {
                                        app.database.userDictionaryDao().setApplyToLiveConversion(entry.id, nextLive)
                                        app.syncUserDictionaryToEngine()
                                    }
                                },
                                label = { Text("ライブ", fontSize = 11.sp) },
                                modifier = Modifier.padding(end = 2.dp)
                            )
                        }
                        IconButton(onClick = {
                            editingEntry = entry
                            dialogInitialReading = entry.reading
                            dialogInitialWord = entry.word
                            isQuickRegisterSession = false
                            dialogSessionKey++
                            showAddDialog = true
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "編集")
                        }
                        IconButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                app.database.userDictionaryDao().deleteById(entry.id)
                                app.syncUserDictionaryToEngine()
                            }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "削除")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
    }

    if (showAddDialog) {
        val target = editingEntry
        var reading by remember(dialogSessionKey, target?.id) {
            mutableStateOf(target?.reading ?: dialogInitialReading)
        }
        var word by remember(dialogSessionKey, target?.id) {
            mutableStateOf(target?.word ?: dialogInitialWord)
        }
        var pos by remember(dialogSessionKey, target?.id) { mutableStateOf(target?.pos ?: "名詞") }
        var comment by remember(dialogSessionKey, target?.id) { mutableStateOf(target?.comment.orEmpty()) }
        var applyToLive by remember(dialogSessionKey, target?.id) {
            mutableStateOf(target?.applyToLiveConversion ?: false)
        }
        val quickPosChips = remember {
            listOf("名詞", "固有名詞", "人名", "地名", "組織", "短縮よみ", "顔文字", "記号", "感動詞", "副詞")
        }

        AlertDialog(
            onDismissRequest = {
                showAddDialog = false
                editingEntry = null
                isQuickRegisterSession = false
            },
            title = { Text(if (target == null) "単語を登録" else "単語を編集") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = reading,
                        onValueChange = { reading = it },
                        label = { Text("よみ（ひらがな・英数字・短縮よみ）") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = word,
                        onValueChange = { word = it },
                        label = { Text("単語") },
                        singleLine = true
                    )
                    Text(
                        "品詞を選択",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        quickPosChips.forEach { preset ->
                            FilterChip(
                                selected = pos == preset,
                                onClick = { pos = preset },
                                label = { Text(preset, fontSize = 12.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = pos,
                        onValueChange = { pos = it },
                        label = { Text("品詞（自由入力可）") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = comment,
                        onValueChange = { comment = it },
                        label = { Text("コメント（任意）") },
                        singleLine = true
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    SwitchSettingRow(
                        title = "ライブ変換に反映",
                        subtitle = if (settings.liveConversionUserDictionaryEnabled) {
                            "全体設定がオンのため現在すべて反映されます（全体オフ時にこの個別設定が使われます）"
                        } else {
                            "全体設定がオフでも、この単語（2文字以上の読み）をライブ変換に優先反映します"
                        },
                        checked = applyToLive,
                        onCheckedChange = { applyToLive = it }
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = TsvDictionaryCodec.normalizeReading(reading).isNotEmpty() && word.isNotBlank(),
                    onClick = {
                        val cleanReading = TsvDictionaryCodec.normalizeReading(reading)
                        val cleanWord = word.trim()
                        val cleanPos = pos.trim().ifBlank { "名詞" }
                        val cleanComment = comment.trim()
                        val cleanApplyLive = applyToLive
                        val prevTarget = target
                        val shouldExitAfterSave = isQuickRegisterSession
                        scope.launch(Dispatchers.IO) {
                            val dao = app.database.userDictionaryDao()
                            if (prevTarget != null) {
                                dao.update(
                                    prevTarget.copy(
                                        reading = cleanReading,
                                        word = cleanWord,
                                        pos = cleanPos,
                                        comment = cleanComment,
                                        applyToLiveConversion = cleanApplyLive,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            } else {
                                val existing = dao.findExact(cleanReading, cleanWord)
                                if (existing != null) {
                                    dao.update(
                                        existing.copy(
                                            pos = cleanPos,
                                            comment = cleanComment,
                                            applyToLiveConversion = cleanApplyLive,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    )
                                } else {
                                    dao.insert(
                                        UserDictionaryEntity(
                                            reading = cleanReading,
                                            word = cleanWord,
                                            pos = cleanPos,
                                            comment = cleanComment,
                                            applyToLiveConversion = cleanApplyLive
                                        )
                                    )
                                }
                            }
                            app.syncUserDictionaryToEngine()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    "「$cleanReading → $cleanWord」を辞書登録しました",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (shouldExitAfterSave) {
                                    onQuickSavedExit()
                                }
                            }
                        }
                        showAddDialog = false
                        editingEntry = null
                        isQuickRegisterSession = false
                    }
                ) { Text(if (target == null) "登録" else "保存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddDialog = false
                    editingEntry = null
                    isQuickRegisterSession = false
                }) { Text("キャンセル") }
            }
        )
    }
}

@Composable
fun BackupAndResetScreen(
    app: MiniImeApplication,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showResetConfirm by remember { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val payload = context.contentResolver.openOutputStream(uri)?.use { out ->
                        app.backupManager.exportToStream(out)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "バックアップ保存完了（定型文${payload?.snippets?.size ?: 0}件・辞書${payload?.userDictionary?.size ?: 0}件・学習${payload?.learnedConversions?.size ?: 0}件）",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "エクスポート失敗: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val payload = context.contentResolver.openInputStream(uri)?.use { input ->
                        app.backupManager.importFromStream(input)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "復元完了（定型文${payload?.snippets?.size ?: 0}件・辞書${payload?.userDictionary?.size ?: 0}件・学習${payload?.learnedConversions?.size ?: 0}件）",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } catch (t: Throwable) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "復元失敗: ${t.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    SettingsSubScaffold(title = "バックアップ・初期化", onBack = onBack) { modifier ->
        Column(
            modifier = modifier
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("JSON 一括バックアップ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "すべての設定、定型文、ピン留めクリップボード、ユーザー辞書、変換学習履歴、誤入力防止の押しグセ・フリック角度学習データを1つのJSONファイルに保存・復元できます。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "※ バックアップJSONは暗号化されずに保存されます。ピン留めクリップボードや学習履歴が含まれるため、共有フォルダや公開クラウドへの保存にはご注意ください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { exportBackupLauncher.launch("mini_ime_backup.json") }) {
                            Text("JSONエクスポート")
                        }
                        OutlinedButton(onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) }) {
                            Text("JSONから復元")
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("設定を初期状態へ戻す", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "ユーザー辞書・定型文・学習履歴は残したまま、入力・外観・操作設定だけを初期状態に戻します。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = { showResetConfirm = true }) {
                        Text("設定のみリセット")
                    }
                }
            }
        }
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("設定を初期化しますか？") },
            text = { Text("レイアウト・外観・ジェスチャー・AI変換などの設定が初期値に戻ります（ユーザー辞書・定型文・学習履歴は残ります）。") },
            confirmButton = {
                Button(onClick = {
                    showResetConfirm = false
                    scope.launch {
                        app.settingsRepository.resetToDefaults()
                        Toast.makeText(context, "設定を初期状態へリセットしました", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("リセット") }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("キャンセル") }
            }
        )
    }
}

internal fun parseKeyboardHeightPercentInput(raw: String): Float? {
    val cleaned = raw.trim().removeSuffix("%").trim()
    if (cleaned.isEmpty()) return null
    val parsed = cleaned.toIntOrNull() ?: return null
    val minPct = (KeyboardCanvasView.MIN_HEIGHT_SCALE_UI * 100f).roundToInt()
    val maxPct = (KeyboardCanvasView.MAX_HEIGHT_SCALE_UI * 100f).roundToInt()
    if (parsed !in minPct..maxPct) return null
    return parsed / 100f
}

private fun clampHeightScaleToUiRange(scale: Float): Float {
    val minPct = (KeyboardCanvasView.MIN_HEIGHT_SCALE_UI * 100f).roundToInt()
    val maxPct = (KeyboardCanvasView.MAX_HEIGHT_SCALE_UI * 100f).roundToInt()
    return (scale * 100f).roundToInt().coerceIn(minPct, maxPct) / 100f
}

@Composable
private fun KeyboardHeightSettingSection(
    heightScale: Float,
    onHeightScaleChange: (Float) -> Unit,
    onOpenVisualAdjuster: () -> Unit
) {
    val minPct = (KeyboardCanvasView.MIN_HEIGHT_SCALE_UI * 100f).roundToInt()
    val maxPct = (KeyboardCanvasView.MAX_HEIGHT_SCALE_UI * 100f).roundToInt()
    val currentPct = (heightScale * 100f).roundToInt().coerceIn(minPct, maxPct)
    var percentText by remember(currentPct) { mutableStateOf(currentPct.toString()) }
    val parsedInput = parseKeyboardHeightPercentInput(percentText)
    val isInputError = percentText.isNotBlank() && parsedInput == null

    Column(modifier = Modifier.fillMaxWidth()) {
        SliderSettingRow(
            title = "キーボードの高さ倍率",
            valueLabel = "$currentPct%",
            value = heightScale.coerceIn(KeyboardCanvasView.MIN_HEIGHT_SCALE_UI, KeyboardCanvasView.MAX_HEIGHT_SCALE_UI),
            valueRange = KeyboardCanvasView.MIN_HEIGHT_SCALE_UI..KeyboardCanvasView.MAX_HEIGHT_SCALE_UI,
            formatLabel = { "${(it * 100f).roundToInt()}%" },
            onLiveValueChange = { live ->
                percentText = (live * 100f).roundToInt().coerceIn(minPct, maxPct).toString()
            },
            onValueChange = { v ->
                val clamped = clampHeightScaleToUiRange(v)
                percentText = (clamped * 100f).roundToInt().toString()
                onHeightScaleChange(clamped)
            }
        )

        // Numeric fine-tuning controls + visual real-keyboard launcher
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    enabled = currentPct > minPct,
                    onClick = { onHeightScaleChange((currentPct - 1).coerceIn(minPct, maxPct) / 100f) }
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "1% 低くする")
                }
                OutlinedTextField(
                    value = percentText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(3)
                        percentText = digits
                        parseKeyboardHeightPercentInput(digits)?.let { validScale ->
                            onHeightScaleChange(validScale)
                        }
                    },
                    label = { Text("倍率 ($minPct〜$maxPct)") },
                    suffix = { Text("%") },
                    isError = isInputError,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(126.dp)
                )
                IconButton(
                    enabled = currentPct < maxPct,
                    onClick = { onHeightScaleChange((currentPct + 1).coerceIn(minPct, maxPct) / 100f) }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "1% 高くする")
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    enabled = currentPct != 100,
                    onClick = { onHeightScaleChange(1.0f) }
                ) {
                    Text("100%")
                }
            }

            FilledTonalButton(
                onClick = onOpenVisualAdjuster,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.SwapVert,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("実際のキーボードを表示して高さを視覚調整")
            }
        }
    }
}

@Composable
private fun VisualKeyboardHeightOverlay(
    settings: ImeSettings,
    resolved: ResolvedTheme,
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val haptic = LocalHapticFeedback.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val minPct = (KeyboardCanvasView.MIN_HEIGHT_SCALE_UI * 100f).roundToInt()
    val maxPct = (KeyboardCanvasView.MAX_HEIGHT_SCALE_UI * 100f).roundToInt()

    var draftScale by remember {
        mutableFloatStateOf(
            settings.keyboardHeightScale.coerceIn(
                KeyboardCanvasView.MIN_HEIGHT_SCALE_UI,
                KeyboardCanvasView.MAX_HEIGHT_SCALE_UI
            )
        )
    }
    val draftPct = (draftScale * 100f).roundToInt().coerceIn(minPct, maxPct)
    var pctText by remember(draftPct) { mutableStateOf(draftPct.toString()) }
    var lastHapticPctBucket by remember { mutableIntStateOf(draftPct / 5) }
    val latestDraftScale by rememberUpdatedState(draftScale)

    val previewSettings = remember(settings, draftScale) {
        settings.copy(keyboardHeightScale = draftScale)
    }
    val previewMode = remember(isLandscape, settings.jaPortraitLayout, settings.jaLandscapeLayout) {
        MiniImeService.resolveJapaneseModeForOrientation(
            isLandscape = isLandscape,
            portraitLayout = settings.jaPortraitLayout,
            landscapeLayout = settings.jaLandscapeLayout
        )
    }
    val previewGrid = remember(previewMode, settings) {
        KeyboardLayouts.build(
            mode = previewMode,
            shiftState = ShiftState.OFF,
            symbolsPage = 0,
            enterLabel = "↵",
            spaceLabel = if (settings.spacebarCustomEnabled) settings.spacebarCustomLabel.ifBlank { "Mini IME" } else "空白",
            showLongPressEditBadges = settings.longPressEditShortcuts,
            show12KeyFlickHints = settings.show12KeyFlickHints,
            useCustomSpacebarLabel = settings.spacebarCustomEnabled,
            isComposing = false,
            enTopRowUpFlickNumber = settings.enTopRowUpFlickNumber,
            enBottomCustomKey1 = settings.enBottomCustomKey1,
            enBottomCustomKey2 = settings.enBottomCustomKey2
        )
    }
    val screenHeightPx = context.resources.displayMetrics.heightPixels
    val keyboardHeightPx = KeyboardCanvasView.computeKeyboardHeightPx(
        rowCount = previewGrid.rowCount,
        heightScale = draftScale,
        isLandscape = isLandscape,
        density = density.density,
        screenHeightPx = screenHeightPx
    )
    val keyboardHeightDp = with(density) { keyboardHeightPx.toDp() }
    val stripRowDp = if (isLandscape) 34.dp else 42.dp
    val toolbarIcons = remember(settings) { settings.visibleToolbarItems().take(6) }
    val panelCorner = settings.panelCornerRadiusDp.coerceIn(0f, 32f).dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
    ) {
        // Floating control card in upper area with live % + numeric controls + Save/Cancel
        Card(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                    Column {
                        Text(
                            text = "実際のキーボードで高さ調整",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "下のバーを上下ドラッグ、または数値で調整（$minPct%〜$maxPct%）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "$draftPct%",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "キー領域 約 ${keyboardHeightDp.value.roundToInt()} dp",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            enabled = draftPct > minPct,
                            onClick = { draftScale = (draftPct - 1).coerceIn(minPct, maxPct) / 100f },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(Icons.Default.Remove, contentDescription = "1% 低くする", modifier = Modifier.size(18.dp))
                        }

                        OutlinedTextField(
                            value = pctText,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }.take(3)
                                pctText = digits
                                parseKeyboardHeightPercentInput(digits)?.let { valid ->
                                    draftScale = valid
                                }
                            },
                            suffix = { Text("%") },
                            isError = pctText.isNotBlank() && parseKeyboardHeightPercentInput(pctText) == null,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(92.dp)
                        )

                        OutlinedButton(
                            enabled = draftPct < maxPct,
                            onClick = { draftScale = (draftPct + 1).coerceIn(minPct, maxPct) / 100f },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "1% 高くする", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        enabled = draftPct != 100,
                        onClick = { draftScale = 1.0f }
                    ) { Text("100%に戻す") }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = onDismiss) {
                        Text("キャンセル")
                    }
                    Button(onClick = { onConfirm(clampHeightScaleToUiRange(draftScale)) }) {
                        Text("保存")
                    }
                }
            }
        }

        // Bottom-anchored 1:1 REAL KeyboardCanvasView + Top Drag Handle
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag-to-resize top handle bar (1:1 vertical tracking with finger)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(isLandscape, previewGrid.rowCount) {
                        detectVerticalDragGestures { change, dragAmount ->
                            change.consume()
                            val nextScale = KeyboardCanvasView.computeHeightScaleFromDragDelta(
                                currentScale = latestDraftScale,
                                dragDyPx = dragAmount,
                                rowCount = previewGrid.rowCount,
                                isLandscape = isLandscape,
                                density = density.density
                            )
                            draftScale = nextScale
                            val nextBucket = ((nextScale * 100f).roundToInt()) / 5
                            if (nextBucket != lastHapticPctBucket) {
                                lastHapticPctBucket = nextBucket
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                tonalElevation = 4.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.45f))
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapVert,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "上下にドラッグして高さを変更（現在 $draftPct%）",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // Authentic IME surface matching user's margins, corner radius, strip height & real KeyboardCanvasView
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = settings.horizontalMarginDp.coerceIn(0f, 24f).dp,
                        end = settings.horizontalMarginDp.coerceIn(0f, 24f).dp,
                        bottom = settings.bottomMarginDp.coerceIn(0f, 32f).dp
                    )
                    .clip(RoundedCornerShape(panelCorner))
                    .background(Color(resolved.keyboardBg))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Authentic strip bar (2 rows when AI dedicated top bar is enabled, else 1 row)
                    if (settings.aiDedicatedTopRowEnabled) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(stripRowDp)
                                .background(Color(resolved.candidateBarBg)),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = "AI 変換 / ライブ変換バー（実寸目安）",
                                fontSize = 12.sp,
                                color = Color(resolved.candidateText).copy(alpha = 0.65f),
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(stripRowDp)
                            .background(Color(resolved.candidateBarBg))
                            .padding(horizontal = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        toolbarIcons.forEach { action ->
                            Icon(
                                painter = painterResource(action.iconRes),
                                contentDescription = null,
                                tint = Color(resolved.candidateText),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // 1:1 REAL KeyboardCanvasView rendered directly at actual physical height!
                    AndroidView(
                        factory = { ctx ->
                            KeyboardCanvasView(ctx).apply {
                                updateState(
                                    newGrid = previewGrid,
                                    newSettings = previewSettings,
                                    newTheme = resolved,
                                    isShiftActive = false
                                )
                            }
                        },
                        update = { view ->
                            view.updateState(
                                newGrid = previewGrid,
                                newSettings = previewSettings,
                                newTheme = resolved,
                                isShiftActive = false
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(keyboardHeightDp)
                    )
                }
            }
        }
    }
}
