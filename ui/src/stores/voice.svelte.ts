// Reactive Svelte 5 store for Vocal MOE Voice (Web Speech API STT + TTS).

import {
  clampSpeechRate,
  isSttSupported,
  isTtsSupported,
  listSpeechVoices,
  speakText,
  stopSpeaking as cancelSpeech,
  type VoiceOption,
} from '../lib/voice';

const STORAGE_KEY = 'vocal_moe.voice';

interface SavedVoicePrefs {
  ttsEnabled?: boolean;
  voiceURI?: string;
  rate?: number;
}

export const VOICE_RATES = [0.75, 1, 1.25, 1.5] as const;

function loadPrefs(): SavedVoicePrefs {
  if (typeof localStorage === 'undefined') return {};
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    return raw ? (JSON.parse(raw) as SavedVoicePrefs) : {};
  } catch {
    return {};
  }
}

class VoiceStore {
  ttsEnabled = $state(false);
  voiceURI = $state('');
  rate = $state(1);
  speaking = $state(false);
  listening = $state(false);
  sttAvailable = $state(false);
  ttsAvailable = $state(false);
  voices = $state<VoiceOption[]>([]);

  constructor() {
    const saved = loadPrefs();
    this.ttsEnabled = Boolean(saved.ttsEnabled);
    this.voiceURI = typeof saved.voiceURI === 'string' ? saved.voiceURI : '';
    this.rate = clampSpeechRate(saved.rate ?? 1);

    if (typeof window !== 'undefined') {
      this.sttAvailable = isSttSupported();
      this.ttsAvailable = isTtsSupported();
      this.refreshVoices();
      if (this.ttsAvailable && 'speechSynthesis' in window) {
        window.speechSynthesis.addEventListener?.('voiceschanged', () => this.refreshVoices());
      }
    }
  }

  refreshVoices(): void {
    this.voices = listSpeechVoices();
  }

  private persist(): void {
    if (typeof localStorage === 'undefined') return;
    try {
      localStorage.setItem(
        STORAGE_KEY,
        JSON.stringify({
          ttsEnabled: this.ttsEnabled,
          voiceURI: this.voiceURI,
          rate: this.rate,
        }),
      );
    } catch {
      // Ignore storage quota errors.
    }
  }

  setTtsEnabled(on: boolean): void {
    this.ttsEnabled = on;
    if (!on) this.stopSpeaking();
    this.persist();
  }

  setVoiceURI(uri: string): void {
    this.voiceURI = uri;
    this.persist();
  }

  setRate(rate: number): void {
    this.rate = clampSpeechRate(rate);
    this.persist();
  }

  speak(text: string): boolean {
    if (!this.ttsAvailable || !this.ttsEnabled) return false;
    return speakText(text, {
      voiceURI: this.voiceURI || undefined,
      rate: this.rate,
      onStart: () => (this.speaking = true),
      onEnd: () => (this.speaking = false),
      onError: () => (this.speaking = false),
    });
  }

  stopSpeaking(): void {
    cancelSpeech();
    this.speaking = false;
  }
}

export const voice = new VoiceStore();
