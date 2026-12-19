// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.concat.editor.api.AppliedEffect
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ConcatApi
import app.concat.editor.api.ProjectView
import app.concat.editor.api.Commands
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The picture a tile previews: a short, low-quality copy of the selected
 * clip (three seconds, low resolution, low frame rate, JPEG frames) that a
 * package can be drawn on without touching the project.
 */
data class PreviewSource(
    /** The file the engine reads; [REFERENCE_FILE] is the built-in still. */
    val file: String,
    val sourceIn: Double,
    val duration: Double,
    val width: Int,
    val height: Int,
    val isImage: Boolean,
    val key: String,
)

/** One tile's frames: filled a frame at a time as they are drawn. */
class PreviewFrames internal constructor(val key: String) {
    val bitmaps = mutableStateListOf<ImageBitmap>()
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
}

/**
 * Draws each effect/filter package on the clip's own footage for the
 * catalogue tiles (#914). The engine has no "render this package on a
 * still" call, so a throw-away project holds the three-second excerpt and
 * every package is rendered through `preview.frame` on it:
 *
 *  1. copy nothing - `media.import` only references the source file;
 *     the excerpt is trimmed to three seconds in a 144px, 12 fps project
 *     (the "compressed" preview), so renders are small and quick;
 *  2. for a package, set the excerpt clip's chain to just that package
 *     and ask for ten frames across the three seconds, re-encoded as small
 *     JPEGs into the cache; the result is an animated tile;
 *  3. the scratch project is closed and deleted a moment after the panel
 *     closes, and every finished package stays in the frame cache.
 */
class CataloguePreviewer(private val context: Context, private val api: ConcatApi, private val scope: CoroutineScope) {
    private val root = File(context.cacheDir, "catalogue-previews")
    private val framesRoot = File(root, "frames")
    private val scratchRoot = File(root, "scratch").apply { mkdirs() }

