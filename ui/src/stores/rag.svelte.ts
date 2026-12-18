// Reactive Svelte 5 store for Vocal MOE on-device RAG.
// Hydrates indexed documents, quantized 384-dim vectors, and imported model.onnx + vocab.txt
// from IndexedDB (vocal_moe_rag) on startup.

import { extractPdfPages } from '../lib/documentFiles';
import { OnnxEmbedder } from '../lib/rag/onnxEmbedder';
import { QuantizedHnswIndex, quantizeInt8 } from '../lib/rag/quantizedIndex';
import { checkSupportedRagFile, chunkPdfPages, chunkPlainText } from '../lib/rag/ragChunker';
import { formatFoundStatus, formatSearchingStatus, spliceRagPrompt, type RetrievedChunk } from '../lib/rag/ragPrompt';
import {
  deleteRagDocument,
  getRagModelFile,
  listAllRagChunks,
  listRagDocuments,
  saveRagDocumentWithChunks,
  saveRagModelFile,
  type RagChunkRecord,
  type RagDocumentRecord,
} from '../lib/rag/ragStore';

const MIN_SIMILARITY_SCORE = 0.2;

class RagStore {
  documents = $state<RagDocumentRecord[]>([]);
  modelFileName = $state<string | null>(null);
  vocabFileName = $state<string | null>(null);
  modelReady = $state(false);
  loadingModel = $state(false);
  indexing = $state(false);
  statusMessage = $state('');
  errorMessage = $state('');

  private readonly embedder = new OnnxEmbedder();
  private readonly index = new QuantizedHnswIndex();
  private readonly chunkMap = new Map<string, RagChunkRecord>();
  private hydrated = false;

  get hasDocuments(): boolean {
    return this.documents.length > 0;
  }

  get isReady(): boolean {
    return this.modelReady && this.embedder.isReady();
  }

  async init(): Promise<void> {
    if (this.hydrated) return;
    this.hydrated = true;
    try {
      const [docs, chunks, modelRec, vocabRec] = await Promise.all([
        listRagDocuments(),
        listAllRagChunks(),
        getRagModelFile('model.onnx'),
        getRagModelFile('vocab.txt'),
      ]);
      this.documents = docs;
      this.index.clear();
      this.chunkMap.clear();
      for (const c of chunks) {
        this.chunkMap.set(c.id, c);
        this.index.add(c.id, { data: new Int8Array(c.vector), scale: c.scale });
      }
      this.modelFileName = modelRec?.name ?? null;
      this.vocabFileName = vocabRec?.name ?? null;
      if (modelRec && vocabRec && modelRec.data instanceof ArrayBuffer && typeof vocabRec.data === 'string') {
        await this.loadEmbedder(modelRec.data, vocabRec.data);
      }
    } catch (e) {
      this.errorMessage = e instanceof Error ? e.message : String(e);
    }
  }

  private async loadEmbedder(modelBytes: ArrayBuffer, vocabText: string): Promise<void> {
    this.loadingModel = true;
    this.errorMessage = '';
    try {
      await this.embedder.load(modelBytes, vocabText);
      this.modelReady = this.embedder.isReady();
    } catch (e) {
      this.modelReady = false;
      this.errorMessage = e instanceof Error ? e.message : String(e);
    } finally {
      this.loadingModel = false;
    }
  }

  async importModelFile(file: File): Promise<boolean> {
    this.errorMessage = '';
    this.statusMessage = '';
    try {
      const buf = await file.arrayBuffer();
      await saveRagModelFile({
        key: 'model.onnx',
        name: file.name,
        data: buf,
        size: buf.byteLength,
        updatedAt: Date.now(),
      });
      this.modelFileName = file.name;
      const vocabRec = await getRagModelFile('vocab.txt');
      if (vocabRec && typeof vocabRec.data === 'string') {
        await this.loadEmbedder(buf, vocabRec.data);
      }
      return true;
    } catch (e) {
      this.errorMessage = e instanceof Error ? e.message : String(e);
      return false;
    }
  }

  async importVocabFile(file: File): Promise<boolean> {
    this.errorMessage = '';
    this.statusMessage = '';
    try {
      const text = await file.text();
      await saveRagModelFile({
        key: 'vocab.txt',
        name: file.name,
        data: text,
        size: text.length,
        updatedAt: Date.now(),
      });
      this.vocabFileName = file.name;
      const modelRec = await getRagModelFile('model.onnx');
      if (modelRec && modelRec.data instanceof ArrayBuffer) {
        await this.loadEmbedder(modelRec.data, text);
      }
      return true;
    } catch (e) {
      this.errorMessage = e instanceof Error ? e.message : String(e);
      return false;
    }
  }

