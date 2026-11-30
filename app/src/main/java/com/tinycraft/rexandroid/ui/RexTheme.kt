package com.tinycraft.rexandroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.tinycraft.rexandroid.ui.theme.TerminalTheme

@Immutable
data class RexColors(
    val dark: Boolean,
    val canvas: Color,
    val sidebar: Color,
    val raised: Color,
    val pane: Color,
    val border: Color,
    val borderStrong: Color,
    val hover: Color,
    val control: Color,
    val selected: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val onAccent: Color,
    val accentDim: Color,
    val accentDimSubtle: Color,
    val danger: Color,
    val success: Color,
    val warning: Color,
    val info: Color,
    val terminalBackground: Color,
)

val LocalRexColors = staticCompositionLocalOf<RexColors> { error("RexColors not provided") }

object Rex {
    val colors: RexColors @Composable get() = LocalRexColors.current
}

fun rexColors(t: TerminalTheme, tint: Boolean): RexColors {
    val u = t.ui
    if (!tint) {
        // Standard neutral colors, like the apps' "Tint with Theme" switched off.
        return if (t.dark) RexColors(
            true, Color(0xFF1C1C1E), Color(0xFF232325), Color(0xFF2C2C2E), Color(0xFF1C1C1E), Color(0x26FFFFFF), Color(0x40FFFFFF),
            Color(0x14FFFFFF), Color(0x0AFFFFFF), Color(0x22FFFFFF), Color(0xFFF2F2F7), Color(0xFF9A9AA0), Color(0xFF6B6B70),
            Color(0xFF0A84FF), Color.White, Color(0x330A84FF), Color(0x1A0A84FF), Color(0xFFFF453A), Color(0xFF32D74B),
            Color(0xFFFFD60A), Color(0xFF64D2FF), Color(t.background),
        ) else RexColors(
            false, Color(0xFFF2F2F7), Color(0xFFEBEBF0), Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0x1F000000), Color(0x33000000),
            Color(0x0F000000), Color(0x08000000), Color(0x1A000000), Color(0xFF1C1C1E), Color(0xFF6C6C70), Color(0xFF8E8E93),
            Color(0xFF007AFF), Color.White, Color(0x33007AFF), Color(0x1A007AFF), Color(0xFFFF3B30), Color(0xFF34C759),
            Color(0xFFFF9500), Color(0xFF5AC8FA), Color(t.background),
        )
    }
    return RexColors(
        dark = t.dark,
        canvas = Color(u.canvas),
        sidebar = Color(u.sidebar),
        raised = Color(u.raised),
        pane = Color(u.pane),
        border = Color(u.border),
        borderStrong = Color(u.borderStrong),
        hover = Color(u.hover),
        control = Color(u.control),
        selected = Color(u.selected),
        text = Color(u.text),
        textSecondary = Color(u.textSecondary),
        textTertiary = Color(u.textTertiary),
        accent = Color(u.accent),
        onAccent = Color(u.accentOnSolid),
        accentDim = Color(u.accentDim),
        accentDimSubtle = Color(u.accentDimSubtle),
        danger = Color(u.danger),
        success = Color(u.success),
        warning = Color(u.warning),
        info = Color(u.info),
        terminalBackground = Color(t.background),
    )
}

@Composable
fun RexTheme(colors: RexColors, content: @Composable () -> Unit) {
    val scheme = if (colors.dark) darkColorScheme(
        primary = colors.accent, onPrimary = colors.onAccent, background = colors.canvas, onBackground = colors.text,
        surface = colors.raised, onSurface = colors.text, surfaceVariant = colors.sidebar, onSurfaceVariant = colors.textSecondary,
        outline = colors.borderStrong, outlineVariant = colors.border, error = colors.danger, secondary = colors.accent,
        surfaceContainer = colors.raised, surfaceContainerHigh = colors.raised, surfaceContainerHighest = colors.raised,
        surfaceContainerLow = colors.sidebar, surfaceContainerLowest = colors.canvas,
    ) else lightColorScheme(
        primary = colors.accent, onPrimary = colors.onAccent, background = colors.canvas, onBackground = colors.text,
        surface = colors.raised, onSurface = colors.text, surfaceVariant = colors.sidebar, onSurfaceVariant = colors.textSecondary,
        outline = colors.borderStrong, outlineVariant = colors.border, error = colors.danger, secondary = colors.accent,
        surfaceContainer = colors.raised, surfaceContainerHigh = colors.raised, surfaceContainerHighest = colors.raised,
        surfaceContainerLow = colors.sidebar, surfaceContainerLowest = colors.canvas,
    )
    val base = Typography()
    val type = base.copy(
        bodyMedium = base.bodyMedium.copy(fontSize = 13.sp),
        bodySmall = base.bodySmall.copy(fontSize = 11.5.sp),
        labelMedium = base.labelMedium.copy(fontSize = 12.sp),
        titleMedium = base.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    )
    CompositionLocalProvider(LocalRexColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

val SectionLabel = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
