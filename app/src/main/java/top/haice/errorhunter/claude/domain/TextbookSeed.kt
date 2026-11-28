package top.haice.errorhunter.claude.domain

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 印刷页码与 PDF 页索引换算（设计书 §9）。内部索引从 0 开始，界面显示 +1。 */
object PageMapping {
    /** pdfPageIndex = firstBodyPageIndex + printedPage - 1 */
    fun printedToPdfIndex(printedPage: Int, firstBodyPageIndex: Int): Int =
        firstBodyPageIndex + printedPage - 1

    fun pdfIndexToPrinted(pdfIndex: Int, firstBodyPageIndex: Int): Int =
        pdfIndex - firstBodyPageIndex + 1

    /** UI 显示的 PDF 页号（从 1 开始）。 */
    fun displayPdfPage(pdfIndex: Int): Int = pdfIndex + 1

    /** 0 <= start <= end < pageCount */
    fun isValidRange(start: Int?, end: Int?, pageCount: Int): Boolean =
        start != null && end != null && start >= 0 && start <= end && end < pageCount
}

enum class ChapterType { UNIT, ACTIVITY, REVIEW;
    companion object {
        fun parse(s: String): ChapterType? = when (s) {
            "unit" -> UNIT; "activity" -> ACTIVITY; "review" -> REVIEW; else -> null
        }
    }
}

data class SeedLink(
    val nodeId: String,
    val source: String,
    val printedStart: Int,
    val printedEnd: Int,
    val pdfIndexStart: Int,
    val pdfIndexEnd: Int,
)

data class SeedChapter(
    val id: String,
    val type: ChapterType,
    val title: String,
    val printedStart: Int,
    val printedEnd: Int,
    val pdfIndexStart: Int,
    val pdfIndexEnd: Int,
    val links: List<SeedLink>,
)

data class NewNodeCandidate(val id: String, val parentId: String, val name: String)

data class TextbookSeed(
    val schemaVersion: Int,
    val seedRevision: Int,
    val bookId: String,
    val subject: String,
    val grade: Int,
    val term: Int,
    val publisher: String,
    val edition: String,
    val isbn: String,
    val pdfSha256: String,
    val pdfSizeBytes: Long,
    val pdfPageCount: Int,
    val tocPdfIndex: Int,
    val firstBodyPageIndex: Int,
    val newParentCandidates: List<Pair<String, String>>,
    val newNodeCandidates: List<NewNodeCandidate>,
    val chapters: List<SeedChapter>,
)

class SeedValidationException(val problems: List<String>) :
    Exception("教材种子无效：" + problems.joinToString("；"))

object TextbookSeedLoader {

