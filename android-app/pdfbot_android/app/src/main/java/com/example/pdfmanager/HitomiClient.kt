package com.example.pdfmanager

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Busca títulos con el mismo índice B-tree que usa el buscador de Hitomi.
 * El índice se consulta con HTTP Range; luego se descargan los metadatos .js.
 */
object HitomiClient {
    private const val HOST = "https://ltn.gold-usergeneratedcontent.net"
    private const val BRANCHING = 16
    private val forbidden = setOf(
        "loli", "lolicon", "shota", "shotacon", "underage", "child",
        "child_abuse", "young", "schoolboy", "schoolgirl"
    )

    data class Match(val title: String, val tags: List<String>, val url: String)
    private data class Pointer(val offset: Long, val length: Int)
    private data class Node(
        val keys: List<ByteArray>,
        val data: List<Pointer>,
        val children: List<Long>
    )

    @Volatile var lastDiagnostic: String = "Sin ejecutar"
        private set

    fun findByPdfName(fileName: String): Match? {
        val cleanedQuery = cleanTitle(fileName)
        val rawWanted = tokens(cleanedQuery)
        val queryChapter = trailingChapterNumber(cleanedQuery)
        val wanted = if (queryChapter != null) rawWanted - queryChapter else rawWanted
        if (wanted.isEmpty()) { lastDiagnostic = "Nombre sin términos detectables"; return null }
        val version = requestText("$HOST/galleriesindex/version")?.trim()?.takeIf { it.isNotEmpty() }
            ?: run { lastDiagnostic = "No se pudo descargar la versión del índice Hitomi (red/servidor)"; return null }

        val idSets = wanted.take(8).map { term ->
            val pointer = findPointer(version, shaPrefix(term)) ?: return@map emptySet<Long>()
            readGalleryIds(version, pointer)
        }.filter { it.isNotEmpty() }
        val idCounts = idSets.map { it.size }
        if (idSets.isEmpty()) { lastDiagnostic = "Índice sin resultados para ${wanted.joinToString()} (listas=$idCounts)"; return null }

        // Cada término del nombre aporta candidatos independientes. Exigir la
        // intersección de TODOS los términos descarta galerías válidas cuando el
        // nombre del PDF contiene números, capítulos, traducciones o texto extra.
        // En su lugar, priorizamos IDs que aparecen en más listas de términos.
        val candidateHits = HashMap<Long, Int>()
        for (ids in idSets) for (id in ids) {
            candidateHits[id] = (candidateHits[id] ?: 0) + 1
        }
        val candidates = candidateHits.entries
            // Ampliar el grupo evita perder galerías cuyos términos aparecen en
            // listas grandes; la puntuación posterior y el filtro numérico
            // mantienen la protección frente a títulos parecidos.
            .sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenByDescending { it.key })
            .take(100)
            .map { it.key }
        if (candidates.isEmpty()) { lastDiagnostic = "Índice encontró 0 galerías para ${wanted.joinToString()} (listas=$idCounts)"; return null }

