package dev.vis.booru.data

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * Gemma 4 E2B, Google's open model (Apache 2.0), run on the phone with LiteRT-LM: on the GPU, or
 * the CPU when the GPU can't take it. Works on any phone with enough memory, unlike Gemini Nano,
 * which Google only opens to apps on some newer phones. Downloaded once, checked by SHA-256.
 */
object GemmaModel {
    const val NAME = "Gemma 4 E2B"
    const val PAGE_URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm"
    private const val FILE = "gemma-4-E2B-it.litertlm"
    private const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/$FILE"
    const val SIZE = 2_588_147_712L
    private const val SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"

    data class Progress(val bytes: Long, val running: Boolean, val error: String? = null, val checking: Boolean = false)

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _progress = MutableStateFlow<Progress?>(null)
    /** The current or last download; it carries on when you leave the screen. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private fun dir(c: Context) = File(c.filesDir, "models").apply { mkdirs() }
    private fun file(c: Context) = File(dir(c), FILE)
    private fun part(c: Context) = File(dir(c), "$FILE.part")

    fun isDownloaded(c: Context) = file(c).length() == SIZE

    /** Stop the download; the partial file stays so the next one resumes. */
    fun stop() {
        job?.cancel()
        _progress.value = _progress.value?.copy(running = false, error = "Stopped. Download again to resume.")
    }

    fun delete(c: Context) {
        job?.cancel()
        file(c).delete(); part(c).delete()
        _progress.value = null
    }

    /** Download, resuming a partial file, then check it against the published SHA-256. */
    fun download(c: Context, api: BooruApi) {
        if (job?.isActive == true) return
        val app = c.applicationContext
        job = scope.launch {
            // An older model from a previous version of the app is no longer used.
            dir(app).listFiles()?.filter { !it.name.startsWith(FILE) }?.forEach { it.delete() }
            val part = part(app)
            try {
                var have = part.length()
                _progress.value = Progress(have, running = true)
                val req = Request.Builder().url(URL)
                    .apply { if (have > 0) header("Range", "bytes=$have-") }
                    .build()
                // The model is far bigger than the HTTP cache; skip it.
                api.client.newBuilder().cache(null).build().newCall(req).execute().use { r ->
                    when {
                        r.code == 416 -> Unit // already complete
                        !r.isSuccessful -> throw ApiException("Hugging Face returned HTTP ${r.code}")
                        else -> {
                            if (r.code == 200) have = 0 // server ignored the range: start over
                            FileOutputStream(part, have > 0).use { out ->
                                val input = r.body!!.byteStream()
                                val buf = ByteArray(1 shl 16)
                                var lastReport = 0L
                                while (isActive) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    have += n
                                    if (have - lastReport > 1 shl 20) { lastReport = have; _progress.value = Progress(have, running = true) }
                                }
                            }
                        }
                    }
                }
                if (part.length() != SIZE) throw ApiException("The download stopped early (${part.length() / 1_048_576} of ${SIZE / 1_048_576} MB). Try again to resume.")
                _progress.value = Progress(SIZE, running = true, checking = true)
                if (sha256(part) != SHA256) {
                    part.delete()
                    throw ApiException("The download was corrupted, so it was deleted. Try again.")
                }
                part.renameTo(file(app))
                _progress.value = Progress(SIZE, running = false)
            } catch (e: Exception) {
                _progress.value = Progress(part.length(), running = false, error = friendlyError(e))
            }
        }
    }

    private val lock = Mutex()

    /** Which processor answered last: "GPU" or "CPU". */
    var lastBackend: String? = null; private set

    /** One answer from Gemma. Tries the GPU first and falls back to the CPU. */
    suspend fun generate(c: Context, prompt: String, model: File = file(c)): String = lock.withLock {
        withContext(Dispatchers.Default) {
            val path = model.absolutePath
            var last: Throwable? = null
            for ((label, backend) in listOf("GPU" to Backend.GPU(), "CPU" to Backend.CPU())) {
                val engine = try {
                    Engine(EngineConfig(modelPath = path, backend = backend, maxNumTokens = 4096, cacheDir = c.cacheDir.path)).also { it.initialize() }
                } catch (e: Throwable) {
                    last = e; continue
                }
                try {
                    engine.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = 10, topP = 0.9, temperature = 0.1))).use { conv ->
                        lastBackend = label
                        return@withContext conv.sendMessage(prompt).toString()
                    }
                } catch (e: Throwable) {
                    last = e
                } finally {
                    engine.close()
                }
            }
            throw ApiException("Gemma couldn't run on this phone: ${last?.message ?: "unknown error"}")
        }
    }
}
