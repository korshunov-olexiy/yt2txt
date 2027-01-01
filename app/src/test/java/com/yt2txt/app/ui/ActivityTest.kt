package com.yt2txt.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.WindowInsets
import android.graphics.Insets
import androidx.lifecycle.ViewModelProvider
import com.yt2txt.app.MainActivity
import com.yt2txt.app.Yt2TxtApplication
import com.yt2txt.app.asr.TranscriptCue
import com.yt2txt.app.data.DocumentSnapshot
import com.yt2txt.app.data.db.TranscriptDocumentEntity
import java.io.ByteArrayOutputStream
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Yt2TxtApplication::class, qualifiers = "w360dp-h760dp")
class ActivityTest {
    private fun render() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))

    @Test
    fun repeatedShareAndBackAfterResizing() {
        RuntimeEnvironment.setFontScale(1.3f)
        val url = "https://example.com/song.mp3"
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Назва відео\n$url")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        val activity = controller.get()
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        try {
            render()
            assertEquals(DetailDestination.PREPARE_URL, vm.destination.value)
            assertEquals(url, vm.prepareUrl.value.inputText)
            vm.openHome()
            render()
            controller.newIntent(intent)
            render()
            assertEquals(DetailDestination.PREPARE_URL, vm.destination.value)
            assertEquals(url, vm.prepareUrl.value.inputText)

            RuntimeEnvironment.setQualifiers("+w840dp-h700dp")
            controller.configurationChange()
            render()
            assertSame(activity, controller.get())
            assertEquals(url, vm.prepareUrl.value.inputText)
            val ime = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 320))
                .setVisible(WindowInsets.Type.ime(), true).build()
            activity.window.decorView.dispatchApplyWindowInsets(ime)
            render()
            activity.onBackPressedDispatcher.onBackPressed()
            render()
            assertEquals(DetailDestination.EMPTY, vm.destination.value)
            vm.openAbout()
            render()
            activity.onBackPressedDispatcher.onBackPressed()
            render()
            assertEquals(DetailDestination.EMPTY, vm.destination.value)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun partialExportNeedsConfirmationAndMismatchedDocumentIsIgnored() {
        RuntimeEnvironment.setFontScale(2f)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        try {
            val doc = TranscriptDocumentEntity(id = "first", title = "Зустріч", sourceType = "LOCAL_FILE",
                createdAtMs = 1, updatedAtMs = 1)
            val cues = listOf(TranscriptCue(1, 0, 1000, "First"), TranscriptCue(2, 1000, 2000, "Second"))
            val app = activity.application as Yt2TxtApplication
            runBlocking {
                app.repository.insertDocuments(listOf(doc))
                app.repository.saveTranscriptAtomically(doc, cues, "en", 2000)
            }
            val data = DocumentSnapshot(doc, cues, mapOf(1 to "Перший"), emptyMap())
            vm.openDocument(doc.id)
            render()
            for (action in OutputAction.entries) {
                vm.requestOutput(data, "uk.txt", action)
                assertEquals(1, vm.partial.value?.replacements?.size)
                render()
                vm.resolvePartial(false)
                assertNull(vm.partial.value)
                render()
            }
            vm.openDocument("second")
            vm.requestOutput(data, "uk.txt", OutputAction.SAVE)
            assertNull(vm.partial.value)
            vm.openHome()
            render()
            assertNull(vm.selectedDocumentId.value)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [34])
    fun srtUsesRealMimeAndKeepsBytesAcrossActivityRecreation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        try {
            val doc = TranscriptDocumentEntity(id = "test", title = "Зустріч", sourceType = "LOCAL_FILE",
                createdAtMs = 1, updatedAtMs = 1)
            val data = DocumentSnapshot(doc, listOf(TranscriptCue(1, 0, 1000, "Hello")), emptyMap(), mapOf(1 to "Hello."))
            val app = activity.application as Yt2TxtApplication
            runBlocking {
                app.repository.insertDocuments(listOf(doc))
                app.repository.saveTranscriptAtomically(doc, data.cues, "en", 1000)
            }
            vm.openDocument(doc.id)
            awaitCondition { vm.snapshot.value?.document?.id == doc.id }
            render()
            vm.requestOutput(data, "proofread.srt", OutputAction.SAVE)
            awaitCondition { shadowOf(activity).peekNextStartedActivityForResult() != null }
            val launch = shadowOf(activity).nextStartedActivityForResult
            val picker = launch.intent
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
            assertEquals("application/x-subrip", picker.type)
            assertTrue(picker.getStringExtra(Intent.EXTRA_TITLE)!!.endsWith(".proofread.srt"))
            val recreated = controller.recreate().get()
            val target = Uri.parse("content://example.test/out")
            val bytes = ByteArrayOutputStream()
            shadowOf(recreated.contentResolver).registerOutputStreamSupplier(target) { bytes }
            render()
            assertTrue(recreated.activityResultRegistry.dispatchResult(
                launch.requestCode, android.app.Activity.RESULT_OK, Intent().setData(target)
            ))
            val expected = OutputRequest(data, "proofread.srt", OutputAction.SAVE).render().toByteArray()
            awaitCondition { bytes.size() >= expected.size }
            assertArrayEquals(expected, bytes.toByteArray())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun awaitCondition(ready: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (!ready()) {
            check(System.nanoTime() < until) { "Timed out waiting for export." }
            render()
            Thread.sleep(10)
        }
    }
}
