// Web Speech API helpers for Vocal MOE Windows WebView2 (Edge Chromium) & browsers.
// Provides speech-to-text (SpeechRecognition / webkitSpeechRecognition) and text-to-speech
// (window.speechSynthesis), with graceful unavailable fallbacks.

export interface SpeechRecognitionResultLike {
  readonly isFinal: boolean;
  readonly 0: { readonly transcript: string };
}

export interface SpeechRecognitionEventLike {
  readonly resultIndex: number;
  readonly results: ArrayLike<SpeechRecognitionResultLike>;
}

export interface SpeechRecognitionLike {
  continuous: boolean;
  interimResults: boolean;
  lang: string;
  onresult: ((ev: SpeechRecognitionEventLike) => void) | null;
  onerror: ((ev: { error?: string }) => void) | null;
  onend: (() => void) | null;
  start(): void;
  stop(): void;
}

export interface SpeechRecognitionCtor {
  new (): SpeechRecognitionLike;
}

export interface VoiceHostWindow {
  SpeechRecognition?: SpeechRecognitionCtor;
  webkitSpeechRecognition?: SpeechRecognitionCtor;
  speechSynthesis?: SpeechSynthesis;
  SpeechSynthesisUtterance?: typeof SpeechSynthesisUtterance;
}

function defaultHost(): VoiceHostWindow | null {
  return typeof window !== 'undefined' ? (window as unknown as VoiceHostWindow) : null;
}

export function getSpeechRecognitionCtor(host: VoiceHostWindow | null = defaultHost()): SpeechRecognitionCtor | null {
  if (!host) return null;
  return host.SpeechRecognition ?? host.webkitSpeechRecognition ?? null;
}

export function isSttSupported(host: VoiceHostWindow | null = defaultHost()): boolean {
  return getSpeechRecognitionCtor(host) !== null;
}

export function isTtsSupported(host: VoiceHostWindow | null = defaultHost()): boolean {
  return Boolean(host?.speechSynthesis && typeof host.speechSynthesis.speak === 'function');
}

export interface VoiceOption {
  voiceURI: string;
  name: string;
  lang: string;
}

export function listSpeechVoices(host: VoiceHostWindow | null = defaultHost()): VoiceOption[] {
  if (!isTtsSupported(host) || !host?.speechSynthesis) return [];
  try {
    return host.speechSynthesis.getVoices().map((v) => ({
      voiceURI: v.voiceURI,
      name: v.name,
      lang: v.lang,
    }));
  } catch {
    return [];
  }
}

/** Strips Markdown syntax and citation tags so spoken replies sound clean and natural. */
export function stripMarkdownForSpeech(text: string): string {
  return text
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/\[\d+\]/g, '')
    .replace(/^#{1,6}\s+/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '')
    .replace(/[*_~]+/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

export function clampSpeechRate(rate: number): number {
  if (!Number.isFinite(rate)) return 1;
  return Math.min(2, Math.max(0.5, Math.round(rate * 100) / 100));
}

export interface SpeakOptions {
  voiceURI?: string;
  rate?: number;
  onStart?: () => void;
  onEnd?: () => void;
  onError?: () => void;
}

export function speakText(text: string, opts: SpeakOptions = {}, host: VoiceHostWindow | null = defaultHost()): boolean {
  if (!isTtsSupported(host) || !host?.speechSynthesis) return false;
  const cleaned = stripMarkdownForSpeech(text);
  if (!cleaned) return false;

  const UtteranceCtor = host.SpeechSynthesisUtterance ?? (typeof SpeechSynthesisUtterance !== 'undefined' ? SpeechSynthesisUtterance : null);
  if (!UtteranceCtor) return false;

  try {
    host.speechSynthesis.cancel();
    const u = new UtteranceCtor(cleaned);
    u.rate = clampSpeechRate(opts.rate ?? 1);
    if (opts.voiceURI) {
      const match = host.speechSynthesis.getVoices().find((v) => v.voiceURI === opts.voiceURI);
      if (match) u.voice = match;
    }
    u.onstart = () => opts.onStart?.();
    u.onend = () => opts.onEnd?.();
    u.onerror = () => opts.onError?.();
    host.speechSynthesis.speak(u);
    return true;
  } catch {
    opts.onError?.();
    return false;
  }
}

export function stopSpeaking(host: VoiceHostWindow | null = defaultHost()): void {
  if (!isTtsSupported(host) || !host?.speechSynthesis) return;
  try {
    host.speechSynthesis.cancel();
  } catch {
    // Ignore cancellation errors.
  }
}

export interface DictationCallbacks {
  onTranscript: (finalText: string, interimText: string) => void;
  onError?: (code: string) => void;
  onEnd?: () => void;
}

export interface DictationController {
  readonly supported: boolean;
  start(): boolean;
  stop(): void;
}

export function createDictationController(
  callbacks: DictationCallbacks,
  host: VoiceHostWindow | null = defaultHost(),
): DictationController {
  const Ctor = getSpeechRecognitionCtor(host);
  if (!Ctor) {
    return {
      supported: false,
      start: () => false,
      stop: () => {},
    };
  }
  let rec: SpeechRecognitionLike | null = null;
  return {
    supported: true,
    start(): boolean {
      try {
        rec = new Ctor();
        rec.continuous = true;
        rec.interimResults = true;
        rec.lang = typeof navigator !== 'undefined' && navigator.language ? navigator.language : 'en-US';
        rec.onresult = (ev) => {
          let finalText = '';
          let interimText = '';
          for (let i = ev.resultIndex; i < ev.results.length; i++) {
            const res = ev.results[i];
            const part = res[0]?.transcript ?? '';
            if (res.isFinal) finalText += part;
            else interimText += part;
          }
          callbacks.onTranscript(finalText, interimText);
        };
        rec.onerror = (ev) => {
          callbacks.onError?.(ev.error ?? 'unknown');
        };
        rec.onend = () => {
          rec = null;
          callbacks.onEnd?.();
        };
        rec.start();
        return true;
      } catch {
        rec = null;
        return false;
      }
    },
    stop(): void {
      if (rec) {
        try {
          rec.stop();
        } catch {
          // Ignore stop errors.
        }
        rec = null;
      }
    },
  };
}
