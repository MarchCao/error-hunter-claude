package top.haice.errorhunter.claude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import top.haice.errorhunter.claude.domain.ChapterType
import top.haice.errorhunter.claude.domain.KnowledgeTree
import top.haice.errorhunter.claude.domain.KnowledgeTreeLoader
import top.haice.errorhunter.claude.domain.PageMapping
import top.haice.errorhunter.claude.domain.SeedValidationException
import top.haice.errorhunter.claude.domain.TextbookSeedLoader
import top.haice.errorhunter.claude.domain.TreeValidationException

class KnowledgeTreeTest {
    private fun tree(): KnowledgeTree = KnowledgeTreeLoader.parse(TestFiles.text(TestFiles.TREE))

    @Test
    fun bundledTreeLoadsAndIsConsistent() {
        val t = tree()
        assertEquals("math-g5-v1", t.version)
        assertEquals("math", t.subject)
        assertEquals(5, t.grade)
        assertEquals(47, t.nodes.size)
        assertEquals(32, t.leaves().size)
        // 每个叶节点的路径从根开始
        for (leaf in t.leaves()) {
            val path = t.path(leaf.id)
            assertNull(path.first().parentId)
            assertEquals(leaf.id, path.last().id)
        }
        // 叶顺序覆盖全部叶节点且互不相同
        val order = t.leafOrder()
        assertEquals(t.leaves().map { it.id }.toSet(), order.keys)
        assertEquals(order.size, order.values.toSet().size)
    }

    @Test
    fun specNodesExistWithExpectedNames() {
        val t = tree()
        assertEquals("除数是小数的小数除法", t.node("M_DEC_DIV_02")!!.name)
        assertEquals("三角形的面积", t.node("M_AREA_02")!!.name)
        assertEquals("组合图形的面积", t.node("M_AREA_04")!!.name)
        // 未核对节点必须如实标记，不得冒充已校验
        assertFalse(t.node("M_FRAC_MEANING")!!.verified)
        assertEquals(2, t.node("M_FRAC_MEANING")!!.term)
        assertFalse(t.node("M_MOVE_01")!!.verified)
    }

    @Test
    fun seedParsesValidatesAgainstTreeAndMatchesSpecFacts() {
        val seed = TextbookSeedLoader.parse(TestFiles.text(TestFiles.SEED))
        val problems = TextbookSeedLoader.validate(seed, tree())
        assertTrue("种子与知识树不一致：$problems", problems.isEmpty())

        assertEquals("math-g5-t1-sujiao-202607-isbn9787574325326", seed.bookId)
        assertEquals("953dac7afe21822838ac66ae6dfdda058b5397c201d5b4b777f1b465ef85a392", seed.pdfSha256)
        assertEquals(140, seed.pdfPageCount)
        assertEquals(14_862_654L, seed.pdfSizeBytes)
        assertEquals("9787574325326", seed.isbn)
        assertEquals(6, seed.tocPdfIndex)
        assertEquals(8, seed.firstBodyPageIndex)

        // 13 个目录入口：8 单元、4 活动、1 期末复习；23 条首批映射
        assertEquals(13, seed.chapters.size)
        assertEquals(8, seed.chapters.count { it.type == ChapterType.UNIT })
        assertEquals(4, seed.chapters.count { it.type == ChapterType.ACTIVITY })
        assertEquals(1, seed.chapters.count { it.type == ChapterType.REVIEW })
        assertEquals(23, seed.chapters.sumOf { it.links.size })
    }

    @Test
    fun seedAnchorsFromSpec() {
        val seed = TextbookSeedLoader.parse(TestFiles.text(TestFiles.SEED))
        fun startOf(node: String) = TextbookSeedLoader.linksFor(seed, node).first().second.printedStart
        assertEquals(33, startOf("M_AREA_02")) // 三角形面积 P33
        assertEquals(42, startOf("M_AREA_04")) // 组合图形 P42
        assertEquals(56, startOf("M_MUL_01")) // 小数乘整数 P56
        assertEquals(60, startOf("M_DEC_DIV_01")) // 小数除以整数 P60
        assertEquals(87, startOf("M_FACTOR_COMMON_DIVISOR")) // 公因数与公倍数 P87
        // 小数除以小数不强挂本册：M_DEC_DIV_02 在知识树里存在，但种子里没有映射（如实显示未映射）
        assertTrue(TextbookSeedLoader.linksFor(seed, "M_DEC_DIV_02").isEmpty())
    }

