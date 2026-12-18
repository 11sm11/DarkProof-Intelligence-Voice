import { describe, expect, it } from 'vitest';
import {
  EMBEDDING_DIM,
  EXACT_SCAN_THRESHOLD,
  QuantizedHnswIndex,
  cosineWithQuantized,
  l2Normalize,
  quantizeInt8,
} from './quantizedIndex';

function seededVector(seed: number, dim = EMBEDDING_DIM): Float32Array {
  let s = seed >>> 0;
  const v = new Float32Array(dim);
  for (let i = 0; i < dim; i++) {
    s = (Math.imul(s, 1664525) + 1013904223) >>> 0;
    v[i] = (s / 0xffffffff) * 2 - 1;
  }
  return l2Normalize(v);
}

describe('quantizedIndex', () => {
  it('quantizes 384-dim vectors to int8 with high cosine fidelity', () => {
    const v = seededVector(42);
    const q = quantizeInt8(v);
    expect(q.data.length).toBe(EMBEDDING_DIM);
    expect(q.scale).toBeGreaterThan(0);
    expect(cosineWithQuantized(v, q)).toBeGreaterThan(0.995);
  });

  it('finds exact nearest neighbor when size <= 256', () => {
    const idx = new QuantizedHnswIndex();
    const target = seededVector(777);
    for (let i = 0; i < 40; i++) {
      idx.add(`doc#${i}`, quantizeInt8(i === 17 ? target : seededVector(1000 + i)));
    }
    const hits = idx.search(target, 3);
    expect(hits[0].id).toBe('doc#17');
    expect(hits[0].score).toBeGreaterThan(0.99);
  });

  it('transitions to quantized HNSW above 256 chunks and retrieves the target + supports removal', () => {
    const idx = new QuantizedHnswIndex({ M: 16, efConstruction: 64, efSearch: 64 });
    const count = EXACT_SCAN_THRESHOLD + 64; // 320 chunks > 256
    const target = seededVector(9999);
    const targetIdx = 211;
    for (let i = 0; i < count; i++) {
      const vec = i === targetIdx ? target : seededVector(50000 + i);
      idx.add(`c#${i}`, quantizeInt8(vec));
    }
    expect(idx.size).toBe(count);

    const hits = idx.search(target, 5);
    expect(hits[0].id).toBe(`c#${targetIdx}`);
    expect(hits[0].score).toBeGreaterThan(0.99);

    expect(idx.remove(`c#${targetIdx}`)).toBe(true);
    expect(idx.size).toBe(count - 1);
    const afterRemove = idx.search(target, 5);
    expect(afterRemove.some((h) => h.id === `c#${targetIdx}`)).toBe(false);
  });
});
