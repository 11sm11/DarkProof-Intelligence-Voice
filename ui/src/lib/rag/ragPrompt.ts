// RAG prompt splicing with inline citations and SSE-style status messages
// ("searching your documents" / "found N relevant sections") matching Vocal MOE Android.

import type { RagSourceType } from './ragChunker';

export interface RetrievedChunk {
  id: string;
  documentId: string;
  text: string;
  sourceFileName: string;
  sourceType: RagSourceType;
  pageNumber: number | null;
  startLine: number | null;
  endLine: number | null;
  citationAnchor: string;
  score: number;
}

export function formatCitation(chunk: RetrievedChunk): string {
  if (chunk.sourceType === 'PDF' && chunk.pageNumber !== null) {
    return `${chunk.sourceFileName} (p. ${chunk.pageNumber})`;
  }
  if (chunk.startLine !== null && chunk.endLine !== null) {
    return chunk.startLine === chunk.endLine
      ? `${chunk.sourceFileName} (L${chunk.startLine})`
      : `${chunk.sourceFileName} (L${chunk.startLine}-${chunk.endLine})`;
  }
  return chunk.sourceFileName;
}

function uniqueNames(names: readonly string[]): string[] {
  const seen = new Set<string>();
  const out: string[] = [];
  for (const n of names) {
    if (!seen.has(n)) {
      seen.add(n);
      out.push(n);
    }
  }
  return out;
}

export function formatSearchingStatus(fileNames: readonly string[]): string {
  const uniq = uniqueNames(fileNames);
  if (uniq.length === 0) return 'searching your documents';
  return `searching your documents (${uniq.join(', ')})`;
}

export function formatFoundStatus(chunks: readonly RetrievedChunk[]): string {
  const count = chunks.length;
  const label = count === 1 ? '1 relevant section' : `${count} relevant sections`;
  if (count === 0) return 'found 0 relevant sections';
  const uniq = uniqueNames(chunks.map((c) => c.sourceFileName));
  return `found ${label} (${uniq.join(', ')})`;
}

export function spliceRagPrompt(userPrompt: string, chunks: readonly RetrievedChunk[]): string {
  if (chunks.length === 0) return userPrompt;
  const contextLines = chunks.map((c, idx) => `[${idx + 1}] ${formatCitation(c)}\n${c.text}`);
  return [
    'Use the following retrieved document excerpts to answer the question. Cite sources using [1], [2], etc.',
    '',
    ...contextLines,
    '',
    `Question: ${userPrompt}`,
  ].join('\n');
}