    @Test
    fun pageOffsetsMatchSpec() {
        // 该文件连续正文 pdfIndex = printedPage + 7；UI 显示 PDF 页号 = printedPage + 8
        for (printed in listOf(1, 33, 42, 56, 60, 87, 125)) {
            val idx = PageMapping.printedToPdfIndex(printed, 8)
            assertEquals(printed + 7, idx)
            assertEquals(printed + 8, PageMapping.displayPdfPage(idx))
            assertEquals(printed, PageMapping.pdfIndexToPrinted(idx, 8))
        }
        // 设计书示例：正文第 1 页是 PDF 第 5 页 => firstBody=4，P28 -> 索引 31（界面第 32 页）
        assertEquals(31, PageMapping.printedToPdfIndex(28, 4))
        assertEquals(32, PageMapping.displayPdfPage(31))
        assertTrue(PageMapping.isValidRange(0, 0, 1))
        assertFalse(PageMapping.isValidRange(3, 2, 10))
        assertFalse(PageMapping.isValidRange(0, 10, 10))
        assertFalse(PageMapping.isValidRange(null, 3, 10))
    }

    // ---- R07：坏资产必须被拒绝 ----

    private fun treeJson(nodes: String) =
        """{"version":"v","subject":"math","grade":5,"curriculum_id":"x","nodes":[$nodes]}"""

    private fun node(id: String, parent: String?, leaf: Boolean) =
        """{"id":"$id","parent_id":${if (parent == null) "null" else "\"$parent\""},"name":"n$id","order_no":1,"term":1,"is_leaf":$leaf}"""

    private fun assertRejected(json: String, fragment: String) {
        try {
            KnowledgeTreeLoader.parse(json)
            fail("应当拒绝：$fragment")
        } catch (e: TreeValidationException) {
            assertTrue("问题列表应含「$fragment」：${e.problems}", e.problems.any { it.contains(fragment) })
        }
    }

    @Test
    fun rejectsDuplicateIds() =
        assertRejected(treeJson(node("A", null, false) + "," + node("B", "A", true) + "," + node("B", "A", true)), "重复节点")

    @Test
    fun rejectsMissingParent() =
        assertRejected(treeJson(node("A", null, false) + "," + node("B", "ZZ", true)), "父节点 ZZ 不存在")

    @Test
    fun rejectsCycle() =
        assertRejected(treeJson(node("A", "B", false) + "," + node("B", "A", false)), "环")

    @Test
    fun rejectsLeafFlagMismatch() {
        assertRejected(treeJson(node("A", null, true) + "," + node("B", "A", true)), "标为叶节点但有子节点")
        assertRejected(treeJson(node("A", null, false)), "标为非叶节点但没有子节点")
    }

    @Test
    fun rejectsWrongTypesAndGarbage() {
        assertRejected(treeJson("""{"id":"A","parent_id":null,"name":"x","order_no":"1","term":1,"is_leaf":true}"""), "order_no 必须是整数")
        assertRejected(treeJson("""{"id":"A","parent_id":null,"name":"  ","order_no":1,"term":1,"is_leaf":true}"""), "name 不能为空")
        try {
            KnowledgeTreeLoader.parse("not json {")
            fail()
        } catch (e: TreeValidationException) {
            assertTrue(e.problems.contains("不是合法 JSON"))
        }
    }

    @Test
    fun seedValidationCatchesBrokenOffsetsAndUnknownNodes() {
        val good = TestFiles.text(TestFiles.SEED)
        // 1) 引用不存在的知识点
        val unknown = good.replaceFirst("M_MOVE_02", "M_DOES_NOT_EXIST")
        val p1 = TextbookSeedLoader.validate(TextbookSeedLoader.parse(unknown), tree())
        assertTrue(p1.any { it.contains("M_DOES_NOT_EXIST") })
        // 2) 把偏移改坏：first_body_page_index 8 -> 9
        val offset = good.replace("\"first_body_page_index\": 8", "\"first_body_page_index\": 9")
        val p2 = TextbookSeedLoader.validate(TextbookSeedLoader.parse(offset), tree())
        assertTrue(p2.any { it.contains("偏移不一致") })
        // 3) 结构错误：缺少 chapters
        try {
            TextbookSeedLoader.parse(good.replace("\"chapters\"", "\"chapters_x\""))
            fail()
        } catch (e: SeedValidationException) {
            assertNotNull(e.problems.firstOrNull { it.contains("chapters") })
        }
    }
}
