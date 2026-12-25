package com.constructioncost.nativeapp.platform.files

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import com.constructioncost.nativeapp.data.local.LedgerRecoveryStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import com.constructioncost.nativeapp.domain.MAX_ATTACHMENT_BYTES

object DocumentPolicy {
    fun checkExportDestination(context: Context, destination: Uri) {
        val ownProvider = destination.scheme == "content" &&
            destination.authority?.substringAfterLast('@') == "${context.packageName}.files"
        val protectedFile = if (destination.scheme == "file") {
            val target = File(requireNotNull(destination.path)).canonicalFile.toPath()
            listOf(context.filesDir, requireNotNull(context.getDatabasePath(LedgerRecoveryStateStore.DATABASE_NAME).parentFile))
                .any { target.startsWith(it.canonicalFile.toPath()) }
        } else false
        require(!ownProvider && !protectedFile) { "Choose an export destination outside BuildLedger's private storage. Original records are preserved" }
    }

    /**
     * Hands the file at [source] to [read] on a thread of its own, so that cancelling the caller never waits for a provider
     * that has stopped answering. Its stream is closed too, which ends a read that is stuck in it. Null when it cannot be opened.
     */
    suspend fun <T : Any> readOutside(context: Context, source: Uri, read: (InputStream) -> T): T? {
        val signal = CancellationSignal()
        val opened = AtomicReference<InputStream>()
        val reading = CoroutineScope(Dispatchers.IO).async {
            context.contentResolver.openAssetFileDescriptor(source, "r", signal)?.createInputStream()?.use { input ->
                opened.set(input)
                ensureActive()
                read(input)
            }
        }
        return try { reading.await() } catch (cancelled: CancellationException) {
            reading.cancel()
            signal.cancel()
            runCatching { opened.get()?.close() }
            throw cancelled
        }
    }

