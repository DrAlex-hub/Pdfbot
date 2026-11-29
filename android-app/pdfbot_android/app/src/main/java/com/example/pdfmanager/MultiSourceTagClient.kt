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
    @Volatile private var nhentaiBlockedUntil:Long=0L

    fun findByPdfName(fileName:String):Result? {
        val query=clean(fileName); val rawWanted=tokens(query)
        val queryChapters=chapterNumbers(query)
        val wanted=rawWanted-queryChapters
        if(wanted.isEmpty()){lastDiagnostic="Nombre sin términos";return null}
        if(!adultQueryAllowed(query)){lastDiagnostic="Búsqueda bloqueada: el nombre contiene indicadores de edad inferior a 18 o términos asociados a menores; no se consultó ninguna fuente.";return null}
        val found=java.util.Collections.synchronizedList(mutableListOf<Candidate>())
        val errors=java.util.Collections.synchronizedList(mutableListOf<String>())
        val timings=java.util.Collections.synchronizedMap(mutableMapOf<String,Long>())
        val counts=java.util.Collections.synchronizedMap(mutableMapOf<String,Int>())
        val pool=java.util.concurrent.Executors.newFixedThreadPool(5)
        val jobs=listOf(
            "Hitomi" to java.util.concurrent.Callable {
                val t=System.nanoTime()
                try { val match=HitomiClient.findByPdfName(fileName); if(match!=null){found.add(Candidate("Hitomi",match.title, emptyList(),match.tags,match.url));counts["Hitomi"]=1}else{counts["Hitomi"]=0;errors.add("Hitomi: ${HitomiClient.lastDiagnostic}")} }
                catch(e:Exception){errors.add("Hitomi: ${e.message}")}
                timings["Hitomi"]=(System.nanoTime()-t)/1_000_000
            },
            "nHentai" to java.util.concurrent.Callable {
                val t=System.nanoTime()
                if(System.currentTimeMillis()<nhentaiBlockedUntil){counts["nHentai"]=0;errors.add("nHentai: omitido temporalmente tras HTTP 403 (pausa de 6 h)")}
                else try { val rows=nhentai(query);found.addAll(rows);counts["nHentai"]=rows.size }
                catch(e:Exception){counts["nHentai"]=0;errors.add("nHentai: "+e.message);if((e.message?: "").contains("HTTP 403"))nhentaiBlockedUntil=System.currentTimeMillis()+6L*60L*60L*1000L}
                timings["nHentai"]=(System.nanoTime()-t)/1_000_000
            },
            "E-Hentai" to java.util.concurrent.Callable {
                val t=System.nanoTime()
                try { val rows=ehentai(query);found.addAll(rows);counts["E-Hentai"]=rows.size } catch(e:Exception){counts["E-Hentai"]=0;errors.add("E-Hentai: ${e.message}")}
                timings["E-Hentai"]=(System.nanoTime()-t)/1_000_000
            },
            "MangaDex" to java.util.concurrent.Callable {
                val t=System.nanoTime()
                try { val rows=mangadex(query);found.addAll(rows);counts["MangaDex"]=rows.size } catch(e:Exception){counts["MangaDex"]=0;errors.add("MangaDex: ${e.message}")}
                timings["MangaDex"]=(System.nanoTime()-t)/1_000_000
            },
            "HentaiEra" to java.util.concurrent.Callable {
                val t=System.nanoTime()
                if (adultQueryAllowed(query)) try { val rows=hentaiera(query);found.addAll(rows);counts["HentaiEra"]=rows.size } catch(e:Exception){counts["HentaiEra"]=0;errors.add("HentaiEra: ${e.message}")}
                else {counts["HentaiEra"]=0;errors.add("HentaiEra: omitido por indicador de edad")}
                timings["HentaiEra"]=(System.nanoTime()-t)/1_000_000
            }
        )
        try {
            val futures=jobs.map { pool.submit(it.second) }
            futures.forEachIndexed { index, future ->
                try { future.get(70,java.util.concurrent.TimeUnit.SECONDS) }
                catch(e:Exception){ errors.add("${jobs[index].first}: tiempo agotado o fallo (${e.javaClass.simpleName})"); future.cancel(true) }
            }
        } finally { pool.shutdownNow() }

        var rejectedChapter=0
        val ranked=found.filter { adultMetadataAllowed(it) }.mapNotNull { c ->
            // Las etiquetas de serie no son títulos alternativos: usarlas como
            // evidencia hacía que nombres genéricos como "Choice" validaran obras distintas.
            val titleEvidence=(listOf(c.title)+c.alternates).mapNotNull { title ->
                val candidateChapters=chapterNumbers(title)
                // La numeración debe concordar en ambos sentidos: un PDF sin
                // capítulo no debe heredar el capítulo 2 de una serie, y un PDF
                // numerado no debe aceptar una ficha genérica sin número.
                if ((queryChapters.isNotEmpty() && queryChapters.intersect(candidateChapters).isEmpty()) ||
                    (queryChapters.isEmpty() && candidateChapters.isNotEmpty())) {
                    rejectedChapter++
                    null
                } else {
                    val t=tokens(title)-candidateChapters
                    if(t.isEmpty()) null else {
                        val common=wanted.intersect(t).size
                        val coverage=common.toDouble()/wanted.size.toDouble()
                        val union=wanted.union(t).size
                        val wn=wanted.filter{it.all(Char::isDigit)}.toSet()
                        val tn=t.filter{it.all(Char::isDigit)}.toSet()
                        if(wn.isNotEmpty()&&tn.isNotEmpty()&&wn.intersect(tn).isEmpty()) null
                        else Triple(coverage*0.72+(common.toDouble()/union)*0.28,common,coverage)
                    }
                }
            }
            val evidence=titleEvidence.maxByOrNull{it.first}
            val score=evidence?.first ?: 0.0
            val hasAuthor=c.tags.any{it.startsWith("artist::")}
            // Autor con dos o más palabras del nombre y cobertura razonable:
            // se conserva como etiqueta válida aunque el título no alcance el
            // umbral para importar etiquetas temáticas de esa galería.
            // La etiqueta de autor no basta para validar una obra: exigir
            // una cobertura mayor evita falsos positivos por palabras comunes.
            val authorEvidence=hasAuthor && evidence!=null &&
                evidence.second>=2 && evidence.third>=0.55
            if(score>=0.62 || authorEvidence) c to score else null
        }.sortedByDescending{it.second}
        if(ranked.isEmpty()){lastDiagnostic="Sin coincidencia; fuentes: Hitomi, nHentai, E-Hentai, MangaDex y HentaiEra; rechazados_por_capitulo=$rejectedChapter; resultados=${counts.entries.joinToString { "${it.key}:${it.value}" }}; tiempos_ms=${timings.entries.joinToString { "${it.key}:${it.value}" }}; errores="+errors.joinToString(" | ");return null}
        val best=ranked.first()
        val partialAuthorOnly = best.second < 0.62
        val confirmed=if(partialAuthorOnly) listOf(best) else ranked.filter { row ->
            row.second>=maxOf(0.68,best.second-0.12) &&
                (row.first===best.first || candidateIdentitySimilarity(best.first,row.first)>=0.72 || sameSeries(best.first,row.first))
        }
        val tags=linkedSetOf<String>()
        if(partialAuthorOnly) tags.addAll(best.first.tags.filter { it.startsWith("artist::") })
        else confirmed.forEach{tags.addAll(it.first.tags)}
        val sources=confirmed.map{it.first.source}.distinct()
        lastDiagnostic="${if(partialAuthorOnly) "Autor identificado; título con coincidencia parcial (solo se conservan etiquetas de autor)" else "Coincidencia de título"}=${best.first.title}; puntuación=${"%.2f".format(Locale.ROOT,best.second)}; fuentes=${sources.joinToString()}; candidatos=${found.size}; rechazados_por_capitulo=$rejectedChapter; tiempos_ms=${timings.entries.joinToString { "${it.key}:${it.value}" }}; errores=${errors.joinToString(" | ")}"
        return Result(best.first.title,tags.toList(),sources,best.second)
    }

    private fun candidateIdentitySimilarity(a:Candidate,b:Candidate):Double {
        val left=(listOf(a.title)+a.alternates).map{tokens(it)}.filter{it.isNotEmpty()}
        val right=(listOf(b.title)+b.alternates).map{tokens(it)}.filter{it.isNotEmpty()}
        return left.flatMap{x->right.map{y->
            val union=x.union(y).size
            if(union==0)0.0 else x.intersect(y).size.toDouble()/union
        }}.maxOrNull()?:0.0
    }
    private fun sameSeries(a:Candidate,b:Candidate):Boolean {
        val left=a.tags.filter{it.startsWith("series::")}.map{normalize(it.removePrefix("series::"))}.toSet()
        val right=b.tags.filter{it.startsWith("series::")}.map{normalize(it.removePrefix("series::"))}.toSet()
        return left.intersect(right).isNotEmpty()
    }

    private fun nhentai(q:String):List<Candidate>{
        val root=json("https://nhentai.net/api/galleries/search?query="+enc(q))
        val arr=root.optJSONArray("result")?:root.optJSONArray("galleries")?:JSONArray()
        val out=mutableListOf<Candidate>()
        for(i in 0 until minOf(arr.length(),5)){
            val item=arr.optJSONObject(i)?:continue; val id=item.optLong("id"); if(id<=0)continue
            val detail=if(item.optJSONArray("tags")==null || item.optJSONObject("title")==null) try{json("https://nhentai.net/api/gallery/$id")}catch(_:Exception){item} else item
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
            .findAll(html).map{it.groupValues[1]}.distinct().take(3).toList()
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
        val blocked=listOf("loli","lolicon","shota","shotacon","underage","under age","minor","child","preteen","pre teen","toddler","infant","kindergarten","elementary school","middle school","junior high","young girl","young boy","little girl","little boy","young teen","schoolgirl","schoolboy","school girl","school boy","ageplay")
        return blocked.none{containsTerm(n,it)}
    }
    private fun adultMetadataAllowed(c:Candidate):Boolean {
        val all=normalize((listOf(c.title)+c.alternates+c.tags).joinToString(" "))
            .replace(Regex("""[^a-z0-9]+""")," ").trim()
        if(Regex("""\b(?:[0-9]|1[0-7])\s*(?:sai|years? old|yo)\b""").containsMatchIn(all)) return false
        val blocked=listOf("loli","lolicon","shota","shotacon","underage","minor","child","preteen","pre teen","toddler","infant","kindergarten","elementary school","middle school","junior high","young girl","young boy","little girl","little boy","young teen","schoolgirl","schoolboy","ageplay")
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
        try{c.connectTimeout=6000;c.readTimeout=9000;c.setRequestProperty("User-Agent","PDFBot/1.1 (Android)");c.setRequestProperty("Accept","application/json,text/html,*/*");c.setRequestProperty("Accept-Language","es,en;q=0.8");c.setRequestProperty("Referer",when { u.contains("mangadex") -> "https://mangadex.org/"; u.contains("hentaiera.com") -> "https://hentaiera.com/"; u.contains("nhentai.net") -> "https://nhentai.net/"; else -> "https://e-hentai.org/" })
            val code=c.responseCode;val stream=if(code in 200..299)c.inputStream else c.errorStream
            val body=stream?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}.orEmpty();if(code !in 200..299)throw java.io.IOException("HTTP $code");return body
        }finally{c.disconnect()}
    }
    private fun post(u:String,b:JSONObject):JSONObject{
        val c=URL(u).openConnection() as HttpURLConnection
        try{c.requestMethod="POST";c.doOutput=true;c.connectTimeout=6000;c.readTimeout=9000;c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("User-Agent","PDFBot/1.0");c.outputStream.use{it.write(b.toString().toByteArray())}
            val code=c.responseCode;val stream=if(code in 200..299)c.inputStream else c.errorStream;val raw=stream?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}.orEmpty();if(code !in 200..299)throw java.io.IOException("HTTP $code");return JSONObject(raw)
        }finally{c.disconnect()}
    }
    private fun clean(s:String)=s.substringBeforeLast('.',s).replace(Regex("""[._|]+""")," ").replace(Regex("""\[[^]]*]""")," ").replace(Regex("""\([^)]*\)""")," ").replace(Regex("""[^\p{L}\p{N} ]""")," ").replace(Regex("""\s+""")," ").trim()
    private fun tokens(s:String)=normalize(s).replace(Regex("""(?<=\p{L})(?=\p{N})|(?<=\p{N})(?=\p{L})""")," ").split(Regex("""[^\p{L}\p{N}]+""")).filter{it.length>=2}.toSet()
    // Extrae identificadores de capítulo/volumen aunque después haya sufijos
    // como "(decensored)", "After" o el nombre de una edición.
    private fun chapterNumbers(s:String):Set<String> {
        val explicit=Regex("""(?i)\b(?:ch(?:apter)?|vol(?:ume)?|part|sono)\s*\.?\s*#?(\d+)\b|#\s*(\d+)\b""")
            .findAll(s).mapNotNull { it.groupValues.drop(1).firstOrNull { v -> v.isNotBlank() } }.toMutableSet()
        // Muchos catálogos omiten "Ch." y dejan el número al final:
        // "Nyotaika Pandemic 3" o "Tsuzuru-chan After 2".
        Regex("""(?:^|[\s._-])(\d{1,3})\s*$""").find(s)?.groupValues?.get(1)?.let { explicit.add(it) }
        return explicit
    }
    private fun normalize(s:String)=Normalizer.normalize(s.lowercase(Locale.ROOT),Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""),"")
}
