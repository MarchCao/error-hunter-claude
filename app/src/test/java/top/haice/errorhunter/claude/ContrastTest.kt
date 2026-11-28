package top.haice.errorhunter.claude

import org.junit.Assert.assertTrue
import org.junit.Test
import top.haice.errorhunter.claude.ui.theme.Contrast
import top.haice.errorhunter.claude.ui.theme.Palette

/** 设计书 §3：所有实际使用的文字/背景搭配，普通文字对比度 >= 4.5:1。 */
class ContrastTest {
    private fun check(name: String, fg: Int, bg: Int, min: Double = 4.5) {
        val r = Contrast.ratio(fg, bg)
        assertTrue("$name 对比度 %.2f 低于 %.1f".format(r, min), r >= min)
    }

    @Test
    fun textOnBackgroundAndCard() {
        check("正文/页面底", Palette.TEXT, Palette.BACKGROUND)
        check("正文/卡片", Palette.TEXT, Palette.CARD)
        check("辅助字/页面底", Palette.TEXT_SECONDARY, Palette.BACKGROUND)
        check("辅助字/卡片", Palette.TEXT_SECONDARY, Palette.CARD)
    }

    @Test
    fun brandAndStatus() {
        check("白字/品牌蓝按钮", Palette.ON_BRAND, Palette.BRAND)
        check("品牌蓝文字/卡片", Palette.BRAND, Palette.CARD)
        check("品牌蓝文字/页面底", Palette.BRAND, Palette.BACKGROUND)
        check("错误红文字/卡片", Palette.ERROR, Palette.CARD)
        check("白字/错误红按钮", Palette.ON_BRAND, Palette.ERROR)
        check("深蓝/品牌容器", Palette.ON_BRAND_CONTAINER, Palette.BRAND_CONTAINER)
        check("深红/错误容器", Palette.ON_ERROR_CONTAINER, Palette.ERROR_CONTAINER)
        check("深绿/成功容器", Palette.ON_SUCCESS_CONTAINER, Palette.SUCCESS_CONTAINER)
        check("成功绿文字版/卡片", Palette.SUCCESS_TEXT, Palette.CARD)
        check("强调文字版/强调容器", Palette.ACCENT_TEXT, Palette.ACCENT_CONTAINER)
        check("强调文字版/卡片", Palette.ACCENT_TEXT, Palette.CARD)
    }

    @Test
    fun rawAccentNeverUsedForBodyText() {
        // 橙色 #F59E0B 在白底上不足 4.5:1，只能做装饰/图标；这条测试固化这个事实。
        assertTrue(Contrast.ratio(Palette.ACCENT, Palette.CARD) < 4.5)
    }
}
