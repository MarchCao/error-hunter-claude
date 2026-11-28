package top.haice.errorhunter.claude.ui.theme

import kotlin.math.pow

/**
 * 设计书 §3 色板。纯 Kotlin（不依赖 Compose），以便 JVM 单元测试直接校验对比度。
 * 值为 0xRRGGBB。
 */
object Palette {
    const val BRAND = 0x2563EB
    const val BACKGROUND = 0xF5F7FB
    const val CARD = 0xFFFFFF
    const val TEXT = 0x172033
    const val TEXT_SECONDARY = 0x5B6B82
    const val BORDER = 0xE2E8F0
    const val SUCCESS = 0x16A34A
    const val ERROR = 0xDC2626
    const val ACCENT = 0xF59E0B // 仅装饰/图标，禁止作为正文色
    const val ACCENT_TEXT = 0x92400E // 强调色的文字版本
    const val ON_BRAND = 0xFFFFFF
    const val BRAND_CONTAINER = 0xDBEAFE
    const val ON_BRAND_CONTAINER = 0x1E3A8A
    const val ACCENT_CONTAINER = 0xFEF3C7
    const val ERROR_CONTAINER = 0xFEE2E2
    const val ON_ERROR_CONTAINER = 0x7F1D1D
    const val SUCCESS_CONTAINER = 0xDCFCE7
    const val ON_SUCCESS_CONTAINER = 0x14532D
    const val SUCCESS_TEXT = 0x15803D // 浅底上的绿色文字版本（#16A34A 在白底上不足 4.5:1）
}

/** WCAG 2.x 对比度计算。 */
object Contrast {
    private fun channel(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(rgb: Int): Double {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    fun ratio(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05) / (lo + 0.05)
    }
}
