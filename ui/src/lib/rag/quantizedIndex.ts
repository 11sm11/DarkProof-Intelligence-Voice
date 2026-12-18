// Symmetric int8 scalar quantization (384 dims) + hybrid exact/HNSW nearest-neighbor index.
// Sized for up to ~100,000 chunks at 384 dimensions (~38 MB of quantized vectors in memory):
//   - Exact linear scan when size <= 256 (fast, 100% recall)
//   - Quantized HNSW graph search when size > 256 (sub-linear query time)

export const EMBEDDING_DIM = 384;
export const EXACT_SCAN_THRESHOLD = 256;
export const MAX_INDEX_CHUNKS = 100_000;

export interface QuantizedVector {
  data: Int8Array;
  scale: number;
}

export interface SearchHit {
  id: string;
  score: number;
}

/** L2-normalizes a float vector in place (or returns a normalized copy). */
export function l2Normalize(vec: Float32Array): Float32Array {
  let sumSq = 0;
  for (let i = 0; i < vec.length; i++) sumSq += vec[i] * vec[i];
  const norm = Math.sqrt(sumSq);
  const out = new Float32Array(vec.length);
  if (norm > 1e-12) {
    const inv = 1 / norm;
    for (let i = 0; i < vec.length; i++) out[i] = vec[i] * inv;
  }
  return out;
}

/** Symmetric int8 quantization: q[i] = round(v[i] / scale), scale = max(|v|) / 127. */
export function quantizeInt8(vec: Float32Array | readonly number[]): QuantizedVector {
  const n = vec.length;
  let maxAbs = 0;
  for (let i = 0; i < n; i++) {
    const a = Math.abs(vec[i]);
    if (a > maxAbs) maxAbs = a;
  }
  const data = new Int8Array(n);
  if (maxAbs < 1e-12) return { data, scale: 1 };
  const scale = maxAbs / 127;
  const inv = 1 / scale;
  for (let i = 0; i < n; i++) {
    const q = Math.round(vec[i] * inv);
    data[i] = q > 127 ? 127 : q < -127 ? -127 : q;
  }
  return { data, scale };
}

/** Cosine similarity between an L2-normalized Float32Array query and a quantized int8 vector. */
export function cosineWithQuantized(query: Float32Array, q: QuantizedVector): number {
  const data = q.data;
  const n = Math.min(query.length, data.length);
  let dot = 0;
  let normQ = 0;
  for (let i = 0; i < n; i++) {
    const qi = data[i];
    dot += query[i] * qi;
    normQ += qi * qi;
  }
  if (normQ === 0) return 0;
  return dot / Math.sqrt(normQ);
}

/** Cosine similarity between two quantized int8 vectors (scale cancels out). */
function cosineQuantizedPair(a: Int8Array, b: Int8Array): number {
  const n = Math.min(a.length, b.length);
  let dot = 0;
  let na = 0;
  let nb = 0;
  for (let i = 0; i < n; i++) {
    const ai = a[i];
    const bi = b[i];
    dot += ai * bi;
    na += ai * ai;
    nb += bi * bi;
  }
  const denom = Math.sqrt(na * nb);
  return denom > 0 ? dot / denom : 0;
}

interface HnswNode {
  id: string;
  vec: QuantizedVector;
  level: number;
  neighbors: number[][];
  deleted: boolean;
}

export class QuantizedHnswIndex {
  private readonly M: number;
  private readonly efConstruction: number;
  private readonly efSearch: number;
  private readonly mL: number;

  private nodes: HnswNode[] = [];
  private idToIdx = new Map<string, number>();
  private entryPoint = -1;
  private maxLevel = -1;
  private activeCount = 0;
  private rngState = 0x9e3779b9;

  constructor(opts?: { M?: number; efConstruction?: number; efSearch?: number }) {
    this.M = opts?.M ?? 16;
    this.efConstruction = opts?.efConstruction ?? 64;
    this.efSearch = opts?.efSearch ?? 48;
    this.mL = 1 / Math.log(this.M);
  }

