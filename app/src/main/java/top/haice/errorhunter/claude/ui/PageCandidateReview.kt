package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.data.PreparedPageIntake

/** Review every selected candidate's actual stored JPEG before draft creation.
 * No selection by default; selection is not final confirmation. */
@Composable
internal fun PageCandidateReview(prepared:PreparedPageIntake,busy:Boolean,message:String,
    onCancel:()->Unit,onSave:(Set<Int>)->Unit) {
    var selected by remember(prepared){mutableStateOf<Set<Int>>(emptySet())}
    var inspect by remember(prepared){mutableStateOf<Int?>(null)}
    var reviewed by remember(prepared){mutableStateOf<Set<Int>>(emptySet())}
    val page=prepared.snapshot
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("整页AI候选核对",style=MaterialTheme.typography.titleLarge)
        Text("候选 ${page.items.size} 道 · 拒绝 ${page.rejected.size} 道 · 估算费用 ¥"+String.format(java.util.Locale.ROOT,"%.4f",page.usage.estimatedCostCny))
        Text("识别可能遗漏或误判。逐题查看原作答，可在题图内直接选中；最后统一保存待核对草稿，不直接入库。")
        if(page.morePossible||page.items.isEmpty())Text("可能还有未识别的错题，请返回手动补录。",color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            items(prepared.candidates,key={it.index}){item->
                val a=item.analysis
                SectionCard {
                    Text("候选 ${item.index+1}",style=MaterialTheme.typography.titleMedium)
                    Text(a.stemText)
                    Text("孩子作答：${a.originalAnswer?:"未识别"} · 参考答案：${a.correctAnswer?:"待核对"}")
                    Text("知识点：${a.primaryNodeId?:"待选择"}")
                    if(a.lowConfidence||a.needsCleanImage)Text("需重点核对"+if(a.needsCleanImage)"；需另备干净题图" else "",color=MaterialTheme.colorScheme.error)
                    if(a.warnings.isNotEmpty())Text(a.warnings.joinToString("\n"),color=MaterialTheme.colorScheme.error)
                    OutlinedButton(enabled=!busy,onClick={inspect=item.index},modifier=Modifier.fillMaxWidth().testTag("page_candidate_inspect_${item.index}")){Text(if(item.index in reviewed)"重新查看题图" else "查看并核对实际题图")}
                    Row {
                        Checkbox(checked=item.index in selected,enabled=!busy&&item.index in reviewed,
                            onCheckedChange={checked->selected=if(checked)selected+item.index else selected-item.index},
                            modifier=Modifier.testTag("page_candidate_select_${item.index}"))
                        Text("保存该候选为草稿",modifier=Modifier.padding(top=12.dp))
                    }
                }
            }
        }
        if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.error)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(enabled=!busy&&selected.isNotEmpty()&&selected.all{it in reviewed},onClick={onSave(selected.toSet())},
            modifier=Modifier.fillMaxWidth().testTag("page_candidate_save")){Text("保存 ${selected.size} 份待核对草稿")}
        TextButton(enabled=!busy,onClick=onCancel){Text("放弃候选／返回手动录入")}
    }
    inspect?.let{index->
        var bitmap by remember(prepared,index){mutableStateOf<Bitmap?>(null)}
        var failed by remember(prepared,index){mutableStateOf(false)}
        LaunchedEffect(prepared,index){
            try {
                bitmap=withContext(Dispatchers.IO){
                    val bytes=prepared.previewCopy(index)
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size)?:error("无法读取题图")
                }
            }catch(e:CancellationException){throw e}
            catch(_:OutOfMemoryError){failed=true}
            catch(_:Exception){failed=true}
        }
        Dialog(onDismissRequest={inspect=null},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize().safeDrawingPadding()){
                Column(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("核对候选 ${index+1} 的实际题图",style=MaterialTheme.typography.titleLarge)
                    val b=bitmap
                    Box(Modifier.weight(1f).fillMaxWidth()){
                        if(b!=null) Image(b.asImageBitmap(),"候选实际题图",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else if(failed)Text("题图读取失败，不能选择此候选") else CircularProgressIndicator()
                    }
                    Text("请检查是否为完整单题、含原始作答且未串题。无法确认时不要选择。")
                    Button(enabled=!busy&&b!=null&&!failed,onClick={
                        reviewed=reviewed+index
                        selected=selected+index
                        inspect=null
                    },modifier=Modifier.fillMaxWidth().testTag("page_candidate_review_select")){Text("核对并选中为草稿")}
                    OutlinedButton(enabled=!busy&&b!=null&&!failed,onClick={reviewed=reviewed+index;inspect=null},
                        modifier=Modifier.fillMaxWidth().testTag("page_candidate_reviewed")){Text("仅核对题图")}
                    TextButton(onClick={inspect=null}){Text("返回")}
                }
            }
        }
    }
}
