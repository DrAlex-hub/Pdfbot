package com.example.pdfmanager

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/** Búsqueda cruzada: una fuente solo aporta tags si su título identifica la misma obra. */
object MultiSourceTagClient {
    data class Result(val title:String, val tags:List<String>, val sources:List<String>, val score:Double)
    private data class Candidate(val source:String,val title:String,val alternates:List<String>,val tags:List<String>,val url:String)
    @Volatile var lastDiagnostic:String="Sin ejecutar"; private set

    fun findByPdfName(fileName:String):Result? {
        val query=clean(fileName); val wanted=tokens(query)
        if(wanted.isEmpty()){lastDiagnostic="Nombre sin términos";return null}
        if(!adultQueryAllowed(query)){lastDiagnostic="Búsqueda bloqueada: el nombre contiene indicadores de edad inferior a 18 o términos asociados a menores; no se consultó ninguna fuente.";return null}
        val found=mutableListOf<Candidate>(); val errors=mutableListOf<String>()
        try { val h=HitomiClient.findByPdfName(fileName); if(h!=null) found+=Candidate("Hitomi",h.title, emptyList(),h.tags,h.url) else errors+="Hitomi: ${HitomiClient.lastDiagnostic}" } catch(e:Exception){errors+="Hitomi: ${e.message}"}
        try { found+=nhentai(query) } catch(e:Exception){errors+="nHentai: ${e.message}"}
        try { found+=ehentai(query) } catch(e:Exception){errors+="E-Hentai: ${e.message}"}
        try { found+=mangadex(query) } catch(e:Exception){errors+="MangaDex: ${e.message}"}
        // HentaiEra solo se consulta para títulos sin indicios de edad menor de 18.
        if (adultQueryAllowed(query)) try { found+=hentaiera(query) } catch(e:Exception){errors+="HentaiEra: ${e.message}"} else errors+="HentaiEra: búsqueda omitida por indicador de edad"

        val ranked=found.filter { adultMetadataAllowed(it) }.mapNotNull { c ->
            val score=(listOf(c.title)+c.alternates).maxOfOrNull { title ->
                val t=tokens(title); if(t.isEmpty()) 0.0 else {
                    val common=wanted.intersect(t).size.toDouble()
                    val coverage=common/wanted.size
                    val jac=common/wanted.union(t).size
                    val wn=wanted.filter{it.all(Char::isDigit)}.toSet()
                    val tn=t.filter{it.all(Char::isDigit)}.toSet()
                    if(wn.isNotEmpty()&&tn.isNotEmpty()&&wn.intersect(tn).isEmpty()) 0.0 else coverage*0.72+(common/jac)*0.28
                }
            } ?: 0.0
            if(score>=0.72) c to score else null
        }.sortedByDescending{it.second}
        if(ranked.isEmpty()){lastDiagnostic="Sin coincidencia segura; consultadas Hitomi, nHentai, E-Hentai y MangaDex. "+errors.joinToString(" | ");return null}
        val best=ranked.first()
        val confirmed=ranked.filter{it.second>=maxOf(0.78,best.second-0.08)}
        val tags=linkedSetOf<String>(); confirmed.forEach{tags.addAll(it.first.tags)}
        val sources=confirmed.map{it.first.source}.distinct()
        lastDiagnostic="Coincidencia=${best.first.title}; puntuación=${"%.2f".format(Locale.ROOT,best.second)}; fuentes=${sources.joinToString()}; candidatos=${found.size}; errores=${errors.joinToString(" | ")}"
        return Result(best.first.title,tags.toList(),sources,best.second)
    }

    private fun nhentai(q:String):List<Candidate>{
        val root=json("https://nhentai.net/api/galleries/search?query="+enc(q))
        val arr=root.optJSONArray("result")?:root.optJSONArray("galleries")?:JSONArray()
        val out=mutableListOf<Candidate>()
        for(i in 0 until minOf(arr.length(),8)){
            val item=arr.optJSONObject(i)?:continue; val id=item.optLong("id"); if(id<=0)continue
            val detail=try{json("https://nhentai.net/api/gallery/$id")}catch(_:Exception){item}
            val titleObj=detail.optJSONObject("title")?:item.optJSONObject("title")?:JSONObject()
            val title=titleObj.optString("english").ifBlank{titleObj.optString("pretty")}.ifBlank{titleObj.optString("japanese")}
            val alt=listOf(titleObj.optString("japanese"),titleObj.optString("pretty")).filter{it.isNotBlank()}
            val tags=mutableListOf<String>(); val ta=detail.optJSONArray("tags")?:item.optJSONArray("tags")?:JSONArray()
            for(j in 0 until ta.length()){val t=ta.optJSONObject(j)?:continue;t.optString("name").takeIf{it.isNotBlank()}?.let{tags+=it}}
            if(title.isNotBlank())out+=Candidate("nHentai",title,alt,tags,"https://nhentai.net/g/$id/")
        }; return out
    }

