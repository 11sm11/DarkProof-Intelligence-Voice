<script lang="ts">
  // PDF and plain-text file attachments for one message, matching Vocal MOE Android behavior:
  // shows "analyzing document" while reading, attaches extracted text or scanned-PDF vision pages,
  // and rejects .doc/.docx or scanned PDFs when the loaded model lacks vision.
  import Icon from '../Icon.svelte';
  import { readAttachedDocument, type AttachedDocument } from '../../lib/documentFiles';
  import { t } from '../../lib/text';

  let {
    docs = $bindable<AttachedDocument[]>([]),
    canVision = false,
  }: {
    docs: AttachedDocument[];
    canVision: boolean;
  } = $props();

  let input: HTMLInputElement | undefined = $state();
  let analyzing = $state(false);
  let note = $state('');

  export function pick(): void {
    note = '';
    input?.click();
  }

  async function onFiles(files: FileList | null): Promise<void> {
    if (!files || files.length === 0) return;
    note = '';
    analyzing = true;
    try {
      for (const file of Array.from(files)) {
        const res = await readAttachedDocument(file, canVision);
        if (res.ok) {
          docs = [...docs, res.doc];
        } else if (res.code === 'unsupported_doc') {
          note = t('composer.file.noDoc');
        } else if (res.code === 'scanned_pdf_no_vision') {
          note = t('composer.file.scannedNoVision');
        } else if (res.code === 'empty_file') {
          note = t('composer.file.empty');
        } else if (res.code === 'unsupported_type') {
          note = t('composer.file.unsupported');
        } else {
          note = t('composer.file.failed');
        }
      }
    } finally {
      analyzing = false;
      if (input) input.value = '';
    }
  }

  function remove(id: string): void {
    docs = docs.filter((d) => d.id !== id);
    note = '';
  }
</script>

<input
  bind:this={input}
  type="file"
  class="visually-hidden"
  accept=".pdf,.txt,.md,.markdown,.json,.csv,.tsv,.xml,.yaml,.yml,.toml,.ini,.cfg,.log,.html,.htm,.css,.js,.ts,.py,.java,.kt,.c,.cpp,.h,.rs,.go,.sh,.sql,text/*,application/pdf"
  multiple
  onchange={(e) => void onFiles((e.currentTarget as HTMLInputElement).files)}
/>

{#if analyzing}
  <p class="status small muted" role="status">{t('composer.file.analyzing')}</p>
{/if}

{#if docs.length > 0}
  <div class="strip" role="list" aria-label={t('composer.file.list')}>
    {#each docs as doc (doc.id)}
      <div class="chip-file" role="listitem">
        <Icon name="file" size={14} />
        <span class="name" title={doc.name}>{doc.name}</span>
        <button type="button" class="rm" aria-label={t('composer.file.remove')} title={t('composer.file.remove')} onclick={() => remove(doc.id)}>
          <Icon name="close" size={12} />
        </button>
      </div>
    {/each}
  </div>
{/if}

{#if note}
  <p class="note small" role="alert">{note}</p>
{/if}

<style>
  .status {
    margin: 0 var(--s2);
  }
  .strip {
    display: flex;
    flex-wrap: wrap;
    gap: var(--s1);
    padding: 0 var(--s2);
  }
  .chip-file {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 4px 8px;
    border-radius: var(--radius-sm);
    border: var(--edge) solid var(--line-strong);
    background: var(--surface-2);
    font-size: var(--fs-sm);
    max-width: 18rem;
  }
  .name {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .rm {
    padding: 2px;
    min-height: auto;
    border: none;
    background: transparent;
    color: var(--muted);
    display: inline-flex;
    align-items: center;
  }
  .rm:hover {
    color: var(--text);
  }
  .note {
    margin: 0 var(--s2);
    color: var(--danger);
  }
</style>