    private val mutex = Mutex()
    private val holders = object : LinkedHashMap<String, PreviewFrames>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreviewFrames>?) = size > MAX_HOLDERS
    }

    private var scratch: Scratch? = null
    @Volatile private var activeSheets = 0
    private val pendingJobs = AtomicInteger(0)
    private var cleanupJob: Job? = null

    private data class Scratch(
        val path: String,
        val clipId: String,
        val width: Int,
        val height: Int,
        val sourceKey: String,
        val duration: Double,
    )

    init {
        // A previous run may have died with its scratch project open: its
        // folder is cache only, and the recents list drops vanished folders.
        runCatching { scratchRoot.deleteRecursively() }
        scratchRoot.mkdirs()
        framesRoot.mkdirs()
    }

    /** The panel showing the tiles is on screen: keep the scratch project alive. */
    fun sheetOpened() {
        activeSheets += 1
        cleanupJob?.cancel()
        cleanupJob = null
    }

    /** The panel closed: once queued work drains, drop the scratch project. */
    fun sheetClosed() {
        activeSheets = (activeSheets - 1).coerceAtLeast(0)
        if (activeSheets == 0) scheduleCleanup()
    }

    /**
     * The frames for [pkgId] on [source], starting the render on first ask.
     * A null [pkgId] means "no package" - the plain excerpt. Kinds with no
     * picture preview (audio, transitions) return null and keep the flat tile.
     */
    fun frames(source: PreviewSource?, pkgId: String?, kind: String): PreviewFrames? {
        if (source == null) return null
        if (kind != "effect" && kind != "filter" && kind != "none") return null
        val key = "${source.key}|${pkgId ?: "none"}"
        var found: PreviewFrames? = null
        var fresh = false
        synchronized(holders) {
            found = holders[key]
            if (found == null) {
                found = PreviewFrames(key)
                holders[key] = found!!
                fresh = true
            }
        }
        val target = found!!
        if (fresh) {
            pendingJobs.incrementAndGet()
            scope.launch(Dispatchers.IO) { render(target, source, pkgId) }
        }
        return target
    }

    private suspend fun render(holder: PreviewFrames, source: PreviewSource, pkgId: String?) {
        try {
            val dir = File(framesRoot, hash(source.key)).let { File(it, (pkgId ?: "none").replace('.', '_')) }
            dir.mkdirs()
            val files = (0 until FRAME_COUNT).map { File(dir, "f$it.jpg") }
            if (files.all { it.isFile && it.length() > 0L }) {
                for (file in files) decode(file)?.let { add(holder, it) }
                finish(holder)
                return
            }
            mutex.withLock {
                val pane = ensureScratch(source)
                api.apply(pane.path, Commands.setChain(pane.clipId, "videoEffects", pkgChain(pkgId)))
                for (i in 0 until FRAME_COUNT) {
                    val out = files[i]
                    if (!(out.isFile && out.length() > 0L)) {
                        val png = File(dir, "f$i.png")
                        try {
                            api.previewFrameTo(pane.path, frameTime(i, pane.duration), png.absolutePath, pane.width, pane.height)
                            compress(png, out)
                        } finally {
                            png.delete()
                        }
                    }
                    decode(out)?.let { add(holder, it) } ?: error("frame $i would not decode")
                }
            }
            finish(holder)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "catalogue preview failed for ${holder.key}", error)
            withContext(Dispatchers.Main) {
                holder.failed = true
                holder.loading = false
            }
        } finally {
            if (pendingJobs.decrementAndGet() <= 0 && activeSheets == 0) scheduleCleanup()
        }
    }

    private fun pkgChain(pkgId: String?): List<org.json.JSONObject> =
        if (pkgId == null) emptyList() else listOf(AppliedEffect.fresh(pkgId))

    /** Calls the main thread to touch snapshot state. */
    private suspend fun add(holder: PreviewFrames, image: ImageBitmap) {
        withContext(Dispatchers.Main) {
            holder.bitmaps.add(image)
            holder.loading = false
        }
    }

    private suspend fun finish(holder: PreviewFrames) {
        withContext(Dispatchers.Main) { holder.loading = false }
    }

    /** The first frame is taken almost at the clip's start so effects that flash on entry show. */
    private fun frameTime(index: Int, duration: Double): Double {
        val span = (duration - 0.04).coerceAtLeast(0.02)
        return 0.02 + span * index / (FRAME_COUNT - 1)
    }

    private suspend fun ensureScratch(source: PreviewSource): Scratch {
        scratch?.let { if (it.sourceKey == source.key) return it }
        closeScratch()
        val aspect = source.width.toFloat() / source.height.coerceAtLeast(1).toFloat()
        val long = PREVIEW_SIDE
        var w = if (aspect >= 1f) long else (long * aspect).roundToInt()
        var h = if (aspect >= 1f) (long / aspect).roundToInt() else long
        w = (w.coerceIn(16, long) and -2).coerceAtLeast(16)
        h = (h.coerceIn(16, long) and -2).coerceAtLeast(16)
        val file = when {
            source.file.startsWith(REFERENCE_PREFIX) -> {
                val still = File(root, "reference.jpg")
                if (!still.isFile) {
                    context.assets.open(REFERENCE_ASSET).use { input -> still.outputStream().use { input.copyTo(it) } }
                }
                still.absolutePath
            }
            else -> source.file
        }
        val baseName = "pv-${System.nanoTime()}"
        val path = api.createProject(scratchRoot.absolutePath, baseName, w, h, PREVIEW_FPS)
        try {
            var view: ProjectView = api.import(path, file)
            val media = view.media.lastOrNull { it.path == file } ?: view.media.lastOrNull() ?: error("no media after import")
            view = api.apply(path, Commands.addClipsInSequence(listOf(media.id), 0.0))
            var clip: Clip = view.clips.lastOrNull() ?: error("no clip after add")
            val clipId = clip.id
            if (!source.isImage && source.sourceIn > 0.005) {
                view = api.apply(path, Commands.trimClip(clipId, "start", source.sourceIn, ripple = true))
                clip = view.clips.first { it.id == clipId }
            }
            if (clip.duration > source.duration + 0.005) {
                view = api.apply(path, Commands.trimClip(clipId, "end", -(clip.duration - source.duration), ripple = false))
                clip = view.clips.first { it.id == clipId }
            }
            val pane = Scratch(path, clipId, w, h, source.key, clip.duration.coerceAtLeast(0.1))
            scratch = pane
            return pane
        } catch (error: Exception) {
            runCatching { api.close(path, false) }
            File(path).deleteRecursively()
            throw error
        }
    }

    private suspend fun closeScratch() {
        val pane = scratch ?: return
        scratch = null
        runCatching { api.close(pane.path, false) }
        File(pane.path).deleteRecursively()
    }

    private fun scheduleCleanup() {
        cleanupJob?.cancel()
        cleanupJob = scope.launch {
            delay(CLEANUP_DELAY_MS)
            mutex.withLock {
                if (activeSheets == 0 && pendingJobs.get() == 0) closeScratch()
            }
        }
    }

    /** Writes the frame as a small JPEG: the compressed picture every tile loops. */
    private fun compress(png: File, jpeg: File) {
        val bitmap = BitmapFactory.decodeFile(png.absolutePath) ?: error("${png.name} would not decode")
        try {
            val scratchFile = File(jpeg.parentFile, jpeg.name + ".part")
            scratchFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            if (!scratchFile.renameTo(jpeg)) {
                scratchFile.copyTo(jpeg, overwrite = true)
                scratchFile.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(file: File): ImageBitmap? =
        runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()

    private fun hash(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "CataloguePreview"
        /** Long side of the compressed preview, in pixels. */
        const val PREVIEW_SIDE = 144
        /** Low frame rate of the excerpt project. */
        const val PREVIEW_FPS = 12
        /** Ten frames over the three seconds: 3.3 fps, looped in the tile. */
        const val FRAME_COUNT = 10
        /** How long each frame shows in the tile; ten frames make the three-second loop. */
        const val FRAME_MILLIS = 333L
        private const val JPEG_QUALITY = 58
        private const val MAX_HOLDERS = 20
        private const val CLEANUP_DELAY_MS = 2500L

        /** The fallback footage when no picture clip is selected: the desktop's reference card. */
        const val REFERENCE_PREFIX = "asset:"
        const val REFERENCE_ASSET = "catalogue_still.jpg"
        const val REFERENCE_FILE = REFERENCE_PREFIX + REFERENCE_ASSET
        const val REFERENCE_SIDE = 720
    }
}

private fun previewKey(file: String, sourceIn: Double, duration: Double, width: Int, height: Int, isImage: Boolean): String {
    val raw = listOf(file, sourceIn.toString(), duration.toString(), width.toString(), height.toString(), isImage.toString()).joinToString("|")
    val bytes = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
    return bytes.take(10).joinToString("") { "%02x".format(it) }
}

/**
 * The three-second excerpt for the tiles: the selected picture clip's
 * source from its in-point, or the built-in reference still when there is
 * no picture clip to take one from.
 */
fun previewSourceFor(view: ProjectView?, clip: Clip?): PreviewSource {
    if (view != null && clip != null) {
        val media = view.mediaOf(clip)
        val path = media?.path.orEmpty()
        if (path.isNotBlank() && File(path).isFile && (clip.kind == ClipKind.Video || clip.kind == ClipKind.Image)) {
            val width = media?.width?.takeIf { it > 0 } ?: 1080
            val height = media?.height?.takeIf { it > 0 } ?: 1920
            val speed = clip.speed.takeIf { it > 0.01 } ?: 1.0
            val duration = if (clip.kind == ClipKind.Image) 3.0 else (clip.duration * speed).coerceAtMost(3.0)
            if (duration >= 0.2) {
                val sourceIn = if (clip.kind == ClipKind.Image) 0.0 else clip.sourceStart.coerceAtLeast(0.0)
                val isImage = clip.kind == ClipKind.Image
                return PreviewSource(path, sourceIn, duration, width, height, isImage, previewKey(path, sourceIn, duration, width, height, isImage))
            }
        }
    }
    return PreviewSource(
        CataloguePreviewer.REFERENCE_FILE, 0.0, 3.0,
        CataloguePreviewer.REFERENCE_SIDE, CataloguePreviewer.REFERENCE_SIDE, true,
        previewKey(CataloguePreviewer.REFERENCE_FILE, 0.0, 3.0, CataloguePreviewer.REFERENCE_SIDE, CataloguePreviewer.REFERENCE_SIDE, true),
    )
}

/**
 * The frame a tile shows now: the frames that exist loop at
 * [CataloguePreviewer.FRAME_MILLIS] each (ten frames make the three-second
 * loop); one frame is simply shown still until the rest arrive.
 */
@Composable
fun rememberPreviewFrame(frames: PreviewFrames?): ImageBitmap? {
    val list = frames?.bitmaps
    val count = list?.size ?: 0
    var index by remember(frames?.key) { mutableIntStateOf(0) }
    LaunchedEffect(frames?.key, count) {
        if (count <= 1) {
            index = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(CataloguePreviewer.FRAME_MILLIS)
            index = (index + 1) % count
        }
    }
    return if (list != null && count > 0) list[index.coerceIn(0, count - 1)] else null
}
