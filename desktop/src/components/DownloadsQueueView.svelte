<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import { downloadStore, type DownloadStateItem } from '../lib/downloadStore.svelte';
  import { formatBytesSafe } from '../lib/r25InternalHelpers';

  interface Props {
    t: Record<string, string>;
    onNotify?: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let { t, onNotify }: Props = $props();

  type FilterKey = 'all' | 'active' | 'queued' | 'paused' | 'done' | 'error';
  let statusFilter = $state<FilterKey>('all');
  let selectedIds = $state<string[]>([]);
  let confirmCancelAll = $state(false);
  let busy = $state(false);

  function normalizeDlStatus(r: DownloadStateItem): 'downloading' | 'preparing' | 'queued' | 'paused' | 'done' | 'error' | 'canceled' {
    const raw = String(r.status || '').toLowerCase();
    if (raw === 'done' || raw === 'completed') return 'done';
    if (raw === 'error' || raw === 'failed' || Boolean(r.error && String(r.error).trim())) return 'error';
    if (raw === 'canceled' || raw === 'cancelled') return 'canceled';
    if (raw === 'paused') return 'paused';
    if (raw === 'queued') return 'queued';
    if (raw === 'preparing') return 'preparing';
    return 'downloading';
  }

  const allRows = $derived(downloadStore.all);
  const filteredRows = $derived(
    allRows.filter((r) => {
      if (statusFilter === 'all') return true;
      const st = normalizeDlStatus(r);
      if (statusFilter === 'active') return st === 'downloading' || st === 'preparing';
      if (statusFilter === 'error') return st === 'error' || st === 'canceled';
      return st === statusFilter;
    })
  );

  const activeCount = $derived(
    allRows.filter((d) => {
      const st = normalizeDlStatus(d);
      return st === 'downloading' || st === 'preparing' || st === 'queued';
    }).length
  );

  function statusLabel(r: DownloadStateItem): string {
    const st = normalizeDlStatus(r);
    if (st === 'done') return t.r25DlDone || 'Done';
    if (st === 'error') return t.r25DlError || 'Error';
    if (st === 'paused') return t.r25DlPaused || 'Paused';
    if (st === 'canceled') return t.r25DlCanceled || 'Canceled';
    if (st === 'queued') return t.r25DlQueued || 'Queued';
    if (st === 'preparing') return t.r25DlPreparing || 'Preparing';
    if (typeof r.progressPct === 'number' && Number.isFinite(r.progressPct)) return `${Math.round(r.progressPct)}%`;
    return t.r25DlDownloading || 'Downloading...';
  }

  function toggleSelect(id: string) {
    selectedIds = selectedIds.includes(id) ? selectedIds.filter((x) => x !== id) : [...selectedIds, id];
  }

  async function moveRow(id: string, delta: -1 | 1 | 'top') {
    const ids = allRows.map((r) => r.id);
    const idx = ids.indexOf(id);
    if (idx < 0) return;
    const next = [...ids];
    if (delta === 'top') {
      const [item] = next.splice(idx, 1);
      next.unshift(item);
    } else {
      const tgt = idx + delta;
      if (tgt < 0 || tgt >= next.length) return;
      [next[idx], next[tgt]] = [next[tgt], next[idx]];
    }
    try {
      const updated = await invoke<DownloadStateItem[]>('download_reorder', { ids: next });
      if (Array.isArray(updated)) {
        for (const row of updated) downloadStore.upsert(row);
      }
    } catch (e) {
      onNotify?.(String(e), 'err');
    }
  }

  async function runCancelAll() {
    if (busy) return;
    busy = true;
    try {
      await invoke('download_cancel_all');
      confirmCancelAll = false;
      selectedIds = [];
      onNotify?.(t.r25DlCanceledAll || 'All downloads canceled.', 'info');
    } catch (e) {
      onNotify?.(String(e), 'err');
    } finally {
      busy = false;
    }
  }

  async function batchCancel() {
    for (const id of selectedIds) await downloadStore.cancel(id).catch(() => {});
    selectedIds = [];
  }

  async function batchPause() {
    for (const id of selectedIds) await downloadStore.pause(id).catch(() => {});
    selectedIds = [];
  }

  async function batchResume() {
    for (const id of selectedIds) await downloadStore.resume(id).catch(() => {});
    selectedIds = [];
  }
</script>

<svelte:window onkeydown={(e) => { if (e.key === 'Escape' && confirmCancelAll) confirmCancelAll = false; }} />

<section class="r25-dl-root" data-testid="downloads-queue-view" aria-label={t.downloads || 'Downloads'}>
  <div class="r25-dl-toolbar">
    <div class="r25-dl-chips">
      {#each [
        ['all', t.r25All || 'All'],
        ['active', t.r25DlActive || 'Active'],
        ['queued', t.r25DlQueued || 'Queued'],
        ['paused', t.r25DlPaused || 'Paused'],
        ['done', t.r25DlDone || 'Done'],
        ['error', t.r25DlError || 'Error'],
      ] as [key, lbl]}
        <button type="button" class="chip" class:active={statusFilter === key} onclick={() => (statusFilter = key as FilterKey)}>
          {lbl}
        </button>
      {/each}
    </div>
    <div class="r25-dl-actions">
      <span class="count-pill">{activeCount} / {allRows.length}</span>
      {#if selectedIds.length > 0}
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void batchPause()}>{t.r25Pause || 'Pause'}</button>
        <button type="button" class="btn btn-primary btn-sm" onclick={() => void batchResume()}>{t.r25Resume || 'Resume'}</button>
        <button type="button" class="btn btn-danger btn-sm" onclick={() => void batchCancel()}>{t.cancel || 'Cancel'}</button>
      {:else if allRows.length > 0}
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void downloadStore.pauseAll()}>{t.r25PauseAll || 'Pause all'}</button>
        <button type="button" class="btn btn-primary btn-sm" onclick={() => void downloadStore.resumeAll()}>{t.r25ResumeAll || 'Resume all'}</button>
        <button id="dl-clear-done" type="button" class="btn btn-ghost btn-sm" onclick={() => void downloadStore.clearDone()}>{t.r25DlClearDone || 'Clear done'}</button>
        <button type="button" class="btn btn-danger btn-sm" onclick={() => (confirmCancelAll = true)}>{t.r25CancelAll || 'Cancel all'}</button>
      {/if}
    </div>
  </div>

  {#if filteredRows.length === 0}
    <StatusState
      mode="empty"
      icon="download"
      title={t.r25DlEmpty || 'No downloads in queue'}
      message={t.r25DlEmptySub || 'Chapters, episodes, novels, and streams queued for download will appear here.'}
    />
  {:else}
    <div class="chapter-list">
      {#each filteredRows as d, idx (d.id)}
        {@const st = normalizeDlStatus(d)}
        {@const pct = typeof d.progressPct === 'number' && Number.isFinite(d.progressPct) ? Math.min(100, Math.max(0, d.progressPct)) : null}
        <div class="chapter-row r25-dl-row" data-dl-status={st}>
          <input type="checkbox" checked={selectedIds.includes(d.id)} aria-label={d.itemName} onchange={() => toggleSelect(d.id)} />
          <div class="r25-dl-meta">
            <strong dir="auto">{d.workTitle} — {d.itemName}</strong>
            <div class="r25-dl-sub" class:is-err={st === 'error'} dir="auto">
              {d.error || `${(d.mediaType || '').toUpperCase()} · ${d.sourceName}${d.totalUnits ? ` · ${d.unitsDone}/${d.totalUnits}` : ''}${d.speedBps > 0 ? ` · ${formatBytesSafe(d.speedBps)}/s` : ''}${d.totalBytes ? ` · ${formatBytesSafe(d.bytesDone)}/${formatBytesSafe(d.totalBytes)}` : ''}`}
            </div>
            {#if st === 'downloading' || st === 'preparing'}
              <div class="r25-dl-bar">
                {#if pct !== null}
                  <div style="width:{pct}%"></div>
                {:else}
                  <div class="indet"></div>
                {/if}
              </div>
            {/if}
          </div>
          <span class="count-pill r25-dl-pill" class:is-err={st === 'error'} class:is-done={st === 'done'}>{statusLabel(d)}</span>
          <div class="r25-dl-reorder">
            {#if st !== 'done' && idx > 0}
              <button type="button" class="icon-btn" title="Top" aria-label="Move to top" onclick={() => void moveRow(d.id, 'top')}>⇈</button>
              <button type="button" class="icon-btn" title="Up" aria-label="Move up" onclick={() => void moveRow(d.id, -1)}><Icon name="arrowUp" size={16} /></button>
            {:else}
              <span aria-hidden="true"></span>
              <span aria-hidden="true"></span>
            {/if}
            {#if st !== 'done' && idx < filteredRows.length - 1}
              <button type="button" class="icon-btn" title="Down" aria-label="Move down" onclick={() => void moveRow(d.id, 1)}><Icon name="arrowDown" size={16} /></button>
            {:else}
              <span aria-hidden="true"></span>
            {/if}
          </div>
          <div class="r25-dl-row-actions">
            {#if st === 'downloading' || st === 'preparing'}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => void downloadStore.pause(d.id)}>{t.r25Pause || 'Pause'}</button>
            {/if}
            {#if st === 'paused'}
              <button type="button" class="btn btn-primary btn-sm" onclick={() => void downloadStore.resume(d.id)}>{t.r25Resume || 'Resume'}</button>
            {/if}
            {#if st === 'error' || st === 'canceled'}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => void downloadStore.retry(d.id)}>{t.r25Retry || 'Retry'}</button>
            {/if}
            {#if st === 'queued' || st === 'preparing' || st === 'downloading' || st === 'paused'}
              <button type="button" class="btn btn-danger btn-sm" onclick={() => void downloadStore.cancel(d.id)}>{t.cancel || 'Cancel'}</button>
            {:else}
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => void downloadStore.removeTask(d.id)}>{t.remove || 'Remove'}</button>
            {/if}
          </div>
        </div>
      {/each}
    </div>
  {/if}
</section>

{#if confirmCancelAll}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !busy) confirmCancelAll = false; }}>
    <div class="modal-card" style="max-width:420px">
      <div class="modal-head">
        <h3>{t.r25CancelAll || 'Cancel all'}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (confirmCancelAll = false)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">{t.r25DlCancelAllBody || 'Cancel every active, queued, and paused download? Completed files will be preserved.'}</p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button type="button" class="btn btn-ghost btn-sm" disabled={busy} onclick={() => (confirmCancelAll = false)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" disabled={busy} onclick={() => void runCancelAll()}>{t.r25CancelAll || 'Cancel all'}</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .r25-dl-root { display: flex; flex-direction: column; gap: 12px; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-dl-toolbar { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
  .r25-dl-chips, .r25-dl-actions, .r25-dl-row-actions { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
  .r25-dl-row { gap: 10px; align-items: center; }
  .r25-dl-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
  .r25-dl-meta strong { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-dl-sub { font-size: 0.78rem; color: var(--text-dim); word-break: break-word; }
  .r25-dl-sub.is-err { color: var(--danger, #f87171); }
  .r25-dl-pill { min-width: 82px; text-align: center; justify-content: center; flex-shrink: 0; }
  .r25-dl-pill.is-err { color: var(--danger, #f87171); border-color: rgba(248, 113, 113, 0.45); background: rgba(248, 113, 113, 0.14); }
  .r25-dl-pill.is-done { color: var(--ok, #4ade80); border-color: rgba(74, 222, 128, 0.42); background: rgba(74, 222, 128, 0.12); }
  .r25-dl-reorder { display: grid; grid-template-columns: repeat(3, 30px); gap: 2px; flex-shrink: 0; align-items: center; justify-items: center; }
  .r25-dl-reorder .icon-btn { width: 28px; height: 28px; padding: 0; }
  .r25-dl-row-actions { width: 242px; flex-wrap: nowrap; justify-content: flex-end; flex-shrink: 0; }
  .r25-dl-bar { width: 100%; height: 5px; border-radius: 999px; background: rgba(255,255,255,0.08); overflow: hidden; margin-top: 2px; }
  .r25-dl-bar > div { height: 100%; background: var(--accent); transition: width 200ms ease; }
  .r25-dl-bar > div.indet { width: 35%; animation: r25-indet 1.2s ease-in-out infinite; }
  @keyframes r25-indet { 0% { transform: translateX(-100%); } 100% { transform: translateX(300%); } }
</style>
