package top.haice.errorhunter.claude.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import top.haice.errorhunter.claude.domain.AnalysisContext
import top.haice.errorhunter.claude.domain.AnalysisValidation
import top.haice.errorhunter.claude.domain.AnalysisValidator
import top.haice.errorhunter.claude.domain.AnalysisEnvelope
import top.haice.errorhunter.claude.domain.KnowledgeTree
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AnalysisClient(private val recentGuard: RecentAnalysisGuard? = null) {
    private class NetworkTrace(val operation:String,val billable:Boolean) {
        @Volatile var stage="准备连接"
        @Volatile var requestStarted=false
        fun failure(e:Exception):String {
            val reason=when(e){
                is java.net.UnknownHostException->"DNS解析失败"
                is javax.net.ssl.SSLException->"TLS证书或握手失败"
                is java.net.SocketTimeoutException->"超时"
                is java.io.InterruptedIOException->"通信中断或超时"
                is java.net.ConnectException->"连接失败"
                else->"通信失败"
            }
            val cost=if(billable&&requestStarted)"可能已计费，不自动重试" else "未提交AI分析请求"
            return "$operation · $stage · $reason；$cost"
        }
    }
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(95, TimeUnit.SECONDS).callTimeout(100, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .eventListenerFactory { call ->
            val trace=call.request().tag(NetworkTrace::class.java)
            object:okhttp3.EventListener(){
                override fun dnsStart(call:Call,domainName:String){trace?.stage="DNS解析"}
                override fun connectStart(call:Call,inetSocketAddress:java.net.InetSocketAddress,proxy:java.net.Proxy){trace?.stage="TCP连接"}
                override fun secureConnectStart(call:Call){trace?.stage="TLS握手"}
                override fun connectionAcquired(call:Call,connection:okhttp3.Connection){trace?.stage="连接已建立"}
                override fun requestHeadersStart(call:Call){trace?.requestStarted=true;trace?.stage="发送请求"}
                override fun requestBodyStart(call:Call){trace?.stage="上传请求内容"}
                override fun responseHeadersStart(call:Call){trace?.stage="等待服务器响应"}
                override fun responseHeadersEnd(call:Call,response:Response){trace?.stage="读取服务器响应"}
            }
        }.build()

    data class Result(val envelope: AnalysisEnvelope, val responseJson: String,
        val elapsedMs: Long, val providerMs: Long?)
    private data class Reply(val code: Int, val body: String)

    private suspend fun request(req: Request): Reply = suspendCancellableCoroutine { cont ->
        val operation=when(req.url.encodedPath){
            "/health"->"健康检查"
            "/v1/device/status"->"设备授权检查"
            "/v1/analyze-page"->"整页分析"
            "/v1/analyze-textbook-catalog"->"教材目录分析"
            else->"单题分析"
        }
        val trace=NetworkTrace(operation,req.method=="POST"&&req.url.encodedPath!="/v1/device/status")
        val call = http.newCall(req.newBuilder().tag(NetworkTrace::class.java,trace).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(IOException(trace.failure(e)))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        val source = it.body?.source() ?: error("代理返回空响应")
                        val buffer = okio.Buffer()
                        while (true) {
                            val n = source.read(buffer, 8192)
                            if (n < 0) break
                            require(buffer.size <= 512L * 1024) { "代理响应过大" }
                        }
                        Reply(it.code, buffer.readUtf8())
                    }
                    if (cont.isActive) cont.resume(reply)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(IOException(trace.failure(e)))
                }
            }
        })
    }

    /** Stable server error codes only; never expose arbitrary provider output or credentials. */
    private fun rejectionDetails(reply:Reply,images:List<ByteArray>,operation:String):String {
        val err=runCatching{JSONObject(reply.body).optJSONObject("error")}.getOrNull()
        val code=err?.optString("code")?.takeIf{it.matches(Regex("[a-z_]{1,64}"))}
        val hint=when(code){
            "invalid_image_dimensions"->"图片尺寸或格式不符合要求"
            "invalid_image","invalid_base64","image_metadata_present","invalid_image_role_or_mime"->"图片编码或格式校验失败"
            "too_many_candidates","invalid_candidate"->"知识点请求参数不符合代理契约"
            "invalid_request_id","bad_request_scope","missing_field","bad_type","invalid_request"->"请求参数校验失败"
            "page_operation","page_single_image"->"整页请求参数错误"
            else->"代理拒绝请求，原因尚未确认"
        }
        val sizes=images.joinToString(" / "){bytes->
            val b=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,b)
            "${b.outWidth}×${b.outHeight}px, ${bytes.size}B"
        }
        return "$operation · HTTP 400 · ${code?:"unknown"} · $hint；上传副本 $sizes；不自动重试"
    }

    /** Diagnostic only: no images, no inference, no budget consumption. */
    suspend fun checkConnection(settings:ProxySettings):String {
        val base=ProxyAddress.normalize(settings.baseUrl,top.haice.errorhunter.claude.BuildConfig.DEBUG)
        val healthReply=try { request(Request.Builder().url("$base/health").build()) }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){return (e.message?:"健康检查通信失败")+"（未发送图片、未调用AI）"}
        if(healthReply.code!=200)return "代理健康检查失败（HTTP ${healthReply.code}），未调用AI"
        val h=runCatching{JSONObject(healthReply.body)}.getOrNull()?:return "代理健康响应格式错误，未调用AI"
        if(h.optString("status")!="ready"||h.opt("mock_mode")!=false||h.opt("key_configured")!=true||
            h.opt("real_analysis_enabled")!=true||h.opt("pricing_confirmed")!=true)
            return "代理可连接，但真实AI或计价配置未就绪"
        val page=if(h.opt("page_analysis_enabled")==true)"整页AI已开放" else "整页AI暂未开放"
        // The status route does not register a new device or call the vendor.
        val auth=try {
            val r=request(Request.Builder().url("$base/v1/device/status")
                .header("Authorization","Bearer "+settings.token)
                .post("{}".toRequestBody("application/json".toMediaType())).build())
            when(r.code){
                200->{
                    val body=runCatching{JSONObject(r.body)}.getOrNull()
                    if(body==null||body.optString("device_id")!=FamilyActivationClient.fingerprint(settings.token))
                        "设备身份响应不匹配，无法确认授权"
                    else when(body.optString("status")){
                        "active"->"设备授权正常"
                        "pending"->"设备等待管理员批准"
                        "missing"->"设备未登记或申请已过期，请联系管理员重新授权"
                        "revoked"->"设备授权已撤销"
                        else->"设备未确认授权"
                    }
                }
                401->"设备令牌未通过鉴权（HTTP 401）"
                403->"设备状态请求被安全规则拒绝（HTTP 403）"
                400->"设备状态不可确认（可能使用手工代理令牌）"
                404->"线上代理未提供设备状态接口"
                else->"设备状态检查失败（HTTP ${r.code}）"
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){e.message?:"设备状态通信失败"}
        return "代理可连接 · $auth · $page（未调用AI）"
    }

    suspend fun catalog(settings: ProxySettings, requestId: String, tree: KnowledgeTree,
        book: top.haice.errorhunter.claude.data.local.TextbookEntity, pages: Map<Int,ByteArray>): CatalogResult {
        require(book.seedRevision==0 && pages.size in 1..2 && pages.keys.all{it in 0 until book.pageCount}
            && pages.values.all{it.size in 1..5*1024*1024})
        val base=ProxyAddress.normalize(settings.baseUrl,top.haice.errorhunter.claude.BuildConfig.DEBUG)
        val h=request(Request.Builder().url("$base/health").build())
        require(h.code==200){"代理未就绪"}
        val health=JSONObject(h.body)
        require(health.optString("status")=="ready" && health.opt("mock_mode")==false &&
            health.opt("key_configured")==true && health.opt("real_analysis_enabled")==true &&
            health.opt("pricing_confirmed")==true){"真实AI未配置"}
        val model=health.getString("model")
        val nodes=tree.leaves()
        val body=withContext(Dispatchers.Default){
            val candidates=JSONArray()
            nodes.forEach{candidates.put(JSONObject().put("id",it.id).put("name",it.name).put("aliases",JSONArray()))}
            val images=JSONArray()
            pages.toSortedMap().forEach{(i,bytes)->images.put(JSONObject().put("pdf_page_index",i).put("image",
                JSONObject().put("mime","image/jpeg").put("base64",Base64.encodeToString(bytes,Base64.NO_WRAP))))}
            JSONObject().put("request_id",requestId).put("schema_version",1).put("knowledge_tree_version",tree.version)
                .put("textbook",JSONObject().put("subject_id","math").put("grade",5).put("semester",book.term)
                    .put("publisher",book.publisher).put("edition",book.edition.takeIf{it.isNotBlank()}?:JSONObject.NULL))
                .put("pages",images).put("knowledge_candidates",candidates).toString()
        }
        val reply=request(Request.Builder().url("$base/v1/analyze-textbook-catalog")
            .header("Authorization","Bearer "+settings.token).post(body.toRequestBody("application/json".toMediaType())).build())
        require(reply.code==200){"目录分析失败（HTTP ${reply.code}）；可能已产生费用，不自动重试，可手工维护"}
        return CatalogResult.parse(reply.body,requestId,model,nodes.map{it.id}.toSet())
    }

    suspend fun analyze(settings: ProxySettings, requestId: String, tree: KnowledgeTree,
        images: List<ByteArray>, repeatApproved: Boolean = false): Result {
        require(images.size in 1..2 && images.all { it.size in 1..3 * 1024 * 1024 } &&
            images.sumOf { it.size.toLong() } <= 5L * 1024 * 1024) { "上传图片超过代理大小限制，未发送" }
        val started = android.os.SystemClock.elapsedRealtime()
        val base = ProxyAddress.normalize(settings.baseUrl, top.haice.errorhunter.claude.BuildConfig.DEBUG)
        // No vendor URL or vendor key in client. Expected model is obtained from the configured proxy.
        val healthReply = request(Request.Builder().url("$base/health").build())
        require(healthReply.code == 200) { "AI代理健康检查失败（HTTP ${healthReply.code}），未发送图片" }
        val health = JSONObject(healthReply.body)
        require(health.optString("status") == "ready" && health.opt("mock_mode") == false &&
            health.opt("key_configured") == true && health.opt("real_analysis_enabled") == true &&
            health.opt("pricing_confirmed") == true) { "真实AI未配置、未启用或计价未核实" }
        val expectedModel = health.getString("model")
        require(expectedModel.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "代理模型配置无效" }
        val nodes = tree.leaves()
        val allowed = nodes.map { it.id }.toSet()
        val body = withContext(Dispatchers.Default) {
            val candidates = JSONArray()
            nodes.forEach { candidates.put(JSONObject().put("id", it.id).put("name", it.name)) }
            val encoded = JSONArray()
            images.forEachIndexed { i, bytes ->
                encoded.put(JSONObject().put("role", if (i == 0) "original" else "work")
                    .put("mime", "image/jpeg").put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP)))
            }
            JSONObject().put("request_id", requestId).put("schema_version", 1).put("subject", "math")
                .put("grade", 5).put("knowledge_tree_version", tree.version).put("images", encoded)
                .put("candidate_nodes", candidates).put("parent_note", "").toString()
        }
        recentGuard?.claim(images, repeatApproved)
        val reply = request(Request.Builder().url("$base/v1/analyze")
            .header("Authorization", "Bearer " + settings.token)
            .post(body.toRequestBody("application/json".toMediaType())).build())
        if (reply.code != 200) error(when (reply.code) {
            400 -> rejectionDetails(reply, images, "单题分析")
            401 -> "代理认证失败或设备未获授权，请在我的页面测试AI连接"
            403 -> "AI请求被访问控制拒绝（HTTP 403），请检查代理安全规则"
            404 -> "线上代理未提供此分析接口（HTTP 404）"
            409 -> "请求重复或状态未知；不会自动再次扣费"
            429 -> "预算不足或调用过于频繁"
            413 -> "图片过大，请重新裁剪"
            422 -> {
                val details = runCatching { JSONObject(reply.body) }.getOrNull()
                val err = details?.optJSONObject("error")
                val rule = err?.optString("validation_rule")?.takeIf { it.matches(Regex("[a-z_]{1,64}")) }
                val cost = details?.optJSONObject("usage")?.opt("estimated_cost_cny")
                val estimate = (cost as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 && it <= 1000 }
                val prefix = if (err?.optString("code") == "incomplete_response") "AI输出未完整结束，未采用结果"
                    else "AI结果结构无效，未采用结果"
                prefix + (rule?.let { "（$it）" } ?: "") +
                    (estimate?.let { "；估算费用 ¥" + String.format(java.util.Locale.ROOT, "%.4f", it) } ?: "") +
                    "；草稿已保留，请勿反复发送同一张图"
            }
            502 -> {
                val err=runCatching{JSONObject(reply.body).optJSONObject("error")}.getOrNull()
                val stage=err?.optString("stage")?.takeIf{it in setOf("fetch_failed","provider_http","response_read_failed","response_json_failed","upstream_wait","usage_parse","completion_parse")}
                val status=err?.opt("provider_http_status") as? Number
                "千问上游调用或响应处理失败（HTTP 502）"+(stage?.let{" · $it"}?:"")+
                    (status?.toInt()?.takeIf{it in 100..599}?.let{" · 上游HTTP $it"}?:"")+"；可能已计费，不自动重试"
            }
            503 -> "代理尚未配置或预算存储不可用"
            504 -> "分析超时，可能已产生费用"
            else -> "AI调用失败（HTTP ${reply.code}），可继续手工录入"
        })
        val valid = AnalysisValidator.validate(reply.body, AnalysisContext(requestId, allowed, allowMock = false))
        val envelope = (valid as? AnalysisValidation.Valid)?.envelope ?: error("AI结果未通过客户端契约校验")
        require(envelope.model == expectedModel || (envelope.model.startsWith("$expectedModel-") &&
            envelope.model.removePrefix("$expectedModel-").matches(Regex("[0-9-]+")))) { "返回的模型与代理配置不符" }
        val ms = runCatching { JSONObject(reply.body).optJSONObject("timing_ms")?.opt("provider") }.getOrNull()
        val providerMs = (ms as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..300000.0 && it % 1.0 == 0.0 }?.toLong()
        return Result(envelope, reply.body, android.os.SystemClock.elapsedRealtime() - started, providerMs)
    }
    /** Non-billable capability check; no credentials, image or request body sent. */
    internal suspend fun pageAvailable(settings:ProxySettings):Boolean {
        val base=ProxyAddress.normalize(settings.baseUrl,top.haice.errorhunter.claude.BuildConfig.DEBUG)
        val h=request(Request.Builder().url("$base/health").build())
        if(h.code!=200)return false
        val o=JSONObject(h.body)
        return o.optString("status")=="ready"&&o.opt("mock_mode")==false&&o.opt("key_configured")==true&&
            o.opt("real_analysis_enabled")==true&&o.opt("pricing_confirmed")==true&&o.opt("page_analysis_enabled")==true
    }

    /** Experimental transport. Caller must provide the exact reviewed JPEG, after
     * explicit parental consent. Not wired to a UI action until review is complete.
     */
    internal suspend fun analyzePage(settings:ProxySettings,requestId:String,tree:KnowledgeTree,
        approvedJpeg:ByteArray,repeatApproved:Boolean=false):top.haice.errorhunter.claude.domain.PageAnalysisSnapshot {
        val exact=approvedJpeg.copyOf()
        require(exact.size in 1..3*1024*1024){"整页图片过大，未发送"}
        val guard=checkNotNull(recentGuard){"重复计费保护未初始化，未发送"}
        val base=ProxyAddress.normalize(settings.baseUrl,top.haice.errorhunter.claude.BuildConfig.DEBUG)
        val healthReply=request(Request.Builder().url("$base/health").build())
        require(healthReply.code==200){"代理健康检查失败（HTTP ${healthReply.code}），未发送图片"}
        val health=JSONObject(healthReply.body)
        require(health.optString("status")=="ready"&&health.opt("mock_mode")==false&&
            health.opt("key_configured")==true&&health.opt("real_analysis_enabled")==true&&
            health.opt("pricing_confirmed")==true&&health.opt("page_analysis_enabled")==true){"整页AI未启用，未发送"}
        val model=health.getString("model")
        require(model.matches(Regex("[A-Za-z0-9._-]{1,100}"))){"代理模型配置无效"}
        val nodes=tree.leaves()
        val body=withContext(Dispatchers.Default){
            val candidates=JSONArray()
            nodes.forEach{candidates.put(JSONObject().put("id",it.id).put("name",it.name))}
            val image=JSONObject().put("role","original").put("mime","image/jpeg")
                .put("base64",Base64.encodeToString(exact,Base64.NO_WRAP))
            JSONObject().put("request_id",requestId).put("schema_version",1).put("subject","math")
                .put("grade",5).put("knowledge_tree_version",tree.version).put("images",JSONArray().put(image))
                .put("candidate_nodes",candidates).put("parent_note","").put("operation","page_analysis").toString()
        }
        guard.claim(listOf(exact),repeatApproved)
        val reply=request(Request.Builder().url("$base/v1/analyze-page").header("Authorization","Bearer "+settings.token)
            .post(body.toRequestBody("application/json".toMediaType())).build())
        if(reply.code==400)error(rejectionDetails(reply,listOf(exact),"整页分析"))
        if(reply.code!=200)error("整页AI分析失败（HTTP ${reply.code}）；可能已产生费用，不会自动重试")
        return top.haice.errorhunter.claude.domain.PageAnalysisValidator.parse(reply.body,
            AnalysisContext(requestId,nodes.map{it.id}.toSet(),false),model,exact)
    }

}