  get size(): number {
    return this.activeCount;
  }

  clear(): void {
    this.nodes = [];
    this.idToIdx.clear();
    this.entryPoint = -1;
    this.maxLevel = -1;
    this.activeCount = 0;
  }

  private nextRand(): number {
    let x = this.rngState;
    x ^= x << 13;
    x ^= x >>> 17;
    x ^= x << 5;
    this.rngState = x >>> 0;
    return (this.rngState + 1) / 4294967297;
  }

  private randomLevel(): number {
    return Math.min(8, Math.floor(-Math.log(this.nextRand()) * this.mL));
  }

  add(id: string, vec: QuantizedVector): void {
    if (this.idToIdx.has(id)) this.remove(id);
    if (this.activeCount >= MAX_INDEX_CHUNKS) {
      throw new Error(`RAG index limit reached (${MAX_INDEX_CHUNKS} chunks)`);
    }

    const level = this.randomLevel();
    const idx = this.nodes.length;
    const node: HnswNode = {
      id,
      vec,
      level,
      neighbors: Array.from({ length: level + 1 }, () => []),
      deleted: false,
    };
    this.nodes.push(node);
    this.idToIdx.set(id, idx);
    this.activeCount++;

    if (this.entryPoint < 0) {
      this.entryPoint = idx;
      this.maxLevel = level;
      return;
    }

    // Greedy descent from top level to level + 1
    let curr = this.entryPoint;
    let currSim = cosineQuantizedPair(vec.data, this.nodes[curr].vec.data);
    for (let l = this.maxLevel; l > level; l--) {
      let improved = true;
      while (improved) {
        improved = false;
        for (const nb of this.nodes[curr].neighbors[l] ?? []) {
          const sim = cosineQuantizedPair(vec.data, this.nodes[nb].vec.data);
          if (sim > currSim) {
            currSim = sim;
            curr = nb;
            improved = true;
          }
        }
      }
    }

    // Insert & connect at levels min(level, maxLevel) down to 0
    const topL = Math.min(level, this.maxLevel);
    for (let l = topL; l >= 0; l--) {
      const candidates = this.searchLayerQuantized(vec.data, curr, this.efConstruction, l);
      const maxLinks = l === 0 ? this.M * 2 : this.M;
      const chosen = candidates.slice(0, maxLinks).map((c) => c.idx);
      node.neighbors[l] = chosen;
      for (const nbIdx of chosen) {
        const nbList = this.nodes[nbIdx].neighbors[l];
        if (!nbList.includes(idx)) {
          nbList.push(idx);
          if (nbList.length > maxLinks) {
            // Keep top maxLinks closest to nbIdx
            const nbVec = this.nodes[nbIdx].vec.data;
            nbList.sort((a, b) => cosineQuantizedPair(nbVec, this.nodes[b].vec.data) - cosineQuantizedPair(nbVec, this.nodes[a].vec.data));
            nbList.length = maxLinks;
          }
        }
      }
      if (candidates.length > 0) curr = candidates[0].idx;
    }

    if (level > this.maxLevel) {
      this.entryPoint = idx;
      this.maxLevel = level;
    }
  }

  remove(id: string): boolean {
    const idx = this.idToIdx.get(id);
    if (idx === undefined) return false;
    this.nodes[idx].deleted = true;
    this.idToIdx.delete(id);
    this.activeCount--;
    if (this.activeCount === 0) {
      this.clear();
    } else if (this.entryPoint === idx) {
      const next = this.nodes.findIndex((n) => !n.deleted);
      this.entryPoint = next;
      this.maxLevel = next >= 0 ? this.nodes[next].level : -1;
    }
    return true;
  }

