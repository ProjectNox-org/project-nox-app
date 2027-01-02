<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onMount } from 'svelte';
  import Icon from './Icon.svelte';

  interface TranslationJob {
    id: string;
    workTitle: string;
    chapterName: string;
    sourceLang: string;
    targetLang: string;
    engine: string;
    state: string;
    completedPages: number[];
    totalPages: number;
    progressPct: number;
    errorMsg: string;
    startedAtMs: number;
  }

  interface TranslationHistoryItem {
    id: string;
    workTitle: string;
    chapterName: string;
    sourceLang: string;
    targetLang: string;
    engine: string;
    pagesCompleted: number;
    totalPages: number;
    result: string;
    errorMsg: string;
    durationMs: number;
    finishedAt: string;
  }

  let { t = {}, onNotify }: { t?: Record<string, string>; onNotify?: (msg: string, kind?: 'ok' | 'err') => void } = $props();

  let subTab = $state<'queue' | 'history'>('queue');
  let jobs = $state<TranslationJob[]>([]);
  let history = $state<TranslationHistoryItem[]>([]);
  let errorDetail = $state<TranslationJob | null>(null);
  let confirmCancelAll = $state(false);
  let confirmClearHistory = $state(false);

  const STATE_LABELS: Record<string, string> = {
    PENDING: 'Aguardando',
    PREPARING: 'Preparando',
    EXTRACTING_OCR: 'Reconhecendo texto',
    TRANSLATING: 'Traduzindo',
    RENDERING: 'Renderizando',
    PAUSED: 'Pausado',
    WAITING_NETWORK: 'Aguardando conexão',
    WAITING_MODELS: 'Aguardando modelos',
    PARTIALLY_COMPLETED: 'Parcialmente concluído',
    COMPLETED: 'Concluído',
    FAILED: 'Falhou',
    CANCELLED: 'Cancelado',
  };

  const pendingCount = $derived(
    jobs.filter((j) =>
      ['PENDING', 'PREPARING', 'EXTRACTING_OCR', 'TRANSLATING', 'RENDERING', 'PAUSED', 'WAITING_NETWORK', 'WAITING_MODELS', 'PARTIALLY_COMPLETED'].includes(j.state)
    ).length
  );
  const completedCount = $derived(jobs.filter((j) => j.state === 'COMPLETED').length);
  const failedCount = $derived(jobs.filter((j) => j.state === 'FAILED').length);

  function etaFor(j: TranslationJob): string {
    const done = j.completedPages?.length || 0;
    if (!done || !j.totalPages || done >= j.totalPages || !j.startedAtMs) return '';
    const elapsedMs = Math.max(1000, Date.now() - j.startedAtMs);
    const remSec = Math.round(((elapsedMs / done) * (j.totalPages - done)) / 1000);
    return remSec >= 60 ? `~${Math.floor(remSec / 60)}m ${remSec % 60}s` : `~${remSec}s`;
  }

  async function refresh() {
    try {
      const [q, h] = await Promise.all([
        invoke<TranslationJob[]>('translation_queue_list'),
        invoke<TranslationHistoryItem[]>('translation_history_list'),
      ]);
      jobs = Array.isArray(q) ? q : [];
      history = Array.isArray(h) ? h : [];
    } catch {}
  }

  onMount(() => {
    void refresh();
    const timer = window.setInterval(() => void refresh(), 2500);
    return () => window.clearInterval(timer);
  });

  async function act(cmd: string, args: Record<string, any> = {}, msg?: string) {
    try {
      await invoke(cmd, args);
      if (msg) onNotify?.(msg, 'ok');
      await refresh();
    } catch (e) {
      onNotify?.(typeof e === 'string' ? e : (t.moreTrOpError || 'Translation operation error.'), 'err');
    }
  }
</script>

