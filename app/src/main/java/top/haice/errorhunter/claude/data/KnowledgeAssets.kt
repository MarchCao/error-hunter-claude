package top.haice.errorhunter.claude.data

import android.content.Context
import top.haice.errorhunter.claude.domain.KnowledgeTree
import top.haice.errorhunter.claude.domain.KnowledgeTreeLoader

/** 从 assets 读取并校验知识树；资产无效时抛 TreeValidationException，调用方保留库内旧数据。 */
object KnowledgeAssets {
    const val MATH_G5_PATH = "knowledge/math_grade5.json"

    fun loadMathGrade5(context: Context): KnowledgeTree {
        val text = context.assets.open(MATH_G5_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return KnowledgeTreeLoader.parse(text)
    }
}
