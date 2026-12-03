package eu.opencloud.android.ui.preview

import android.app.Application
import android.content.Intent
import android.net.Uri
import eu.opencloud.android.extensions.openOCFile
import eu.opencloud.android.testutil.OC_FILE
import eu.opencloud.android.ui.activity.FileActivity
import eu.opencloud.android.ui.helpers.FileOperationsHelper
import eu.opencloud.android.utils.UriUtilsKt
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class PdfRoutingTest {
    @Test
    fun `cached and downloaded PDFs open the internal reader without an external chooser`() {
        val activity = mockk<FileActivity>(relaxed = true)
        val launched = slot<Intent>()
        every { activity.startActivity(capture(launched)) } returns Unit
        val uri = Uri.parse("content://test/document.pdf")
        mockkObject(UriUtilsKt)
        try {
            every { UriUtilsKt.getExposedFileUriForOCFile(activity, any()) } returns uri
            val cases = listOf(
                OC_FILE.copy(remotePath = "/document.pdf", mimeType = "application/pdf"),
                OC_FILE.copy(remotePath = "/DOCUMENT.PDF", mimeType = "application/octet-stream"),
                OC_FILE.copy(remotePath = "/document", mimeType = "application/pdf")
            )
            cases.forEach { file ->
                activity.openOCFile(file)
                assertEquals(PreviewPdfActivity::class.java.name, launched.captured.component?.className)
                assertEquals(uri, launched.captured.data)
                assertEquals(file.fileName, launched.captured.getStringExtra(PreviewPdfActivity.EXTRA_TITLE))
                assertFalse(launched.captured.action == Intent.ACTION_CHOOSER)

                // Explicit Open with must still offer external apps for PDFs.
                activity.openOCFile(file, openExternally = true)
                assertEquals(Intent.ACTION_CHOOSER, launched.captured.action)
                val external = launched.captured.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                assertEquals(Intent.ACTION_VIEW, external?.action)
                assertNull(external?.component)
                assertEquals(uri, external?.data)

                FileOperationsHelper(activity).openFile(file)
                assertEquals(Intent.ACTION_CHOOSER, launched.captured.action)
            }
            verify(exactly = 9) { activity.startActivity(any()) }
        } finally {
            unmockkObject(UriUtilsKt)
        }
    }
}
