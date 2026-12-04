package top.haice.errorhunter.claude.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop

/** Local crop editor. A new rectangle must be explicitly applied and reviewed again.
 * Coordinates use the fitted full image, not the already-cropped JPEG preview.
 */
@Composable
internal fun RectangleCropDialog(store:EvidenceStore,path:String,initial:UploadCrop,
    onDismiss:()->Unit,onApply:(UploadCrop)->Unit,previous:List<UploadCrop> = emptyList()) {
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        RectangleCropContent(store,path,initial,onDismiss,onApply,previous)
    }
}

/** Can also live inside the existing upload dialog, avoiding window recreation. */
@Composable
internal fun RectangleCropContent(store:EvidenceStore,path:String,initial:UploadCrop,
    onDismiss:()->Unit,onApply:(UploadCrop)->Unit,previous:List<UploadCrop> = emptyList()) {
    var bitmap by remember(path,initial.rotation){mutableStateOf<Bitmap?>(null)}
    var failed by remember(path,initial.rotation){mutableStateOf(false)}
    var start by remember(path,initial){mutableStateOf(Offset(initial.left,initial.top))}
    var end by remember(path,initial){mutableStateOf(Offset(1f-initial.right,1f-initial.bottom))}
    var dragging by remember{mutableStateOf(false)}
    LaunchedEffect(store,path,initial.rotation) {
        try {
            val raw=store.preview(path)?:error("原图不可用")
            bitmap=if(initial.rotation==0)raw else withContext(Dispatchers.Default) {
                var rotated:Bitmap?=null
                try {
                    val result=Bitmap.createBitmap(raw,0,0,raw.width,raw.height,
                        Matrix().apply{setRotate(initial.rotation.toFloat())},true)
                    rotated=result
                    result
                } finally {if(rotated!==raw)raw.recycle()}
            }
        } catch(e:CancellationException){throw e}
        catch(_:OutOfMemoryError){failed=true;android.util.Log.w("RectangleCrop","preview memory exhausted")}
        catch(e:Exception){failed=true;android.util.Log.w("RectangleCrop","preview failed: "+e.javaClass.simpleName)}
    }
    val selected=UploadCrop.fromRectangle(start.x,start.y,end.x,end.y,initial.rotation)
    Surface(Modifier.fillMaxSize().safeDrawingPadding().testTag("rectangle_crop_dialog")) {
            Column(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("框选一道错题",style=MaterialTheme.typography.titleLarge)
                Text("在整张原图上拖出矩形，尽量包括题干与孩子作答。原图不会改变。")
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                    val b=bitmap
                    if(b==null) {
                        if(failed)Text("无法读取图片，请取消后重新选择。",modifier=Modifier.testTag("rectangle_crop_failed"))
                        else Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text("正在读取完整原图…",modifier=Modifier.testTag("rectangle_crop_loading"))
                        }
                    } else {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val w=constraints.maxWidth.toFloat()
                            val h=constraints.maxHeight.toFloat()
                            val fit=minOf(w/b.width,h/b.height)
                            val iw=b.width*fit
                            val ih=b.height*fit
                            val ox=(w-iw)/2
                            val oy=(h-ih)/2
                            if(iw>0&&ih>0) {
                                fun normalized(p:Offset)=Offset(((p.x-ox)/iw).coerceIn(0f,1f),((p.y-oy)/ih).coerceIn(0f,1f))
                                Image(b.asImageBitmap(),contentDescription="完整原图",modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                Canvas(Modifier.fillMaxSize().testTag("rectangle_crop_canvas").semantics { contentDescription="拖动框选区域" }.pointerInput(b,w,h) {
                                    awaitEachGesture {
                                        val down=awaitFirstDown(requireUnconsumed=false)
                                        // Use the actual down point, not the touch-slop crossing point.
                                        // A cancellation keeps the last valid rectangle for explicit apply.
                                        val oldStart=start
                                        val oldEnd=end
                                        start=normalized(down.position)
                                        end=start
                                        dragging=true
                                        down.consume()
                                        try {
                                            while(true) {
                                                val event=awaitPointerEvent()
                                                val change=event.changes.firstOrNull{it.id==down.id}?:break
                                                end=normalized(change.position)
                                                change.consume()
                                                if(!change.pressed)break
                                            }
                                        } finally {
                                            dragging=false
                                            if(UploadCrop.fromRectangle(start.x,start.y,end.x,end.y,initial.rotation)==null) {
                                                start=oldStart;end=oldEnd
                                            }
                                        }
                                    }
                                }) {
                                    val left=ox+minOf(start.x,end.x)*iw
                                    val top=oy+minOf(start.y,end.y)*ih
                                    val right=ox+maxOf(start.x,end.x)*iw
                                    val bottom=oy+maxOf(start.y,end.y)*ih
                                    val shade=Color.Black.copy(alpha=.45f)
                                    drawRect(shade,Offset(ox,oy),Size(iw,(top-oy).coerceAtLeast(0f)))
                                    drawRect(shade,Offset(ox,bottom),Size(iw,(oy+ih-bottom).coerceAtLeast(0f)))
                                    drawRect(shade,Offset(ox,top),Size((left-ox).coerceAtLeast(0f),(bottom-top).coerceAtLeast(0f)))
                                    drawRect(shade,Offset(right,top),Size((ox+iw-right).coerceAtLeast(0f),(bottom-top).coerceAtLeast(0f)))
                                    previous.filter{it.rotation==initial.rotation}.forEach { p ->
                                        drawRect(Color(0xff18a558),Offset(ox+p.left*iw,oy+p.top*ih),
                                            Size((1-p.left-p.right)*iw,(1-p.top-p.bottom)*ih),style=Stroke(2.dp.toPx()))
                                    }
                                    drawRect(Color(0xff2e7dff),Offset(left,top),Size((right-left).coerceAtLeast(0f),(bottom-top).coerceAtLeast(0f)),style=Stroke(3.dp.toPx()))
                                }
                            }
                        }
                    }
                }
                // Reserve the same space throughout a drag. Otherwise the image bounds
                // change when the rectangle is temporarily too small and restart pointerInput.
                Box(Modifier.fillMaxWidth().height(28.dp),contentAlignment=Alignment.CenterStart) {
                    Text(if(dragging)"拖动中，松手后可确认或重新框选" else if(selected==null)"区域太小，请重新拖框" else "已选区域，确认后才生效",
                        style=MaterialTheme.typography.bodySmall,maxLines=1,
                        color=if(selected==null&&!dragging)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton(onClick=onDismiss){Text("取消")}
                    TextButton(enabled=!dragging,onClick={start=Offset.Zero;end=Offset(1f,1f)}){Text("选整页")}
                    Button(enabled=bitmap!=null&&!dragging&&selected!=null,onClick={selected?.let(onApply)},
                        modifier=Modifier.testTag("rectangle_crop_apply")){Text("应用框选")}
                }
            }
    }
}
