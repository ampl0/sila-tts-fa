package app.sila.tts.model

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Owns model folders in app storage:
 *   files/model-phonon/          Mini (Phonon layout)
 *   files/model-onnx-mini/       Mini ONNX (precision subfolders int8/int4/fp16/fp32)
 *   files/model-onnx-lite/       Lite ONNX
 *   files/voices-custom/         user voice prompts + meta (see VoicesActivity)
 *   files/lexicon.csv            custom word bank
 *   files/history/               saved utterances
 * Download = fetch zip from GitHub Release pack, verify SHA-256, unzip to staging, swap.
 * Local import = SAF folder copy (upstream FolderImport pattern) or zip file pick.
 */
class ModelManager(private val context: Context) {

    val phononDir: File get() = File(context.filesDir, "model-phonon")
    fun onnxDir(variant: String): File = File(context.filesDir, "model-onnx-$variant")
    val customVoicesDir: File get() = File(context.filesDir, "voices-custom").apply { mkdirs() }
    val historyDir: File get() = File(context.filesDir, "history").apply { mkdirs() }
    val lexiconFile: File get() = File(context.filesDir, "lexicon.csv")

    // --- presence checks (cheap, file-based; no native load) ---

    fun phononMissing(dir: File = phononDir): String? {
        if (!File(dir, "config.json").isFile) return "config.json"
        if (!File(dir, "tokenizer.json").isFile) return "tokenizer.json"
        if (!File(dir, "model.q8.gguf").isFile && !File(dir, "model.safetensors").isFile) {
            return "model.safetensors"
        }
        return null
    }

    fun isPhononInstalled(): Boolean = phononMissing() == null

    fun onnxMissing(variant: String, precision: String): String? {
        val base = onnxDir(variant)
        val sub = File(base, "onnx-$precision")
        val d = if (sub.isDirectory) sub else base
        for (f in listOf("flow_lm_kv.onnx", "flow_net.onnx", "mimi_decoder.onnx", "text_conditioner.onnx")) {
            if (!File(d, f).isFile) return f
        }
        if (!File(base, "tts_constants.bin").isFile && !File(d, "tts_constants.bin").isFile) return "tts_constants.bin"
        return null
    }

    fun isOnnxInstalled(variant: String, precision: String): Boolean = onnxMissing(variant, precision) == null

    /** Precomputed Phonon voices shipped with the pack (file stem names). */
    fun phononVoices(): List<String> {
        val vd = File(phononDir, "voices")
        if (!vd.isDirectory) return emptyList()
        return vd.listFiles { f -> f.name.endsWith(".safetensors") }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()
    }

    /** ONNX precomputed voice embeddings (*.emb.bin stems) in a variant pack. */
    fun onnxVoices(variant: String): List<String> {
        val vd = File(onnxDir(variant), "voices")
        if (!vd.isDirectory) return emptyList()
        return vd.listFiles { f -> f.name.endsWith(".emb.bin") }?.map { it.name.removeSuffix(".emb.bin") }?.sorted() ?: emptyList()
    }

    fun tokenizerJsonPhonon(): File = File(phononDir, "tokenizer.json")
    fun tokenizerJsonOnnx(variant: String): File {
        val f = File(onnxDir(variant), "tokenizer.json")
        return if (f.isFile) f else File(onnxDir(variant), "tokenizer-config/tokenizer.json")
    }

    fun dirSizeMb(dir: File): Long {
        if (!dir.exists()) return 0
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total / (1024 * 1024)
    }

    // --- download ---

    fun interface Progress { fun onProgress(downloadedBytes: Long, totalBytes: Long) }

