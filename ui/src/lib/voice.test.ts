import { describe, expect, it, vi } from 'vitest';
import { classifyDocumentFile, formatAttachedDocumentsPrompt } from './documentFiles';
import {
  clampSpeechRate,
  createDictationController,
  isSttSupported,
  isTtsSupported,
  speakText,
  stripMarkdownForSpeech,
  type SpeechRecognitionLike,
  type VoiceHostWindow,
} from './voice';

describe('voice helpers', () => {
  it('gracefully reports unavailable when Web Speech APIs are absent', () => {
    const emptyHost: VoiceHostWindow = {};
    expect(isSttSupported(emptyHost)).toBe(false);
    expect(isTtsSupported(emptyHost)).toBe(false);

    const ctrl = createDictationController({ onTranscript: () => {} }, emptyHost);
    expect(ctrl.supported).toBe(false);
    expect(ctrl.start()).toBe(false);
    expect(speakText('Hello', {}, emptyHost)).toBe(false);
  });

  it('handles dictation lifecycle with a mocked webkitSpeechRecognition', () => {
    let instance: SpeechRecognitionLike | null = null;
    class MockRec implements SpeechRecognitionLike {
      continuous = false;
      interimResults = false;
      lang = '';
      onresult: SpeechRecognitionLike['onresult'] = null;
      onerror: SpeechRecognitionLike['onerror'] = null;
      onend: SpeechRecognitionLike['onend'] = null;
      start = vi.fn();
      stop = vi.fn(() => this.onend?.());
      constructor() {
        instance = this;
      }
    }

    const onTranscript = vi.fn();
    const onEnd = vi.fn();
    const ctrl = createDictationController({ onTranscript, onEnd }, { webkitSpeechRecognition: MockRec });
    expect(ctrl.supported).toBe(true);
    expect(ctrl.start()).toBe(true);
    expect(instance).not.toBeNull();

    instance!.onresult?.({
      resultIndex: 0,
      results: {
        length: 2,
        0: { isFinal: true, 0: { transcript: 'hello ' } },
        1: { isFinal: false, 0: { transcript: 'world' } },
      },
    });
    expect(onTranscript).toHaveBeenCalledWith('hello ', 'world');

    ctrl.stop();
    expect(onEnd).toHaveBeenCalledTimes(1);
  });

  it('strips markdown and citations for speech and clamps speech rate', () => {
    const clean = stripMarkdownForSpeech('## Heading\nSee [docs](https://example.com) [1] and `code`!\n```js\nconst x = 1;\n```');
    expect(clean).toBe('Heading See docs and code!');
    expect(clampSpeechRate(0.1)).toBe(0.5);
    expect(clampSpeechRate(3.5)).toBe(2);
    expect(clampSpeechRate(Number.NaN)).toBe(1);
  });
});

describe('documentFiles helpers', () => {
  it('classifies PDF and plain text and rejects .doc/.docx', () => {
    expect(classifyDocumentFile('a.pdf')).toBe('pdf');
    expect(classifyDocumentFile('notes.md')).toBe('text');
    expect(classifyDocumentFile('old.doc')).toBe('unsupported_doc');
    expect(classifyDocumentFile('new.docx')).toBe('unsupported_doc');
    expect(classifyDocumentFile('photo.png')).toBe('unsupported_type');
  });

  it('formats attached text documents into the outgoing prompt', () => {
    const out = formatAttachedDocumentsPrompt(
      [{ id: '1', name: 'memo.txt', kind: 'text', text: 'Quarterly summary' }],
      'Summarize this',
    );
    expect(out).toContain('[Attached file: memo.txt]');
    expect(out).toContain('Quarterly summary');
    expect(out).toContain('Summarize this');
  });
});