    private fun ehentai(q:String):List<Candidate>{
        val html=get("https://e-hentai.org/?f_search="+enc(q))
        val refs=Regex("""(?:https?://(?:www\.)?e-hentai\.org)?/g/(\d+)/([a-zA-Z0-9]+)/""").findAll(html).map{it.groupValues[1] to it.groupValues[2]}.distinct().take(5).toList()
        if(refs.isEmpty())return emptyList()
        val ids=JSONArray();refs.forEach{ids.put(JSONArray().put(it.first.toLong()).put(it.second))}
        val req=JSONObject().put("method","gdata").put("gidlist",ids).put("namespace",1)
        val data=post("https://api.e-hentai.org/api.php",req).optJSONArray("gmetadata")?:JSONArray()
        val out=mutableListOf<Candidate>()
        for(i in 0 until data.length()){
            val g=data.optJSONObject(i)?:continue;val title=g.optString("title").ifBlank{g.optString("title_jpn")}
            val tags=mutableListOf<String>();val a=g.optJSONArray("tags")?:JSONArray()
            for(j in 0 until a.length()){val s=a.optString(j).substringAfter(':').replace('_',' ');if(s.isNotBlank())tags+=s}
            val id=g.optLong("gid");val token=g.optString("token")
            if(title.isNotBlank())out+=Candidate("E-Hentai",title,listOf(g.optString("title_jpn")),tags,"https://e-hentai.org/g/$id/$token/")
        };return out
    }


    /** HentaiEra: resultados HTML y metadatos de galería; sin evadir CAPTCHA/Cloudflare. */
    private fun hentaiera(q:String):List<Candidate>{
        val html=get("https://hentaiera.com/search/?key="+enc(q))
        val ids=Regex("""(?:https?://hentaiera\.com)?/gallery/(\d+)/?""")
            .findAll(html).map{it.groupValues[1]}.distinct().take(8).toList()
        val out=mutableListOf<Candidate>()
        for(id in ids){
            val page=try{get("https://hentaiera.com/gallery/$id")}catch(_:Exception){continue}
            val title=Regex("""(?is)<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""")
                .find(page)?.groupValues?.get(1)
                ?: Regex("""(?is)<title[^>]*>(.*?)</title>""").find(page)?.groupValues?.get(1)
                ?: continue
            val tags=Regex("""(?is)href=["'][^"']*/tag/([^/"'?]+)[^"']*["'][^>]*>(.*?)</a>""")
                .findAll(page).map{decodeHtml(it.groupValues[1]).replace('-',' ') }.filter{it.isNotBlank()}.distinct().toList()
            val cleanTitle=decodeHtml(title).replace(Regex("""\s*[-|–].*$"""),"").trim()
            if(cleanTitle.isNotBlank()) out+=Candidate("HentaiEra",cleanTitle,emptyList(),tags,"https://hentaiera.com/gallery/$id")
        }
        return out
    }

    // No buscar títulos que declaren una edad inferior a 18 ni etiquetas asociadas
    // a menores. Esto no relaja la validación de identidad del título.
    private fun adultQueryAllowed(q:String):Boolean {
        val n=normalize(q).replace(Regex("""[^a-z0-9]+""")," ").trim()
        if(Regex("""\b(?:[0-9]|1[0-7])\s*(?:sai|years? old|yo)\b""").containsMatchIn(n)) return false
        val blocked=listOf("loli","lolicon","shota","shotacon","underage","under age","minor","child","young girl","young boy","schoolgirl","schoolboy","school girl","school boy")
        return blocked.none{containsTerm(n,it)}
    }
    private fun adultMetadataAllowed(c:Candidate):Boolean {
        val all=normalize((listOf(c.title)+c.alternates+c.tags).joinToString(" "))
            .replace(Regex("""[^a-z0-9]+""")," ").trim()
        if(Regex("""\b(?:[0-9]|1[0-7])\s*(?:sai|years? old|yo)\b""").containsMatchIn(all)) return false
        val blocked=listOf("loli","lolicon","shota","shotacon","underage","minor","child","young girl","young boy","schoolgirl","schoolboy")
        return blocked.none{containsTerm(all,it)}
    }
    // Comparación por palabra completa para evitar coincidencias parciales.
    private fun containsTerm(normalizedText:String, term:String):Boolean =
        Regex("""(?:^| )${Regex.escape(term)}(?:$| )""").containsMatchIn(normalizedText)

