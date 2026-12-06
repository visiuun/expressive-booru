package dev.vis.booru.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs the on-device model code (LiteRT-LM, GPU then CPU) for real. Push any small .litertlm first:
 *   adb push Qwen3-0.6B.litertlm /data/local/tmp/test-model.litertlm
 *   ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceModelTest {
    @Test
    fun answersWithJson() = runBlocking {
        val model = File("/data/local/tmp/test-model.litertlm")
        assumeTrue("push a .litertlm to ${model.path}", model.canRead())
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val answer = GemmaModel.generate(c, "Reply with only this JSON and nothing else: {\"postsUrl\": \"{base}/posts.json\"}", model)
        println("backend=${GemmaModel.lastBackend} answer=$answer")
        android.util.Log.i("OnDeviceModelTest", "backend=${GemmaModel.lastBackend} answer=$answer")
        assertTrue(answer, answer.contains("posts.json"))
    }
}