    val categories = listOf("Architectural drawings", "Structural drawings", "Sump and underground", "Survey / CAD",
        "Lift and equipment", "MEP drawings", "Bills and proof", "Agreements", "Site photographs", "Approvals", "Warranties", "Miscellaneous")
    fun cleanupArchiveStaging(directory: File, createdBefore: Long) {
        val root = directory.canonicalFile
        val uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        val stagingName = Regex("(?:backup|legacy)-$uuid")
        val candidateName = Regex("candidate-$uuid\\.db(?:-(?:wal|shm|journal))?")
        // Project export temp files (ProjectWorkbookExport) a killed process left in the cache root.
        val exportName = Regex("project-$uuid(?:\\.zip|-verify\\.xlsx|\\.xlsx(?:-(?:overflow-$uuid\\.jsonl|sheet\\d+-$uuid\\.xml))?)")
        for (file in directory.listFiles().orEmpty()) {
            if (file.lastModified() >= createdBefore || Files.isSymbolicLink(file.toPath()) || file.canonicalFile.parentFile != root) continue
            if (file.isFile && candidateName.matches(file.name)) {
                val databaseName = file.name.substringBefore(".db") + ".db"
                if (listOf("", "-wal", "-shm", "-journal").any { suffix ->
                    directory.resolve(databaseName + suffix).let { it.exists() && it.lastModified() >= createdBefore }
                }) continue
                check(file.delete()) { "Cannot remove interrupted archive validation" }
            } else if (file.isFile && exportName.matches(file.name)) {
                check(file.delete()) { "Cannot remove interrupted export file" }
            } else if (file.isDirectory && stagingName.matches(file.name)) {
                val contents = file.listFiles() ?: continue
                if (contents.any { !it.isFile || Files.isSymbolicLink(it.toPath()) || it.lastModified() >= createdBefore ||
                    it.canonicalFile.parentFile != file.canonicalFile }) continue
                contents.forEach { check(it.delete()) { "Cannot remove interrupted archive staging" } }
                check(file.delete()) { "Cannot remove interrupted archive staging" }
            }
        }
    }
    /** Makes renames in [directory] last: without it a power cut can bring a file back under the name it was written as. */
    fun syncDirectory(directory: File) {
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }
    private val unfinishedCopy = Regex("(?:copy|capture)-\\d+\\.tmp")
    /** Removes the copies an import, a restore or a photo move was still making when the app was stopped. No record ever names one. */
    fun clearUnfinishedCopies(directory: File, keep: Set<String> = emptySet()) {
        if (Files.isSymbolicLink(directory.toPath())) return
        directory.listFiles().orEmpty().filter { unfinishedCopy.matches(it.name) && it.name !in keep && it.isFile && !Files.isSymbolicLink(it.toPath()) }
            .forEach { it.delete() }
    }
    fun cleanupCameraFiles(directory: File, pendingName: String?, createdBefore: Long) {
        directory.listFiles()?.filter { it.isFile && it.length() == 0L && it.name != pendingName &&
            it.name.matches(Regex("photo-[0-9a-fA-F-]{36}\\.jpg")) && it.lastModified() < createdBefore && it.canonicalFile.parentFile == directory.canonicalFile }
            ?.forEach { check(it.delete()) { "Cannot remove interrupted photo capture" } }
    }
    fun category(name: String): String = when (name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)) {
        "dwg", "dxf", "ifc", "rvt", "dgn", "skp" -> "Survey / CAD"
        "jpg", "jpeg", "png", "webp", "gif", "heic", "bmp", "avif" -> "Site photographs"
        else -> "Miscellaneous"
    }
    const val MAX_FILE_BYTES = MAX_ATTACHMENT_BYTES
    fun copy(input: InputStream, output: OutputStream, limit: Long = MAX_FILE_BYTES): Long {
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) throw IOException("Document stream stopped returning data")
            count += read
            require(count <= limit) { "Document exceeds the $limit byte limit" }
            output.write(buffer, 0, read)
        }
        return count
    }
    fun sha256(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun safeFile(root: File, name: String): File {
        require(name.matches(Regex("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9]{1,12})?"))) { "Unsafe document storage name" }
        val file = File(root, name).canonicalFile
        require(file.parentFile == root.canonicalFile) { "Document escapes private storage" }
        return file
    }
    // Only content-checked types get a real extension; everything else exports inert.
    private val checkedExtensions = mapOf(
        "application/pdf" to "pdf", "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp",
        "text/plain" to "txt", "text/csv" to "csv", OLD_CSV_TYPE to "csv", "application/msword" to "doc", "application/vnd.ms-excel" to "xls",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    )
    fun exportExtension(mime: String) = checkedExtensions[mime] ?: "bin" // exact match: validate() only content-checks these spellings
    /** What Android 8 to 10 call a CSV file. Files added there before this was known keep it as their type. */
    const val OLD_CSV_TYPE = "text/comma-separated-values"
    const val OPAQUE_TYPE = "application/octet-stream"
    /** The type to keep a new file under. Contents that do not fit the stated type are kept as an opaque original, never decoded as that type. */
    fun storedType(file: File, stated: String): String {
        val mime = stated.substringBefore(';').trim().let { if (it == OLD_CSV_TYPE) "text/csv" else it }
        return try { validate(file, mime); mime }
            catch (_: IllegalArgumentException) { validate(file, OPAQUE_TYPE); OPAQUE_TYPE }
    }
    fun validate(file: File, mime: String) {
        require(file.length() in 1..MAX_FILE_BYTES) { "Document is empty or exceeds 250 MiB" }
        require(Regex("[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}").matches(mime)) { "Invalid document MIME type" }
        val head = file.inputStream().use { input ->
            val buffer = ByteArray(512)
            var size = 0
            while (size < buffer.size) {
                val read = input.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            buffer.copyOf(size)
        }
        fun starts(vararg bytes: Int) = head.size >= bytes.size && bytes.indices.all { head[it].toInt() and 255 == bytes[it] }
        val valid = when (mime) {
            "application/pdf" -> starts(37, 80, 68, 70, 45)
            "image/jpeg" -> starts(255, 216, 255)
            "image/png" -> starts(137, 80, 78, 71, 13, 10, 26, 10)
            "image/gif" -> String(head.take(6).toByteArray(), Charsets.US_ASCII) in setOf("GIF87a", "GIF89a")
            "image/webp" -> head.size >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WEBP"
            "text/plain", "text/csv" -> head.none { it.toInt() == 0 } && head.all { (it.toInt() and 255) >= 32 || it.toInt() in setOf(9, 10, 13) || it.toInt() < 0 }
            "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint" -> starts(208, 207, 17, 224, 161, 177, 26, 225)
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> starts(80, 75, 3, 4)
            // Opaque originals are preserved without decoding; viewing uses an installed handler.
            else -> true
        }
        require(valid) { "Unsupported document type or contents do not match $mime" }
    }
}