  search(query: Float32Array, topK: number): SearchHit[] {
    if (this.activeCount === 0 || topK <= 0) return [];
    const normQuery = l2Normalize(query);

    // Exact brute-force scan for small collections (<= 256 chunks)
    if (this.activeCount <= EXACT_SCAN_THRESHOLD) {
      const hits: SearchHit[] = [];
      for (const node of this.nodes) {
        if (node.deleted) continue;
        hits.push({ id: node.id, score: cosineWithQuantized(normQuery, node.vec) });
      }
      hits.sort((a, b) => b.score - a.score);
      return hits.slice(0, topK);
    }

    // HNSW graph search for larger collections (> 256 up to 100k)
    let curr = this.entryPoint;
    if (curr < 0) return [];
    let currSim = cosineWithQuantized(normQuery, this.nodes[curr].vec);
    for (let l = this.maxLevel; l > 0; l--) {
      let improved = true;
      while (improved) {
        improved = false;
        for (const nb of this.nodes[curr].neighbors[l] ?? []) {
          const sim = cosineWithQuantized(normQuery, this.nodes[nb].vec);
          if (sim > currSim) {
            currSim = sim;
            curr = nb;
            improved = true;
          }
        }
      }
    }

    const ef = Math.max(this.efSearch, topK * 4);
    const layerHits = this.searchLayerFloat(normQuery, curr, ef, 0);
    const out: SearchHit[] = [];
    for (const h of layerHits) {
      const node = this.nodes[h.idx];
      if (!node.deleted) {
        out.push({ id: node.id, score: h.sim });
        if (out.length >= topK) break;
      }
    }
    return out;
  }

  private searchLayerQuantized(qData: Int8Array, entry: number, ef: number, level: number): { idx: number; sim: number }[] {
    const visited = new Set<number>([entry]);
    const entrySim = cosineQuantizedPair(qData, this.nodes[entry].vec.data);
    const candidates: { idx: number; sim: number }[] = [{ idx: entry, sim: entrySim }];
    const results: { idx: number; sim: number }[] = [{ idx: entry, sim: entrySim }];

    while (candidates.length > 0) {
      candidates.sort((a, b) => b.sim - a.sim);
      const best = candidates.shift()!;
      results.sort((a, b) => b.sim - a.sim);
      const worstResult = results[results.length - 1];
      if (results.length >= ef && best.sim < worstResult.sim) break;

      for (const nb of this.nodes[best.idx].neighbors[level] ?? []) {
        if (visited.has(nb)) continue;
        visited.add(nb);
        const sim = cosineQuantizedPair(qData, this.nodes[nb].vec.data);
        if (results.length < ef || sim > results[results.length - 1].sim) {
          candidates.push({ idx: nb, sim });
          results.push({ idx: nb, sim });
          if (results.length > ef) {
            results.sort((a, b) => b.sim - a.sim);
            results.length = ef;
          }
        }
      }
    }
    results.sort((a, b) => b.sim - a.sim);
    return results;
  }

  private searchLayerFloat(normQuery: Float32Array, entry: number, ef: number, level: number): { idx: number; sim: number }[] {
    const visited = new Set<number>([entry]);
    const entrySim = cosineWithQuantized(normQuery, this.nodes[entry].vec);
    const candidates: { idx: number; sim: number }[] = [{ idx: entry, sim: entrySim }];
    const results: { idx: number; sim: number }[] = [{ idx: entry, sim: entrySim }];

    while (candidates.length > 0) {
      candidates.sort((a, b) => b.sim - a.sim);
      const best = candidates.shift()!;
      results.sort((a, b) => b.sim - a.sim);
      const worstResult = results[results.length - 1];
      if (results.length >= ef && best.sim < worstResult.sim) break;

      for (const nb of this.nodes[best.idx].neighbors[level] ?? []) {
        if (visited.has(nb)) continue;
        visited.add(nb);
        const sim = cosineWithQuantized(normQuery, this.nodes[nb].vec);
        if (results.length < ef || sim > results[results.length - 1].sim) {
          candidates.push({ idx: nb, sim });
          results.push({ idx: nb, sim });
          if (results.length > ef) {
            results.sort((a, b) => b.sim - a.sim);
            results.length = ef;
          }
        }
      }
    }
    results.sort((a, b) => b.sim - a.sim);
    return results;
  }
}
