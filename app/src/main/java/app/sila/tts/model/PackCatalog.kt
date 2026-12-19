package app.sila.tts.model

/**
 * Downloadable model packs, hosted on GitHub Releases of ampl0/sila-tts-fa
 * (built by tools/make_model_packs.py from public sources — see docs/MODEL-CARDS.md).
 * Weights are CC BY-NC 4.0 (non-commercial). The app verifies SHA-256 before use.
 * SHA256 values are filled in at release packaging time.
 */
data class Pack(
    val id: String,
    val titleFa: String,
    val fileName: String,
    val sizeMbApprox: Int,
    val sha256: String,
    val kind: String, // "phonon" | "onnx"
    val variant: String, // "mini" | "lite"
    val precision: String, // for onnx packs
)

object PackCatalog {
    const val RELEASE_BASE =
        "https://github.com/ampl0/sila-tts-fa/releases/download/v1.0.0"

    // sha256 placeholders are replaced by tools/make_model_packs.py output before release.
    val MINI_PHONON = Pack(
        id = "mini-phonon",
        titleFa = "مینی فونون (پیشنهادی)",
        fileName = "sila-mini-phonon.zip",
        sizeMbApprox = 108,
        sha256 = "__SHA256_MINI_PHONON__",
        kind = "phonon",
        variant = "mini",
        precision = "fp32",
    )

    val MINI_ONNX_INT8 = Pack(
        id = "mini-onnx-int8",
        titleFa = "مینی ONNX — INT8 (شبیه‌سازی صدا)",
        fileName = "sila-mini-onnx-int8.zip",
        sizeMbApprox = 125,
        sha256 = "__SHA256_MINI_ONNX_INT8__",
        kind = "onnx",
        variant = "mini",
        precision = "int8",
    )

    val LITE_ONNX_INT8 = Pack(
        id = "lite-onnx-int8",
        titleFa = "لایت ONNX — INT8 (کیفیت بالاتر)",
        fileName = "sila-lite-onnx-int8.zip",
        sizeMbApprox = 300,
        sha256 = "__SHA256_LITE_ONNX_INT8__",
        kind = "onnx",
        variant = "lite",
        precision = "int8",
    )

    val EXTRA_VOICES = Pack(
        id = "voices-extra",
        titleFa = "صداهای اضافه (۲۸ صدا)",
        fileName = "sila-voices-extra.zip",
        sizeMbApprox = 3,
        sha256 = "__SHA256_VOICES_EXTRA__",
        kind = "onnx",
        variant = "mini",
        precision = "emb",
    )

    val ALL = listOf(MINI_PHONON, MINI_ONNX_INT8, LITE_ONNX_INT8, EXTRA_VOICES)

    fun url(pack: Pack): String = "$RELEASE_BASE/${pack.fileName}"

    /** Also allow falling back to the public Hugging Face sources documented in MODEL-CARDS.md. */
    val HF_SOURCES = mapOf(
        "mini-phonon" to "https://huggingface.co/spaces/mehdi-hf/cilla-mini-demo/tree/main/model",
        "mini-onnx-int8" to "https://huggingface.co/nativelda/cilla-mini-quantized/tree/main/onnx-int8",
        "lite-onnx-int8" to "https://huggingface.co/nativelda/cilla-lite-quantized/tree/main/onnx-int8",
    )
}
