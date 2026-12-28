package io.github.miniime.keyboard.theme

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Immutable
import io.github.miniime.keyboard.data.DarkModePolicy
import io.github.miniime.keyboard.data.ImeSettings
import io.github.miniime.keyboard.data.ThemeMode
import kotlinx.serialization.Serializable

@Serializable
data class CustomThemeSpec(
    val id: String,
    val name: String,
    val author: String = "Mini IME User",
    val version: Int = 1,
    val keyboardBgArgb: Long = 0xFFECEFF4,
    val keyBgArgb: Long = 0xFFFFFFFF,
    val keyPressedBgArgb: Long = 0xFFD8E2F3,
    val specialKeyBgArgb: Long = 0xFFDCE1EA,
    val accentKeyBgArgb: Long = 0xFF1A73E8,
    val accentKeyTextArgb: Long = 0xFFFFFFFF,
    val keyTextArgb: Long = 0xFF1F1F1F,
    val keyHintTextArgb: Long = 0xFF5F6368,
    val keyBorderArgb: Long = 0x22000000,
    val candidateBarBgArgb: Long = 0xFFE3E7EF,
    val candidateTextArgb: Long = 0xFF1F1F1F,
    val popupBgArgb: Long = 0xFFFFFFFF,
    val popupTextArgb: Long = 0xFF1F1F1F,
    val frostedGlassDefault: Boolean = false,
    val backgroundOpacityDefault: Float = 1.0f,
    val backgroundImageFileName: String? = null,
    val backgroundImageDimAlpha: Float = 0.35f
)

@Immutable
data class ResolvedTheme(
    val isDark: Boolean,
    val keyboardBg: Int,
    val keyBg: Int,
    val keyPressedBg: Int,
    val specialKeyBg: Int,
    val pillSpecialKeyBg: Int,
    val accentKeyBg: Int,
    val accentKeyText: Int,
    val keyText: Int,
    val keyHintText: Int,
    val keyBorder: Int,
    val candidateBarBg: Int,
    val candidateText: Int,
    val popupBg: Int,
    val popupText: Int,
    val spacebarBg: Int,
    val spacebarText: Int,
    val frostedGlassEnabled: Boolean,
    val frostedGlassBlurRadius: Int,
    val backgroundOpacity: Float,
    val backgroundImagePath: String?,
    val backgroundImageDimAlpha: Float
)

object ThemeResolver {

    fun isDarkActive(context: Context, policy: DarkModePolicy): Boolean = when (policy) {
        DarkModePolicy.DARK -> true
        DarkModePolicy.LIGHT -> false
        DarkModePolicy.SYSTEM -> {
            val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            nightFlags == Configuration.UI_MODE_NIGHT_YES
        }
    }

    /**
     * Resolves a preview palette for a given ThemeMode (used by the visual theme gallery cards).
     */
    fun resolveModePreview(
        context: Context,
        mode: ThemeMode,
        darkPolicy: DarkModePolicy = DarkModePolicy.SYSTEM,
        customTheme: CustomThemeSpec? = null,
        customThemeImagePath: String? = null
    ): ResolvedTheme {
        val isFrostedPreset = mode == ThemeMode.FROSTED_GLASS_LIGHT || mode == ThemeMode.FROSTED_GLASS_DARK
        val previewSettings = ImeSettings(
            themeMode = mode,
            darkModePolicy = darkPolicy,
            frostedGlassEnabled = customTheme?.frostedGlassDefault ?: isFrostedPreset,
            backgroundOpacity = customTheme?.backgroundOpacityDefault ?: if (isFrostedPreset) 0.68f else 1.0f,
            backgroundImageDimAlpha = customTheme?.backgroundImageDimAlpha ?: 0.35f
        )
        return resolve(context, previewSettings, customTheme, customThemeImagePath)
    }

