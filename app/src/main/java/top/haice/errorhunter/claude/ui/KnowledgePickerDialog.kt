package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.domain.KnowledgeNode
import top.haice.errorhunter.claude.domain.KnowledgeTree

/**
 * 知识点选择。只有「叶子 + 已对照教材核对」的节点可选；未核对的叶子照实显示并禁用。
 * 大类节点点击展开/收起。
 */
@Composable
fun KnowledgePickerDialog(
    tree: KnowledgeTree,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var expanded by remember {
        mutableStateOf(selectedId?.let { id -> tree.path(id).map { it.id }.toSet() } ?: emptySet())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择知识点") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()).testTag("picker_list")) {
                Text(
                    "只能选择已对照教材核对的具体知识点；标注“未核对”的暂时不能选。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                fun rows(nodes: List<KnowledgeNode>, depth: Int): List<Pair<KnowledgeNode, Int>> =
                    nodes.flatMap { n ->
                        listOf(n to depth) + if (!n.isLeaf && n.id in expanded) rows(tree.children(n.id), depth + 1) else emptyList()
                    }
                rows(tree.roots(), 0).forEach { (n, depth) ->
                    val selectable = n.isLeaf && n.verified
                    val label = when {
                        !n.isLeaf -> (if (n.id in expanded) "▾ " else "▸ ") + n.name
                        n.verified -> (if (n.id == selectedId) "● " else "○ ") + n.name
                        else -> "○ ${n.name}（未核对教材）"
                    }
                    Text(
                        text = label,
                        color = if (n.isLeaf && !n.verified) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        style = if (n.isLeaf) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("node_${n.id}")
                            .then(
                                when {
                                    !n.isLeaf -> Modifier.clickable {
                                        expanded = if (n.id in expanded) expanded - n.id else expanded + n.id
                                    }
                                    selectable -> Modifier.clickable { onSelect(n.id) }
                                    else -> Modifier
                                },
                            )
                            .padding(start = (depth * 16).dp, top = 10.dp, bottom = 10.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("picker_close")) { Text("关闭") } },
    )
}
