package io.bigmoeonedge.app.rag

import java.util.PriorityQueue
import java.util.Random
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Symmetric int8 scalar-quantized vector (~384 bytes + 4-byte scale for 384 dims;
 * ~38.8 MB for 100,000 chunks).
 */
class QuantizedVector(
    val bytes: ByteArray,
    val scale: Float,
) {
    val dimensions: Int get() = bytes.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QuantizedVector) return false
        return scale == other.scale && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + scale.hashCode()

    companion object {
        /** L2-normalizes [vector] and quantizes it to symmetric int8 in [-127, 127]. */
        fun quantize(vector: FloatArray): QuantizedVector {
            val n = vector.size
            val out = ByteArray(n)
            var sumSq = 0.0
            for (i in 0 until n) {
                val v = vector[i].toDouble()
                sumSq += v * v
            }
            if (sumSq <= 0.0) return QuantizedVector(out, 0f)
            val invNorm = (1.0 / sqrt(sumSq)).toFloat()

            var maxAbs = 0f
            for (i in 0 until n) {
                val a = abs(vector[i] * invNorm)
                if (a > maxAbs) maxAbs = a
            }
            if (maxAbs == 0f) return QuantizedVector(out, 0f)

            val scale = maxAbs / 127f
            val invScale = 127f / maxAbs
            for (i in 0 until n) {
                val q = (vector[i] * invNorm * invScale).roundToInt().coerceIn(-127, 127)
                out[i] = q.toByte()
            }
            return QuantizedVector(out, scale)
        }

        /** Dequantizes back to approximate unit-length float32 values. */
        fun dequantize(q: QuantizedVector): FloatArray {
            val out = FloatArray(q.bytes.size)
            val s = q.scale
            for (i in out.indices) out[i] = q.bytes[i] * s
            return out
        }

        /** Fast int32-accumulated cosine similarity between two L2-normalized int8 vectors. */
        fun cosineSimilarity(a: QuantizedVector, b: QuantizedVector): Float {
            val ab = a.bytes
            val bb = b.bytes
            val n = ab.size
            if (n != bb.size || a.scale == 0f || b.scale == 0f) return 0f
            var acc = 0
            var i = 0
            while (i < n) {
                acc += ab[i].toInt() * bb[i].toInt()
                i++
            }
            return acc * (a.scale * b.scale)
        }
    }
}

/** One nearest-neighbor hit returned by [QuantizedVectorIndex]. */
data class ScoredId(val chunkId: Long, val score: Float)

/**
 * Pure-Kotlin quantized int8 HNSW (Hierarchical Navigable Small World) nearest-neighbor index,
 * sized for up to ~100,000 chunks at 384 dimensions.
 *
 * Uses exact int8 cosine scan when the index holds <= [EXACT_SCAN_THRESHOLD] vectors and
 * hierarchical graph traversal above that threshold so small collections stay exact and large
 * collections stay fast on mobile CPUs.
 */
