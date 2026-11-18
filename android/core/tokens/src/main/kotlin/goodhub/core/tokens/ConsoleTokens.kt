package goodhub.core.tokens

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * 控制台风格 design tokens（ui-design.md §1/§2/§4 的 Compose 随迁件）。
 *
 * SSOT 纪律（goodhub-ui skill）：色彩/字体/圆角/边框/动效时长一律 token 化，
 * 组件内禁止散落魔法值——组件只从 `LocalConsoleTokens.current` 取值；
 * 注入缺省即 [ConsoleTokens.fallback] 兜底（与 Flutter 侧 console_tokens.dart
 * 同源对拍：色值/圆角/时长逐项一致，改 token 须两轮同改）。
 */
data class ConsoleTokens(
    /** L1 只读执行/成功（Emerald 400，ui-design §1） */
    val l1Ok: Color,
    /** L1 就绪/轻提示（Cyan 500） */
    val l1Info: Color,
    /** L2 写操作待确认（Amber 500） */
    val l2Warn: Color,
    /** L2 联合授权备用（Orange 400，M2.5 `$ref` 卡用） */
    val l2Accent: Color,
    /** 熔断/中止（Rose 500） */
    val danger: Color,
    /** 强中止/ABORT（Crimson） */
    val dangerDeep: Color,
    /** 终态锁定灰阶（ui-design §3.2「灰阶弱化态」） */
    val terminalMuted: Color,
    /** 1px 细边框基色（预乘 12% 不透明度，§4.3 禁弥散投影） */
    val hairline: Color,
    /** 代码块/行内代码微深底（§2「代码块背景微深」） */
    val codeBg: Color,
    /** 数据指针与资源（Indigo 400，§1——`$ref` 句柄、链接、媒体降级行） */
    val dataRef: Color,
    /** 等宽字体族（遥测/参数强制等宽，§2） */
    val monoFamily: String,
    /** 卡片微圆角（§3.2 8~12px） */
    val cardRadius: Float,
    /** 紧凑动效时长毫秒（§4.2 150~200ms，禁 Spring） */
    val fastDurationMs: Int,
) {
    companion object {
        /**
         * 深色套（Zinc 900/950 底；fallback 同源——语义色沿用 §1 参考值，hairline
         * 换白基 12%——黑基 12% 在深底上不可见，属 fallback 历史遗留）。
         */
        val dark = ConsoleTokens(
            l1Ok = Color(0xFF34D399),
            l1Info = Color(0xFF06B6D4),
            l2Warn = Color(0xFFF59E0B),
            l2Accent = Color(0xFFFB923C),
            danger = Color(0xFFF43F5E),
            dangerDeep = Color(0xFFDC143C),
            terminalMuted = Color(0xFF9E9E9E),
            hairline = Color(0x1FFFFFFF),
            codeBg = Color(0x14FFFFFF),
            dataRef = Color(0xFF818CF8),
            monoFamily = "monospace",
            cardRadius = 10f,
            fastDurationMs = 180,
        )

        /**
         * 浅色套（Slate 50/100 底；语义色整体降一档提对比——Emerald/Cyan/Amber/
         * Orange/Rose 600，Indigo 600；terminalMuted = Slate 600）。
         * 对比度加固（2026-10-17 用户反馈亮色看不清）：terminalMuted 自 Slate 500
         * 升 Slate 600（6.5:1）、dataRef 自 Indigo 500 升 Indigo 600（5.8:1），
         * 全部 ≥ WCAG AA（ui-design §6）。
         */
        val light = ConsoleTokens(
            l1Ok = Color(0xFF059669),
            l1Info = Color(0xFF0891B2),
            l2Warn = Color(0xFFD97706),
            l2Accent = Color(0xFFEA580C),
            danger = Color(0xFFE11D48),
            dangerDeep = Color(0xFF9F1239),
            terminalMuted = Color(0xFF475569),
            hairline = Color(0x1F000000),
            codeBg = Color(0x141E293B),
            dataRef = Color(0xFF4F46E5),
            monoFamily = "monospace",
            cardRadius = 10f,
            fastDurationMs = 180,
        )

        /**
         * 暖色套（Stone 暖纸底）。语义色沿用 §1 600 档（与浅色同源保辨识），
         * dataRef = Indigo 600（暖纸对比 5.8:1）；terminalMuted = Stone 500
         * （暖纸 7:1）；codeBg = Stone 900 8% 暖调。
         */
        val warm = ConsoleTokens(
            l1Ok = Color(0xFF059669),
            l1Info = Color(0xFF0891B2),
            l2Warn = Color(0xFFD97706),
            l2Accent = Color(0xFFEA580C),
            danger = Color(0xFFE11D48),
            dangerDeep = Color(0xFF9F1239),
            terminalMuted = Color(0xFF78716C),
            hairline = Color(0x1F000000),
            codeBg = Color(0x141C1917),
            dataRef = Color(0xFF4F46E5),
            monoFamily = "monospace",
            cardRadius = 10f,
            fastDurationMs = 180,
        )

        val fallback = ConsoleTokens(
            l1Ok = Color(0xFF34D399),
            l1Info = Color(0xFF06B6D4),
            l2Warn = Color(0xFFF59E0B),
            l2Accent = Color(0xFFFB923C),
            danger = Color(0xFFF43F5E),
            dangerDeep = Color(0xFFDC143C),
            terminalMuted = Color(0xFF9E9E9E),
            hairline = Color(0x1F000000),
            codeBg = Color(0x1427272B),
            dataRef = Color(0xFF818CF8),
            monoFamily = "monospace",
            cardRadius = 10f,
            fastDurationMs = 180,
        )
    }
}

/**
 * token 注入入口（组件取 token 的统一通道）。缺省落 [ConsoleTokens.fallback]，
 * 与 Flutter 侧 `consoleTokens(context)` 同口径。
 */
val LocalConsoleTokens = staticCompositionLocalOf { ConsoleTokens.fallback }

/**
 * 排版字号表（ui-design §2 双轨排印的字号 token；与 Flutter 侧 Fsz 同源——
 * 阅读轨 = reading/listPrimary/body/mediaLabel；操作/遥测轨 = note/
 * telemetry/telemetrySm/micro/microSm；面板层级 = sectionTitle/panelTitle）。
 */
object Fsz {
    /** 阅读轨正文（聊天流段落/列表项，行高 1.55）。 */
    val reading: TextUnit = 14.5.sp

    /** 列表主文（比 reading 略收）。 */
    val listPrimary: TextUnit = 14.0.sp

    /** 紧凑正文/表单输入（13）。 */
    val body: TextUnit = 13.0.sp

    /** 媒体降级行链接文本（13.5）。 */
    val mediaLabel: TextUnit = 13.5.sp

    /** 通告/辅助正文（12.5）。 */
    val note: TextUnit = 12.5.sp

    /** 遥测轨主字号（工具名/端口/参数/日志，12）。 */
    val telemetry: TextUnit = 12.0.sp

    /** 小遥测（11.5——错误摘要/概要标题）。 */
    val telemetrySm: TextUnit = 11.5.sp

    /** 微遥测（11——时间戳/元数据/指纹）。 */
    val micro: TextUnit = 11.0.sp

    /** 极微标注（10.5——生效中标签/已卸载角标）。 */
    val microSm: TextUnit = 10.5.sp

    /** 面板区块标题（15）。 */
    val sectionTitle: TextUnit = 15.0.sp

    /** 顶层面板/弹层标题（16）。 */
    val panelTitle: TextUnit = 16.0.sp
}
