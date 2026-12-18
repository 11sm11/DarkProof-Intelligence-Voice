// On-device quantized text embedder using onnxruntime-web + pure-TypeScript WordPieceTokenizer.
// Produces 384-dim L2-normalized Float32Array embeddings via attention-masked mean pooling.
// Gracefully reports isReady() === false until both model.onnx and vocab.txt have been imported.

import { EMBEDDING_DIM, l2Normalize } from './quantizedIndex';

export interface TokenizedInput {
  inputIds: BigInt64Array;
  attentionMask: BigInt64Array;
  tokenTypeIds: BigInt64Array;
  length: number;
}

const MAX_SEQ_LEN = 256;

/** Pure-TypeScript BERT/MiniLM/BGE WordPiece tokenizer compatible with Hugging Face vocab.txt. */
export class WordPieceTokenizer {
  private readonly vocab = new Map<string, number>();
  private readonly clsId: number;
  private readonly sepId: number;
  private readonly unkId: number;
  private readonly padId: number;

  constructor(vocabText: string) {
    const lines = vocabText.replace(/\r\n?/g, '\n').split('\n');
    let idx = 0;
    for (const line of lines) {
      if (line.length === 0 && idx > 0) continue;
      this.vocab.set(line, idx++);
    }
    this.clsId = this.vocab.get('[CLS]') ?? 101;
    this.sepId = this.vocab.get('[SEP]') ?? 102;
    this.unkId = this.vocab.get('[UNK]') ?? 100;
    this.padId = this.vocab.get('[PAD]') ?? 0;
  }

  get vocabSize(): number {
    return this.vocab.size;
  }

  tokenize(text: string, maxLen = MAX_SEQ_LEN): TokenizedInput {
    const words = basicTokenize(text);
    const ids: number[] = [this.clsId];
    const limit = Math.max(2, maxLen - 1);

    for (const word of words) {
      if (ids.length >= limit) break;
      const pieces = this.wordPiece(word);
      for (const p of pieces) {
        if (ids.length >= limit) break;
        ids.push(p);
      }
    }
    ids.push(this.sepId);

    const len = ids.length;
    const inputIds = new BigInt64Array(len);
    const attentionMask = new BigInt64Array(len);
    const tokenTypeIds = new BigInt64Array(len);
    for (let i = 0; i < len; i++) {
      inputIds[i] = BigInt(ids[i]);
      attentionMask[i] = ids[i] === this.padId ? 0n : 1n;
      tokenTypeIds[i] = 0n;
    }
    return { inputIds, attentionMask, tokenTypeIds, length: len };
  }

  private wordPiece(word: string): number[] {
    if (word.length > 100) return [this.unkId];
    const exact = this.vocab.get(word);
    if (exact !== undefined) return [exact];

    const subIds: number[] = [];
    let start = 0;
    while (start < word.length) {
      let end = word.length;
      let foundId: number | undefined;
      while (start < end) {
        const sub = start === 0 ? word.slice(start, end) : '##' + word.slice(start, end);
        const id = this.vocab.get(sub);
        if (id !== undefined) {
          foundId = id;
          break;
        }
        end--;
      }
      if (foundId === undefined) return [this.unkId];
      subIds.push(foundId);
      start = end;
    }
    return subIds;
  }
}

function basicTokenize(text: string): string[] {
  const lower = text.toLowerCase();
  const out: string[] = [];
  let buf = '';
  for (let i = 0; i < lower.length; i++) {
    const ch = lower[i];
    if (/\s/.test(ch)) {
      if (buf) {
        out.push(buf);
        buf = '';
      }
    } else if (/[\p{P}\p{S}]/u.test(ch)) {
      if (buf) {
        out.push(buf);
        buf = '';
      }
      out.push(ch);
    } else {
      buf += ch;
    }
  }
  if (buf) out.push(buf);
  return out;
}

/** Attention-masked mean pooling over [1, seqLen, hiddenDim] token embeddings -> L2-normalized Float32Array. */
export function meanPoolAndNormalize(hidden: Float32Array, attentionMask: BigInt64Array, seqLen: number, dim: number): Float32Array {
  const pooled = new Float32Array(dim);
  let tokenCount = 0;
  for (let t = 0; t < seqLen; t++) {
    if (attentionMask[t] === 0n) continue;
    tokenCount++;
    const base = t * dim;
    for (let d = 0; d < dim; d++) pooled[d] += hidden[base + d];
  }
  if (tokenCount > 0) {
    const inv = 1 / tokenCount;
    for (let d = 0; d < dim; d++) pooled[d] *= inv;
  }
  return l2Normalize(pooled);
}

type OrtModule = typeof import('onnxruntime-web');
type OrtSession = import('onnxruntime-web').InferenceSession;

export class OnnxEmbedder {
  private ort: OrtModule | null = null;
  private session: OrtSession | null = null;
  private tokenizer: WordPieceTokenizer | null = null;

  isReady(): boolean {
    return this.session !== null && this.tokenizer !== null;
  }

  async load(modelBytes: ArrayBuffer, vocabText: string): Promise<void> {
    await this.dispose();
    const ort = await import('onnxruntime-web');
    // Single-threaded WASM avoids COOP/COEP SharedArrayBuffer requirements in WebView2.
    ort.env.wasm.numThreads = 1;
    const session = await ort.InferenceSession.create(new Uint8Array(modelBytes.slice(0)), {
      executionProviders: ['wasm'],
    });
    this.ort = ort;
    this.session = session;
    this.tokenizer = new WordPieceTokenizer(vocabText);
  }

  async embed(text: string): Promise<Float32Array> {
    if (!this.ort || !this.session || !this.tokenizer) {
      throw new Error('Embedding model is not loaded');
    }
    const tok = this.tokenizer.tokenize(text);
    const dims = [1, tok.length];
    const feeds: Record<string, import('onnxruntime-web').Tensor> = {};
    const names = this.session.inputNames;
    if (names.includes('input_ids')) feeds['input_ids'] = new this.ort.Tensor('int64', tok.inputIds, dims);
    if (names.includes('attention_mask')) feeds['attention_mask'] = new this.ort.Tensor('int64', tok.attentionMask, dims);
    if (names.includes('token_type_ids')) feeds['token_type_ids'] = new this.ort.Tensor('int64', tok.tokenTypeIds, dims);

    const outputs = await this.session.run(feeds);
    const firstKey = this.session.outputNames[0];
    const outTensor = outputs[firstKey];
    const data = outTensor.data as Float32Array;
    const outDims = outTensor.dims;

    let vec: Float32Array;
    if (outDims.length === 3) {
      const seqLen = Number(outDims[1]);
      const dim = Number(outDims[2]);
      vec = meanPoolAndNormalize(data, tok.attentionMask, seqLen, dim);
    } else if (outDims.length === 2) {
      const dim = Number(outDims[1]);
      vec = l2Normalize(data.slice(0, dim));
    } else {
      vec = l2Normalize(data.slice(0, EMBEDDING_DIM));
    }
    return vec;
  }

  async dispose(): Promise<void> {
    if (this.session) {
      try {
        await this.session.release();
      } catch {
        // Ignore release errors on shutdown.
      }
    }
    this.session = null;
    this.tokenizer = null;
  }
}