class QuantizedVectorIndex(
    val dimensions: Int = EMBEDDING_DIM,
    val maxCapacity: Int = MAX_INDEX_CHUNKS,
    private val m: Int = 12,
    private val efConstruction: Int = 64,
    private val efSearch: Int = 48,
    seed: Long = 42L,
) {
    companion object {
        private const val EXACT_SCAN_THRESHOLD = 256
    }

    private class Node(
        val id: Long,
        var vector: QuantizedVector,
        val level: Int,
        val neighbors: Array<MutableList<Int>>,
        var deleted: Boolean = false,
    )

    private val lock = ReentrantReadWriteLock()
    private val rng = Random(seed)
    private val levelMult = 1.0 / ln(m.toDouble().coerceAtLeast(2.0))
    private val maxM0 = m * 2

    private val nodes = ArrayList<Node>()
    private val idToSlot = HashMap<Long, Int>()
    private var entryPoint: Int = -1
    private var maxLevel: Int = -1
    private var liveCount: Int = 0

    fun size(): Int = lock.read { liveCount }

    fun clear() = lock.write {
        nodes.clear()
        idToSlot.clear()
        entryPoint = -1
        maxLevel = -1
        liveCount = 0
    }

    fun addFloat(chunkId: Long, vector: FloatArray) {
        require(vector.size == dimensions) { "Expected $dimensions dims, got ${vector.size}" }
        add(chunkId, QuantizedVector.quantize(vector))
    }

    fun add(chunkId: Long, vector: QuantizedVector) = lock.write {
        require(vector.dimensions == dimensions) { "Expected $dimensions dims, got ${vector.dimensions}" }
        idToSlot[chunkId]?.let { existing ->
            val node = nodes[existing]
            node.vector = vector
            if (node.deleted) {
                node.deleted = false
                liveCount++
            }
            return@write
        }
        check(liveCount < maxCapacity) { "QuantizedVectorIndex capacity ($maxCapacity) exceeded" }

        val level = sampleLevel()
        val slot = nodes.size
        val node = Node(
            id = chunkId,
            vector = vector,
            level = level,
            neighbors = Array(level + 1) { ArrayList() },
        )
        nodes.add(node)
        idToSlot[chunkId] = slot
        liveCount++

        if (entryPoint < 0) {
            entryPoint = slot
            maxLevel = level
            return@write
        }

        var curr = entryPoint
        var currSim = QuantizedVector.cosineSimilarity(vector, nodes[curr].vector)

        for (lc in maxLevel downTo level + 1) {
            var changed = true
            while (changed) {
                changed = false
                val adj = nodes[curr].neighbors[lc]
                for (i in adj.indices) {
                    val nb = adj[i]
                    val sim = QuantizedVector.cosineSimilarity(vector, nodes[nb].vector)
                    if (sim > currSim) {
                        curr = nb
                        currSim = sim
                        changed = true
                    }
                }
            }
        }

        for (lc in minOf(level, maxLevel) downTo 0) {
            val candidates = searchLayer(vector, curr, efConstruction, lc)
            val limit = if (lc == 0) maxM0 else m
            val selected = candidates.asSequence()
                .filter { it.slot != slot && !nodes[it.slot].deleted }
                .take(limit)
                .map { it.slot }
                .toList()

            node.neighbors[lc].addAll(selected)
            for (nbSlot in selected) {
                val nbNode = nodes[nbSlot]
                val nbAdj = nbNode.neighbors[lc]
                if (!nbAdj.contains(slot)) {
                    nbAdj.add(slot)
                    if (nbAdj.size > limit) {
                        pruneNeighbors(nbSlot, nbAdj, limit)
                    }
                }
            }
            if (candidates.isNotEmpty()) curr = candidates[0].slot
        }

        if (level > maxLevel) {
            maxLevel = level
            entryPoint = slot
        }
    }

    fun loadAll(entries: Iterable<Pair<Long, QuantizedVector>>) {
        clear()
        for ((id, vec) in entries) {
            if (liveCount >= maxCapacity) break
            add(id, vec)
        }
    }

    fun remove(chunkId: Long): Boolean = lock.write {
        val slot = idToSlot.remove(chunkId) ?: return@write false
        val node = nodes[slot]
        if (!node.deleted) {
            node.deleted = true
            liveCount--
        }
        true
    }

    fun search(
        query: FloatArray,
        topK: Int,
        minScore: Float = Float.NEGATIVE_INFINITY,
    ): List<ScoredId> {
        require(query.size == dimensions) { "Expected $dimensions dims, got ${query.size}" }
        if (topK <= 0) return emptyList()
        return searchQuantized(QuantizedVector.quantize(query), topK, minScore)
    }

    fun searchQuantized(
        query: QuantizedVector,
        topK: Int,
        minScore: Float = Float.NEGATIVE_INFINITY,
    ): List<ScoredId> = lock.read {
        if (liveCount == 0 || topK <= 0 || entryPoint < 0) return@read emptyList()

        if (nodes.size <= EXACT_SCAN_THRESHOLD) {
            return@read exactScan(query, topK, minScore)
        }

        var curr = entryPoint
        var currSim = QuantizedVector.cosineSimilarity(query, nodes[curr].vector)
        for (lc in maxLevel downTo 1) {
            var changed = true
            while (changed) {
                changed = false
                val adj = nodes[curr].neighbors[lc]
                for (i in adj.indices) {
                    val nb = adj[i]
                    val sim = QuantizedVector.cosineSimilarity(query, nodes[nb].vector)
                    if (sim > currSim) {
                        curr = nb
                        currSim = sim
                        changed = true
                    }
                }
            }
        }

        val ef = maxOf(efSearch, topK * 2)
        val candidates = searchLayer(query, curr, ef, 0)
        candidates.asSequence()
            .filter { !nodes[it.slot].deleted && it.score >= minScore }
            .take(topK)
            .map { ScoredId(nodes[it.slot].id, it.score) }
            .toList()
    }

    private data class Candidate(val slot: Int, val score: Float)

    private fun exactScan(query: QuantizedVector, topK: Int, minScore: Float): List<ScoredId> {
        val heap = PriorityQueue<ScoredId>(topK + 1, compareBy { it.score })
        for (i in nodes.indices) {
            val node = nodes[i]
            if (node.deleted) continue
            val score = QuantizedVector.cosineSimilarity(query, node.vector)
            if (score < minScore) continue
            if (heap.size < topK) {
                heap.add(ScoredId(node.id, score))
            } else if (score > heap.peek()!!.score) {
                heap.poll()
                heap.add(ScoredId(node.id, score))
            }
        }
        return heap.sortedByDescending { it.score }
    }

    private fun searchLayer(query: QuantizedVector, startSlot: Int, ef: Int, layer: Int): List<Candidate> {
        val visited = BooleanArray(nodes.size)
        val startScore = QuantizedVector.cosineSimilarity(query, nodes[startSlot].vector)
        visited[startSlot] = true

        val toExplore = PriorityQueue<Candidate>(compareByDescending { it.score })
        val best = PriorityQueue<Candidate>(compareBy { it.score })

        val first = Candidate(startSlot, startScore)
        toExplore.add(first)
        best.add(first)

        while (toExplore.isNotEmpty()) {
            val curr = toExplore.poll()!!
            val worstBest = best.peek()!!
            if (curr.score < worstBest.score && best.size >= ef) break

            val adj = nodes[curr.slot].neighbors[layer]
            for (i in adj.indices) {
                val nb = adj[i]
                if (visited[nb]) continue
                visited[nb] = true
                val sim = QuantizedVector.cosineSimilarity(query, nodes[nb].vector)
                if (best.size < ef || sim > best.peek()!!.score) {
                    val cand = Candidate(nb, sim)
                    toExplore.add(cand)
                    best.add(cand)
                    if (best.size > ef) best.poll()
                }
            }
        }
        return best.sortedByDescending { it.score }
    }

    private fun pruneNeighbors(nodeSlot: Int, adj: MutableList<Int>, limit: Int) {
        val baseVec = nodes[nodeSlot].vector
        adj.sortByDescending { nb -> QuantizedVector.cosineSimilarity(baseVec, nodes[nb].vector) }
        while (adj.size > limit) adj.removeAt(adj.lastIndex)
    }

    private fun sampleLevel(): Int {
        val u = rng.nextDouble().coerceIn(1e-9, 1.0)
        return (-ln(u) * levelMult).toInt().coerceIn(0, 16)
    }
}