        var fetched = 0; var spanish = 0; var titleFound = 0; var scoreRejected = 0; var numberRejected = 0
        val nearMatches = mutableListOf<String>()
        var best: Match? = null
        var bestScore = 0.0
        var bestAuthorOnly: Match? = null
        var bestAuthorScore = 0.0
        val galleryExecutor = java.util.concurrent.Executors.newFixedThreadPool(12)
        val galleryFutures = candidates.map { id ->
            id to galleryExecutor.submit<JSONObject?> { fetchGallery(id.toString()) }
        }
        try {
        for ((id, future) in galleryFutures) {
            val info = try { future.get(7, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) { null } ?: continue
            fetched++
            // Publicar únicamente galerías cuyo idioma declarado sea español.
            val language = info.optString("language").lowercase(Locale.ROOT)
            val localLanguage = info.optString("language_localname").lowercase(Locale.ROOT)
            if (!language.startsWith("spanish") && !language.contains("español") &&
                !localLanguage.contains("español") && !localLanguage.contains("spanish")) continue
            spanish++
            // Hitomi puede guardar el título romanizado/inglés y el título
            // japonés en campos separados. Evaluar ambos evita perder una obra
            // cuando el PDF usa el título alternativo.
            val titleVariants = listOf(
                info.optString("title"),
                info.optString("japanese_title")
            ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (titleVariants.isEmpty()) continue
            titleFound++
            val tags = extractTags(info)
            val seriesTokens = tags.filter { it.startsWith("series::") }.flatMap { tokens(it.removePrefix("series::")) }.toSet()
            if (tags.any { tag ->
                val normalized = normalize(tag)
                containsForbidden(normalized)
            }) continue
            // Los números forman parte de la identidad del título (10-sai no
            // debe confundirse con 15-sai). Aplicar la validación a cada título
            // alternativo de la galería, no solo al campo principal.
            val wantedNumbers = wanted.filter { it.all(Char::isDigit) }.toSet()
            var galleryBestTitle: String? = null
            var galleryBestScore = 0.0
            for (title in titleVariants) {
                val rawTitleTokens = tokens(title)
                val titleChapter = trailingChapterNumber(title)
                if (queryChapter != null && titleChapter != null && queryChapter != titleChapter) {
                    numberRejected++
                    continue
                }
                val titleTokens = if (titleChapter != null) rawTitleTokens - titleChapter else rawTitleTokens
                val titleNumbers = titleTokens.filter { it.all(Char::isDigit) }.toSet()
                val identityNumbers = if (queryChapter != null) wantedNumbers - queryChapter else wantedNumbers
                if (identityNumbers.isNotEmpty() && titleNumbers.isNotEmpty() &&
                    identityNumbers.intersect(titleNumbers).isEmpty()) { numberRejected++; continue }

                val identityTokens = titleTokens + seriesTokens
                val matchedTokens = wanted.intersect(identityTokens).size
                val coverage = matchedTokens.toDouble() / wanted.size.toDouble()
                val jaccard = similarity(wanted, identityTokens)
                val score = coverage * 0.70 + jaccard * 0.30

                // Coincidencia parcial: recuperar SOLO el autor si hay evidencia
                // de al menos dos términos compartidos; nunca copiar tags de otra obra.
                if (matchedTokens >= 2 && coverage >= 0.45 && score > bestAuthorScore) {
                    val authors = tags.filter { it.startsWith("artist::") }
                    if (authors.isNotEmpty()) {
                        bestAuthorScore = score
                        bestAuthorOnly = Match(title, authors, "https://hitomi.la/reader/$id.html")
                    }
                }
                // Umbral moderado para tolerar capítulos, subtítulos y variantes.
                if (coverage < 0.65 || jaccard < 0.15) {
                    scoreRejected++
                    if (nearMatches.size < 8 && matchedTokens > 0) nearMatches += "${title.take(90)} (cobertura=${"%.2f".format(Locale.ROOT, coverage)}, similitud=${"%.2f".format(Locale.ROOT, jaccard)})"
                    continue
                }
                if (score > galleryBestScore) {
                    galleryBestScore = score
                    galleryBestTitle = title
                }
            }
            if (galleryBestTitle != null && galleryBestScore > bestScore) {
                bestScore = galleryBestScore
                best = Match(galleryBestTitle, tags, "https://hitomi.la/reader/$id.html")
            }
        }
        } finally {
            galleryExecutor.shutdownNow()
        }
        if (best == null && bestAuthorOnly != null) best = bestAuthorOnly
        lastDiagnostic = when {
            best != null && best!!.tags.all { it.startsWith("artist::") } ->
                "Coincidencia parcial; solo autor recuperado; puntuación=${"%.2f".format(Locale.ROOT, bestAuthorScore)}; listas=$idCounts; candidatos=${candidates.size}; galerías_leídas=$fetched; español=$spanish"
            best != null ->
                "Coincidencia=${best!!.title}; listas=$idCounts; candidatos=${candidates.size}; galerías_leídas=$fetched; español=$spanish"
            else -> "Sin coincidencia; términos=${wanted.joinToString()}; listas=$idCounts; candidatos=${candidates.size}; galerías_leídas=$fetched; español=$spanish; con_título=$titleFound; rechazadas_por_número=$numberRejected; rechazadas_por_puntuación=$scoreRejected; títulos_cercanos=${nearMatches.joinToString(" || ")}"
        }
        return best
    }

    private fun shaPrefix(term: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(term.toByteArray(Charsets.UTF_8)).copyOfRange(0, 4)

    private fun findPointer(version: String, key: ByteArray): Pointer? {
        val indexUrl = "$HOST/galleriesindex/galleries.$version.index"
        var address = 0L
        repeat(40) {
            val bytes = requestRange(indexUrl, address, 4095) ?: return null
            val node = parseNode(bytes) ?: return null
            var childIndex = 0
            for (i in node.keys.indices) {
                val cmp = compareUnsigned(key, node.keys[i])
                if (cmp == 0) return node.data.getOrNull(i)
                if (cmp < 0) { childIndex = i; break }
                childIndex = i + 1
            }
            val next = node.children.getOrNull(childIndex) ?: return null
            if (next == 0L) return null
            address = next
        }
        return null
    }

    private fun parseNode(bytes: ByteArray): Node? {
        return try {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val keyCount = b.int
            if (keyCount !in 0..64) return null
            val keys = ArrayList<ByteArray>(keyCount)
            repeat(keyCount) {
                val size = b.int
                if (size !in 1..128 || size > b.remaining()) return null
                val key = ByteArray(size)
                b.get(key)
                keys.add(key)
            }
            val dataCount = b.int
            if (dataCount !in 0..64) return null
            val data = ArrayList<Pointer>(dataCount)
            repeat(dataCount) { data.add(Pointer(b.long, b.int)) }
            val children = ArrayList<Long>(BRANCHING + 1)
            repeat(BRANCHING + 1) { children.add(b.long) }
            Node(keys, data, children)
        } catch (_: Exception) {
            null
        }
    }

    private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toInt() and 255
            val y = b[i].toInt() and 255
            if (x != y) return x.compareTo(y)
        }
        return a.size.compareTo(b.size)
    }

