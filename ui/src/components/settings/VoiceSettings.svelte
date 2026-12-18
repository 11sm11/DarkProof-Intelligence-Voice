<script lang="ts">
  // Settings -> Voice: Web Speech API text-to-speech spoken replies, voice selector,
  // speech rate, and stop-speaking control.
  import Icon from '../Icon.svelte';
  import Segmented from './Segmented.svelte';
  import { VOICE_RATES, voice } from '../../stores/voice.svelte';
  import { t } from '../../lib/text';

  let toggleOptions = $derived([
    { value: 'off', label: t('settings.voice.off') },
    { value: 'on', label: t('settings.voice.on') },
  ]);
</script>

<section class="section" aria-labelledby="voice-title">
  <h2 id="voice-title">{t('settings.voice')}</h2>

  {#if !voice.ttsAvailable}
    <p class="muted small">{t('settings.voice.unavailable')}</p>
  {:else}
    <div class="setting">
      <div class="what">
        <span class="label">{t('settings.voice.spokenReplies')}</span>
        <span class="muted small">{t('settings.voice.spokenReplies.help')}</span>
      </div>
      <Segmented
        label={t('settings.voice.spokenReplies')}
        value={voice.ttsEnabled ? 'on' : 'off'}
        options={toggleOptions}
        onchange={(v: string) => voice.setTtsEnabled(v === 'on')}
      />
    </div>

    <div class="setting">
      <div class="what">
        <span class="label" id="voice-select-label">{t('settings.voice.voice')}</span>
        <span class="muted small">{t('settings.voice.voice.help')}</span>
      </div>
      <select
        aria-labelledby="voice-select-label"
        value={voice.voiceURI}
        onchange={(e) => voice.setVoiceURI((e.currentTarget as HTMLSelectElement).value)}
      >
        <option value="">{t('settings.voice.systemDefault')}</option>
        {#each voice.voices as opt (opt.voiceURI)}
          <option value={opt.voiceURI}>{opt.name} ({opt.lang})</option>
        {/each}
      </select>
    </div>

    <div class="setting">
      <div class="what">
        <span class="label">{t('settings.voice.rate')}</span>
        <span class="muted small">{t('settings.voice.rate.help')}</span>
      </div>
      <Segmented
        label={t('settings.voice.rate')}
        value={voice.rate}
        options={VOICE_RATES.map((r) => ({ value: r, label: `${r}x` }))}
        onchange={(r: number) => voice.setRate(r)}
      />
    </div>

    {#if voice.speaking}
      <div class="setting">
        <div class="what">
          <span class="label">{t('settings.voice.speaking')}</span>
        </div>
        <button type="button" onclick={() => voice.stopSpeaking()}>
          <Icon name="stop" size={14} />{t('settings.voice.stop')}
        </button>
      </div>
    {/if}
  {/if}
</section>

<style>
  h2 {
    overflow-wrap: break-word;
    min-width: 0;
  }
  select {
    max-width: 18rem;
  }
</style>
