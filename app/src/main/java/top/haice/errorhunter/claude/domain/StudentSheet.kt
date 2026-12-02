package top.haice.errorhunter.claude.domain

/** Deliberately cannot hold correct answer, original work, error card, student name or original evidence. */
data class StudentSheetItem(
    val number: Int,
    val stem: String,
    val cleanImagePath: String?,
    val workSpacePt: Int,
)

object StudentSheet {
    fun project(gate: QuestionGate, number: Int?, cleanPath: String?): StudentSheetItem {
        require(QuestionGates.canEnterStudentPdf(gate)) { "题目尚未满足学生练习条件" }
        require(number != null && number > 0) { "题号无效" }
        val image = cleanPath.takeIf { gate.hasCleanImage && gate.cleanImageVerified }
        require(!gate.needsCleanImage || image != null) { "缺少已确认的干净题图" }
        val stem = gate.stemText.orEmpty()
        require(stem.isNotBlank() || image != null) { "缺少题面" }
        return StudentSheetItem(number, stem, image, if (gate.needsCleanImage || stem.length > 50) 120 else 60)
    }
}