  async ingestDocument(file: File): Promise<{ ok: boolean; errorCode?: 'model_not_ready' | 'unsupported_doc' | 'unsupported_type' | 'empty' | 'failed' }> {
    this.errorMessage = '';
    this.statusMessage = '';
    const check = checkSupportedRagFile(file.name, file.type);
    if (!check.ok) {
      return { ok: false, errorCode: check.reason };
    }
    if (!this.isReady) {
      return { ok: false, errorCode: 'model_not_ready' };
    }

    this.indexing = true;
    try {
      let drafts;
      if (check.sourceType === 'PDF') {
        const pages = await extractPdfPages(await file.arrayBuffer());
        drafts = chunkPdfPages(file.name, pages);
      } else {
        const text = await file.text();
        drafts = chunkPlainText(file.name, text);
      }

      if (drafts.length === 0) {
        return { ok: false, errorCode: 'empty' };
      }

      const docId = `rag-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
      const records: RagChunkRecord[] = [];
      for (const d of drafts) {
        const vec = await this.embedder.embed(d.text);
        const q = quantizeInt8(vec);
        const raw = new ArrayBuffer(q.data.byteLength);
        new Int8Array(raw).set(q.data);
        const rec: RagChunkRecord = {
          id: `${docId}#${d.chunkIndex}`,
          documentId: docId,
          chunkIndex: d.chunkIndex,
          text: d.text,
          sourceFileName: d.sourceFileName,
          sourceType: d.sourceType,
          pageNumber: d.pageNumber,
          startLine: d.startLine,
          endLine: d.endLine,
          citationAnchor: d.citationAnchor,
          vector: raw,
          scale: q.scale,
        };
        records.push(rec);
      }

      const doc: RagDocumentRecord = {
        id: docId,
        fileName: file.name,
        sourceType: check.sourceType,
        chunkCount: records.length,
        createdAt: Date.now(),
      };
      await saveRagDocumentWithChunks(doc, records);

      for (const rec of records) {
        this.chunkMap.set(rec.id, rec);
        this.index.add(rec.id, { data: new Int8Array(rec.vector), scale: rec.scale });
      }
      this.documents = [doc, ...this.documents];
      return { ok: true };
    } catch (e) {
      this.errorMessage = e instanceof Error ? e.message : String(e);
      return { ok: false, errorCode: 'failed' };
    } finally {
      this.indexing = false;
    }
  }

  async removeDocument(documentId: string): Promise<void> {
    this.errorMessage = '';
    try {
      const removedIds = await deleteRagDocument(documentId);
      for (const cid of removedIds) {
        this.chunkMap.delete(cid);
        this.index.remove(cid);
      }
      // Also clean up any in-memory chunks if IDB was unavailable
      for (const [cid, c] of this.chunkMap.entries()) {
        if (c.documentId === documentId) {
          this.chunkMap.delete(cid);
          this.index.remove(cid);
        }
      }
      this.documents = this.documents.filter((d) => d.id !== documentId);
    } catch (e) {
      this.errorMessage = e instanceof Error ? e.message : String(e);
    }
  }

  /**
   * Retrieves top-k relevant chunks for a user prompt and splices them into the prompt with
   * citations. Emits "searching your documents" before retrieval and "found N relevant sections"
   * after retrieval via onStatus.
   */
  async retrieveForPrompt(
    userPrompt: string,
    topK = 4,
    onStatus?: (status: string) => void,
  ): Promise<{ prompt: string; chunks: RetrievedChunk[] }> {
    if (!this.isReady || this.index.size === 0 || !userPrompt.trim()) {
      return { prompt: userPrompt, chunks: [] };
    }

    onStatus?.(formatSearchingStatus(this.documents.map((d) => d.fileName)));
    try {
      const queryVec = await this.embedder.embed(userPrompt);
      const hits = this.index.search(queryVec, topK);
      const chunks: RetrievedChunk[] = [];
      for (const hit of hits) {
        if (hit.score < MIN_SIMILARITY_SCORE) continue;
        const rec = this.chunkMap.get(hit.id);
        if (!rec) continue;
        chunks.push({
          id: rec.id,
          documentId: rec.documentId,
          text: rec.text,
          sourceFileName: rec.sourceFileName,
          sourceType: rec.sourceType,
          pageNumber: rec.pageNumber,
          startLine: rec.startLine,
          endLine: rec.endLine,
          citationAnchor: rec.citationAnchor,
          score: hit.score,
        });
      }
      onStatus?.(formatFoundStatus(chunks));
      return { prompt: spliceRagPrompt(userPrompt, chunks), chunks };
    } catch {
      onStatus?.('');
      return { prompt: userPrompt, chunks: [] };
    }
  }
}

export const rag = new RagStore();
