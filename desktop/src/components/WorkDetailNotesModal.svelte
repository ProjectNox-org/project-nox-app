<script lang="ts">
  import Icon from './Icon.svelte';

  interface Props {
    open: boolean;
    workTitle: string;
    initialNotes: string;
    onSave: (notes: string) => Promise<void>;
    onClose: () => void;
  }

  let { open, workTitle, initialNotes, onSave, onClose }: Props = $props();

  let draft = $state('');
  let saving = $state(false);
  let textareaEl = $state<HTMLTextAreaElement | null>(null);

  function portalToApp(node: HTMLElement) {
    const target = document.querySelector('.app') || document.body;
    target.appendChild(node);
    return {
      destroy() {
        node.remove();
      },
    };
  }

  $effect(() => {
    if (open) {
      draft = initialNotes || '';
      requestAnimationFrame(() => textareaEl?.focus());
    }
  });

  async function save() {
    if (saving) return;
    saving = true;
    try {
      await onSave(draft);
      onClose();
    } finally {
      saving = false;
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      onClose();
    } else if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
      e.preventDefault();
      void save();
    }
  }
</script>

{#if open}
  <div
    class="modal-backdrop"
    use:portalToApp
    role="dialog"
    aria-modal="true"
    aria-label="Notas pessoais"
    tabindex="-1"
    onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}
    onkeydown={handleKeydown}
  >
    <div class="modal-card wd-notes-card" data-testid="wd-notes-modal">
      <div class="modal-head">
        <div style="min-width:0">
          <h3 style="margin:0;font-size:1.05rem">Notas pessoais</h3>
          <div class="wd-notes-sub" dir="auto">{workTitle}</div>
        </div>
        <button type="button" class="icon-btn" aria-label="Fechar" onclick={onClose}>
          <Icon name="close" size={18} />
        </button>
      </div>
      <textarea
        bind:this={textareaEl}
        bind:value={draft}
        class="nox-input wd-notes-area"
        rows="8"
        maxlength="10000"
        placeholder="Escreva lembretes, impressões ou anotações sobre esta obra..."
        dir="auto"
      ></textarea>
      <div class="wd-notes-foot">
        <span class="wd-notes-count">{draft.length}/10000</span>
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-ghost btn-sm" disabled={saving} onclick={onClose}>Cancelar</button>
          <button type="button" class="btn btn-primary btn-sm" disabled={saving} onclick={() => void save()}>
            {saving ? 'Salvando...' : 'Salvar notas'}
          </button>
        </div>
      </div>
    </div>
  </div>
{/if}

<style>
  .wd-notes-card {
    width: min(540px, 92vw);
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .wd-notes-sub {
    font-size: 0.8rem;
    color: var(--text-dim);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .wd-notes-area {
    width: 100%;
    min-height: 180px;
    resize: vertical;
    padding: 12px;
    line-height: 1.5;
    font-family: inherit;
    font-size: 0.92rem;
  }
  .wd-notes-foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }
  .wd-notes-count {
    font-size: 0.78rem;
    color: var(--text-dim);
    font-variant-numeric: tabular-nums;
  }
</style>
