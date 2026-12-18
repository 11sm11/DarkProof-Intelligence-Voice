package io.bigmoeonedge.app.rag

import kotlin.math.sqrt

/**
 * Contract for an on-device text embedding model producing fixed-width dense vectors
 * (384 dimensions by default for quantized MiniLM / BGE models).
 */
interface TextEmbedder : AutoCloseable {
    val dimensions: Int get() = EMBEDDING_DIM

    /** True when the underlying model weights and vocabulary are loaded and ready to embed. */
    fun isReady(): Boolean

    /** Computes an L2-normalized embedding vector of length [dimensions] for [text]. */
    fun embed(text: String): FloatArray

    override fun close() {}
}

/** Tokenized input tensors expected by BERT / MiniLM / BGE ONNX models. */
data class TokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    val tokenTypeIds: LongArray,
)

/**
 * Lightweight pure-Kotlin WordPiece tokenizer compatible with Hugging Face BERT / MiniLM / BGE
 * vocab.txt files (e.g. all-MiniLM-L6-v2, bge-small-en-v1.5).
 */
class WordPieceTokenizer(
    private val vocab: Map<String, Int>,
    val maxLength: Int = 256,
) {
    private val clsId = vocab["[CLS]"] ?: 101
    private val sepId = vocab["[SEP]"] ?: 102
    private val unkId = vocab["[UNK]"] ?: 100

    fun tokenize(text: String): TokenizedInput {
        val ids = ArrayList<Long>(minOf(maxLength, 64))
        ids += clsId.toLong()

        val maxBodyTokens = (maxLength - 2).coerceAtLeast(0)
        outer@ for (word in basicTokenize(text)) {
            for (subId in wordPiece(word)) {
                if (ids.size - 1 >= maxBodyTokens) break@outer
                ids += subId.toLong()
            }
        }
        ids += sepId.toLong()

        val len = ids.size
        val inputIds = LongArray(len) { ids[it] }
        val attentionMask = LongArray(len) { 1L }
        val tokenTypeIds = LongArray(len) { 0L }
        return TokenizedInput(inputIds, attentionMask, tokenTypeIds)
    }

    private fun basicTokenize(text: String): List<String> {
        val tokens = ArrayList<String>()
        val cur = StringBuilder()
        for (raw in text) {
            val ch = raw.lowercaseChar()
            when {
                ch.isWhitespace() -> {
                    if (cur.isNotEmpty()) {
                        tokens += cur.toString()
                        cur.setLength(0)
                    }
                }
                isPunctuation(ch) -> {
                    if (cur.isNotEmpty()) {
                        tokens += cur.toString()
                        cur.setLength(0)
                    }
                    tokens += ch.toString()
                }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        return tokens
    }

    private fun wordPiece(word: String): List<Int> {
        if (word.length > 100) return listOf(unkId)
        vocab[word]?.let { return listOf(it) }

        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var matchId: Int? = null
            while (start < end) {
                val sub = if (start == 0) word.substring(start, end) else "##" + word.substring(start, end)
                val id = vocab[sub]
                if (id != null) {
                    matchId = id
                    break
                }
                end--
            }
            if (matchId == null) return listOf(unkId)
            out += matchId
            start = end
        }
        return out
    }

    private fun isPunctuation(ch: Char): Boolean {
        val cp = ch.code
        if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    companion object {
        fun fromVocabLines(lines: Iterable<String>, maxLength: Int = 256): WordPieceTokenizer {
            val map = HashMap<String, Int>(32768)
            var idx = 0
            for (line in lines) {
                val token = line.trimEnd('\r', '\n')
                if (token.isNotEmpty()) map[token] = idx
                idx++
            }
            return WordPieceTokenizer(map, maxLength)
        }
    }
}

/** Pooling and normalization helpers shared by ONNX embeddings and tests. */
object EmbeddingMath {
    /** Mean-pools token embeddings weighted by [attentionMask], then L2-normalizes. */
    fun meanPoolAndNormalize(
        tokenEmbeddings: Array<FloatArray>,
        attentionMask: LongArray,
        dimensions: Int = EMBEDDING_DIM,
    ): FloatArray {
        val pooled = FloatArray(dimensions)
        var maskSum = 0f
        val seqLen = minOf(tokenEmbeddings.size, attentionMask.size)
        for (t in 0 until seqLen) {
            if (attentionMask[t] <= 0L) continue
            val row = tokenEmbeddings[t]
            val dLimit = minOf(dimensions, row.size)
            for (d in 0 until dLimit) pooled[d] += row[d]
            maskSum += 1f
        }
        if (maskSum > 0f) {
            val inv = 1f / maskSum
            for (d in 0 until dimensions) pooled[d] *= inv
        }
        return l2Normalize(pooled)
    }

    fun l2Normalize(vector: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vector) sumSq += v.toDouble() * v.toDouble()
        if (sumSq <= 0.0) return vector
        val inv = (1.0 / sqrt(sumSq)).toFloat()
        return FloatArray(vector.size) { i -> vector[i] * inv }
    }
}
