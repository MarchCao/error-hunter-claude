package top.haice.errorhunter.claude.data

import org.json.JSONArray
import org.json.JSONObject

data class CatalogSuggestion(val name:String,val printedPage:Int?,val confidence:Double?,val nodes:List<String>,val sections:List<CatalogSuggestion>)
data class CatalogResult(val chapters:List<CatalogSuggestion>,val unknown:List<String>){
    companion object{
        fun parse(raw:String,rid:String,model:String,allowed:Set<String>):CatalogResult{
            val o=JSONObject(raw)
            require(o.get("schema_version")==1 && o.get("request_id")==rid && o.get("source")=="real" &&
                o.get("provider")=="dashscope" && o.get("prompt_version")=="catalog-v1")
            val actual=o.get("model") as String
            require(actual==model||(actual.startsWith("$model-")&&actual.removePrefix("$model-").matches(Regex("[0-9-]+"))))
            val usage=o.getJSONObject("usage")
            for(k in listOf("input_tokens","output_tokens")) require(usage.get(k).let{it is Int && it>=0})
            require((usage.get("estimated_cost_cny") as Number).toDouble().let{it.isFinite()&&it>=0})
            val html=Regex("(?i)<\\s*/?\\s*[a-z][^>]*>|javascript:")
            fun str(v:Any,max:Int):String=(v as String).also{require(it.length<=max&&!html.containsMatchIn(it))}
            var count=0
            fun parseEntries(a:JSONArray,depth:Int):List<CatalogSuggestion>{
                require(a.length()==0||depth<=3)
                return (0 until a.length()).map{i->
                    require(++count<=60)
                    val x=a.getJSONObject(i)
                    val name=str(x.get("name"),100);require(name.isNotBlank())
                    val page=x.get("printed_page").let{if(it==JSONObject.NULL)null else (it as Int).also{v->require(v in 1..2000)}}
                    val conf=x.get("confidence").let{if(it==JSONObject.NULL)null else (it as Number).toDouble().also{v->require(v.isFinite()&&v in 0.0..1.0)}}
                    val ids=x.getJSONArray("knowledge_node_ids");require(ids.length()<=10)
                    val nodes=(0 until ids.length()).map{str(ids.get(it),100)}
                    require(nodes.distinct().size==nodes.size&&nodes.all{it in allowed})
                    CatalogSuggestion(name,page,conf,nodes,parseEntries(x.getJSONArray("sections"),depth+1))
                }
            }
            val c=o.getJSONObject("catalog")
            val entries=parseEntries(c.getJSONArray("chapters"),1)
            val u=c.getJSONArray("unrecognized_items");require(u.length()<=60)
            return CatalogResult(entries,(0 until u.length()).map{str(u.get(it),200)})
        }
    }
}