    private fun decodeHtml(v:String):String = v.replace("&amp;","&").replace("&quot;","\"")
        .replace("&#039;","'").replace("&lt;","<").replace("&gt;",">").replace("&#8211;","–")

    private fun mangadex(q:String):List<Candidate>{
        val root=json("https://api.mangadex.org/manga?title="+enc(q)+"&limit=10&contentRating[]=safe&contentRating[]=suggestive&contentRating[]=erotica")
        val a=root.optJSONArray("data")?:JSONArray();val out=mutableListOf<Candidate>()
        for(i in 0 until minOf(a.length(),10)){
            val row=a.optJSONObject(i)?:continue;val at=row.optJSONObject("attributes")?:continue
            val tm=at.optJSONObject("title")?:JSONObject()
            val title=tm.optString("en").ifBlank{tm.optString("ja-ro")}.ifBlank{tm.keys().asSequence().map{tm.optString(it)}.firstOrNull().orEmpty()}
            val al=mutableListOf<String>();val aa=at.optJSONArray("altTitles")?:JSONArray()
            for(j in 0 until aa.length()){val m=aa.optJSONObject(j)?:continue;val it=m.keys();while(it.hasNext())m.optString(it.next()).takeIf{v->v.isNotBlank()}?.let{v->al+=v}}
            val tags=mutableListOf<String>();val ta=at.optJSONArray("tags")?:JSONArray()
            for(j in 0 until ta.length())ta.optJSONObject(j)?.optJSONObject("attributes")?.optJSONObject("name")?.optString("en")?.takeIf{it.isNotBlank()}?.let{tags+=it}
            if(title.isNotBlank())out+=Candidate("MangaDex",title,al,tags,"https://mangadex.org/title/"+row.optString("id"))
        };return out
    }

    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun json(u:String):JSONObject {
        val raw=get(u).trimStart()
        if(!raw.startsWith("{")) {
            val preview=raw.take(100).replace(Regex("""\s+""")," ")
            throw java.io.IOException("Respuesta no JSON del servidor: $preview")
        }
        return JSONObject(raw)
    }
    private fun get(u:String):String{
        val c=URL(u).openConnection() as HttpURLConnection
        try{c.connectTimeout=9000;c.readTimeout=14000;c.setRequestProperty("User-Agent","PDFBot/1.1 (Android)");c.setRequestProperty("Accept","application/json,text/html,*/*");c.setRequestProperty("Accept-Language","es,en;q=0.8");c.setRequestProperty("Referer",when { u.contains("mangadex") -> "https://mangadex.org/"; u.contains("hentaiera.com") -> "https://hentaiera.com/"; u.contains("nhentai.net") -> "https://nhentai.net/"; else -> "https://e-hentai.org/" })
            val code=c.responseCode;val stream=if(code in 200..299)c.inputStream else c.errorStream
            val body=stream?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}.orEmpty();if(code !in 200..299)throw java.io.IOException("HTTP $code");return body
        }finally{c.disconnect()}
    }
    private fun post(u:String,b:JSONObject):JSONObject{
        val c=URL(u).openConnection() as HttpURLConnection
        try{c.requestMethod="POST";c.doOutput=true;c.connectTimeout=9000;c.readTimeout=14000;c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("User-Agent","PDFBot/1.0");c.outputStream.use{it.write(b.toString().toByteArray())}
            val code=c.responseCode;val stream=if(code in 200..299)c.inputStream else c.errorStream;val raw=stream?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}.orEmpty();if(code !in 200..299)throw java.io.IOException("HTTP $code");return JSONObject(raw)
        }finally{c.disconnect()}
    }
    private fun clean(s:String)=s.substringBeforeLast('.',s).replace(Regex("""[._|]+""")," ").replace(Regex("""\[[^]]*]""")," ").replace(Regex("""\([^)]*\)""")," ").replace(Regex("""[^\p{L}\p{N} ]""")," ").replace(Regex("""\s+""")," ").trim()
    private fun tokens(s:String)=normalize(s).replace(Regex("""(?<=\p{L})(?=\p{N})|(?<=\p{N})(?=\p{L})""")," ").split(Regex("""[^\p{L}\p{N}]+""")).filter{it.length>=2}.toSet()
    private fun normalize(s:String)=Normalizer.normalize(s.lowercase(Locale.ROOT),Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""),"")
}
