package com.zzh.goodhub.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import goodhub.core.tokens.ConsoleTokens
import goodhub.core.tokens.LocalConsoleTokens

/**
 * 全局主题模式（暗色 / 亮色 / 暖色）与运行时切换（对位 lib/ui/tokens/app_theme.dart）。
 *
 * SSOT 纪律（goodhub-ui skill）：色彩/字体/圆角一律 token 化，组件只从
 * `LocalConsoleTokens.current` 取值。本件承载三套主题的 **装配**（中性基底
 * surface 家族 + ConsoleTokens 语义色注入）。
 */

/** 三态主题模式（用户显式选择，不再跟随系统）。 */
enum class AppTheme(val label: String) {
    dark("暗色"),
    light("亮色"),
    warm("暖色"),
}

/** 持久键（SharedPreferences，与 Dart 侧同键——P5 前夜双栈共存期互通）。 */
const val APP_THEME_KEY = "app.theme"

/** 读当前主题持久值（首次未设置返回 null——跟随系统由调用面裁决）。 */
fun readAppThemePref(context: Context): AppTheme? {
    val sp = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
    val v = sp.getString(APP_THEME_KEY, null) ?: return null
    return AppTheme.entries.firstOrNull { it.name == v }
}

/** 写当前主题。 */
fun writeAppThemePref(context: Context, theme: AppTheme) {
    context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        .edit().putString(APP_THEME_KEY, theme.name).apply()
}

/** 全局主题控制器（单例，StateHolder 形态）：设置页经 [set] 写入并持久化，
 *  App 根经 [current] 监听重建。 */
object AppThemeController {
    private val _current = mutableStateOf(AppTheme.light)

    /** 当前主题（App 根启动期以持久值覆盖；非 late 默认 = 亮色）。 */
    val current: AppTheme get() = _current.value

    /** Compose 观测口（保真C｜1：App 根经此 observe，切换免重启）。 */
    val state: androidx.compose.runtime.State<AppTheme> get() = _current

    /** 启动装配（保真C｜1）：以持久值覆盖默认（缺省由调用面给——原版缺省=暗色）；
     *  仅改内存态不回写（无偏好时保持「未设置」语义）。 */
    fun init(initial: AppTheme) {
        _current.value = initial
    }

    /** 切换主题：值相同则跳过（免空写 + 免无谓重建），否则更新并持久化。 */
    fun set(context: Context, next: AppTheme) {
        if (_current.value == next) return
        _current.value = next
        writeAppThemePref(context, next)
    }
}

// 中性种子：暗/亮 = Zinc 500；暖 = Stone 500（交互色由种子派生近灰阶，
// 杜绝「两个 indigo」，见 main.dart C2 注释）。
private const val SEED_NEUTRAL = 0xFF71717A
private const val SEED_WARM = 0xFF78716C

// surface 家族贴 ui-design §1 底色表（浅 Slate 50/100；暖 = Stone 暖纸；
// 深 Zinc 900/950）。暖色卡用纯白保清晰，阅读轨底用暖纸。
private const val SURFACE_DARK = 0xFF09090B
private const val SURFACE_WARM = 0xFFFBF7F1
private const val SURFACE_LIGHT = 0xFFF8FAFC
// surfaceContainerLowest：暗 = 纯底色；亮/暖 = 纯白（对位旧 app_theme.dart surfaceLowest）。
private const val SURFACE_LOWEST_DARK = 0xFF09090B
private const val SURFACE_LOWEST_LIGHT = 0xFFFFFFFF
// surfaceLow 暗色档 2026-12-28 轮廓补强：#18181B → #1A1A1E——纯黑底上卡面几乎无
// 分离，提一档亮度配合 hairline 让卡片轮廓可辨（ui-design §1 底色表随迁）。
private const val SURFACE_LOW_DARK = 0xFF1A1A1E
private const val SURFACE_LOW_WARM = 0xFFF5EFE6
private const val SURFACE_LOW_LIGHT = 0xFFF1F5F9
private const val SURFACE_HIGH_DARK = 0xFF27272A
private const val SURFACE_HIGH_WARM = 0xFFEAE2D5
private const val SURFACE_HIGH_LIGHT = 0xFFE2E8F0
private const val ON_SURFACE_DARK = 0xFFFAFAFA
private const val ON_SURFACE_WARM = 0xFF1C1917
private const val ON_SURFACE_LIGHT = 0xFF0F172A
private const val ON_SURFACE_VARIANT_DARK = 0xFFA1A1AA
private const val ON_SURFACE_VARIANT_WARM = 0xFF57534E
private const val ON_SURFACE_VARIANT_LIGHT = 0xFF334155 // 亮色 Slate 700：对比度 9.5:1
private const val OUTLINE_DARK = 0xFF3F3F46
private const val OUTLINE_WARM = 0xFFD6CCBC
private const val OUTLINE_LIGHT = 0xFFCBD5E1

