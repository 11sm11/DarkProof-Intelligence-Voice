import { describe, expect, it } from 'vitest';
import { WordPieceTokenizer, meanPoolAndNormalize } from './onnxEmbedder';
import {
  formatCitation,
  formatFoundStatus,
  formatSearchingStatus,
  spliceRagPrompt,
  type RetrievedChunk,
} from './ragPrompt';

const sampleChunks: RetrievedChunk[] = [
  {
    id: 'd1#0',
    documentId: 'd1',
    text: 'Vocal MOE runs locally with quantized embeddings.',
    sourceFileName: 'guide.pdf',
    sourceType: 'PDF',
    pageNumber: 4,
    startLine: null,
    endLine: null,
    citationAnchor: '#page=4',
    score: 0.91,
  },
  {
    id: 'd2#1',
    documentId: 'd2',
    text: 'Set chunk overlap to 100 characters.',
    sourceFileName: 'notes.txt',
    sourceType: 'TEXT',
    pageNumber: null,
    startLine: 12,
    endLine: 18,
    citationAnchor: '#L12-18',
    score: 0.84,
  },
];

describe('ragPrompt & tokenizer', () => {
  it('formats PDF and plain-text citations and splices them into the prompt', () => {
    expect(formatCitation(sampleChunks[0])).toBe('guide.pdf (p. 4)');
    expect(formatCitation(sampleChunks[1])).toBe('notes.txt (L12-18)');

    const spliced = spliceRagPrompt('How does RAG work?', sampleChunks);
    expect(spliced).toContain('[1] guide.pdf (p. 4)');
    expect(spliced).toContain('[2] notes.txt (L12-18)');
    expect(spliced).toContain('Question: How does RAG work?');

    // Unchanged when no chunks are retrieved
    expect(spliceRagPrompt('Plain question', [])).toBe('Plain question');
  });

  it('formats searching and found status messages with deduplicated file names', () => {
    expect(formatSearchingStatus(['guide.pdf', 'notes.txt', 'guide.pdf'])).toBe(
      'searching your documents (guide.pdf, notes.txt)',
    );
    expect(formatFoundStatus(sampleChunks)).toBe('found 2 relevant sections (guide.pdf, notes.txt)');
    expect(formatFoundStatus([sampleChunks[0]])).toBe('found 1 relevant section (guide.pdf)');
    expect(formatFoundStatus([])).toBe('found 0 relevant sections');
  });

  it('tokenizes text with WordPiece and mean-pools + L2-normalizes embeddings', () => {
    const vocab = ['[PAD]', '[UNK]', '[CLS]', '[SEP]', 'vocal', 'moe', 'play', '##ing'].join('\n');
    const tok = new WordPieceTokenizer(vocab);
    const out = tok.tokenize('Vocal playing!');
    expect(Array.from(out.inputIds)).toEqual([2n, 4n, 6n, 7n, 1n, 3n]);
    expect(Array.from(out.attentionMask)).toEqual([1n, 1n, 1n, 1n, 1n, 1n]);

    const hidden = new Float32Array([
      1, 0, 0, 0,
      0, 1, 0, 0,
      9, 9, 9, 9, // masked out
    ]);
    const mask = new BigInt64Array([1n, 1n, 0n]);
    const pooled = meanPoolAndNormalize(hidden, mask, 3, 4);
    expect(pooled[0]).toBeCloseTo(Math.SQRT1_2, 5);
    expect(pooled[1]).toBeCloseTo(Math.SQRT1_2, 5);
    expect(pooled[2]).toBe(0);
  });
});
