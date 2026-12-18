package io.bigmoeonedge.app.rag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class QuantizedVectorIndexTest {

    private fun randomUnitVector(rng: Random, dim: Int = EMBEDDING_DIM): FloatArray {
        val v = FloatArray(dim) { (rng.nextGaussian()).toFloat() }
        var sumSq = 0.0
        for (x in v) sumSq += x * x
        val inv = (1.0 / sqrt(sumSq)).toFloat()
        for (i in v.indices) v[i] *= inv
        return v
    }

    private fun exactCosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    @Test
    fun int8QuantizationMatchesFloat32CosineCloselyAt384Dims() {
        val rng = Random(123L)
        val a = randomUnitVector(rng)
        val b = randomUnitVector(rng)
        val qa = QuantizedVector.quantize(a)
        val qb = QuantizedVector.quantize(b)

        assertEquals(EMBEDDING_DIM, qa.bytes.size)
        val approxSelf = QuantizedVector.cosineSimilarity(qa, qa)
        assertTrue("Self similarity should be ~1.0, got $approxSelf", abs(1f - approxSelf) < 0.02f)

        val exact = exactCosine(a, b)
        val approx = QuantizedVector.cosineSimilarity(qa, qb)
        assertTrue("Quantized cosine ($approx) should be close to float32 ($exact)", abs(exact - approx) < 0.03f)
    }

    @Test
    fun hnswIndexFindsTopKNeighborsAt384DimsAndSupportsDelete() {
        val rng = Random(77L)
        val index = QuantizedVectorIndex(dimensions = EMBEDDING_DIM, maxCapacity = MAX_INDEX_CHUNKS, seed = 7L)

        // Insert 400 random 384-dim vectors (above the 256 exact-scan threshold so HNSW graph is exercised).
        val targetVec = randomUnitVector(rng)
        val nearVec = FloatArray(EMBEDDING_DIM) { i -> targetVec[i] * 0.95f + (rng.nextGaussian().toFloat() * 0.02f) }

        index.addFloat(1001L, targetVec)
        index.addFloat(1002L, nearVec)
        for (i in 1..400) {
            index.addFloat(2000L + i, randomUnitVector(rng))
        }
        assertEquals(402, index.size())

        val hits = index.search(targetVec, topK = 5)
        assertEquals(5, hits.size)
        assertEquals(1001L, hits[0].chunkId)
        assertEquals(1002L, hits[1].chunkId)
        assertTrue(hits[0].score > 0.98f)
        assertTrue(hits[1].score > 0.85f)

        // Delete top hit and confirm it no longer appears.
        assertTrue(index.remove(1001L))
        assertEquals(401, index.size())
        val afterDelete = index.search(targetVec, topK = 3)
        assertEquals(1002L, afterDelete[0].chunkId)
        assertTrue(afterDelete.none { it.chunkId == 1001L })
    }
}
