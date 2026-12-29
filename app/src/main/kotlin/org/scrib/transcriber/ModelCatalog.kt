package org.scrib.transcriber

data class WhisperModel(
    val id: String,
    val displayName: String,
    val fileName: String,
    val url: String,
    val approxBytes: Long,
    val multilingual: Boolean,
    val tier: Int,
    val recommended: Boolean = false,
    val custom: Boolean = false,
    val sha256: String? = null
)

object ModelCatalog {

    private const val BASE = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    // The ggml weights every family but whisper is published in, one file per model and quant.
    private const val GGUF = "https://huggingface.co/handy-computer/"

    // Silero VAD, which finds the speech in a recording. It transcribes nothing on its own and is
    // never the active model — it is a small companion to whichever whisper model is chosen.
    const val VAD_FILE = "ggml-silero-v5.1.2.bin"
    const val VAD_URL = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/$VAD_FILE"
    const val VAD_SHA256 = "29940d98d42b91fbd05ce489f3ecf7c72f0a42f027e4875919a28fb4c04ea2cf"
    const val SHERPA_VAD_FILE = "silero_vad.onnx"
    const val SHERPA_VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$SHERPA_VAD_FILE"
    const val SHERPA_VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"

    private fun standard(
        id: String,
        displayName: String,
        fileName: String,
        approxBytes: Long,
        multilingual: Boolean,
        tier: Int,
        recommended: Boolean = false,
        sha256: String? = null
    ) = WhisperModel(id, displayName, fileName, BASE + fileName, approxBytes, multilingual, tier, recommended, sha256 = sha256)

    private fun gguf(
        id: String,
        displayName: String,
        fileName: String,
        approxBytes: Long,
        multilingual: Boolean,
        tier: Int,
        recommended: Boolean = false,
        sha256: String? = null
    ) = WhisperModel(id, displayName, fileName, GGUF + id + "/resolve/main/" + fileName, approxBytes, multilingual, tier, recommended, sha256 = sha256)

    val MODELS: List<WhisperModel> = listOf(
        standard("tiny-q5_1", "Whisper Tiny (Multilingual)", "ggml-tiny-q5_1.bin", 32_200_000, true, 1, sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
        standard("base-q5_1", "Whisper Base (Multilingual)", "ggml-base-q5_1.bin", 57_800_000, true, 2, recommended = true, sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
        standard("small-q5_1", "Whisper Small (Multilingual)", "ggml-small-q5_1.bin", 190_000_000, true, 3, sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb"),
        // The families below are not whisper at all: one ggml library reads them all, one file is
        // the whole model, and the quant is part of the file name. Ordered by what a phone can
        // still run at a sensible pace, cheapest first.
        gguf("parakeet-tdt_ctc-110m-gguf", "Parakeet (English)", "parakeet-tdt_ctc-110m-Q4_K_M.gguf", 90_000_000, false, 2, recommended = true, sha256 = "486414fd90185a8c8a4ced7c123cfb133ff4f7958426c6b8bd9049946b56b448"),
        gguf("canary-180m-flash-gguf", "Canary Flash (Multilingual)", "canary-180m-flash-Q4_K_M.gguf", 139_200_000, true, 3, sha256 = "0bcbac1d05674625393ac6be663a04d34341e39ea14cd172d4cd35d958343da8"),
        gguf("parakeet-tdt-0.6b-v3-gguf", "Parakeet (Multilingual)", "parakeet-tdt-0.6b-v3-Q4_K_M.gguf", 485_400_000, true, 4, sha256 = "b68557be1e3c40207fd7c4bd9d63f1d3316b963f15325bfb0cc16a8bb0ffd181")
    )

    val PARAKEET_LANGUAGES: List<String> = listOf(
        "bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "hr", "hu", "it",
        "lt", "lv", "mt", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "uk"
    )

    fun byFileName(fileName: String): WhisperModel? = MODELS.firstOrNull { it.fileName == fileName }

    fun isEnglishOnly(fileName: String): Boolean {
        val name = fileName.lowercase()
        if (name.contains(".en-") || name.contains(".en.") || name.endsWith(".en.bin")) {
            return true
        }
        // A gguf file carries the quant in its name rather than a language marker, so the families
        // that only ever transcribe English are recognised by what they are called.
        return name.contains("moonshine") || name.contains("gigaam") || name.contains("110m")
    }

    fun customModel(fileName: String, url: String): WhisperModel = WhisperModel(
        id = "custom:$fileName",
        displayName = fileName.removePrefix("ggml-").removeSuffix(".bin").removeSuffix(".gguf"),
        fileName = fileName,
        url = url,
        approxBytes = 0,
        multilingual = !isEnglishOnly(fileName),
        tier = 3,
        custom = true
    )
}
