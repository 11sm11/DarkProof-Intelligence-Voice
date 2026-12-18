// Overlapping document chunking for Vocal MOE on-device RAG.
// Preserves source file name, source type (PDF | TEXT), 1-based PDF page number,
// 1-based plain-text startLine/endLine, and deep-link citation anchor (#page=N or #Lstart-end).

import { classifyDocumentFile, type ExtractedPdfPage } from '../documentFiles';

export type RagSourceType = 'PDF' | 'TEXT';

export const DEFAULT_CHUNK_SIZE = 500;
export const DEFAULT_CHUNK_OVERLAP = 100;

export interface ChunkDraft {
  chunkIndex: number;
  text: string;
  sourceFileName: string;
  sourceType: RagSourceType;
  pageNumber: number | null;
  startLine: number | null;
  endLine: number | null;
  citationAnchor: string;
}

export function checkSupportedRagFile(fileName: string, mimeType = ''): { ok: true; sourceType: RagSourceType } | { ok: false; reason: 'unsupported_doc' | 'unsupported_type' } {
  const cls = classifyDocumentFile(fileName, mimeType);
  if (cls === 'pdf') return { ok: true, sourceType: 'PDF' };
  if (cls === 'text') return { ok: true, sourceType: 'TEXT' };
  return { ok: false, reason: cls };
}

function lineNumberAt(lineStarts: number[], offset: number): number {
  let lo = 0;
  let hi = lineStarts.length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (lineStarts[mid] <= offset) lo = mid + 1;
    else hi = mid - 1;
  }
  return Math.max(1, hi + 1);
}

/** Splits a plain-text document into overlapping windows with 1-based line ranges. */
export function chunkPlainText(
  fileName: string,
  content: string,
  chunkSize = DEFAULT_CHUNK_SIZE,
  overlap = DEFAULT_CHUNK_OVERLAP,
): ChunkDraft[] {
  const normalized = content.replace(/\r\n?/g, '\n');
  if (!normalized.trim()) return [];
  const size = Math.max(50, chunkSize);
  const step = Math.max(1, size - Math.min(overlap, size - 1));

  const lineStarts: number[] = [0];
  for (let i = 0; i < normalized.length; i++) {
    if (normalized.charCodeAt(i) === 10) lineStarts.push(i + 1);
  }

  const out: ChunkDraft[] = [];
  let start = 0;
  while (start < normalized.length) {
    const rawEnd = Math.min(normalized.length, start + size);
    const slice = normalized.slice(start, rawEnd);
    const trimmed = slice.trim();
    if (trimmed.length > 0) {
      const leadTrim = slice.indexOf(trimmed);
      const actualStart = start + Math.max(0, leadTrim);
      const actualEnd = Math.max(actualStart, actualStart + trimmed.length - 1);
      const startLine = lineNumberAt(lineStarts, actualStart);
      const endLine = lineNumberAt(lineStarts, actualEnd);
      out.push({
        chunkIndex: out.length,
        text: trimmed,
        sourceFileName: fileName,
        sourceType: 'TEXT',
        pageNumber: null,
        startLine,
        endLine,
        citationAnchor: `#L${startLine}-${endLine}`,
      });
    }
    if (rawEnd >= normalized.length) break;
    start += step;
  }
  return out;
}

/** Splits PDF pages (1-based) into overlapping windows with page number citation metadata. */
export function chunkPdfPages(
  fileName: string,
  pages: ExtractedPdfPage[],
  chunkSize = DEFAULT_CHUNK_SIZE,
  overlap = DEFAULT_CHUNK_OVERLAP,
): ChunkDraft[] {
  const size = Math.max(50, chunkSize);
  const step = Math.max(1, size - Math.min(overlap, size - 1));
  const out: ChunkDraft[] = [];

  for (const page of pages) {
    const text = page.text.trim();
    if (!text) continue;
    let start = 0;
    while (start < text.length) {
      const end = Math.min(text.length, start + size);
      const piece = text.slice(start, end).trim();
      if (piece.length > 0) {
        out.push({
          chunkIndex: out.length,
          text: piece,
          sourceFileName: fileName,
          sourceType: 'PDF',
          pageNumber: page.pageNumber,
          startLine: null,
          endLine: null,
          citationAnchor: `#page=${page.pageNumber}`,
        });
      }
      if (end >= text.length) break;
      start += step;
    }
  }
  return out;
}