    fun parse(jsonText: String): TextbookSeed {
        val el = try {
            Json.parseToJsonElement(jsonText)
        } catch (e: SerializationException) {
            throw SeedValidationException(listOf("不是合法 JSON"))
        } catch (e: IllegalArgumentException) {
            throw SeedValidationException(listOf("不是合法 JSON"))
        }
        val o = el as? JsonObject ?: throw SeedValidationException(listOf("根必须是对象"))
        val p = ArrayList<String>()

        val schemaVersion = o.int("schema_version", p)
        val seedRevision = o.int("seed_revision", p)
        val bookId = o.str("book_id", p)
        val subject = o.str("subject", p)
        val grade = o.int("grade", p)
        val term = o.int("term", p)
        val publisher = o.str("publisher", p)
        val edition = o.str("edition", p)
        val isbn = o.str("isbn", p)
        val sha = o.str("pdf_sha256", p)
        val pageCount = o.int("pdf_page_count", p)
        val tocIdx = o.int("toc_pdf_index", p)
        val firstBody = o.int("first_body_page_index", p)
        val size = (o["pdf_size_bytes"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
        if (size == null) p.add("pdf_size_bytes 必须是整数")

        val parents = ArrayList<Pair<String, String>>()
        (o["new_parent_candidates"] as? JsonArray)?.forEach { e ->
            val x = e as? JsonObject
            val id = x?.get("id")?.let { (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content }
            val name = x?.get("name")?.let { (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content }
            if (id == null || name == null) p.add("new_parent_candidates 项格式错误") else parents.add(id to name)
        } ?: p.add("new_parent_candidates 必须是数组")

        val cands = ArrayList<NewNodeCandidate>()
        (o["new_node_candidates"] as? JsonArray)?.forEach { e ->
            val x = e as? JsonObject
            val local = ArrayList<String>()
            val id = x?.str("id", local)
            val pid = x?.str("parent_id", local)
            val name = x?.str("name", local)
            if (local.isNotEmpty()) p.add("new_node_candidates 项格式错误") else cands.add(NewNodeCandidate(id!!, pid!!, name!!))
        } ?: p.add("new_node_candidates 必须是数组")

        val chapters = ArrayList<SeedChapter>()
        val chArr = o["chapters"] as? JsonArray
        if (chArr == null) p.add("chapters 必须是数组")
        chArr?.forEachIndexed { i, ce ->
            val c = ce as? JsonObject
            if (c == null) { p.add("chapters[$i] 必须是对象"); return@forEachIndexed }
            val local = ArrayList<String>()
            val id = c.str("id", local)
            val typeStr = c.str("type", local)
            val title = c.str("title", local)
            val ps = c.int("printed_start", local); val pe = c.int("printed_end", local)
            val xs = c.int("pdf_index_start", local); val xe = c.int("pdf_index_end", local)
            val type = typeStr?.let { ChapterType.parse(it) }
            if (typeStr != null && type == null) local.add("type 非法：$typeStr")
            val links = ArrayList<SeedLink>()
            val la = c["links"] as? JsonArray
            if (la == null) local.add("links 必须是数组")
            la?.forEachIndexed { j, le ->
                val l = le as? JsonObject
                val ll = ArrayList<String>()
                val nid = l?.str("node_id", ll); val src = l?.str("source", ll)
                val a = l?.int("printed_start", ll); val b = l?.int("printed_end", ll)
                val xa = l?.int("pdf_index_start", ll); val xb = l?.int("pdf_index_end", ll)
                if (l == null || ll.isNotEmpty()) local.add("links[$j] 格式错误")
                else links.add(SeedLink(nid!!, src!!, a!!, b!!, xa!!, xb!!))
            }
            if (local.isNotEmpty()) p.add("chapters[$i](${id ?: "?"}): " + local.joinToString(","))
            else chapters.add(SeedChapter(id!!, type!!, title!!, ps!!, pe!!, xs!!, xe!!, links))
        }
        if (p.isNotEmpty()) throw SeedValidationException(p.distinct())

        return TextbookSeed(
            schemaVersion!!, seedRevision!!, bookId!!, subject!!, grade!!, term!!, publisher!!, edition!!, isbn!!,
            sha!!, size!!, pageCount!!, tocIdx!!, firstBody!!, parents, cands, chapters,
        )
    }

    /**
     * 业务校验：页码偏移、范围、章节顺序、与知识树的一致性。
     * 返回问题列表（空 = 通过）。
     */
    fun validate(seed: TextbookSeed, tree: KnowledgeTree): List<String> {
        val p = ArrayList<String>()
        if (seed.schemaVersion != 1) p.add("schema_version 不是 1")
        if (seed.pdfSha256.length != 64 || !seed.pdfSha256.all { it in "0123456789abcdef" }) p.add("pdf_sha256 不是 64 位小写十六进制")
        if (seed.pdfPageCount <= 0) p.add("pdf_page_count 必须为正")
        if (seed.subject != tree.subject || seed.grade != tree.grade) p.add("学科/年级与知识树不一致")

        var prevEnd = 0
        val ids = HashSet<String>()
        for (c in seed.chapters) {
            if (!ids.add(c.id)) p.add("重复章节 ID ${c.id}")
            if (c.printedStart > c.printedEnd) p.add("${c.id} 印刷页范围倒置")
            if (c.printedStart <= prevEnd) p.add("${c.id} 与上一章重叠或顺序错误")
            prevEnd = c.printedEnd
            if (c.pdfIndexStart != PageMapping.printedToPdfIndex(c.printedStart, seed.firstBodyPageIndex) ||
                c.pdfIndexEnd != PageMapping.printedToPdfIndex(c.printedEnd, seed.firstBodyPageIndex)
            ) p.add("${c.id} 的 PDF 索引与 firstBodyPageIndex 偏移不一致")
            if (!PageMapping.isValidRange(c.pdfIndexStart, c.pdfIndexEnd, seed.pdfPageCount)) p.add("${c.id} PDF 索引越界")
            if (c.type != ChapterType.UNIT && c.links.isNotEmpty()) p.add("${c.id} 活动/复习章节不应直接带知识点映射")
            val linkKeys = HashSet<String>()
            for (l in c.links) {
                if (!tree.contains(l.nodeId)) p.add("${c.id} 的映射引用了不存在的知识点 ${l.nodeId}")
                else if (!tree.node(l.nodeId)!!.isLeaf) p.add("${c.id} 的映射 ${l.nodeId} 不是叶节点")
                if (!linkKeys.add("${l.nodeId}:${l.printedStart}")) p.add("${c.id} 映射重复 ${l.nodeId}")
                if (l.printedStart > l.printedEnd) p.add("${c.id}/${l.nodeId} 印刷页范围倒置")
                if (l.printedStart < c.printedStart || l.printedEnd > c.printedEnd) p.add("${c.id}/${l.nodeId} 超出章节页范围")
                if (l.pdfIndexStart != PageMapping.printedToPdfIndex(l.printedStart, seed.firstBodyPageIndex) ||
                    l.pdfIndexEnd != PageMapping.printedToPdfIndex(l.printedEnd, seed.firstBodyPageIndex)
                ) p.add("${c.id}/${l.nodeId} PDF 索引与偏移不一致")
            }
        }
        for (cand in seed.newNodeCandidates) {
            val n = tree.node(cand.id)
            if (n == null) p.add("种子候选节点 ${cand.id} 未进入知识树")
            else if (n.parentId != cand.parentId) p.add("种子候选节点 ${cand.id} 的父节点与知识树不一致")
        }
        for ((pid, _) in seed.newParentCandidates) if (!tree.contains(pid)) p.add("种子候选父节点 $pid 未进入知识树")
        return p
    }

    /** 当前教材中，某知识点已核对的页范围（印刷页）。 */
    fun linksFor(seed: TextbookSeed, nodeId: String): List<Pair<SeedChapter, SeedLink>> =
        seed.chapters.flatMap { c -> c.links.filter { it.nodeId == nodeId }.map { c to it } }
}
