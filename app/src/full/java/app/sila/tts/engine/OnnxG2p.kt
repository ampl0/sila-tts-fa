package app.sila.tts.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer

/**
 * Optional user-supplied ONNX grapheme-to-phoneme model (seq2seq, greedy decode).
 *
 * Folder (app files/g2p/, importable via file manager / adb):
 *   encoder.onnx   inputs: input_ids int64[1,T] (+ attention_mask int64[1,T] if declared)
 *                  outputs: last_hidden_state (any float tensor) — actually the export may
 *                  instead expose encoder outputs tuple; we feed encoder outputs positionally
 *                  into decoder input "encoder_hidden_states" when the decoder declares it.
 *   decoder.onnx   inputs: decoder_input_ids int64[1,S] (+ encoder_hidden_states if declared,
 *                          + encoder_attention_mask if declared)
 *                  outputs: logits float[1,S,V] (first output)
 *   vocab.txt      one token per line; line index = token id. Tokens are single codepoints
 *                  (Persian letters) or pieces; "▁" means word boundary.
 *   config.json    optional {"bos_id":1,"eos_id":2,"pad_id":0,"unk_id":0}
 *
 * This is the contract a persian-g2p-tiny (ByT5) export must be converted to —
 * see docs/G2P-AND-LEXICON.md. pronounceText() replaces each whitespace token
 * with the model's output when the output is non-empty Persian text; otherwise
 * the original token is kept. Loaded reflectively by SynthPipeline, so the
 * tiny flavor simply has no custom G2P.
 */
class OnnxG2p(private val dir: File) {

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions()
    private val encoder: OrtSession
    private val decoder: OrtSession
    private val vocab: List<String>
    private val tokenToId: Map<String, Int>
    private val bosId: Long
    private val eosId: Long
    private val padId: Long
    private val unkId: Long

    init {
        val encFile = File(dir, "encoder.onnx")
        val decFile = File(dir, "decoder.onnx")
        require(encFile.isFile && decFile.isFile) { "encoder.onnx/decoder.onnx missing in ${dir.absolutePath}" }
        opts.setIntraOpNumThreads(1)
        encoder = env.createSession(encFile.absolutePath, opts)
        decoder = env.createSession(decFile.absolutePath, opts)
        val vocabFile = File(dir, "vocab.txt")
        require(vocabFile.isFile) { "vocab.txt missing in g2p folder" }
        vocab = vocabFile.readLines().map { it.trimEnd('\r') }
        require(vocab.isNotEmpty()) { "vocab.txt is empty" }
        tokenToId = vocab.withIndex().associate { it.value to it.index }
        val cfgFile = File(dir, "config.json")
        val cfg = if (cfgFile.isFile) try { JSONObject(cfgFile.readText()) } catch (_: Exception) { JSONObject() } else JSONObject()
        bosId = cfg.optLong("bos_id", 1L)
        eosId = cfg.optLong("eos_id", 2L)
        padId = cfg.optLong("pad_id", 0L)
        unkId = cfg.optLong("unk_id", padId)
    }

    /** Replace every whitespace-separated token with its G2P reading when available. */
    fun pronounceText(text: String): String {
        if (text.isBlank()) return text
        return text.split(Regex("(?<=\\s)|(?=\\s)")).joinToString("") { tok ->
            if (tok.isBlank()) tok else pronounceWord(tok) ?: tok
        }
    }

    fun pronounceWord(word: String): String? {
        // strip surrounding punctuation we should not feed to G2P
        val lead = word.takeWhile { !it.isLetterOrDigit() }
        val trailAll = word.takeLastWhile { !it.isLetterOrDigit() }
        val trail = if (lead.length + trailAll.length < word.length) trailAll else ""
        val core = word.removePrefix(lead).removeSuffix(trail)
        if (core.isEmpty()) return null
        return try {
            val out = decode(core)
            if (out.isBlank() || out == core) null else lead + out + trail
        } catch (t: Throwable) {
            Log.w(TAG, "g2p failed for '$core': ${t.message}")
            null
        }
    }

    private fun encodeInput(word: String): LongArray {
        val ids = ArrayList<Long>()
        ids += bosId
        for (cp in word.codePoints().toArray()) {
            val ch = String(Character.toChars(cp))
            ids += (tokenToId[ch] ?: unkId.toInt()).toLong()
        }
        ids += eosId
        return LongArray(ids.size) { ids[it] }
    }

    private fun decode(word: String): String {
        val inputIds = encodeInput(word)
        val encInputs = HashMap<String, OnnxTensor>()
        val encNames = encoder.inputNames
        val idsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), longArrayOf(1, inputIds.size.toLong()))
        encInputs[if ("input_ids" in encNames) "input_ids" else encNames.first()] = idsTensor
        var maskTensor: OnnxTensor? = null
        if ("attention_mask" in encNames) {
            maskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(inputIds.size) { 1L }), longArrayOf(1, inputIds.size.toLong()))
            encInputs["attention_mask"] = maskTensor
        }
        val encOut = encoder.run(encInputs)
        val hidden = encOut.get(0).get() as? OnnxTensor
        idsTensor.close(); maskTensor?.close()

        val decNames = decoder.inputNames
        val generated = mutableListOf<Long>()
        var current = longArrayOf(bosId)
        val maxLen = (word.length * 3 + 8).coerceIn(8, 64)
        for (step in 0 until maxLen) {
            val inputs = HashMap<String, OnnxTensor>()
            val curTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(current), longArrayOf(1, current.size.toLong()))
            inputs[if ("decoder_input_ids" in decNames) "decoder_input_ids" else decNames.first()] = curTensor
            var encHiddenTensor: OnnxTensor? = null
            if ("encoder_hidden_states" in decNames && hidden != null) {
                // Re-wrap encoder output values with its shape (session output already a tensor)
                encHiddenTensor = hidden
                inputs["encoder_hidden_states"] = encHiddenTensor
            }
            var encMaskTensor: OnnxTensor? = null
            if ("encoder_attention_mask" in decNames) {
                encMaskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(inputIds.size) { 1L }), longArrayOf(1, inputIds.size.toLong()))
                inputs["encoder_attention_mask"] = encMaskTensor
            }
            val result = decoder.run(inputs)
            val logits = result.get(0).get() as OnnxTensor
            val info = logits.info as ai.onnxruntime.TensorInfo
            val shape = info.shape
            val vocabSize = if (shape.size >= 3) shape[2].toInt() else 0
            val buf = logits.floatBuffer
            if (vocabSize <= 0 || buf.remaining() < vocabSize) {
                curTensor.close(); encMaskTensor?.close()
                break
            }
            // argmax over last position
            val offset = buf.remaining() - vocabSize
            var bestId = 0; var bestVal = Float.NEGATIVE_INFINITY
            for (v in 0 until vocabSize) {
                val x = buf.get(offset + v)
                if (x > bestVal) { bestVal = x; bestId = v }
            }
            curTensor.close(); encMaskTensor?.close()
            if (bestId.toLong() == eosId) break
            generated += bestId.toLong()
            current += bestId.toLong()
        }
        try { encOut.close() } catch (_: Exception) { }
        val sb = StringBuilder()
        for (id in generated) {
            if (id == bosId || id == eosId || id == padId) continue
            val tok = vocab.getOrNull(id.toInt()) ?: continue
            when {
                tok.startsWith("<") && tok.endsWith(">") -> continue
                tok == "▁" -> sb.append(' ')
                else -> sb.append(tok)
            }
        }
        return sb.toString().trim()
    }

    companion object { private const val TAG = "SilaG2P" }
}
