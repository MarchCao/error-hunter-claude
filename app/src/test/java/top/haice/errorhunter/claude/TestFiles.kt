package top.haice.errorhunter.claude

import java.io.File

/** 测试辅助：从当前目录向上查找仓库内文件（兼容 Gradle 的 app/ 工作目录与脚本的仓库根目录）。 */
object TestFiles {
    fun find(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, relative)
            if (f.exists()) return f
            val g = File(dir, "app/$relative")
            if (g.exists()) return g
            dir = dir.parentFile
        }
        error("找不到测试资源：$relative（user.dir=${System.getProperty("user.dir")}）")
    }

    fun text(relative: String): String = find(relative).readText(Charsets.UTF_8)

    const val TREE = "src/main/assets/knowledge/math_grade5.json"
    const val SEED = "src/main/assets/textbook/ErrorHunter_Sujiao_G5_T1_202607_Seed.json"
}
