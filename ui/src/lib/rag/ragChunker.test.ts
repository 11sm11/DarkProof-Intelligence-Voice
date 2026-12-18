import { describe, expect, it } from 'vitest';
import { checkSupportedRagFile, chunkPdfPages, chunkPlainText } from './ragChunker';

describe('ragChunker', () => {
  it('accepts PDF and plain text and rejects .doc/.docx and binaries', () => {
    expect(checkSupportedRagFile('manual.pdf', 'application/pdf')).toEqual({ ok: true, sourceType: 'PDF' });
    expect(checkSupportedRagFile('notes.txt', 'text/plain')).toEqual({ ok: true, sourceType: 'TEXT' });
    expect(checkSupportedRagFile('README.md')).toEqual({ ok: true, sourceType: 'TEXT' });
    expect(checkSupportedRagFile('legacy.doc')).toEqual({ ok: false, reason: 'unsupported_doc' });
    expect(checkSupportedRagFile('report.docx')).toEqual({ ok: false, reason: 'unsupported_doc' });
    expect(checkSupportedRagFile('archive.zip')).toEqual({ ok: false, reason: 'unsupported_type' });
  });

  it('chunks plain text with overlap and 1-based line citations', () => {
    const lines = Array.from({ length: 20 }, (_, i) => `Line ${i + 1}: quick brown fox jumps over the lazy dog.`);
    const content = lines.join('\n');
    const chunks = chunkPlainText('notes.txt', content, 200, 50);

    expect(chunks.length).toBeGreaterThan(2);
    expect(chunks[0].sourceFileName).toBe('notes.txt');
    expect(chunks[0].sourceType).toBe('TEXT');
    expect(chunks[0].pageNumber).toBeNull();
    expect(chunks[0].startLine).toBe(1);
    expect(chunks[0].endLine).toBeGreaterThanOrEqual(chunks[0].startLine!);
    expect(chunks[0].citationAnchor).toBe(`#L${chunks[0].startLine}-${chunks[0].endLine}`);

    // Second chunk should overlap with the end of the first chunk
    const tailOfFirst = chunks[0].text.slice(-20);
    expect(chunks[1].text.includes(tailOfFirst.trim().slice(0, 12))).toBe(true);
    expect(chunks[chunks.length - 1].endLine).toBe(20);
  });

  it('chunks PDF pages with 1-based page metadata and skips blank pages', () => {
    const longPage = 'Alpha beta gamma delta. '.repeat(35);
    const chunks = chunkPdfPages(
      'spec.pdf',
      [
        { pageNumber: 1, text: longPage },
        { pageNumber: 2, text: '   ' },
        { pageNumber: 3, text: 'Final summary on page three.' },
      ],
      300,
      60,
    );

    expect(chunks.length).toBeGreaterThan(2);
    const p1 = chunks.filter((c) => c.pageNumber === 1);
    const p3 = chunks.filter((c) => c.pageNumber === 3);
    expect(p1.length).toBeGreaterThan(1);
    expect(p1[0].citationAnchor).toBe('#page=1');
    expect(p1[0].startLine).toBeNull();
    expect(p3).toHaveLength(1);
    expect(p3[0].citationAnchor).toBe('#page=3');
  });
});
