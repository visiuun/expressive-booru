package dev.vis.booru.data

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * "Set up from documentation" for Custom sites. Three passes, each checked by the next:
 *  1. Recognise the API family from the pasted docs (and say so when a built-in type fits better).
 *  2. If Gemini Nano is on the phone, let it read the docs and fill in the URL and field paths.
 *  3. Fetch a few real posts and keep only field paths that resolve; fill the rest from the live JSON.
 * Nothing leaves the phone except the requests to the site itself.
 */
class AutoSetup(private val api: BooruApi, private val context: android.content.Context? = null) {

    data class Result(
        val config: CustomApi,
        val apiUrl: String,
        /** A built-in type that speaks this API natively, if the docs match one. */
        val betterType: ApiType?,
        val usedAi: Boolean,
        /** Posts found when checking against the site; null when it couldn't be reached. */
        val posts: Int?,
        val message: String,
    )

    suspend fun run(docs: String, apiUrlHint: String): Result {
        val base = apiUrlHint.trim().trimEnd('/').takeIf { it.startsWith("http") && it.length > 10 }
            ?: BASE_URL.find(docs)?.value?.trimEnd('/', '.', ',')
            ?: throw ApiException("The docs don't name the site's address. Fill in the API base URL first.")
        val (family, betterType) = family(docs)
        var config = family
        var usedAi = false
        val gemma = context?.let { GemmaModel.isDownloaded(it) } == true
        val ai = runCatching { askAi(docs, base, gemma) }
        ai.getOrNull()?.let { config = merge(config, it); usedAi = true }

        var (checked, posts, sampleError) = check(base, config)
        // The AI sometimes gets the basics wrong (page numbering, the list URL). When its settings find
        // nothing, try the plain template for the software the docs describe and keep whichever works.
        if ((posts ?: 0) == 0 && usedAi && config != family) {
            val alt = check(base, family)
            if ((alt.posts ?: -1) > (posts ?: -1)) {
                checked = alt.config.copy(postPage = CustomApi.webPage(config.postPage, alt.config.postsUrl))
                posts = alt.posts; sampleError = alt.error
            }
        }
        if (posts != null && posts > 0) checked = checkAutocomplete(base, checked, family)

        val how = when (val e = ai.exceptionOrNull()) {
            null -> if (gemma) "Filled in by on-device AI (${GemmaModel.NAME} on the ${GemmaModel.lastBackend ?: "GPU"})" else "Filled in by on-device AI (Gemini Nano)"
            is NanoUnavailable -> when (e.status) {
                Nano.DOWNLOADABLE, Nano.DOWNLOADING -> "Gemini Nano isn't downloaded yet, so this was filled in from the docs' layout"
                else -> "This phone doesn't support Gemini Nano, so this was filled in from the docs' layout"
            }
            else -> "On-device AI couldn't read the docs (${friendlyError(e).trimEnd('.')}), so this was filled in from their layout"
        }
        val check = when {
            posts == null -> ". Couldn't check it against the site: ${(sampleError?.let(::friendlyError) ?: "no response").trimEnd('.')}."
            posts == 0 -> ". The site answered but no posts were found yet; check the post list path and fields."
            else -> ", and checked against the site: got $posts posts."
        }
        val hint = betterType?.let { " This looks like ${it.label} software, which the built-in ${it.label} type supports fully." }.orEmpty()
        return Result(checked, base, betterType, usedAi, posts, how + check + hint)
    }

    /** The template whose fingerprints show up in the docs, plus a built-in type that would fit. */
    private fun family(docs: String): Pair<CustomApi, ApiType?> {
        val d = docs.lowercase()
        val t = CustomApi.templates.toMap()
        return when {
            "/api/v1/json/search/images" in d -> CustomApi() to ApiType.PHILOMENA
            "/api/danbooru/find_posts" in d -> CustomApi() to ApiType.SHIMMIE
            "page=dapi" in d -> t.getValue("Gelbooru-like") to ApiType.GELBOORU
            "post.json" in d || "post.xml" in d || "password_hash" in d && "/post/" in d -> t.getValue("Moebooru-like") to ApiType.MOEBOORU
            "files.original" in d || "\"original\"" in d && "\"preview\"" in d || "e621" in d || "/tags/autocomplete" in d -> t.getValue("e621-like") to ApiType.E621
            "/posts.json" in d || "tag_string" in d || "/posts/" in d && ".json" in d -> t.getValue("Danbooru-like") to ApiType.DANBOORU
            else -> CustomApi() to null
        }
    }

    /** Where Gemini Nano stands on this phone. */
    enum class Nano { AVAILABLE, DOWNLOADABLE, DOWNLOADING, UNAVAILABLE }

    data class NanoState(val status: Nano, val reason: String? = null)