    /**
     * Resolves the un-alpha-multiplied base palette (used by ZIP export so re-importing never
     * double-applies backgroundOpacity alpha multiplication).
     */
    fun resolveBasePalette(
        context: Context,
        settings: ImeSettings,
        customTheme: CustomThemeSpec? = null
    ): ResolvedTheme {
        val isDark = isDarkActive(context, settings.darkModePolicy)
        return when (settings.themeMode) {
            ThemeMode.MATERIAL_YOU -> resolveMaterialYou(context, isDark)
            ThemeMode.LIGHT_GBOARD -> gboardLightPalette()
            ThemeMode.DARK_GBOARD -> gboardDarkPalette()
            ThemeMode.AMOLED_DARK -> amoledDarkPalette()
            ThemeMode.OCEAN_BLUE -> oceanBluePalette()
            ThemeMode.SAKURA_PINK -> sakuraPinkPalette()
            ThemeMode.FOREST_GREEN -> forestGreenPalette()
            ThemeMode.LAVENDER_MIST -> lavenderPalette()
            ThemeMode.FROSTED_GLASS_LIGHT -> gboardLightPalette().copy(
                keyboardBg = 0xFFEAF0F7.toInt(),
                candidateBarBg = 0xFFE3EBF5.toInt()
            )
            ThemeMode.FROSTED_GLASS_DARK -> gboardDarkPalette().copy(
                keyboardBg = 0xFF141820.toInt(),
                candidateBarBg = 0xFF10141B.toInt()
            )
            ThemeMode.CUSTOM -> {
                if (customTheme != null) {
                    fromCustomSpec(customTheme)
                } else {
                    resolveMaterialYou(context, isDark)
                }
            }
        }
    }

    fun resolve(
        context: Context,
        settings: ImeSettings,
        customTheme: CustomThemeSpec? = null,
        customThemeImagePath: String? = null
    ): ResolvedTheme {
        val crossWindowBlurAllowed = try {
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled ?: true
        } catch (_: Throwable) {
            true
        }
        // Respect the user's explicit frostedGlassEnabled toggle (do NOT force blur back ON when disabled!)
        val effectiveFrosted = settings.frostedGlassEnabled && crossWindowBlurAllowed

        val alphaFactor = when {
            effectiveFrosted -> settings.backgroundOpacity.coerceIn(0.25f, 0.76f)
            settings.frostedGlassEnabled && !crossWindowBlurAllowed ->
                // Cross-window blur unavailable (e.g. Battery Saver): keep keyboard readable
                settings.backgroundOpacity.coerceAtLeast(0.92f).coerceIn(0.25f, 1.0f)
            else -> settings.backgroundOpacity.coerceIn(0.25f, 1.0f)
        }

        val base = resolveBasePalette(context, settings, customTheme)

        val safeSettingsBgPath = settings.backgroundImagePath?.takeIf { candidate ->
            try {
                val bgDirCanonical = java.io.File(context.filesDir, "backgrounds").canonicalPath
                val prefix = if (bgDirCanonical.endsWith(java.io.File.separator)) {
                    bgDirCanonical
                } else {
                    bgDirCanonical + java.io.File.separator
                }
                val file = java.io.File(candidate).canonicalFile
                file.isFile && file.path.startsWith(prefix)
            } catch (_: Throwable) {
                false
            }
        }
        val effectiveImagePath = when (settings.themeMode) {
            ThemeMode.CUSTOM -> customThemeImagePath ?: safeSettingsBgPath
            ThemeMode.FROSTED_GLASS_LIGHT, ThemeMode.FROSTED_GLASS_DARK -> null
            else -> safeSettingsBgPath ?: customThemeImagePath
        }
        val keyAlphaMultiplier = if (effectiveImagePath != null || effectiveFrosted) {
            (alphaFactor * 0.88f).coerceIn(0.30f, 0.95f)
        } else {
            1.0f
        }

        val keyboardBg = applyAlpha(base.keyboardBg, alphaFactor)
        val candidateBg = applyAlpha(base.candidateBarBg, (alphaFactor * 0.95f).coerceIn(0.25f, 1.0f))
        val keyBg = applyAlpha(base.keyBg, keyAlphaMultiplier)
        val specialKeyBg = applyAlpha(base.specialKeyBg, keyAlphaMultiplier)

        val spacebarBg = if (settings.spacebarCustomEnabled && settings.spacebarCustomBgArgb != 0L) {
            settings.spacebarCustomBgArgb.toInt()
        } else {
            keyBg
        }
        val spacebarText = if (settings.spacebarCustomEnabled && settings.spacebarCustomTextArgb != 0L) {
            settings.spacebarCustomTextArgb.toInt()
        } else {
            base.keyHintText
        }

        return base.copy(
            isDark = base.isDark,
            keyboardBg = keyboardBg,
            keyBg = keyBg,
            specialKeyBg = specialKeyBg,
            candidateBarBg = candidateBg,
            spacebarBg = spacebarBg,
            spacebarText = spacebarText,
            frostedGlassEnabled = effectiveFrosted,
            frostedGlassBlurRadius = settings.frostedGlassBlurRadius.coerceIn(8, 120),
            backgroundOpacity = alphaFactor,
            backgroundImagePath = effectiveImagePath,
            backgroundImageDimAlpha = settings.backgroundImageDimAlpha.coerceIn(0f, 0.85f)
        )
    }