private fun scheme(
    dark: Boolean,
    surface: Long,
    surfaceLowest: Long,
    surfaceLow: Long,
    surfaceHigh: Long,
    onSurface: Long,
    onSurfaceVariant: Long,
    outline: Long,
    outlineVariant: Long,
): ColorScheme {
    val base = if (dark) {
        darkColorScheme()
    } else {
        lightColorScheme()
    }
    return base.copy(
        // background 与 surfaceContainer* 家族必须随底色表显式钉死：漏映射会落
        // Compose 默认值（body #1C1B1F ≠ surface #09090B），顶栏/正文出现色带断层。
        background = Color(surface),
        surface = Color(surface),
        surfaceContainerLowest = Color(surfaceLowest),
        surfaceContainerLow = Color(surfaceLow),
        surfaceContainer = Color(surfaceLow),
        surfaceContainerHigh = Color(surfaceHigh),
        surfaceContainerHighest = Color(surfaceHigh),
        onSurface = Color(onSurface),
        onSurfaceVariant = Color(onSurfaceVariant),
        outline = Color(outline),
        outlineVariant = Color(outlineVariant),
    )
}

/** 由 [AppTheme] 装配 Material3 ColorScheme（对位 buildAppTheme 的 scheme 面）。 */
fun buildColorScheme(appTheme: AppTheme): ColorScheme = when (appTheme) {
    AppTheme.dark -> scheme(
        dark = true,
        surface = SURFACE_DARK,
        surfaceLowest = SURFACE_LOWEST_DARK,
        surfaceLow = SURFACE_LOW_DARK,
        surfaceHigh = SURFACE_HIGH_DARK,
        onSurface = ON_SURFACE_DARK,
        onSurfaceVariant = ON_SURFACE_VARIANT_DARK,
        outline = OUTLINE_DARK,
        outlineVariant = SURFACE_HIGH_DARK,
    )
    AppTheme.warm -> scheme(
        dark = false,
        surface = SURFACE_WARM,
        surfaceLowest = SURFACE_LOWEST_LIGHT,
        surfaceLow = SURFACE_LOW_WARM,
        surfaceHigh = SURFACE_HIGH_WARM,
        onSurface = ON_SURFACE_WARM,
        onSurfaceVariant = ON_SURFACE_VARIANT_WARM,
        outline = OUTLINE_WARM,
        outlineVariant = SURFACE_HIGH_WARM,
    )
    AppTheme.light -> scheme(
        dark = false,
        surface = SURFACE_LIGHT,
        surfaceLowest = SURFACE_LOWEST_LIGHT,
        surfaceLow = SURFACE_LOW_LIGHT,
        surfaceHigh = SURFACE_HIGH_LIGHT,
        onSurface = ON_SURFACE_LIGHT,
        onSurfaceVariant = ON_SURFACE_VARIANT_LIGHT,
        outline = OUTLINE_LIGHT,
        outlineVariant = SURFACE_HIGH_LIGHT,
    )
}

/** 由 [AppTheme] 取 token 套（dark/light/warm 四套同 ConsoleTokens 侧）。 */
fun tokensOf(appTheme: AppTheme): ConsoleTokens = when (appTheme) {
    AppTheme.dark -> ConsoleTokens.dark
    AppTheme.warm -> ConsoleTokens.warm
    AppTheme.light -> ConsoleTokens.light
}

/** [AppTheme] 装配根：MaterialTheme（中性基底）+ ConsoleTokens 注入单点——
 *  组件面统一 LocalConsoleTokens 取值（与 Dart 侧 ThemeExtension 注入同构）。 */
@Composable
fun GoodhubTheme(appTheme: AppTheme, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = buildColorScheme(appTheme)) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalConsoleTokens provides tokensOf(appTheme),
            content = content,
        )
    }
}