    private class NanoUnavailable(val status: Nano) : Exception()

    /** Ask Android (AICore) whether Gemini Nano can run here; any failure counts as unavailable, with the reason. */
    suspend fun nanoState(): NanoState = runCatching {
        when (Generation.getClient().checkStatus()) {
            FeatureStatus.AVAILABLE -> NanoState(Nano.AVAILABLE)
            FeatureStatus.DOWNLOADABLE -> NanoState(Nano.DOWNLOADABLE)
            FeatureStatus.DOWNLOADING -> NanoState(Nano.DOWNLOADING)
            else -> NanoState(Nano.UNAVAILABLE)
        }
    }.getOrElse { NanoState(Nano.UNAVAILABLE, it.message) }

    /** Progress of a Gemini Nano download: bytes so far, then done (or an error). */
    data class DownloadProgress(val bytes: Long, val done: Boolean = false, val error: String? = null)

    /** Download Gemini Nano through AICore; also follows a download that's already running. */
    fun downloadNano(): Flow<DownloadProgress> = flow {
        var bytes = 0L
        Generation.getClient().download().collect { st ->
            when (st) {
                is DownloadStatus.DownloadProgress -> { bytes = st.totalBytesDownloaded; emit(DownloadProgress(bytes)) }
                is DownloadStatus.DownloadFailed -> emit(DownloadProgress(bytes, done = true, error = st.e.message ?: "Download failed"))
                DownloadStatus.DownloadCompleted -> emit(DownloadProgress(bytes, done = true))
                else -> emit(DownloadProgress(bytes))
            }
        }
    }.catch { emit(DownloadProgress(0, done = true, error = it.message ?: "Download failed")) }

    /** Ask Gemini Nano for the settings as JSON. Throws [NanoUnavailable] when it isn't ready on this phone. */
    /** Ask the on-device AI for the settings: Gemma when it's downloaded, otherwise Gemini Nano. */
    private suspend fun askAi(docs: String, base: String, gemma: Boolean): CustomApi {
        val prompt = """
            You configure an image board client. From the API documentation below, output ONE plain JSON object and nothing else (no comments, no explanations, no code fences; every value a JSON string or number), with these keys:
            "postsUrl": URL template to list/search posts, using {base} for $base, {tags} for the search, {page}, {limit}; must return JSON,
            "firstPage": 0 or 1, "tagSeparator": usually " ",
            "postsPath": dot path to the array of posts in the response, "" if the response is the array,
            "idField", "fileField", "sampleField", "previewField", "tagsField", "widthField", "heightField", "ratingField", "scoreField", "md5Field", "extField", "sourceField", "createdField": dot paths inside one post ("" if absent),
            "autocompleteUrl": URL template with {term} for tag suggestions or "", "autocompletePath", "autocompleteNameField", "autocompleteCountField",
            "postPage": URL template of the post's normal HTML page that a person opens in a web browser, using {web} and {id}; NOT an API URL, no .json, no format/json parameters (e.g. {web}/posts/{id} or {web}/index.php?page=post&s=view&id={id}).
            Documentation:
            ${condense(docs)}
        """.trimIndent()
        val text = if (gemma) GemmaModel.generate(context!!, prompt) else nano(prompt)
        val json = JSON_OBJECT.find(cleanJson(text))?.value ?: throw ApiException("the AI didn't return settings")
        return runCatching { parseAnswer(json, base) }.getOrElse { throw ApiException("the AI's answer wasn't valid settings") }
    }

    /** Gemini Nano's answer; throws [NanoUnavailable] when it isn't ready on this phone. */
    private suspend fun nano(prompt: String): String {
        val state = nanoState()
        if (state.status != Nano.AVAILABLE) throw NanoUnavailable(state.status)
        val model = Generation.getClient()
        val response = model.generateContent(generateContentRequest(TextPart(prompt)) {
            temperature = 0.1f
            topK = 10
            maxOutputTokens = 512
        })
        return response.candidates.firstOrNull()?.text.orEmpty()
    }

