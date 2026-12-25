package com.constructioncost.nativeapp.platform.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.constructioncost.nativeapp.domain.AttachmentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File

internal fun supportsLocalPreview(mime: String) = mime.startsWith("image/") || mime.startsWith("audio/") ||
    mime.startsWith("video/") || mime in setOf("text/plain", "text/csv", DocumentPolicy.OLD_CSV_TYPE)

internal fun previewText(file: File): String = file.reader(Charsets.UTF_8).use { reader ->
    val text = StringBuilder()
    val buffer = CharArray(8192)
    while (text.length < 1_048_576) {
        val count = reader.read(buffer, 0, minOf(buffer.size, 1_048_576 - text.length))
        if (count < 0) return@use text.toString()
        text.append(buffer, 0, count)
    }
    // The limit can fall inside a surrogate pair; the whole pair is left out. The read below still finds its second half.
    if (text.last().isHighSurrogate()) text.setLength(text.length - 1)
    if (reader.read() >= 0) text.append("\n\nPreview limited to the first 1 MiB of text. Export the original to read the complete file.")
    text.toString()
}

internal const val PREVIEW_CHUNK_LIMIT = 20_000

/** The preview's rows: each line, long ones split, and never more than the limit plus a notice. */
internal fun previewChunks(text: String): List<String> {
    val chunks = text.lineSequence().flatMap { line ->
        sequence {
            var start = 0
            do {
                var end = minOf(start + 4096, line.length)
                if (end < line.length && Character.isHighSurrogate(line[end - 1])) end--
                yield(line.substring(start, end))
                start = end
            } while (start < line.length)
        }
    }.take(PREVIEW_CHUNK_LIMIT + 1).toMutableList()
    if (chunks.size > PREVIEW_CHUNK_LIMIT) chunks[PREVIEW_CHUNK_LIMIT] = "Preview limited to the first 20,000 lines. Export the original to read the complete file."
    return chunks
}

internal fun previewImage(file: File, maxPixels: Long = 4_000_000L): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported image." }
    var sample = 1
    // Android 8 draws nothing for a picture with a side longer than the graphics chip takes, 4096 on small ones.
    while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > maxPixels ||
        maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("Image cannot be decoded.")
    val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    if (matrix.isIdentity) return bitmap
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        if (it !== bitmap) bitmap.recycle()
    }
}

// Originals are immutable, so the content hash and the decoded size identify a thumbnail.
private val thumbnails = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}
private val thumbnailDecoding = Dispatchers.IO.limitedParallelism(2)

/** Square crop decoded near its display size. Skips the full-file hash check that opening the original performs. */
@Composable
internal fun AttachmentThumbnail(info: AttachmentInfo, store: AttachmentStore, size: Dp, modifier: Modifier = Modifier,
    description: String? = info.name, fallback: @Composable () -> Unit) {
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val id = "${info.sha256}@$pixels"
    val image by key(id) { produceState(thumbnails[id]) {
        if (value == null) value = withContext(thumbnailDecoding) {
            runCatching { previewImage(store.fileFor(info), 4L * pixels * pixels).asImageBitmap() }.getOrNull()
        }?.also { thumbnails.put(id, it) }
    } }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        image?.let { Image(it, description, Modifier.matchParentSize(), contentScale = ContentScale.Crop) } ?: fallback()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentPreviewScreen(info: AttachmentInfo, store: AttachmentStore, back: () -> Unit, external: () -> Unit) {
    BackHandler(onBack = back)
    var bitmap by remember(info.id) { mutableStateOf<Bitmap?>(null) }
    var chunks by remember(info.id) { mutableStateOf<List<String>?>(null) }
    var file by remember(info.id) { mutableStateOf<File?>(null) }
    var error by remember(info.id) { mutableStateOf<String?>(null) }
    var zoom by rememberSaveable(info.id) { mutableFloatStateOf(1f) }
    val media = info.mimeType.startsWith("audio/") || info.mimeType.startsWith("video/")
    LaunchedEffect(info.id) {
        try {
            val preview = withContext(Dispatchers.IO) {
                val verified = store.verifiedFile(info)
                Triple(verified, if (!media && info.mimeType.startsWith("image/")) previewImage(verified) else null,
                    if (!media && !info.mimeType.startsWith("image/")) previewChunks(previewText(verified)) else null)
            }
            file = preview.first; bitmap = preview.second; chunks = preview.third
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "This file cannot be opened. Try opening it with another installed app." }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(info.name) }, navigationIcon = { TextButton(back) { Text("Back") } },
        actions = { TextButton(external) { Text("Open with") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (media) {
                if (file == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                file?.let { LocalMediaPreview(info, it) { error = "This media cannot be played. Try opening it with another installed app." } }
            } else if (bitmap == null && chunks == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            bitmap?.let { image ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({ zoom = (zoom - .5f).coerceAtLeast(1f) }, enabled = zoom > 1f) { Text("Zoom out") }
                    Text("${(zoom * 100).toInt()}%")
                    TextButton({ zoom = (zoom + .5f).coerceAtMost(4f) }, enabled = zoom < 4f) { Text("Zoom in") }
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val imageWidth = maxWidth * zoom
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                        Image(image.asImageBitmap(), info.name, Modifier.width(imageWidth))
                    }
                }
            }
            chunks?.let { rows ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    items(rows.size) { index -> Text(rows[index]) }
                }
            }
        }
    }
}

@Composable
private fun LocalMediaPreview(info: AttachmentInfo, file: File, failed: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var view by remember(info.id) { mutableStateOf<VideoView?>(null) }
    Text("Use the playback controls to play or pause. Playback pauses when the app moves to the background.", Modifier.padding(16.dp))
    AndroidView(factory = { context -> VideoView(context).apply {
        setMediaController(MediaController(context).also { it.setAnchorView(this) })
        setOnErrorListener { _, _, _ -> failed(); true }
        setOnPreparedListener { controller ->
            controller.setScreenOnWhilePlaying(info.mimeType.startsWith("video/"))
            seekTo(1)
        }
        setVideoURI(Uri.fromFile(file))
        view = this
    } }, modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 420.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton({ view?.start() }) { Text("Play") }
        TextButton({ view?.pause() }) { Text("Pause") }
        TextButton({ view?.seekTo(0) }) { Text("Restart") }
    }
    DisposableEffect(lifecycle, info.id) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) view?.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); view?.stopPlayback() }
    }
}
