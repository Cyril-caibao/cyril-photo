// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.models

import android.content.Context
import android.util.Log
import app.concat.editor.api.ModelInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The caption model that ships inside the APK: Whisper's multilingual Base
 * model (the engine's own `base`, sha256 60ed5bc3...fba2efe), bundled for
 * Chinese captions so they need no download.
 *
 * The engine only loads a model file from its data folder, so the asset is
 * copied once to `<app data>/app.concat.editor/whisper-models/ggml-base.bin`
 * - the exact place `models.download` would have put it. The engine then
 * reports `base` as downloaded; [merge] swaps that row for this one, and
 * [engineId] maps the row's id back to `base` for `captions.transcribe`.
 */
object BuiltinChineseModel {
    /** The id the caption UI knows this model by. */
    const val ID = "zh"

    /** The engine model whose weights are bundled. */
    const val ENGINE_ID = "base"

    /** Where the weights live in the APK's assets. */
    const val ASSET = "models/ggml-base.bin"

    const val FILE_NAME = "ggml-base.bin"

    /** The exact size and digest of the bundled file. */
    const val SIZE_BYTES = 147_951_465L
    const val SHA256 = "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe"

    private const val TAG = "concat-models"
    private const val COPY_BUFFER = 1 shl 20

    private val lock = Mutex()

    /** The row shown in the caption model picker and in Settings. Built in: nothing to download. */
    val info = ModelInfo(
        id = ID,
        label = "Chinese (Built-in)",
        blurb = "Bundled Chinese speech recognition. Nothing to download.",
        family = "",
        englishOnly = false,
        sizeBytes = 0,
        downloaded = true,
    )

    fun isBuiltin(id: String?): Boolean = id == ID

    /** What `captions.transcribe` should call the model in the engine's vocabulary. */
    fun engineId(id: String): String = if (id == ID) ENGINE_ID else id

    /** Where the engine expects the weights: `<files>/app.concat.editor/whisper-models/ggml-base.bin`. */
    fun file(context: Context): File =
        File(context.filesDir, "app.concat.editor/whisper-models/$FILE_NAME")

    /** Whether the whole file is already in place. */
    fun isInstalled(context: Context): Boolean {
        val file = file(context)
        return file.isFile && file.length() == SIZE_BYTES
    }

    /**
     * Copies the bundled weights into the engine's models folder once, off
     * the main thread. Safe to call from anywhere and as often as wanted:
     * callers wait on one another and a finished copy returns at once.
     * False when the asset is missing or the copy failed (the ordinary
     * downloadable models stay available then).
     */
    suspend fun ensureInstalled(context: Context): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (isInstalled(context)) return@withContext true
            val target = file(context)
            val partial = File(target.parentFile, "$FILE_NAME.part")
            try {
                target.parentFile?.mkdirs()
                context.assets.open(ASSET).use { input ->
                    partial.outputStream().use { output -> input.copyTo(output, COPY_BUFFER) }
                }
                if (partial.length() != SIZE_BYTES) {
                    Log.w(TAG, "bundled model is ${partial.length()} bytes, expected $SIZE_BYTES")
                    partial.delete()
                    return@withContext false
                }
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) {
                    Log.w(TAG, "could not move bundled model into ${target.absolutePath}")
                    partial.delete()
                    return@withContext false
                }
                Log.i(TAG, "bundled Chinese model installed at ${target.absolutePath}")
                true
            } catch (error: Exception) {
                Log.w(TAG, "could not install the bundled Chinese model", error)
                partial.delete()
                false
            }
        }
    }

    /**
     * The engine's transcriber rows with the bundled model added: it takes
     * the place of `base` (whose file it is), first in the list so a fresh
     * Chinese install picks it without a download.
     */
    fun merge(transcribers: List<ModelInfo>): List<ModelInfo> =
        listOf(info) + transcribers.filterNot { it.id == ENGINE_ID }
}