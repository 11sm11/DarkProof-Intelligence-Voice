package io.bigmoeonedge.app.rag

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.LongBuffer

/**
 * On-device text embedder backed by ONNX Runtime Android AAR.
 *
 * Expects a quantized 384-dim BERT / MiniLM / BGE ONNX model (e.g. all-MiniLM-L6-v2 or
 * bge-small-en-v1.5) and its matching WordPiece vocab file inside [modelDir]:
 *   - filesDir/rag/model/model.onnx
 *   - filesDir/rag/model/vocab.txt
 *
 * If either file is not yet installed on device, [isReady] returns false gracefully without
 * throwing or crashing the app.
 */
class OnnxTextEmbedder(
    val modelDir: File,
    override val dimensions: Int = EMBEDDING_DIM,
    private val maxLength: Int = 256,
) : TextEmbedder {
    companion object {
        const val MODEL_FILE_NAME = "model.onnx"
        const val VOCAB_FILE_NAME = "vocab.txt"
    }

    val modelFile: File get() = File(modelDir, MODEL_FILE_NAME)
    val vocabFile: File get() = File(modelDir, VOCAB_FILE_NAME)

    private val lock = Any()
    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: WordPieceTokenizer? = null
    @Volatile private var loadFailed = false

    override fun isReady(): Boolean {
        if (session != null && tokenizer != null) return true
        if (loadFailed) return false
        if (!modelFile.isFile || !vocabFile.isFile) return false
        return ensureLoaded()
    }

    /** Clears any cached load failure so a newly dropped model.onnx + vocab.txt can be picked up. */
    fun reload(): Boolean {
        synchronized(lock) {
            closeLocked()
            loadFailed = false
        }
        return isReady()
    }

    override fun embed(text: String): FloatArray {
        check(ensureLoaded()) {
            "ONNX embedding model is not installed. Place $MODEL_FILE_NAME and $VOCAB_FILE_NAME in ${modelDir.absolutePath}."
        }
        val ortEnv = env!!
        val ortSession = session!!
        val tok = tokenizer!!

        val encoded = tok.tokenize(text)
        val seqLen = encoded.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        val tensors = HashMap<String, OnnxTensor>(3)
        try {
            val inputNames = ortSession.inputNames
            if ("input_ids" in inputNames) {
                tensors["input_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encoded.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                tensors["attention_mask"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encoded.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                tensors["token_type_ids"] = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encoded.tokenTypeIds), shape)
            }

            ortSession.run(tensors).use { result ->
                val raw = result[0].value
                return extractEmbedding(raw, encoded.attentionMask)
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractEmbedding(raw: Any?, attentionMask: LongArray): FloatArray {
        return when (raw) {
            // [1, seq_len, hidden_dim] -> mean pool with attention mask + L2 normalize
            is Array<*> -> {
                val first = raw.firstOrNull()
                when (first) {
                    is Array<*> -> {
                        val tokenRows = first as Array<FloatArray>
                        EmbeddingMath.meanPoolAndNormalize(tokenRows, attentionMask, dimensions)
                    }
                    // [1, hidden_dim] -> already pooled; L2 normalize
                    is FloatArray -> {
                        val vec = if (first.size == dimensions) first.copyOf() else FloatArray(dimensions) { i ->
                            if (i < first.size) first[i] else 0f
                        }
                        EmbeddingMath.l2Normalize(vec)
                    }
                    else -> FloatArray(dimensions)
                }
            }
            is FloatArray -> EmbeddingMath.l2Normalize(
                FloatArray(dimensions) { i -> if (i < raw.size) raw[i] else 0f },
            )
            else -> FloatArray(dimensions)
        }
    }

    private fun ensureLoaded(): Boolean {
        if (session != null && tokenizer != null) return true
        synchronized(lock) {
            if (session != null && tokenizer != null) return true
            if (loadFailed || !modelFile.isFile || !vocabFile.isFile) return false
            return try {
                val tok = vocabFile.useLines { lines ->
                    WordPieceTokenizer.fromVocabLines(lines.asIterable(), maxLength)
                }
                val ortEnv = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setIntraOpNumThreads(2)
                }
                val ortSession = ortEnv.createSession(modelFile.absolutePath, opts)
                env = ortEnv
                session = ortSession
                tokenizer = tok
                true
            } catch (_: Throwable) {
                loadFailed = true
                closeLocked()
                false
            }
        }
    }

    private fun closeLocked() {
        runCatching { session?.close() }
        session = null
        tokenizer = null
    }

    override fun close() {
        synchronized(lock) { closeLocked() }
    }
}
