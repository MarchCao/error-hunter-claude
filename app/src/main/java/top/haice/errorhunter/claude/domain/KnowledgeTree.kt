package top.haice.errorhunter.claude.domain

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** 标准知识树节点。ID 跨教材稳定，与章节/教材版次无关（设计书 §5、§9）。 */
data class KnowledgeNode(
    val id: String,
    val parentId: String?,
    val name: String,
    val orderNo: Int,
    /** 0=不分册, 1=上册, 2=下册；仅用于辅助展示，教材 mapping 决定实际册位置。 */
    val term: Int,
    val isLeaf: Boolean,
    /** false=未对照教材核对（推断名称或下册框架），UI 必须如实显示。 */
    val verified: Boolean,
    val origin: String,
)

class TreeValidationException(val problems: List<String>) :
    Exception("知识树资产无效：" + problems.joinToString("；"))

class KnowledgeTree(
    val version: String,
    val subject: String,
    val grade: Int,
    val curriculumId: String,
    val nodes: List<KnowledgeNode>,
) {
    private val byId: Map<String, KnowledgeNode> = nodes.associateBy { it.id }
    private val childrenOf: Map<String?, List<KnowledgeNode>> =
        nodes.groupBy { it.parentId }.mapValues { (_, v) -> v.sortedBy { it.orderNo } }

    fun node(id: String): KnowledgeNode? = byId[id]
    fun contains(id: String): Boolean = byId.containsKey(id)
    fun roots(): List<KnowledgeNode> = childrenOf[null].orEmpty()
    fun children(id: String): List<KnowledgeNode> = childrenOf[id].orEmpty()
    fun leaves(): List<KnowledgeNode> = nodes.filter { it.isLeaf }

    /** 根 -> 自身 的路径。 */
    fun path(id: String): List<KnowledgeNode> {
        val out = ArrayList<KnowledgeNode>()
        var cur = byId[id]
        var guard = 0
        while (cur != null && guard++ < 64) {
            out.add(0, cur)
            cur = cur.parentId?.let { byId[it] }
        }
        return out
    }

    /** 深度优先的展示顺序（用于按知识树节点顺序分组打印，设计书 §8）。 */
    fun leafOrder(): Map<String, Int> {
        val order = LinkedHashMap<String, Int>()
        fun walk(n: KnowledgeNode) {
            if (n.isLeaf) order[n.id] = order.size else children(n.id).forEach { walk(it) }
        }
        roots().forEach { walk(it) }
        return order
    }

    fun descendantLeafIds(id: String): List<String> {
        val n = byId[id] ?: return emptyList()
        if (n.isLeaf) return listOf(n.id)
        return children(id).flatMap { descendantLeafIds(it.id) }
    }
}

object KnowledgeTreeLoader {

    /** 解析并校验；任何问题都抛 TreeValidationException（坏资产拒绝加载，原数据保留）。 */
    fun parse(jsonText: String): KnowledgeTree {
        val root = try {
            Json.parseToJsonElement(jsonText)
        } catch (e: SerializationException) {
            throw TreeValidationException(listOf("不是合法 JSON"))
        } catch (e: IllegalArgumentException) {
            throw TreeValidationException(listOf("不是合法 JSON"))
        }
        val problems = ArrayList<String>()
        val obj = root as? JsonObject ?: throw TreeValidationException(listOf("根必须是对象"))

        val version = obj.str("version", problems)
        val subject = obj.str("subject", problems)
        val grade = obj.int("grade", problems)
        val curriculum = obj.str("curriculum_id", problems)
        val arr = obj["nodes"] as? JsonArray
        if (arr == null) problems.add("nodes 必须是数组")

        val nodes = ArrayList<KnowledgeNode>()
        arr?.forEachIndexed { i, el ->
            val o = el as? JsonObject
            if (o == null) {
                problems.add("nodes[$i] 必须是对象"); return@forEachIndexed
            }
            val local = ArrayList<String>()
            val id = o.str("id", local)
            val parent: String? = when (val p = o["parent_id"]) {
                null, JsonNull -> null
                is JsonPrimitive -> if (p.isString) p.content else { local.add("parent_id 类型错误"); null }
                else -> { local.add("parent_id 类型错误"); null }
            }
            val name = o.str("name", local)
            val orderNo = o.int("order_no", local)
            val term = o.int("term", local)
            val isLeaf = o.bool("is_leaf", local)
            val verified = (o["verified"] as? JsonPrimitive)?.booleanOrNull ?: false
            val origin = (o["origin"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "unknown"
            if (name != null && name.isBlank()) local.add("name 不能为空")
            if (term != null && term !in 0..2) local.add("term 必须是 0/1/2")
            if (local.isNotEmpty()) {
                problems.add("nodes[$i](${id ?: "?"}): " + local.joinToString(","))
            } else {
                nodes.add(KnowledgeNode(id!!, parent, name!!, orderNo!!, term!!, isLeaf!!, verified, origin))
            }
        }
        if (version != null && version.isBlank()) problems.add("version 不能为空")

        // 结构校验：唯一、父存在、无环、叶标记一致
        val seen = HashSet<String>()
        for (n in nodes) if (!seen.add(n.id)) problems.add("重复节点 ID：${n.id}")
        val ids = nodes.map { it.id }.toSet()
        for (n in nodes) {
            if (n.parentId != null && n.parentId !in ids) problems.add("${n.id} 的父节点 ${n.parentId} 不存在")
            if (n.parentId == n.id) problems.add("${n.id} 的父节点是自己")
        }
        val parentOf = nodes.associate { it.id to it.parentId }
        for (n in nodes) {
            var cur: String? = n.id
            var steps = 0
            while (cur != null && steps <= nodes.size) {
                cur = parentOf[cur]; steps++
            }
            if (steps > nodes.size) { problems.add("节点 ${n.id} 处于环中"); break }
        }
        val hasChild = nodes.mapNotNull { it.parentId }.toSet()
        for (n in nodes) {
            if (n.isLeaf && n.id in hasChild) problems.add("${n.id} 标为叶节点但有子节点")
            if (!n.isLeaf && n.id !in hasChild) problems.add("${n.id} 标为非叶节点但没有子节点")
        }
        if (nodes.isEmpty() && problems.isEmpty()) problems.add("nodes 不能为空")

        if (problems.isNotEmpty()) throw TreeValidationException(problems.distinct())
        return KnowledgeTree(version!!, subject!!, grade!!, curriculum!!, nodes)
    }
}

internal fun JsonObject.str(key: String, problems: MutableList<String>): String? {
    val p = this[key] as? JsonPrimitive
    if (p == null || p is JsonNull || !p.isString) {
        problems.add("$key 必须是字符串"); return null
    }
    return p.content
}

internal fun JsonObject.int(key: String, problems: MutableList<String>): Int? {
    val p = this[key] as? JsonPrimitive
    val v = if (p == null || p is JsonNull || p.isString) null else p.intOrNull
    if (v == null) problems.add("$key 必须是整数")
    return v
}

internal fun JsonObject.bool(key: String, problems: MutableList<String>): Boolean? {
    val p = this[key] as? JsonPrimitive
    val v = if (p == null || p is JsonNull || p.isString) null else p.booleanOrNull
    if (v == null) problems.add("$key 必须是布尔值")
    return v
}

internal fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject
