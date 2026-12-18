// File attachment support for Vocal MOE web UI: PDF (via pdfjs-dist) and plain text files only.
// Rejects .doc/.docx and unsupported binary files. For scanned PDFs (no extractable text),
// renders pages to JPEG data URLs when the loaded model supports vision, or reports a clear notice.

export interface ExtractedPdfPage {
  pageNumber: number;
  text: string;
}

export interface AttachedTextDocument {
  id: string;
  name: string;
  kind: 'text';
  text: string;
  pageCount?: number;
}

export interface AttachedImageDocument {
  id: string;
  name: string;
  kind: 'images';
  images: string[];
  pageCount: number;
}

export type AttachedDocument = AttachedTextDocument | AttachedImageDocument;

export type DocumentReadResult =
  | { ok: true; doc: AttachedDocument }
  | { ok: false; code: 'unsupported_doc' | 'unsupported_type' | 'scanned_pdf_no_vision' | 'empty_file' | 'read_failed'; detail?: string };

const TEXT_EXTENSIONS = new Set([
  'txt', 'md', 'markdown', 'json', 'csv', 'tsv', 'xml', 'yaml', 'yml', 'toml',
  'ini', 'cfg', 'conf', 'log', 'html', 'htm', 'css', 'js', 'mjs', 'cjs', 'ts',
  'mts', 'cts', 'jsx', 'tsx', 'svelte', 'py', 'java', 'kt', 'kts', 'c', 'cc',
  'cpp', 'cxx', 'h', 'hpp', 'rs', 'go', 'sh', 'bash', 'ps1', 'bat', 'sql', 'rtf',
]);

const MAX_ATTACHED_CHARS = 48_000;
const MAX_SCANNED_PDF_PAGES = 4;

export function fileExtension(fileName: string): string {
  const idx = fileName.lastIndexOf('.');
  return idx >= 0 ? fileName.slice(idx + 1).toLowerCase() : '';
}

export function classifyDocumentFile(fileName: string, mimeType = ''): 'pdf' | 'text' | 'unsupported_doc' | 'unsupported_type' {
  const ext = fileExtension(fileName);
  const mime = mimeType.toLowerCase();
  if (ext === 'doc' || ext === 'docx' || mime.includes('msword') || mime.includes('wordprocessingml')) {
    return 'unsupported_doc';
  }
  if (ext === 'pdf' || mime === 'application/pdf') {
    return 'pdf';
  }
  if (TEXT_EXTENSIONS.has(ext) || mime.startsWith('text/') || mime === 'application/json' || mime === 'application/xml') {
    return 'text';
  }
  return 'unsupported_type';
}

let pdfjsReady = false;
async function loadPdfJs() {
  const pdfjs = await import('pdfjs-dist');
  if (!pdfjsReady) {
    pdfjs.GlobalWorkerOptions.workerSrc = new URL('pdfjs-dist/build/pdf.worker.min.mjs', import.meta.url).toString();
    pdfjsReady = true;
  }
  return pdfjs;
}

/** Extracts text page-by-page (1-based page numbers) from a PDF ArrayBuffer using pdfjs-dist. */
export async function extractPdfPages(data: ArrayBuffer): Promise<ExtractedPdfPage[]> {
  const pdfjs = await loadPdfJs();
  const loadingTask = pdfjs.getDocument({ data: new Uint8Array(data.slice(0)) });
  const pdf = await loadingTask.promise;
  const pages: ExtractedPdfPage[] = [];
  try {
    for (let p = 1; p <= pdf.numPages; p++) {
      const page = await pdf.getPage(p);
      const content = await page.getTextContent();
      const parts: string[] = [];
      for (const item of content.items) {
        if ('str' in item && typeof item.str === 'string') {
          parts.push(item.str);
          if ('hasEOL' in item && item.hasEOL) parts.push('\n');
          else parts.push(' ');
        }
      }
      const text = parts.join('').replace(/[ \t]+\n/g, '\n').replace(/ {2,}/g, ' ').trim();
      pages.push({ pageNumber: p, text });
    }
  } finally {
    await loadingTask.destroy();
  }
  return pages;
}

/** Renders up to maxPages pages of a scanned PDF into JPEG data URLs for vision-capable models. */
export async function renderPdfPagesToImages(data: ArrayBuffer, maxPages = MAX_SCANNED_PDF_PAGES): Promise<{ images: string[]; totalPages: number }> {
  if (typeof document === 'undefined') return { images: [], totalPages: 0 };
  const pdfjs = await loadPdfJs();
  const loadingTask = pdfjs.getDocument({ data: new Uint8Array(data.slice(0)) });
  const pdf = await loadingTask.promise;
  const images: string[] = [];
  const count = Math.min(pdf.numPages, maxPages);
  try {
    for (let p = 1; p <= count; p++) {
      const page = await pdf.getPage(p);
      const viewport = page.getViewport({ scale: 1.5 });
      const canvas = document.createElement('canvas');
      canvas.width = Math.max(1, Math.round(viewport.width));
      canvas.height = Math.max(1, Math.round(viewport.height));
      const ctx = canvas.getContext('2d');
      if (!ctx) continue;
      await page.render({ canvas, canvasContext: ctx, viewport }).promise;
      images.push(canvas.toDataURL('image/jpeg', 0.85));
    }
    return { images, totalPages: pdf.numPages };
  } finally {
    await loadingTask.destroy();
  }
}

export async function readAttachedDocument(file: File, canVision: boolean): Promise<DocumentReadResult> {
  const kind = classifyDocumentFile(file.name, file.type);
  if (kind === 'unsupported_doc') return { ok: false, code: 'unsupported_doc' };
  if (kind === 'unsupported_type') return { ok: false, code: 'unsupported_type' };

  const id = `doc-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  try {
    if (kind === 'text') {
      const text = (await file.text()).trim();
      if (!text) return { ok: false, code: 'empty_file' };
      return { ok: true, doc: { id, name: file.name, kind: 'text', text } };
    }

    const buf = await file.arrayBuffer();
    const pages = await extractPdfPages(buf);
    const nonEmpty = pages.filter((p) => p.text.length > 0);
    if (nonEmpty.length > 0) {
      const combined = nonEmpty.map((p) => `--- Page ${p.pageNumber} ---\n${p.text}`).join('\n\n');
      return { ok: true, doc: { id, name: file.name, kind: 'text', text: combined, pageCount: pages.length } };
    }

    // Scanned PDF: render pages as images only when the active model supports vision.
    if (!canVision) {
      return { ok: false, code: 'scanned_pdf_no_vision' };
    }
    const rendered = await renderPdfPagesToImages(buf);
    if (rendered.images.length === 0) {
      return { ok: false, code: 'scanned_pdf_no_vision' };
    }
    return {
      ok: true,
      doc: { id, name: file.name, kind: 'images', images: rendered.images, pageCount: rendered.totalPages },
    };
  } catch (e) {
    return { ok: false, code: 'read_failed', detail: e instanceof Error ? e.message : String(e) };
  }
}

/** Splices attached plain-text / extracted-PDF documents ahead of the user's message text. */
export function formatAttachedDocumentsPrompt(docs: AttachedDocument[], userText: string): string {
  const textDocs = docs.filter((d): d is AttachedTextDocument => d.kind === 'text');
  if (textDocs.length === 0) return userText;
  const blocks = textDocs.map((d) => {
    const body =
      d.text.length > MAX_ATTACHED_CHARS
        ? `${d.text.slice(0, MAX_ATTACHED_CHARS)}\n[...truncated after ${MAX_ATTACHED_CHARS} characters]`
        : d.text;
    return `[Attached file: ${d.name}]\n${body}\n[/Attached file]`;
  });
  const trimmed = userText.trim();
  return trimmed ? `${blocks.join('\n\n')}\n\n${trimmed}` : blocks.join('\n\n');
}