<div class="trq-root" data-testid="translation-queue-view" aria-label={t.r25TranslationQueue || 'Translation queue'}>
  <div class="trq-header">
    <div role="tablist" aria-label={t.r25TranslationQueue || 'Translation queue'} class="trq-tabs">
      <button type="button" role="tab" class="chip" class:active={subTab === 'queue'} aria-selected={subTab === 'queue'} onclick={() => (subTab = 'queue')}>
        {t.r25TranslationQueue || 'Queue'} ({pendingCount})
      </button>
      <button type="button" role="tab" class="chip" class:active={subTab === 'history'} aria-selected={subTab === 'history'} onclick={() => (subTab = 'history')}>
        {t.history || 'History'} ({history.length})
      </button>
    </div>
    {#if subTab === 'queue'}
      <div class="trq-actions">
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void act('translation_queue_pause_all')}>{t.r25PauseAll || 'Pause all'}</button>
        <button type="button" class="btn btn-primary btn-sm" onclick={() => void act('translation_queue_resume_all')}>{t.r25ResumeAll || 'Resume all'}</button>
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void act('translation_queue_retry_failed')}>{t.r25Retry || 'Retry failed'}</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => void act('translation_queue_clear_completed')}>{t.r25DlClearDone || 'Clear done'}</button>
        <button type="button" class="btn btn-danger btn-sm" onclick={() => (confirmCancelAll = true)}>{t.r25CancelAll || 'Cancel all'}</button>
      </div>
    {:else if history.length > 0}
      <button type="button" class="btn btn-danger btn-sm" onclick={() => (confirmClearHistory = true)}>{t.r25HistClearAll || 'Clear history'}</button>
    {/if}
  </div>

  {#if subTab === 'queue'}
    <div class="trq-summary surface-card">
      <div><strong>{pendingCount}</strong><span>{t.moreTrPending || 'Pending'}</span></div>
      <div><strong>{completedCount}</strong><span>{t.r25DlDone || 'Completed'}</span></div>
      <div><strong>{failedCount}</strong><span>{t.r25DlError || 'Failed'}</span></div>
    </div>

    {#if jobs.length === 0}
      <div class="empty-state">
        <div class="empty-icon-ring"><Icon name="translate" size={32} /></div>
        <h3>{t.moreTrEmpty || 'No translations in queue.'}</h3>
        <p>{t.moreTrEmptySub || 'Queue chapters from a work screen or enable auto-translation after download.'}</p>
      </div>
    {:else}
      <div class="chapter-list">
        {#each jobs as j, idx (j.id)}
          <div class="chapter-row trq-row" data-trq-state={j.state}>
            <div class="trq-meta">
              <strong>{j.workTitle} — {j.chapterName}</strong>
              <div class="trq-sub">
                {j.sourceLang} → {j.targetLang}{j.engine ? ` · ${j.engine}` : ''} · {STATE_LABELS[j.state] || j.state}
                {#if j.totalPages > 0} · {j.completedPages?.length || 0}/{j.totalPages} págs ({j.progressPct}%){/if}
                {#if etaFor(j)} · {etaFor(j)}{/if}
              </div>
              {#if j.totalPages > 0}
                <div class="trq-bar"><div style="width:{Math.min(100, Math.max(0, j.progressPct))}%"></div></div>
              {/if}
              {#if j.errorMsg}
                <button type="button" class="btn btn-ghost btn-sm trq-err-btn" onclick={() => (errorDetail = j)}>{t.moreTrViewErr || 'View error'}</button>
              {/if}
            </div>
            <div class="trq-row-actions">
              {#if idx > 0}
                <button type="button" class="icon-btn" aria-label={t.moreTrPrioritize || 'Prioritize'} onclick={() => void act('translation_queue_move_top', { id: j.id })}>
                  <Icon name="arrowUp" size={16} />
                </button>
                <button type="button" class="btn btn-ghost btn-sm" aria-label={t.moreTrMoveUp || 'Move up'} onclick={() => void act('translation_queue_move', { id: j.id, delta: -1 })}>↑</button>
              {/if}
              {#if idx < jobs.length - 1}
                <button type="button" class="btn btn-ghost btn-sm" aria-label={t.moreTrMoveDown || 'Move down'} onclick={() => void act('translation_queue_move', { id: j.id, delta: 1 })}>↓</button>
              {/if}
              {#if ['PAUSED', 'FAILED', 'CANCELLED', 'PARTIALLY_COMPLETED'].includes(j.state)}
                <button type="button" class="btn btn-primary btn-sm" onclick={() => void act('translation_queue_set_state', { id: j.id, nextState: 'PENDING', errorMsg: '' })}>{t.r25Resume || 'Resume'}</button>
              {:else if j.state !== 'COMPLETED'}
                <button type="button" class="btn btn-tonal btn-sm" onclick={() => void act('translation_queue_set_state', { id: j.id, nextState: 'PAUSED' })}>{t.r25Pause || 'Pause'}</button>
              {/if}
              <button type="button" class="btn btn-danger btn-sm" onclick={() => void act('translation_queue_set_state', { id: j.id, nextState: 'CANCELLED' })}>{t.moreTrCancelItem || 'Cancel'}</button>
            </div>
          </div>
        {/each}
      </div>
    {/if}
  {:else}
    {#if history.length === 0}
      <div class="empty-state">
        <div class="empty-icon-ring"><Icon name="history" size={32} /></div>
        <h3>{t.moreTrHistEmpty || 'No translation history entries.'}</h3>
      </div>
    {:else}
      <div class="chapter-list">
        {#each history as h (h.id)}
          <div class="chapter-row">
            <div style="flex:1;min-width:0">
              <strong>{h.workTitle} — {h.chapterName}</strong>
              <div class="trq-sub">
                {h.sourceLang} → {h.targetLang} · {h.result} · {h.pagesCompleted}/{h.totalPages} {t.r25PageShort || 'p.'} · {new Date(h.finishedAt).toLocaleString()}
              </div>
              {#if h.errorMsg}
                <div style="font-size:11.5px;color:#fca5a5">{h.errorMsg}</div>
              {/if}
            </div>
            <button type="button" class="btn btn-ghost btn-sm" aria-label={t.remove || 'Remove'} onclick={() => void act('translation_history_remove', { id: h.id })}>{t.remove || 'Remove'}</button>
          </div>
        {/each}
      </div>
    {/if}
  {/if}
</div>

{#if confirmCancelAll}
  <div class="modal-backdrop" role="dialog" aria-modal="true" aria-label={t.r25CancelAll || 'Cancel all'}>
    <div class="modal-card" style="max-width:420px">
      <h3>{t.r25CancelAll || 'Cancel all'}</h3>
      <p style="font-size:0.9rem;color:var(--text-dim)">{t.moreTrCancelAllBody || 'Downloaded chapters and completed translations already saved will be preserved.'}</p>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (confirmCancelAll = false)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" onclick={() => { confirmCancelAll = false; void act('translation_queue_cancel_all'); }}>{t.r25CancelAll || 'Cancel all'}</button>
      </div>
    </div>
  </div>
{/if}

{#if confirmClearHistory}
  <div class="modal-backdrop" role="dialog" aria-modal="true" aria-label={t.r25HistClearAll || 'Clear history'}>
    <div class="modal-card" style="max-width:420px">
      <h3>{t.r25HistClearAll || 'Clear history'}</h3>
      <p style="font-size:0.9rem;color:var(--text-dim)">{t.moreTrHistClearBody || 'Translated files saved on disk will NOT be deleted.'}</p>
      <div style="display:flex;gap:8px;justify-content:flex-end">
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (confirmClearHistory = false)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" onclick={() => { confirmClearHistory = false; void act('translation_history_clear'); }}>{t.r25HistClearAll || 'Clear history'}</button>
      </div>
    </div>
  </div>
{/if}

{#if errorDetail}
  <div class="modal-backdrop" role="dialog" aria-modal="true" aria-label={t.moreTrErrDetails || 'Error details'}>
    <div class="modal-card" style="max-width:460px">
      <h3>{t.moreTrErrDetails || 'Error details'}</h3>
      <p style="font-size:0.88rem;color:var(--text-dim)"><strong>{errorDetail.workTitle} — {errorDetail.chapterName}</strong></p>
      <pre style="white-space:pre-wrap;font-size:0.8rem;background:rgba(0,0,0,0.3);padding:10px;border-radius:10px">{errorDetail.errorMsg}</pre>
      <div style="display:flex;justify-content:flex-end">
        <button type="button" class="btn btn-primary btn-sm" onclick={() => (errorDetail = null)}>{t.close || 'Close'}</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .trq-root { display: flex; flex-direction: column; gap: 12px; }
  .trq-header { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
  .trq-tabs, .trq-actions, .trq-row-actions { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
  .trq-summary { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; padding: 12px; text-align: center; }
  .trq-summary strong { display: block; font-size: 1.25rem; color: var(--accent); }
  .trq-summary span { font-size: 0.78rem; color: var(--text-dim); }
  .trq-row { gap: 12px; align-items: center; flex-wrap: wrap; }
  .trq-meta { flex: 1; min-width: 220px; }
  .trq-sub { font-size: 12px; color: var(--text-dim); margin-top: 2px; }
  .trq-bar { margin-top: 6px; height: 4px; border-radius: 99px; background: rgba(255,255,255,0.12); overflow: hidden; }
  .trq-bar > div { height: 100%; background: var(--accent); transition: width 0.2s ease; }
  .trq-err-btn { padding: 2px 6px; margin-top: 4px; color: #fca5a5; }
</style>