    /**
     * Configures native Android 14+ real-time Window background blur (Frosted Glass) on the IME surface ONLY.
     * Deliberately clears FLAG_BLUR_BEHIND so the host app's text editor above the keyboard is NEVER blurred.
     */
    fun applyWindowFrostedGlass(window: Window?, theme: ResolvedTheme) {
        if (window == null) return
        try {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val lp = window.attributes
            if (lp.blurBehindRadius != 0) {
                lp.blurBehindRadius = 0
                window.attributes = lp
            }
            if (theme.frostedGlassEnabled) {
                window.setBackgroundBlurRadius(theme.frostedGlassBlurRadius)
            } else {
                window.setBackgroundBlurRadius(0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun resolveMaterialYou(context: Context, isDark: Boolean): ResolvedTheme {
        return try {
            if (isDark) {
                val bg = context.getColor(android.R.color.system_neutral1_900)
                val key = context.getColor(android.R.color.system_neutral2_800)
                val pressed = context.getColor(android.R.color.system_accent2_700)
                val special = context.getColor(android.R.color.system_accent2_800)
                val pillSpecial = context.getColor(android.R.color.system_neutral2_600)
                val accent = context.getColor(android.R.color.system_accent1_200)
                val accentText = context.getColor(android.R.color.system_accent1_900)
                val text = context.getColor(android.R.color.system_neutral1_100)
                val hint = context.getColor(android.R.color.system_neutral2_300)
                val candBg = context.getColor(android.R.color.system_neutral2_900)
                ResolvedTheme(
                    isDark = true,
                    keyboardBg = bg,
                    keyBg = key,
                    keyPressedBg = pressed,
                    specialKeyBg = special,
                    pillSpecialKeyBg = pillSpecial,
                    accentKeyBg = accent,
                    accentKeyText = accentText,
                    keyText = text,
                    keyHintText = hint,
                    keyBorder = 0x26FFFFFF,
                    candidateBarBg = candBg,
                    candidateText = text,
                    popupBg = special,
                    popupText = text,
                    spacebarBg = key,
                    spacebarText = hint,
                    frostedGlassEnabled = false,
                    frostedGlassBlurRadius = 42,
                    backgroundOpacity = 1f,
                    backgroundImagePath = null,
                    backgroundImageDimAlpha = 0.35f
                )
            } else {
                val bg = context.getColor(android.R.color.system_neutral2_100)
                val key = context.getColor(android.R.color.system_neutral1_0)
                val pressed = context.getColor(android.R.color.system_accent1_100)
                val special = context.getColor(android.R.color.system_accent2_100)
                val pillSpecial = context.getColor(android.R.color.system_neutral2_200)
                val accent = context.getColor(android.R.color.system_accent1_600)
                val accentText = context.getColor(android.R.color.system_neutral1_0)
                val text = context.getColor(android.R.color.system_neutral1_900)
                val hint = context.getColor(android.R.color.system_neutral2_600)
                val candBg = context.getColor(android.R.color.system_neutral2_50)
                ResolvedTheme(
                    isDark = false,
                    keyboardBg = bg,
                    keyBg = key,
                    keyPressedBg = pressed,
                    specialKeyBg = special,
                    pillSpecialKeyBg = pillSpecial,
                    accentKeyBg = accent,
                    accentKeyText = accentText,
                    keyText = text,
                    keyHintText = hint,
                    keyBorder = 0x1F000000,
                    candidateBarBg = candBg,
                    candidateText = text,
                    popupBg = key,
                    popupText = text,
                    spacebarBg = key,
                    spacebarText = hint,
                    frostedGlassEnabled = false,
                    frostedGlassBlurRadius = 42,
                    backgroundOpacity = 1f,
                    backgroundImagePath = null,
                    backgroundImageDimAlpha = 0.35f
                )
            }
        } catch (_: Throwable) {
            if (isDark) gboardDarkPalette() else gboardLightPalette()
        }
    }

    private fun gboardLightPalette() = ResolvedTheme(
        isDark = false,
        keyboardBg = 0xFFECEFF1.toInt(),
        keyBg = 0xFFFFFFFF.toInt(),
        keyPressedBg = 0xFFD2E3FC.toInt(),
        specialKeyBg = 0xFFDDE3EA.toInt(),
        pillSpecialKeyBg = 0xFFCFD6E0.toInt(),
        accentKeyBg = 0xFF1A73E8.toInt(),
        accentKeyText = 0xFFFFFFFF.toInt(),
        keyText = 0xFF1F1F1F.toInt(),
        keyHintText = 0xFF5F6368.toInt(),
        keyBorder = 0x1F000000,
        candidateBarBg = 0xFFE3E8EE.toInt(),
        candidateText = 0xFF1F1F1F.toInt(),
        popupBg = 0xFFFFFFFF.toInt(),
        popupText = 0xFF1F1F1F.toInt(),
        spacebarBg = 0xFFFFFFFF.toInt(),
        spacebarText = 0xFF5F6368.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    private fun gboardDarkPalette() = ResolvedTheme(
        isDark = true,
        keyboardBg = 0xFF121315.toInt(),
        keyBg = 0xFF2B2D31.toInt(),
        keyPressedBg = 0xFF3A3D42.toInt(),
        specialKeyBg = 0xFF212326.toInt(),
        pillSpecialKeyBg = 0xFF54565A.toInt(),
        accentKeyBg = 0xFF0E456B.toInt(),
        accentKeyText = 0xFFEAF4FF.toInt(),
        keyText = 0xFFEFEFF2.toInt(),
        keyHintText = 0xFFA4A9B0.toInt(),
        keyBorder = 0x22FFFFFF,
        candidateBarBg = 0xFF1F2023.toInt(),
        candidateText = 0xFFF1F3F6.toInt(),
        popupBg = 0xFF35383C.toInt(),
        popupText = 0xFFEAECEF.toInt(),
        spacebarBg = 0xFF2B2D31.toInt(),
        spacebarText = 0xFFB8BDC4.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    private fun amoledDarkPalette() = gboardDarkPalette().copy(
        keyboardBg = 0xFF0A0A0B.toInt(),
        keyBg = 0xFF1A1C1F.toInt(),
        specialKeyBg = 0xFF141618.toInt(),
        pillSpecialKeyBg = 0xFF585A5E.toInt(),
        candidateBarBg = 0xFF1D1E21.toInt(),
        candidateText = 0xFFF3F5F8.toInt(),
        spacebarBg = 0xFF1A1C1F.toInt()
    )

    private fun oceanBluePalette() = ResolvedTheme(
        isDark = true,
        keyboardBg = 0xFF0F2438.toInt(),
        keyBg = 0xFF183652.toInt(),
        keyPressedBg = 0xFF254F78.toInt(),
        specialKeyBg = 0xFF132D46.toInt(),
        pillSpecialKeyBg = 0xFF234B70.toInt(),
        accentKeyBg = 0xFF38BDF8.toInt(),
        accentKeyText = 0xFF082032.toInt(),
        keyText = 0xFFE6F4FF.toInt(),
        keyHintText = 0xFF93C5FD.toInt(),
        keyBorder = 0x2893C5FD,
        candidateBarBg = 0xFF0C1E30.toInt(),
        candidateText = 0xFFE6F4FF.toInt(),
        popupBg = 0xFF1E4366.toInt(),
        popupText = 0xFFFFFFFF.toInt(),
        spacebarBg = 0xFF183652.toInt(),
        spacebarText = 0xFF93C5FD.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    private fun sakuraPinkPalette() = ResolvedTheme(
        isDark = false,
        keyboardBg = 0xFFFCE8EE.toInt(),
        keyBg = 0xFFFFF8FA.toInt(),
        keyPressedBg = 0xFFF8C6D6.toInt(),
        specialKeyBg = 0xFFF6D5E0.toInt(),
        pillSpecialKeyBg = 0xFFEDC2D1.toInt(),
        accentKeyBg = 0xFFD81B60.toInt(),
        accentKeyText = 0xFFFFFFFF.toInt(),
        keyText = 0xFF3A1D28.toInt(),
        keyHintText = 0xFF8A5669.toInt(),
        keyBorder = 0x228A5669,
        candidateBarBg = 0xFFF9DFE8.toInt(),
        candidateText = 0xFF3A1D28.toInt(),
        popupBg = 0xFFFFFFFF.toInt(),
        popupText = 0xFF3A1D28.toInt(),
        spacebarBg = 0xFFFFF8FA.toInt(),
        spacebarText = 0xFF8A5669.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    private fun forestGreenPalette() = ResolvedTheme(
        isDark = true,
        keyboardBg = 0xFF13221A.toInt(),
        keyBg = 0xFF1E3529.toInt(),
        keyPressedBg = 0xFF2E503E.toInt(),
        specialKeyBg = 0xFF182C22.toInt(),
        pillSpecialKeyBg = 0xFF2D4C3C.toInt(),
        accentKeyBg = 0xFF6EE7B7.toInt(),
        accentKeyText = 0xFF0A241A.toInt(),
        keyText = 0xFFE6F7EE.toInt(),
        keyHintText = 0xFF86BFA3.toInt(),
        keyBorder = 0x246EE7B7,
        candidateBarBg = 0xFF101D16.toInt(),
        candidateText = 0xFFE6F7EE.toInt(),
        popupBg = 0xFF274536.toInt(),
        popupText = 0xFFFFFFFF.toInt(),
        spacebarBg = 0xFF1E3529.toInt(),
        spacebarText = 0xFF86BFA3.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    private fun lavenderPalette() = ResolvedTheme(
        isDark = false,
        keyboardBg = 0xFFEDE7F6.toInt(),
        keyBg = 0xFFFAF8FF.toInt(),
        keyPressedBg = 0xFFD1C4E9.toInt(),
        specialKeyBg = 0xFFE0D6F0.toInt(),
        pillSpecialKeyBg = 0xFFD2C5E8.toInt(),
        accentKeyBg = 0xFF673AB7.toInt(),
        accentKeyText = 0xFFFFFFFF.toInt(),
        keyText = 0xFF261C3B.toInt(),
        keyHintText = 0xFF69588A.toInt(),
        keyBorder = 0x2069588A,
        candidateBarBg = 0xFFE6DEF3.toInt(),
        candidateText = 0xFF261C3B.toInt(),
        popupBg = 0xFFFFFFFF.toInt(),
        popupText = 0xFF261C3B.toInt(),
        spacebarBg = 0xFFFAF8FF.toInt(),
        spacebarText = 0xFF69588A.toInt(),
        frostedGlassEnabled = false,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = 1f,
        backgroundImagePath = null,
        backgroundImageDimAlpha = 0.35f
    )

    fun isColorDark(argb: Int): Boolean {
        val luminance = 0.2126 * Color.red(argb) + 0.7152 * Color.green(argb) + 0.0722 * Color.blue(argb)
        return luminance < 128.0
    }

    private fun fromCustomSpec(spec: CustomThemeSpec) = ResolvedTheme(
        isDark = isColorDark(spec.keyboardBgArgb.toInt()),
        keyboardBg = spec.keyboardBgArgb.toInt(),
        keyBg = spec.keyBgArgb.toInt(),
        keyPressedBg = spec.keyPressedBgArgb.toInt(),
        specialKeyBg = spec.specialKeyBgArgb.toInt(),
        pillSpecialKeyBg = spec.specialKeyBgArgb.toInt(),
        accentKeyBg = spec.accentKeyBgArgb.toInt(),
        accentKeyText = spec.accentKeyTextArgb.toInt(),
        keyText = spec.keyTextArgb.toInt(),
        keyHintText = spec.keyHintTextArgb.toInt(),
        keyBorder = spec.keyBorderArgb.toInt(),
        candidateBarBg = spec.candidateBarBgArgb.toInt(),
        candidateText = spec.candidateTextArgb.toInt(),
        popupBg = spec.popupBgArgb.toInt(),
        popupText = spec.popupTextArgb.toInt(),
        spacebarBg = spec.keyBgArgb.toInt(),
        spacebarText = spec.keyHintTextArgb.toInt(),
        frostedGlassEnabled = spec.frostedGlassDefault,
        frostedGlassBlurRadius = 42,
        backgroundOpacity = spec.backgroundOpacityDefault,
        backgroundImagePath = null,
        backgroundImageDimAlpha = spec.backgroundImageDimAlpha
    )

    fun applyAlpha(argb: Int, factor: Float): Int {
        val baseAlpha = Color.alpha(argb)
        val newAlpha = (baseAlpha * factor).toInt().coerceIn(0, 255)
        return Color.argb(newAlpha, Color.red(argb), Color.green(argb), Color.blue(argb))
    }
}
