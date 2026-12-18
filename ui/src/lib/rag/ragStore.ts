// IndexedDB persistence for Vocal MOE on-device RAG (database: vocal_moe_rag).
// Stores indexed documents, chunks with citation metadata + quantized int8 vectors,
// and the imported model.onnx + vocab.txt blobs so users never have to locate app-data folders.

import type { RagSourceType } from './ragChunker';

export const RAG_DB_NAME = 'vocal_moe_rag';
const RAG_DB_VERSION = 1;

export interface RagDocumentRecord {
  id: string;
  fileName: string;
  sourceType: RagSourceType;
  chunkCount: number;
  createdAt: number;
}

export interface RagChunkRecord {
  id: string;
  documentId: string;
  chunkIndex: number;
  text: string;
  sourceFileName: string;
  sourceType: RagSourceType;
  pageNumber: number | null;
  startLine: number | null;
  endLine: number | null;
  citationAnchor: string;
  /** Raw bytes of Int8Array (384 bytes per chunk). */
  vector: ArrayBuffer;
  scale: number;
}

export type RagModelFileKey = 'model.onnx' | 'vocab.txt';

export interface RagModelFileRecord {
  key: RagModelFileKey;
  name: string;
  data: ArrayBuffer | string;
  size: number;
  updatedAt: number;
}

function hasIndexedDb(): boolean {
  return typeof indexedDB !== 'undefined';
}

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(RAG_DB_NAME, RAG_DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains('documents')) {
        db.createObjectStore('documents', { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains('chunks')) {
        const store = db.createObjectStore('chunks', { keyPath: 'id' });
        store.createIndex('by_document', 'documentId', { unique: false });
      }
      if (!db.objectStoreNames.contains('model_files')) {
        db.createObjectStore('model_files', { keyPath: 'key' });
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('Failed to open vocal_moe_rag IndexedDB'));
  });
}

function txDone(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error ?? new Error('IndexedDB transaction failed'));
    tx.onabort = () => reject(tx.error ?? new Error('IndexedDB transaction aborted'));
  });
}

function reqPromise<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('IndexedDB request failed'));
  });
}

export async function listRagDocuments(): Promise<RagDocumentRecord[]> {
  if (!hasIndexedDb()) return [];
  const db = await openDb();
  try {
    const tx = db.transaction('documents', 'readonly');
    const docs = await reqPromise(tx.objectStore('documents').getAll() as IDBRequest<RagDocumentRecord[]>);
    return docs.sort((a, b) => b.createdAt - a.createdAt);
  } finally {
    db.close();
  }
}

export async function listAllRagChunks(): Promise<RagChunkRecord[]> {
  if (!hasIndexedDb()) return [];
  const db = await openDb();
  try {
    const tx = db.transaction('chunks', 'readonly');
    return await reqPromise(tx.objectStore('chunks').getAll() as IDBRequest<RagChunkRecord[]>);
  } finally {
    db.close();
  }
}

export async function saveRagDocumentWithChunks(doc: RagDocumentRecord, chunks: RagChunkRecord[]): Promise<void> {
  if (!hasIndexedDb()) return;
  const db = await openDb();
  try {
    const tx = db.transaction(['documents', 'chunks'], 'readwrite');
    tx.objectStore('documents').put(doc);
    const chunkStore = tx.objectStore('chunks');
    for (const c of chunks) chunkStore.put(c);
    await txDone(tx);
  } finally {
    db.close();
  }
}

export async function deleteRagDocument(documentId: string): Promise<string[]> {
  if (!hasIndexedDb()) return [];
  const db = await openDb();
  const removedChunkIds: string[] = [];
  try {
    const tx = db.transaction(['documents', 'chunks'], 'readwrite');
    tx.objectStore('documents').delete(documentId);
    const index = tx.objectStore('chunks').index('by_document');
    const keys = await reqPromise(index.getAllKeys(documentId));
    const chunkStore = tx.objectStore('chunks');
    for (const k of keys) {
      removedChunkIds.push(String(k));
      chunkStore.delete(k);
    }
    await txDone(tx);
    return removedChunkIds;
  } finally {
    db.close();
  }
}

export async function saveRagModelFile(record: RagModelFileRecord): Promise<void> {
  if (!hasIndexedDb()) return;
  const db = await openDb();
  try {
    const tx = db.transaction('model_files', 'readwrite');
    tx.objectStore('model_files').put(record);
    await txDone(tx);
  } finally {
    db.close();
  }
}

export async function getRagModelFile(key: RagModelFileKey): Promise<RagModelFileRecord | null> {
  if (!hasIndexedDb()) return null;
  const db = await openDb();
  try {
    const tx = db.transaction('model_files', 'readonly');
    const rec = await reqPromise(tx.objectStore('model_files').get(key) as IDBRequest<RagModelFileRecord | undefined>);
    return rec ?? null;
  } finally {
    db.close();
  }
}
