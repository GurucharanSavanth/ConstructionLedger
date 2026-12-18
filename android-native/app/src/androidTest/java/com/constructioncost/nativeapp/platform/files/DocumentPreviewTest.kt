package com.constructioncost.nativeapp.platform.files

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.constructioncost.nativeapp.data.local.LedgerDatabase
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import com.constructioncost.nativeapp.data.repository.LedgerRepository
import com.constructioncost.nativeapp.domain.AttachmentInfo
import com.constructioncost.nativeapp.domain.ProjectInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DocumentPreviewTest {
    @Test fun imagePreviewPreservesEveryExifOrientationWithoutChangingOriginal() {
        val file = File.createTempFile("orientation-", ".jpg", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        val corners = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        val expected = listOf(listOf(0, 1, 2, 3), listOf(1, 0, 3, 2), listOf(3, 2, 1, 0), listOf(2, 3, 0, 1),
            listOf(0, 2, 1, 3), listOf(2, 0, 3, 1), listOf(3, 1, 2, 0), listOf(1, 3, 0, 2))
        try {
            val source = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
            for (y in 0 until source.height) for (x in 0 until source.width) source.setPixel(x, y, corners[(if (y < 40) 0 else 2) + if (x < 60) 0 else 1])
            file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            source.recycle()
            for (orientation in 1..8) {
                ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
                val hash = DocumentPolicy.sha256(file)
                val image = previewImage(file)
                try {
                    assertEquals(if (orientation >= 5) 80 else 120, image.width)
                    assertEquals(if (orientation >= 5) 120 else 80, image.height)
                    val pixels = listOf(image.getPixel(image.width / 4, image.height / 4), image.getPixel(image.width * 3 / 4, image.height / 4),
                        image.getPixel(image.width / 4, image.height * 3 / 4), image.getPixel(image.width * 3 / 4, image.height * 3 / 4))
                    pixels.zip(expected[orientation - 1]).forEach { (actual, corner) ->
                        val color = corners[corner]
                        assertTrue("EXIF orientation $orientation", kotlin.math.abs(Color.red(actual) - Color.red(color)) < 40 &&
                            kotlin.math.abs(Color.green(actual) - Color.green(color)) < 40 && kotlin.math.abs(Color.blue(actual) - Color.blue(color)) < 40)
                    }
                    assertEquals(hash, DocumentPolicy.sha256(file))
                } finally { image.recycle() }
            }
        } finally { file.delete() }
    }
    @Test fun textPreviewIsBoundedAndPlainAndDoesNotChangeOriginal() {
        val file = File.createTempFile("preview-", ".txt", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            file.writeText("<script>offline evidence</script>\nUnicode: ₹ 水")
            assertEquals(file.readText(), previewText(file))
            val bytes = ByteArray(140 * 8192) { 'a'.code.toByte() }
            file.writeBytes(bytes)
            val size = file.length()
            val result = previewText(file)
            assertTrue(result.length < 1_049_000)
            assertTrue(result.contains("Preview limited"))
            assertEquals(size, file.length())
            // Same length is not same bytes: the original must still hash to what was written.
            assertEquals(sha256(bytes), DocumentPolicy.sha256(file))
        } finally { file.delete() }
    }

    @Test fun theOriginalExportedAfterALimitedPreviewMatchesTheStoredBytes() = runBlocking<Unit> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val sandbox = File(base.cacheDir, "preview-export-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(sandbox, "files").apply { check(mkdirs() || isDirectory) }
            override fun getCacheDir() = File(sandbox, "cache").apply { check(mkdirs() || isDirectory) }
        }
        val repository = trustedRepository(context)
        try {
            val store = AttachmentStore(context, repository)
            val bytes = ByteArray(140 * 8192) { 'a'.code.toByte() } // over the 1 MiB preview limit
            val stored = File(store.root, "large.bin").apply { writeBytes(bytes) }
            val hash = sha256(bytes)
            repository.saveProject(ProjectInfo("preview-project", "Preview project"))
            repository.insertAttachment(AttachmentInfo("large", "preview-project", "large.txt", "text/plain", bytes.size.toLong(), hash, stored.name, 1))
            val info = repository.attachment("large")!!
            assertTrue(previewText(store.verifiedFile(info)).contains("Preview limited"))
            val exported = File(context.cacheDir, "exported-large.txt")
            store.exportDocument("large", Uri.fromFile(exported))
            assertEquals(hash, DocumentPolicy.sha256(exported))
            assertEquals(info.sha256, DocumentPolicy.sha256(exported))
            assertEquals(hash, DocumentPolicy.sha256(stored))
            assertArrayEquals(bytes, exported.readBytes())
        } finally {
            repository.close()
            sandbox.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun trustedRepository(context: Context): LedgerRepository {
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        val sql = database.openHelper.writableDatabase
        sql.query("PRAGMA integrity_check").use { cursor -> assertTrue(cursor.moveToFirst()); assertEquals("ok", cursor.getString(0)) }
        sql.query("PRAGMA foreign_key_check").use { cursor -> assertFalse(cursor.moveToFirst()) }
        LedgerRecoveryStateStore(context).markLedgerValidated()
        return LedgerRepository(database, context)
    }

    @Test fun largeImagesAreSampledAndInvalidImagesFailCleanly() {
        val file = File.createTempFile("preview-", ".png", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            val source = Bitmap.createBitmap(3000, 2000, Bitmap.Config.RGB_565)
            file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
            source.recycle()
            val image = previewImage(file)
            assertTrue(image.width.toLong() * image.height <= 4_000_000L)
            assertEquals(1500, image.width)
            assertEquals(1000, image.height)
            image.recycle()
            file.writeText("Not an image")
            assertThrows(IllegalArgumentException::class.java) { previewImage(file) }
            assertTrue(supportsLocalPreview("image/png"))
            assertTrue(supportsLocalPreview("audio/mpeg"))
            assertFalse(supportsLocalPreview("text/html"))
        } finally { file.delete() }
    }
}
