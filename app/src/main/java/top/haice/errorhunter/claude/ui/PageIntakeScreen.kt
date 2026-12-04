package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.AppContainer
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop
import top.haice.errorhunter.claude.data.PreparedPageIntake
import java.util.UUID
import top.haice.errorhunter.claude.data.local.ChildEntity

/** Local intake only. The selected regions are derivative evidence, not clean student sheets.
 * No AI call and no confirmed question are created by this screen.
 */
@Composable
internal fun PageIntakeScreen(container:AppContainer,child:ChildEntity,onBack:()->Unit,onSaved:(Int,Int)->Unit) {
    val store=container.originals
    val scope=rememberCoroutineScope()
    var page by rememberSaveable(child.id){mutableStateOf<String?>(null)}
    var crops by rememberSaveable(child.id,stateSaver=listSaver<List<UploadCrop>,String>(
        save={list->list.map{c->listOf(c.left,c.top,c.right,c.bottom,c.rotation).joinToString(",")}},
        restore={list->list.map{v->val a=v.split(",");UploadCrop(a[0].toFloat(),a[1].toFloat(),a[2].toFloat(),a[3].toFloat(),a[4].toInt())}}
    )){mutableStateOf<List<UploadCrop>>(emptyList())}
    var rotation by rememberSaveable(child.id){mutableIntStateOf(0)}
    var suggestions by remember{mutableStateOf<List<UploadCrop>>(emptyList())}
    var suggestedEdit by remember{mutableStateOf<UploadCrop?>(null)}
    var editing by remember{mutableStateOf<Int?>(null)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var leave by remember{mutableStateOf(false)}
    var uploadPage by remember{mutableStateOf(false)}
    var result by remember(child.id){mutableStateOf<PreparedPageIntake?>(null)}
    var pageEnabled by remember{mutableStateOf(false)}
    var checkDone by remember{mutableStateOf(false)}
    LaunchedEffect(container,page) {
        pageEnabled=false;checkDone=false
        if(page!=null) {
            try { val settings=container.proxySettings.load();pageEnabled=settings!=null&&container.analysisClient.pageAvailable(settings) }
            catch(e:CancellationException){throw e}
            catch(_:Exception){pageEnabled=false}
            finally{checkDone=true}
        }
    }
    fun back() {
        if(!busy) { if(crops.isEmpty())onBack() else leave=true }
    }
    BackHandler{back()}
    val gallery=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null&&!busy) {
            busy=true
            scope.launch {
                try {
                    val imported=store.importFrom(uri)
                    page=imported;crops=emptyList();suggestions=emptyList();rotation=0;message=""
                }catch(e:CancellationException){throw e}
                catch(_:OutOfMemoryError){message="图片过大或内存不足，请换图"}
                catch(_:Exception){message="读取试卷失败，之前的选题未修改"}
                finally{busy=false}
            }
        }
    }
    val candidateBatch=result
    if(candidateBatch!=null) {
        BackHandler { if(!busy)leave=true }
        PageCandidateReview(candidateBatch,busy,message,onCancel={leave=true},onSave={selected->
            busy=true;message=""
            scope.launch {
                try {
                    val saved=container.repository.createPageCandidateDrafts(child.id,candidateBatch,selected)
                    result=null
                    onSaved(saved.questionIds.size,saved.duplicates)
                }catch(e:CancellationException){throw e}
                catch(_:OutOfMemoryError){message="内存不足，候选结果仍保留，请减少选题"}
                catch(_:Exception){message="草稿保存失败，候选结果保留；可重试保存，不会再次调用AI"}
                finally{busy=false}
            }
        })
        if(leave)AlertDialog(onDismissRequest={leave=false},title={Text("放弃未保存的AI候选？")},
            text={Text("本次识别可能已经计费，放弃后不会自动重试。")},
            confirmButton={TextButton(onClick={result=null;leave=false;message=""}){Text("放弃候选")}},
            dismissButton={TextButton(onClick={leave=false}){Text("继续核对")}})
        return
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(enabled=!busy,onClick={back()}){Text("返回")}
            Text("整页试卷录入",style=MaterialTheme.typography.titleLarge)
        }
        Text("选择整页试卷 → AI找错题，或手动框出单题。原图保留。",style=MaterialTheme.typography.bodyMedium)
        OutlinedButton(enabled=!busy&&crops.isEmpty(),onClick={try{gallery.launch("image/*")}catch(_:Exception){message="无法打开相册"}},modifier=Modifier.fillMaxWidth().testTag("page_gallery")){
            Text(if(page==null)"选择整页照片" else "更换照片")
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        val source=page
        if(source!=null) {
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("已选 ${crops.size}/12 道",modifier=Modifier.weight(1f))
                TextButton(enabled=!busy&&crops.isEmpty(),onClick={rotation=(rotation+90)%360;suggestions=emptyList()}){Text("旋转90°")}
            }
            if(crops.isEmpty()) Text("请先调整方向，再框选第一道题。")
            if(crops.isEmpty()) {
                Button(enabled=!busy&&pageEnabled,onClick={uploadPage=true},modifier=Modifier.fillMaxWidth().testTag("page_ai_open")){Text("整页AI找错题")}
                if(checkDone&&!pageEnabled)Text("线上代理暂不支持整页识别，请先手动框选。不要用单题分析替代整页识别。",style=MaterialTheme.typography.bodySmall)
                if(!checkDone)Text("正在检查整页AI能力…",style=MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled=!busy&&crops.size<12,onClick={
                busy=true;message=""
                scope.launch {
                    try {
                        suggestions=store.suggestRedRegions(source,rotation)
                        message=if(suggestions.isEmpty())"未找到可靠的红笔区域，请手动框选" else ""
                    }catch(e:CancellationException){throw e}
                    catch(_:OutOfMemoryError){message="辅助定位内存不足，请手动框选"}
                    catch(_:Exception){message="辅助定位失败，请手动框选"}
                    finally{busy=false}
                }
            },modifier=Modifier.testTag("page_suggest_red")){Text("辅助定位红笔标记（离线）")}
            Button(enabled=!busy&&crops.size<12,onClick={suggestedEdit=null;editing=-1},modifier=Modifier.fillMaxWidth().testTag("page_add_region")){
                Text(if(crops.isEmpty())"框选第一道错题" else "继续框选")
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if(suggestions.isNotEmpty()) {
                    item { Text("红笔候选（${suggestions.size}处）：包括对勾、订正和分数，不代表错题。请逐一检查。") }
                    itemsIndexed(suggestions,key={i,c->"hint:$i:$c"}){i,c->
                        SectionCard {
                            Text("候选区域 ${i+1}")
                            RegionThumbnail(store,source,c)
                            Row {
                                TextButton(enabled=!busy&&crops.size<12,onClick={suggestedEdit=c;editing=-1},
                                    modifier=Modifier.testTag("page_suggestion_$i")){Text("核对并调整")}
                                TextButton(enabled=!busy,onClick={suggestions=suggestions.filterIndexed{j,_->j!=i}}){Text("忽略")}
                            }
                        }
                    }
                }
                itemsIndexed(crops,key={i,c->"$i:$c"}) { i,c ->
                    SectionCard {
                        Text("区域 ${i+1}")
                        RegionThumbnail(store,source,c)
                        Row {
                            TextButton(enabled=!busy,onClick={suggestedEdit=null;editing=i}){Text("调整")}
                            TextButton(enabled=!busy,onClick={crops=crops.filterIndexed{j,_->j!=i}}){Text("移除")}
                        }
                    }
                }
            }
            Button(enabled=!busy&&crops.isNotEmpty(),onClick={
                busy=true;message=""
                val selected=crops.toList()
                scope.launch {
                    try {
                        val r=container.repository.createRegionDrafts(child.id,source,selected)
                        crops=emptyList()
                        onSaved(r.questionIds.size,r.duplicates)
                    }catch(e:CancellationException){throw e}
                    catch(_:OutOfMemoryError){message="图片过大，未完成保存；请减少选题或重试"}
                    catch(_:Exception){message="批量保存失败；请重试，已保存的相同区域不会重复创建"}
                    finally{busy=false}
                }
            },modifier=Modifier.fillMaxWidth().testTag("page_save_drafts")){Text("保存 ${crops.size} 份待核对草稿")}
        } else Spacer(Modifier.weight(1f))
        if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.error)
    }
    val index=editing
    val source=page
    if(uploadPage&&source!=null) UploadReviewDialog(store,listOf(source),onDismiss={uploadPage=false},
        recentCheck={container.recentAnalysis.wasRecentlySent(it)},pageMode=true,initialRotation=rotation,familyAuthorized=pageEnabled,
        onSend={_,copies,repeatApproved->
            uploadPage=false;busy=true;message=""
            scope.launch {
                try {
                    val settings=container.proxySettings.load()?:error("AI代理未配置")
                    val response=container.analysisClient.analyzePage(settings,UUID.randomUUID().toString(),container.knowledgeTree,copies.single(),repeatApproved)
                    result=PreparedPageIntake.prepare(response)
                }catch(e:CancellationException){throw e}
                catch(_:OutOfMemoryError){message="内存不足，整页请求可能已计费；可手动框选，不自动重试"}
                catch(e:Exception){message=e.message?:"整页分析未完成，可能已计费；可手动框选，不自动重试"}
                finally{busy=false}
            }
        })
    if(index!=null&&source!=null) {
        RectangleCropDialog(store,source,if(index<0)suggestedEdit?:UploadCrop(rotation=rotation) else crops[index],
            onDismiss={editing=null;suggestedEdit=null},onApply={c->
                val others=crops.filterIndexed{i,_->i!=index}
                if(c.left+c.top+c.right+c.bottom<.03f){
                    if(pageEnabled&&crops.isEmpty()) {
                        rotation=c.rotation
                        uploadPage=true
                        message=""
                    } else message=if(crops.isNotEmpty())"已有单题框选，请先保存或移除后再识别整页" else "整页已选中，但线上代理尚未开放整页AI。请手动框选单题，不能将整页作为一条错题入库。"
                }
                else if(c in others)message="已选过相同区域"
                else {
                    crops=if(index<0)crops+c else crops.mapIndexed{i,old->if(i==index)c else old}
                    suggestedEdit?.let{used->suggestions=suggestions.filterNot{it==used}}
                    message=""
                }
                editing=null;suggestedEdit=null
            },previous=crops.filterIndexed{i,_->i!=index})
    }
    if(leave)AlertDialog(onDismissRequest={leave=false},title={Text("放弃未保存的框选？")},
        text={Text("相册原图不会修改；已保存草稿不会删除。")},
        confirmButton={TextButton(onClick={leave=false;onBack()}){Text("放弃框选")}},
        dismissButton={TextButton(onClick={leave=false}){Text("继续选题")}})
}

@Composable
private fun RegionThumbnail(store:EvidenceStore,page:String,crop:UploadCrop) {
    var bitmap by remember(page,crop){mutableStateOf<Bitmap?>(null)}
    var failed by remember(page,crop){mutableStateOf(false)}
    LaunchedEffect(store,page,crop) {
        try {
            val bytes=store.uploadCopy(page,crop)
            bitmap=withContext(Dispatchers.IO){
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                var sample=1
                while(maxOf(bounds.outWidth,bounds.outHeight)/sample>480)sample*=2
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})
                    ?:error("无法生成缩略图")
            }
        }catch(e:CancellationException){throw e}
        catch(_:OutOfMemoryError){failed=true}
        catch(_:Exception){failed=true}
    }
    val b=bitmap
    if(b!=null)Image(b.asImageBitmap(),"选题区域预览",Modifier.fillMaxWidth().heightIn(min=48.dp,max=140.dp),contentScale=ContentScale.Fit)
    else Text(if(failed)"缩略图不可用，可重新框选" else "正在生成缩略图…")
}