    private fun parseAnswer(json: String, base: String): CustomApi {
        val o = AppJson.parseToJsonElement(json) as? JsonObject ?: throw ApiException("The AI didn't return settings")
        val d = CustomApi()
        fun s(k: String, def: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: def
        return CustomApi(
            postsUrl = s("postsUrl", d.postsUrl).replace(base, "{base}"),
            tagSeparator = s("tagSeparator", d.tagSeparator).ifEmpty { " " },
            firstPage = s("firstPage", "1").toIntOrNull()?.coerceIn(0, 1) ?: 1,
            postsPath = s("postsPath", ""), idField = s("idField", d.idField), fileField = s("fileField", d.fileField),
            sampleField = s("sampleField", d.sampleField), previewField = s("previewField", d.previewField),
            tagsField = s("tagsField", d.tagsField), widthField = s("widthField", d.widthField), heightField = s("heightField", d.heightField),
            ratingField = s("ratingField", d.ratingField), scoreField = s("scoreField", d.scoreField), md5Field = s("md5Field", d.md5Field),
            extField = s("extField", ""), sourceField = s("sourceField", d.sourceField), createdField = s("createdField", d.createdField),
            autocompleteUrl = s("autocompleteUrl", "").replace(base, "{base}"), autocompletePath = s("autocompletePath", ""),
            autocompleteNameField = s("autocompleteNameField", d.autocompleteNameField),
            autocompleteCountField = s("autocompleteCountField", d.autocompleteCountField),
            postPage = s("postPage", d.postPage),
        )
    }

    /** Prefer the AI's URLs; field paths get settled against the live response afterwards. */
    private fun merge(family: CustomApi, ai: CustomApi): CustomApi {
        val posts = ai.postsUrl.takeIf { "{" in it } ?: family.postsUrl
        return ai.copy(
            postsUrl = posts,
            autocompleteUrl = ai.autocompleteUrl.ifBlank { family.autocompleteUrl },
            postPage = CustomApi.webPage(ai.postPage.replace(Regex("https?://[^/{]+"), "{web}"), posts),
        )
    }

    private data class Checked(val config: CustomApi, val posts: Int?, val error: Throwable?)

    /** Settle [config]'s list path and fields against the live site and count the posts it then shows. */
    private suspend fun check(base: String, config: CustomApi): Checked {
        val source = Source("setup", "setup", ApiType.CUSTOM, base, custom = config)
        val sample = runCatching { sample(source) }
        val fitted = sample.getOrNull()?.let { (path, items) -> fit(config.copy(postsPath = path), items) } ?: config
        val posts = runCatching { api.posts(source.copy(custom = fitted), "", limit = 20).size }.getOrNull()
        val paged = if ((posts ?: 0) > 0) fixFirstPage(source.copy(custom = fitted)) else fitted
        return Checked(paged, posts, sample.exceptionOrNull())
    }

    /**
     * Sites that count pages from 1 often treat page 0 as page 1, so a wrong "first page 0" shows the
     * first page twice. If the first two pages match, count from 1.
     */
    private suspend fun fixFirstPage(s: Source): CustomApi {
        val c = s.custom!!
        if (c.firstPage != 0 || "{page}" !in c.postsUrl) return c
        val ids = runCatching {
            api.page(s, "", null, 5).posts.map { it.id } to api.page(s, "", "1", 5).posts.map { it.id }
        }.getOrNull() ?: return c
        return if (ids.first.isNotEmpty() && ids.first == ids.second) c.copy(firstPage = 1) else c
    }

    /** Keep the autocomplete URL only if it answers with a list; otherwise the software's usual one, or none. */
    private suspend fun checkAutocomplete(base: String, c: CustomApi, family: CustomApi): CustomApi {
        suspend fun works(x: CustomApi) = x.autocompleteUrl.isNotBlank() && runCatching {
            Custom(api).autocomplete(Source("setup", "setup", ApiType.CUSTOM, base, custom = x), "a").isNotEmpty()
        }.getOrDefault(false)
        if (works(c)) return c
        val usual = c.copy(
            autocompleteUrl = family.autocompleteUrl, autocompletePath = family.autocompletePath,
            autocompleteNameField = family.autocompleteNameField, autocompleteCountField = family.autocompleteCountField,
        )
        return if (works(usual)) usual else c.copy(autocompleteUrl = "")
    }

    /** The list of posts in a live response: its path and the posts in it. */
    private suspend fun sample(s: Source): Pair<String, List<JsonObject>> {
        val c = s.custom!!
        val body = api.get(s, CustomApi.fill(c.postsUrl, s, page = 0, limit = 20)).trim()
        notJson(body)?.let { throw ApiException(it) }
        val root = AppJson.parseToJsonElement(body)
        for (path in listOf(c.postsPath) + LIST_PATHS) {
            val list = (Custom.at(root, path) ?: root.takeIf { path.isEmpty() }) as? JsonArray ?: continue
            val items = list.mapNotNull { it as? JsonObject }.filter { "id" in it }
            if (items.isNotEmpty()) return path to items
        }
        throw ApiException("Couldn't find a list of posts in the site's response")
    }

    /**
     * For each field, the path that resolves on the most of the sampled posts: the current one
     * first, then common names. Several posts, because sites hide fields on some posts (Danbooru
     * leaves out file URLs on posts a signed-out visitor can't see), and judging by the first post
     * alone then blanks the file fields, which hides every post.
     */
    internal fun fit(c: CustomApi, posts: List<JsonObject>): CustomApi {
        fun hits(path: String) = if (path.isBlank()) 0 else posts.count { post ->
            Custom.at(post, path).let { it != null && !(it is JsonPrimitive && it.contentOrNull.isNullOrBlank()) }
        }
        fun pick(current: String, candidates: List<String>): String {
            val best = (listOf(current) + candidates).filter { it.isNotBlank() }.distinct().maxByOrNull(::hits) ?: return current
            return if (hits(best) > 0) best else current
        }
        return c.copy(
            idField = pick(c.idField, listOf("id")),
            fileField = pick(c.fileField, FILE),
            sampleField = pick(c.sampleField, SAMPLE),
            previewField = pick(c.previewField, PREVIEW),
            tagsField = pick(c.tagsField, listOf("tag_string", "tags")),
            widthField = pick(c.widthField, listOf("image_width", "width", "files.original.width", "file.width")),
            heightField = pick(c.heightField, listOf("image_height", "height", "files.original.height", "file.height")),
            ratingField = pick(c.ratingField, listOf("rating")),
            scoreField = pick(c.scoreField, listOf("score", "stats.score.total", "score.total")),
            md5Field = pick(c.md5Field, listOf("md5", "hash", "files.meta.md5", "file.md5")),
            extField = pick(c.extField, listOf("file_ext", "files.meta.ext", "file.ext", "format", "ext")),
            sourceField = pick(c.sourceField, listOf("source", "source_url", "sources.0")),
            createdField = pick(c.createdField, listOf("created_at", "date", "posted")),
        )
    }

    companion object {
        /**
         * Small models dress JSON up: `// notes`, `/* notes */`, trailing commas, code fences.
         * Strip those (outside strings) so the answer parses.
         */
        fun cleanJson(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            var inString = false
            while (i < text.length) {
                val ch = text[i]
                if (inString) {
                    out.append(ch)
                    if (ch == '\\' && i + 1 < text.length) { out.append(text[i + 1]); i += 2; continue }
                    if (ch == '"') inString = false
                    i++; continue
                }
                when {
                    ch == '"' -> { inString = true; out.append(ch); i++ }
                    ch == '/' && text.getOrNull(i + 1) == '/' -> { while (i < text.length && text[i] != '\n') i++ }
                    ch == '/' && text.getOrNull(i + 1) == '*' -> {
                        val end = text.indexOf("*/", i + 2)
                        i = if (end < 0) text.length else end + 2
                    }
                    else -> { out.append(ch); i++ }
                }
            }
            return out.toString().replace(Regex(""",\s*([}\]])"""), "$1")
        }

        /** An HTML document (a bot check, sign-in wall or error page) rather than JSON or XML. */
        fun isWebPage(body: String): Boolean {
            val t = body.trimStart()
            if (!t.startsWith("<")) return false
            val head = t.take(600).lowercase()
            return "<html" in head || "<!doctype" in head
        }

        /** Why a response that should be JSON isn't, in words; null when it is JSON. */
        fun notJson(body: String): String? {
            val t = body.trimStart()
            if (!t.startsWith("<")) return null
            return if (isWebPage(t))
                "The site sent a web page instead of API data. Tap “See page” to open it: pass the check or sign in there, then try again"
            else "The site answered in XML; Custom needs a JSON URL (Gelbooru-style sites want &json=1)"
        }

        private val BASE_URL = Regex("https?://[a-z0-9.-]+\\.[a-z]{2,}", RegexOption.IGNORE_CASE)
        private val JSON_OBJECT = Regex("\\{[\\s\\S]*\\}")
        private val LIST_PATHS = listOf("", "posts", "post", "images", "data", "results", "items")
        private val FILE = listOf("file_url", "files.original.url", "file.url", "representations.full", "image_url", "original_url", "url", "src")
        private val SAMPLE = listOf("large_file_url", "sample_url", "files.sample.jpg", "sample.url", "representations.large", "jpeg_url")
        private val PREVIEW = listOf("preview_file_url", "preview_url", "files.preview.jpg", "preview.url", "representations.thumb", "thumbnail_url", "thumb_url")

        /**
         * Gemini Nano reads about 4,000 tokens, so keep the lines that matter (URLs, endpoints,
         * parameters, field names) and cut the prose.
         */
        fun condense(docs: String, max: Int = 7_000): String {
            val lines = docs.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val useful = lines.filter { l ->
                l.contains('/') || l.contains('?') || l.contains('=') || l.contains('{') || l.contains('"') ||
                    l.startsWith("GET", true) || l.contains("json", true) || l.contains("param", true) || l.contains("field", true)
            }
            // The useful lines, after a few opening lines for context (the site's name, what the API is).
            val picked = (if (useful.isEmpty()) lines else (lines.take(3) + useful).distinct()).joinToString("\n")
            return if (picked.length <= max) picked else picked.take(max)
        }
    }
}