    /** Blocking; call off the main thread. Returns true on verified install. */
    fun downloadPack(pack: Pack, progress: Progress? = null): Boolean {
        val tmpZip = File(context.cacheDir, pack.fileName)
        tmpZip.parentFile?.mkdirs()
        val url = URL(PackCatalog.url(pack))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("User-Agent", "SilaTTS/1.0 Android")
        }
        conn.inputStream.use { input ->
            FileOutputStream(tmpZip).use { out ->
                val buf = ByteArray(256 * 1024)
                var total = 0L
                var read: Int
                val len = conn.contentLengthLong
                while (input.read(buf).also { read = it } > 0) {
                    out.write(buf, 0, read)
                    total += read
                    progress?.onProgress(total, len)
                }
            }
        }
        if (!pack.sha256.startsWith("__") && sha256(tmpZip) != pack.sha256) {
            Log.e(TAG, "sha256 mismatch for ${pack.id}")
            tmpZip.delete()
            return false
        }
        val dest = when {
            pack.kind == "phonon" -> phononDir
            pack.id == "voices-extra" -> onnxDir("mini") // extra .emb.bin voices merge into mini pack
            else -> onnxDir(pack.variant)
        }
        installZip(tmpZip, dest, merge = pack.id == "voices-extra")
        tmpZip.delete()
        return true
    }

    fun installZip(zip: File, dest: File, merge: Boolean = false) {
        val staging = File(context.filesDir, dest.name + ".staging")
        staging.deleteRecursively(); staging.mkdirs()
        unzipGuarded(zip, staging)
        // Pak zips may wrap files in a top folder (e.g. model/…). Unwrap single-dir packs.
        val payload = unwrapSingleDir(staging)
        if (merge) {
            copyTree(payload, dest)
        } else {
            synchronized(this) {
                dest.deleteRecursively()
                if (!payload.renameTo(dest)) { copyTree(payload, dest) }
            }
        }
        staging.deleteRecursively()
    }

    private fun unwrapSingleDir(dir: File): File {
        val kids = dir.listFiles()?.toList() ?: return dir
        if (kids.size == 1 && kids[0].isDirectory) {
            val inner = kids[0]
            val names = inner.list()?.toSet() ?: emptySet()
            val looksModel = names.any { it in setOf("config.json", "model.safetensors", "onnx-int8", "onnx-int4", "flow_lm_kv.onnx", "voices") }
            if (looksModel) return inner
        }
        return dir
    }

    private fun copyTree(src: File, dst: File) {
        src.walkTopDown().forEach { f ->
            val rel = f.relativeTo(src)
            val to = File(dst, rel.path)
            if (f.isDirectory) to.mkdirs()
            else { to.parentFile?.mkdirs(); f.inputStream().use { i -> to.outputStream().use { i.copyTo(it) } } }
        }
    }

    fun unzipGuarded(zip: File, dest: File) {
        val destRoot = dest.canonicalPath
        ZipInputStream(FileInputStream(zip)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val out = File(dest, entry.name)
                if (!out.canonicalPath.startsWith(destRoot)) { zis.nextEntry; continue }
                if (entry.isDirectory) out.mkdirs()
                else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zis.copyTo(it) }
                }
                zis.nextEntry.also { entry = it }
            }
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(256 * 1024)
            var r: Int
            while (input.read(buf).also { r = it } > 0) md.update(buf, 0, r)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // --- SAF local import ---

    /**
     * Copy a picked model folder (ACTION_OPEN_DOCUMENT_TREE) into [dest].
     * [keepNames] at top level; [keepFolders] one level deep (e.g. "voices").
     */
    fun importFolder(tree: Uri, dest: File, keepNames: Set<String>, keepFolders: Set<String> = emptySet(), progress: (String) -> Unit = {}) {
        fun children(id: String): Map<String, Pair<String, Boolean>> {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            val out = mutableMapOf<String, Pair<String, Boolean>>()
            context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) out[c.getString(1)] = c.getString(2) to (c.getString(2) == Document.MIME_TYPE_DIR)
            }
            return out
        }
        fun copy(id: String, to: File) {
            progress(to.name)
            to.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
                ?: error("cannot read ${to.name}")
            input.use { from -> to.outputStream().use { from.copyTo(it, 1 shl 20) } }
        }
        val staging = File(context.filesDir, dest.name + ".staging")
        staging.deleteRecursively(); staging.mkdirs()
        try {
            val root = children(DocumentsContract.getTreeDocumentId(tree))
            for ((name, entry) in root) {
                val (id, isDir) = entry
                if (!isDir && name in keepNames) copy(id, File(staging, name))
                else if (isDir && name in keepFolders) {
                    for ((child, inner) in children(id)) {
                        if (!inner.second && '/' !in child) copy(inner.first, File(staging, "$name/$child"))
                    }
                }
            }
            synchronized(this) {
                dest.deleteRecursively()
                check(staging.renameTo(dest)) { "could not move imported model into place" }
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    companion object { private const val TAG = "SilaModels" }
}
