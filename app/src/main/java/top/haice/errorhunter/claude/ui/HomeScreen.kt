package top.haice.errorhunter.claude.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.data.statusEnum
import top.haice.errorhunter.claude.domain.Labels

@Composable
fun HomeScreen(
    container: AppContainer,
    child: ChildEntity,
    onAdd: () -> Unit,
    onStudent: () -> Unit,
    onTextbooks: () -> Unit,
    onOpenDraft: (String) -> Unit,
    onOpenErrorBook: () -> Unit,
    onQuickCapture: ((Boolean) -> Unit)? = null,
    onPageIntake: (() -> Unit)? = null,
    onOpenRepeated: ((String) -> Unit)? = null,
) {
    val repo = container.repository
    val drafts by remember(repo, child.id) { repo.observeDrafts(child.id) }.collectAsState(initial = emptyList())
    val confirmedCount by remember(repo, child.id) { repo.observeConfirmedCount(child.id) }.collectAsState(initial = 0)
    val today=container.clock.today()
    val activity by remember(container,child.id,today){container.practice.observeRecentActivity(child.id,today)}.collectAsState(initial=null)

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("你好，${child.nickname}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("home_greeting"))

        Text("数学 · 五年级${if (child.term == 1) "上册" else "下册"} · 苏教版知识体系", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("home_subject"))

        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(onQuickCapture!=null) HomeTile("拍照录错题","home_camera",{onQuickCapture(true)},Modifier.weight(1f),true,"camera","单题识别与诊断")
            if(onPageIntake!=null) HomeTile("整页试卷","home_page_intake",onPageIntake,Modifier.weight(1f),true,"page","批量收集错题")
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            if(onQuickCapture!=null) HomeTile("相册","home_gallery",{onQuickCapture(false)},Modifier.weight(1f),false,"gallery")
            HomeTile("手工录入","home_add",onAdd,Modifier.weight(1f),false,"edit")
            HomeTile("教材","home_textbooks",onTextbooks,Modifier.weight(1f),false,"book")
            HomeTile("错题本","home_open_errorbook",onOpenErrorBook,Modifier.weight(1f),false,"list")
            HomeTile("复习","home_student",onStudent,Modifier.weight(1f),false,"check")
        }
        Text("学习概览",style=MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Surface(modifier=Modifier.weight(1f),shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceVariant){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text("$confirmedCount",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.primary)
                    Text("已入库 $confirmedCount 道",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("home_confirmed_count"))
                }
            }
            Surface(modifier=Modifier.weight(1f),shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceVariant){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text("${drafts.size}",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.primary)
                    Text("待核对草稿",style=MaterialTheme.typography.bodySmall)
                }
            }
        }

        SectionCard(title = "未完成的草稿（${drafts.size}）") {
            if (drafts.isEmpty()) {
                Text("没有未完成的草稿。", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("home_no_drafts"))
            } else {
                drafts.forEachIndexed { i, d ->
                    if (i > 0) HorizontalDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenDraft(d.id) }.padding(vertical = 6.dp).testTag("home_draft_row"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(d.stemText.ifBlank { "（还没有写题目）" }, maxLines = 2)
                        Text(
                            "${Labels.questionStatus(d.statusEnum())} · 点击继续编辑",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        activity?.let { a ->
            SectionCard(title="最近7天复习记录") {
                Text(if(a.attempts==0)"尚无复习记录" else "共 ${a.attempts} 次作答 · 纸面 ${a.paper} 次")
                if(a.variants>0) Text("额外变式：${a.variantCorrect}/${a.variants} 道答对（不计入原题晋级）")
                if(a.attempts>0) {
                    Text("独立对 ${a.independent} · 提示后对 ${a.assisted} · 错 ${a.wrong} · 不会 ${a.unknown}")
                    Text("复测阶段推进 ${a.advanced} 次")
                    if(a.repeatedQuestionFailures>0) {
                        Text("${a.repeatedQuestionFailures} 道原题在最近7天至少错／不会2次，建议查看作答记录。",color=MaterialTheme.colorScheme.error)
                        a.repeatedExamples.forEach { item ->
                            Column(Modifier.fillMaxWidth().then(if(onOpenRepeated!=null) Modifier.clickable{onOpenRepeated(item.questionId)} else Modifier)
                                .padding(vertical=6.dp).testTag("home_repeated_${item.number}")) {
                                Text("第 ${item.number} 题 · 错／不会 ${item.failureCount} 次",style=MaterialTheme.typography.bodyMedium)
                                Text(item.stem,maxLines=2,style=MaterialTheme.typography.bodySmall)
                                if(onOpenRepeated!=null)Text("查看错题详情及历史作答",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text("仅显示仍在错题本中的最多3道代表题；历史出错不代表当前仍不会。",style=MaterialTheme.typography.bodySmall)
                    }
                    Text("以上含人工登记结果，不等同于知识点掌握率。",style=MaterialTheme.typography.bodySmall)
                }
            }
        }

    }
}

@Composable
private fun HomeTile(label:String,tag:String,onClick:()->Unit,modifier:Modifier,primary:Boolean,kind:String,subtitle:String="") {
    val tileColor=if(kind=="page")Color(0xff087b82) else Color(0xff315ac8)
    if(primary){
        Surface(modifier=modifier.heightIn(min=100.dp).testTag(tag).clickable(role=Role.Button,onClick=onClick),
            shape=RoundedCornerShape(16.dp),color=tileColor,contentColor=Color.White) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                HomeGlyph(kind,Color.White,Modifier.size(30.dp))
                Text(label,style=MaterialTheme.typography.titleSmall)
                Text(subtitle,style=MaterialTheme.typography.labelSmall,color=Color.White.copy(alpha=.87f))
            }
        }
    } else {
        Column(modifier.heightIn(min=68.dp).testTag(tag).clickable(role=Role.Button,onClick=onClick).padding(vertical=5.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
            val color=when(kind){"gallery"->Color(0xff376ac3);"edit"->Color(0xffb46421);"book"->Color(0xff087b82);"check"->Color(0xff6949a4);else->Color(0xff315ac8)}
            Surface(shape=RoundedCornerShape(12.dp),color=color.copy(alpha=.12f)){
                Box(Modifier.size(40.dp),contentAlignment=Alignment.Center){
                    HomeGlyph(kind,color,Modifier.size(24.dp))
                }
            }
            Text(label,style=MaterialTheme.typography.labelSmall,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun HomeGlyph(kind:String,color:Color,modifier:Modifier){
    if(kind in setOf("edit","check","list")){
        Icon(when(kind){"edit"->Icons.Filled.Edit;"check"->Icons.Filled.Check;else->Icons.Filled.List},contentDescription=null,modifier=modifier,tint=color)
    }else Canvas(modifier){
        val stroke=Stroke(width=2.dp.toPx())
        fun at(x:Float,y:Float)=Offset(size.width*x,size.height*y)
        fun line(x:Float,y:Float,x2:Float,y2:Float)=drawLine(color,at(x,y),at(x2,y2),strokeWidth=2.dp.toPx())
        when(kind){
            "camera"->{
                drawRoundRect(color,at(.08f,.25f),Size(size.width*.84f,size.height*.62f),CornerRadius(3.dp.toPx()),style=stroke)
                drawCircle(color,size.width*.17f,at(.5f,.56f),style=stroke)
                line(.32f,.25f,.4f,.12f);line(.4f,.12f,.65f,.12f);line(.65f,.12f,.73f,.25f)
            }
            "gallery"->{
                drawRoundRect(color,at(.08f,.08f),Size(size.width*.84f,size.height*.84f),CornerRadius(2.dp.toPx()),style=stroke)
                drawCircle(color,size.width*.09f,at(.68f,.32f));line(.15f,.78f,.4f,.46f);line(.4f,.46f,.8f,.78f)
            }
            "book"->{
                drawRoundRect(color,at(.08f,.1f),Size(size.width*.84f,size.height*.8f),CornerRadius(2.dp.toPx()),style=stroke)
                line(.5f,.1f,.5f,.9f);line(.19f,.35f,.37f,.35f);line(.63f,.35f,.81f,.35f)
            }
            else->{
                drawRoundRect(color,at(.16f,.07f),Size(size.width*.68f,size.height*.86f),CornerRadius(2.dp.toPx()),style=stroke)
                line(.3f,.27f,.7f,.27f);line(.3f,.44f,.7f,.44f);line(.3f,.61f,.57f,.61f)
                line(.55f,.75f,.64f,.84f);line(.64f,.84f,.81f,.65f)
            }
        }
    }
}
