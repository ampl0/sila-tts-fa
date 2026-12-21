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

    /** Result of importing a pack zip: detected kind/variant/precision + completeness. */
    data class PackImport(
        val kind: String, // "phonon" | "onnx" | "voices" | "unknown"
        val variant: String, // "mini" | "lite"
        val precision: String, // "int8" | "int4" | "fp16" | "fp32"
        val dest: File,
        val missing: String?,
    )

    /**
     * Install a pack zip by inspecting its contents (not by file name):
     * Phonon (config.json + model.safetensors) -> model-phonon/;
     * ONNX (flow_lm_kv.onnx) -> model-onnx-mini|lite/ with variant from
     * manifest.json / folder name / constants size, precision from the
     * onnx-<precision> folder; voices-only zips merge into the mini pack.
     * Returns what was detected and whether anything required is missing.
     */
    fun installPackZip(zip: File): PackImport {
        val names = ArrayList<String>()
        var manifestText = ""
        var constantsSize = -1L
        java.util.zip.ZipFile(zip).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                names += e.name
                if (e.name.endsWith("manifest.json")) {
                    manifestText = zf.getInputStream(e).readBytes().decodeToString()
                }
                if (e.name.endsWith("tts_constants.bin")) constantsSize = e.size
            }
        }
        val joined = names.joinToString("\n")
        val isVoicesOnly = names.isNotEmpty() && names.all { it.endsWith(".emb.bin") }
        val isPhonon = names.any { it == "config.json" || it.endsWith("/config.json") } &&
            names.any { it.endsWith("model.safetensors") || it.endsWith("model.q8.gguf") }
        val isOnnx = names.any { it.contains("flow_lm_kv.onnx") }
        val variant = when {
            manifestText.contains("cilla-lite") -> "lite"
            names.any { it.contains("lite", ignoreCase = true) } -> "lite"
            constantsSize > 100_000L -> "lite"
            else -> "mini"
        }
        val precision = when {
            joined.contains("onnx-int4") -> "int4"
            joined.contains("onnx-fp32") -> "fp32"
            joined.contains("onnx-fp16") -> "fp16"
            else -> "int8"
        }
        return when {
            isVoicesOnly -> {
                val dest = onnxDir("mini")
                installZip(zip, dest, merge = true)
                PackImport("voices", "mini", precision, dest, onnxMissing("mini", "int8"))
            }
            isPhonon -> {
                installZip(zip, phononDir)
                PackImport("phonon", "mini", precision, phononDir, phononMissing())
            }
            isOnnx -> {
                val dest = onnxDir(variant)
                installZip(zip, dest)
                PackImport("onnx", variant, precision, dest, onnxMissing(variant, precision))
            }
            else -> PackImport("unknown", variant, precision, phononDir, "config.json / onnx/flow_lm_kv.onnx")
        }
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

    /** Is this catalog pack currently installed (by its own completeness check)? */
    fun isPackInstalled(pack: Pack): Boolean = when (pack.id) {
        "mini-phonon" -> isPhononInstalled()
        "mini-onnx-int8" -> isOnnxInstalled("mini", "int8")
        "lite-onnx-int8" -> isOnnxInstalled("lite", "int8")
        "voices-extra" -> onnxVoices("mini").size > 3
        else -> false
    }

    fun packDirFor(pack: Pack): File = when {
        pack.kind == "phonon" -> phononDir
        pack.variant == "lite" -> onnxDir("lite")
        else -> onnxDir("mini")
    }

    fun deletePack(pack: Pack) {
        val dir = packDirFor(pack)
        synchronized(this) {
            if (pack.id == "voices-extra") {
                // remove only the extra .emb.bin voices, keep the base mini pack
                File(dir, "voices").listFiles { f -> f.name.endsWith(".emb.bin") }
                    ?.filter { it.name.removeSuffix(".emb.bin") !in setOf("parisa", "voice1", "voice2") }
                    ?.forEach { it.delete() }
            } else {
                dir.deleteRecursively()
            }
        }
    }

    /**
     * Zip an installed pack folder into cacheDir/<rootname>.zip (same layout as the
     * release packs) so the user can access/copy/share their downloaded models —
     * app-private storage is not visible in the file manager.
     * Blocking; call off the main thread. Returns the zip file, or null if absent.
     */
    fun exportPackZip(pack: Pack): File? {
        val srcRoot = packDirFor(pack)
        if (!srcRoot.isDirectory) return null
        val rootName = when (pack.id) {
            "mini-phonon" -> "sila-mini-phonon"
            "mini-onnx-int8" -> "sila-mini-onnx"
            "lite-onnx-int8" -> "sila-lite-onnx"
            else -> "sila-voices-extra"
        }
        val out = File(context.cacheDir, "$rootName.zip")
        java.util.zip.ZipOutputStream(out.outputStream()).use { zos ->
            val prefixLen = srcRoot.absolutePath.length + 1
            srcRoot.walkTopDown().forEach { f ->
                if (f.isFile) {
                    val rel = f.absolutePath.substring(prefixLen).replace(File.separatorChar, '/')
                    val entry = java.util.zip.ZipEntry("$rootName/$rel")
                    zos.putNextEntry(entry)
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        return out
    }

    /** Human-readable storage locations (shown in the model manager dialog). */
    fun storageInfoText(): String = buildString {
        append("فونون مینی: files/model-phonon/ (${dirSizeMb(phononDir)} MB)\n")
        append("ONNX مینی: files/model-onnx-mini/ (${dirSizeMb(onnxDir("mini"))} MB)\n")
        append("ONNX لایت: files/model-onnx-lite/ (${dirSizeMb(onnxDir("lite"))} MB)\n")
        append("صداهای شخصی: files/voices-custom/\n")
        append("تاریخچه: files/history/")
    }

    companion object { private const val TAG = "SilaModels" }
}
