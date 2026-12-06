package dev.vis.booru.data

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.vis.booru.Graph
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * Every built-in site through private connections, on a device: the first page, then one thumbnail.
 * A site may still refuse for its own reasons (it wants an API key); what must not happen is a
 * lookup or TLS failure. Results are logged under the tag "PrivateSites".
 *   ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.vis.booru.data.PrivateSitesTest
 */
@RunWith(AndroidJUnit4::class)
class PrivateSitesTest {
    @Test
    fun everySiteLoadsPrivately() = runBlocking {
        val before = PrivateNet.config.value
        PrivateNet.update { it.copy(on = true, proxy = false, provider = DnsProvider.CLOUDFLARE) }
        val failures = mutableListOf<String>()
        try {
            val api = Graph.api
            for (site in Presets.all) {
                val host = java.net.URI(site.apiUrl).host
                val line = try {
                    val posts = api.posts(site, "", limit = 5)
                    val thumb = posts.firstNotNullOfOrNull { it.previewUrl ?: it.sampleUrl }
                    val image = if (thumb == null) "no thumbnail" else api.client.newCall(Request.Builder().url(thumb).build()).execute().use { r ->
                        val media = java.net.URI(thumb).host
                        "thumbnail HTTP ${r.code} from $media (name ${if (PrivateNet.resolver?.ech(media) != null) "hidden" else "visible"})"
                    }
                    "${posts.size} posts, $image"
                } catch (e: ApiException) {
                    "site said: ${e.message}"
                } catch (e: IOException) {
                    failures += "${site.name}: $e"
                    "FAILED $e"
                }
                Log.i("PrivateSites", "${site.name} [$host, name ${if (PrivateNet.resolver?.ech(host) != null) "hidden" else "visible"}]: $line")
            }
        } finally {
            PrivateNet.update { before }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