    private fun readGalleryIds(version: String, pointer: Pointer): Set<Long> {
        if (pointer.length !in 4..2_000_000) return emptySet()
        val bytes = requestRange(
            "$HOST/galleriesindex/galleries.$version.data",
            pointer.offset,
            pointer.length - 1
        ) ?: return emptySet()
        if (bytes.size < 4) return emptySet()
        return try {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val count = b.int
            if (count < 0 || count > (bytes.size - 4) / 4) return emptySet()
            buildSet { repeat(count) { add(b.int.toLong() and 0xffffffffL) } }
        } catch (_: Exception) { emptySet() }
    }

    private fun fetchGallery(id: String): JSONObject? {
        val raw = requestText("$HOST/galleries/$id.js") ?: return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try { JSONObject(raw.substring(start, end + 1)) } catch (_: Exception) { null }
    }

    private fun requestRange(address: String, start: Long, length: Int): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 7000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                setRequestProperty("Referer", "https://hitomi.la/")
                setRequestProperty("Range", "bytes=$start-${start + length}")
            }
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_PARTIAL) {
                connection.inputStream.use { it.readBytes() }
            } else if (code == HttpURLConnection.HTTP_OK && start == 0L) {
                connection.inputStream.use { it.readNBytes(length + 1) }
            } else {
                // Si el servidor ignora Range, no se puede interpretar el inicio del índice
                // como si correspondiera al nodo solicitado.
                null
            }
        } catch (_: Exception) { null } finally { connection?.disconnect() }
    }

    private fun requestText(address: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 9000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
                setRequestProperty("Referer", "https://hitomi.la/")
            }
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) { null } finally { connection?.disconnect() }
    }

    private fun extractTags(info: JSONObject): List<String> {
        val result = linkedSetOf<String>()
        val fields = mapOf(
            "tags" to "tag", "artists" to "artist", "groups" to "group",
            "parodys" to "parody", "characters" to "character", "series" to "series"
        )
        for ((arrayName, valueName) in fields) {
            val values = info.optJSONArray(arrayName) ?: continue
            for (i in 0 until values.length()) {
                val item = values.optJSONObject(i) ?: continue
                val value = item.optString(valueName).takeIf { it.isNotBlank() } ?: continue
                // Autor, grupo, serie y franquicia son nombres propios.
                val marker = when (arrayName) {
                    "artists" -> "artist::"
                    "groups" -> "group::"
                    "series", "parodys" -> "series::"
                    else -> ""
                }
                result.add(marker + value)
            }
        }
        return result.toList()
    }

    private fun cleanTitle(fileName: String): String =
        fileName.substringBeforeLast('.', fileName)
            .replace(Regex("""[._]+"""), " ")
            .replace(Regex("""\[[^]]*]"""), " ")
            .replace(Regex("""\([^)]*\)"""), " ")
            .replace(Regex("""[^\p{L}\p{N} ]"""), " ")
            .replace(Regex("""\s+"""), " ").trim()

    private fun tokens(value: String): Set<String> =
        // Separa cambios entre letras y números: "10sai" y "10-sai"
        // deben producir los mismos tokens.
        normalize(value)
            .replace(Regex("""(?<=\p{L})(?=\p{N})|(?<=\p{N})(?=\p{L})"""), " ")
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }
            .toSet()

    // Ignora únicamente el número final de capítulo/volumen; mantiene cifras internas como 10-sai.
    private fun trailingChapterNumber(value: String): String? {
        val match = Regex("""(?:^|\s)(?:(?:ch(?:apter)?|vol(?:ume)?|part)\s*\.?\s*|#\s*)(\d+)\s*$""", RegexOption.IGNORE_CASE).find(value.trim())
        return match?.groupValues?.get(1)
    }

    private fun normalize(value: String): String =
        java.text.Normalizer.normalize(value.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")

    private fun containsForbidden(value: String): Boolean {
        val normalized = normalize(value).replace(Regex("""[^a-z0-9]+"""), " ").trim()
        return forbidden.any { term ->
            Regex("""(?:^| )${Regex.escape(term)}(?:$| )""").containsMatchIn(normalized)
        }
    }

    private fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.intersect(b).size.toDouble() / a.union(b).size.toDouble()
    }

    // Conserva términos japoneses romanizados conocidos; no son etiquetas inglesas.
    private val keepRomaji = setOf(
        "mesugaki", "ntr", "netorare", "netori", "tsundere", "yandere",
        "kuudere", "dandere", "senpai", "onee-san", "oneesan", "imouto",
        "onii-san", "oniisan", "loli", "lolicon", "shota", "shotacon"
    )
    private val translationCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun translateEnglishTag(tag: String): String {
        val original = tag.trim()
        if (original.isBlank() || normalize(original) in keepRomaji) return original
        translationCache[original]?.let { return it }
        var connection: HttpURLConnection? = null
        return try {
            val query = java.net.URLEncoder.encode(original, "UTF-8")
            val address = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=es&dt=t&q=$query"
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 7000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (connection.responseCode !in 200..299) return original
            val json = org.json.JSONArray(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            val detectedLanguage = json.optString(2).lowercase(Locale.ROOT)
            // Solo traducimos cuando el servicio identifica inequívocamente el tag como inglés.
            if (detectedLanguage != "en" && !detectedLanguage.startsWith("en-")) return original
            val segments = json.optJSONArray(0) ?: return original
            val translated = buildString {
                for (i in 0 until segments.length()) {
                    append(segments.optJSONArray(i)?.optString(0).orEmpty())
                }
            }.trim()
            if (translated.isBlank()) original else translated.also { translationCache[original] = it }
        } catch (_: Exception) {
            original
        } finally {
            connection?.disconnect()
        }
    }

    fun hashtags(tags: List<String>): String =
        tags.mapNotNull { tag ->
            val isProperName = tag.startsWith("series::") || tag.startsWith("artist::") || tag.startsWith("group::")
            val original = when {
                tag.startsWith("series::") -> tag.removePrefix("series::").trim()
                tag.startsWith("artist::") -> tag.removePrefix("artist::").trim()
                tag.startsWith("group::") -> tag.removePrefix("group::").trim()
                else -> tag
            }
            val translated = if (isProperName) original else translateEnglishTag(original)
            val safe = if (isProperName) translated.replace(Regex("""[^\p{L}\p{N}]+"""), "_").trim('_')
                       else normalize(translated).replace(Regex("""[^\p{L}\p{N}]+"""), "_").trim('_')
            if (safe.length < 2 || containsForbidden(safe.replace('_', ' '))) null else "#$safe"
        }.distinct().take(25).joinToString(" ")
}
