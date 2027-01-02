<script lang="ts">
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import { computeSafePercent, summarizeMigrationResults } from '../lib/r25InternalHelpers';
  import type { LibraryItem, MediaTab } from '../lib/types';

  export interface MigrateTargetOption {
    sourceId: string;
    sourceName: string;
    pkgName: string;
    item: {
      title: string;
      url: string;
      thumbnailUrl?: string;
      coverUrl?: string;
      chapterCount?: number;
      latestChapter?: string;
    };
  }

  interface Props {
    t: Record<string, string>;
    mediaTab: MediaTab;
    works: LibraryItem[];
    availableSources: Array<{ id: string; name: string; pkgName: string; lang?: string }>;
    coverDisplaySrc: (url?: string | null, thumb?: boolean) => string;
    resolveSourceName: (sourceId: number | string, mediaType: string) => string;
    onSearchSources: (
      query: string,
      selectedSourceIds: string[],
      originWork: LibraryItem
    ) => Promise<MigrateTargetOption[]>;
    onExecuteMigration: (
      originWork: LibraryItem,
      target: MigrateTargetOption,
      options: { copyOnly: boolean; keepChapters: boolean; keepCategories: boolean; keepNotes: boolean; removeDownloads: boolean }
    ) => Promise<void>;
    onNotify?: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let {
    t,
    mediaTab,
    works = [],
    availableSources = [],
    coverDisplaySrc,
    resolveSourceName,
    onSearchSources,
    onExecuteMigration,
    onNotify,
  }: Props = $props();

  let selectedOriginIds = $state<string[]>([]);
  let activeWork = $state<LibraryItem | null>(null);
  let originSearch = $state('');
  let selectedSourceIds = $state<string[]>([]);
  let sourceOrder = $state<string[]>([]);
  let searchQuery = $state('');
  let searching = $state(false);
  let searchError = $state('');
  let results = $state<MigrateTargetOption[]>([]);
  let chosenTarget = $state<MigrateTargetOption | null>(null);

  let copyOnly = $state(false);
  let keepChapters = $state(true);
  let keepCategories = $state(true);
  let keepNotes = $state(true);
  let removeDownloads = $state(false);

  let confirmOpen = $state(false);
  let running = $state(false);
  let cancelRequested = $state(false);
  let progressDone = $state(0);
  let progressTotal = $state(0);
  let summary = $state<ReturnType<typeof summarizeMigrationResults> | null>(null);
  let failureDetails = $state<string[]>([]);

  $effect(() => {
    const validIds = availableSources.map((s) => s.id);
    if (sourceOrder.length === 0 && validIds.length > 0) {
      sourceOrder = [...validIds];
      selectedSourceIds = [...validIds];
    }
  });

  const filteredWorks = $derived.by(() => {
    const q = originSearch.trim().toLowerCase();
    const list = works.filter((w) => w.contentType === mediaTab);
    if (!q) return list;
    return list.filter((w) => w.title.toLowerCase().includes(q));
  });

  const orderedSources = $derived.by(() => {
    const byId = new Map(availableSources.map((s) => [s.id, s]));
    const out: Array<{ id: string; name: string; pkgName: string; lang?: string }> = [];
    for (const id of sourceOrder) {
      const s = byId.get(id);
      if (s) out.push(s);
    }
    for (const s of availableSources) {
      if (!sourceOrder.includes(s.id)) out.push(s);
    }
    return out;
  });

  function toggleSource(id: string) {
    if (selectedSourceIds.includes(id)) {
      selectedSourceIds = selectedSourceIds.filter((x) => x !== id);
    } else {
      selectedSourceIds = [...selectedSourceIds, id];
    }
  }

  function moveSource(id: string, delta: -1 | 1) {
    const arr = orderedSources.map((s) => s.id);
    const idx = arr.indexOf(id);
    const next = idx + delta;
    if (idx < 0 || next < 0 || next >= arr.length) return;
    [arr[idx], arr[next]] = [arr[next], arr[idx]];
    sourceOrder = arr;
  }

  function toggleOrigin(stableId: string) {
    if (selectedOriginIds.includes(stableId)) {
      selectedOriginIds = selectedOriginIds.filter((x) => x !== stableId);
    } else {
      selectedOriginIds = [...selectedOriginIds, stableId];
    }
  }

  function startSingle(work: LibraryItem) {
    if (running) return;
    activeWork = work;
    searchQuery = work.title;
    results = [];
    chosenTarget = null;
    searchError = '';
    summary = null;
    failureDetails = [];
  }

  async function runSearch() {
    if (!activeWork || searching || running) return;
    const q = searchQuery.trim();
    if (!q) return;
    if (selectedSourceIds.length === 0) {
      onNotify?.(t.r25MigSelectSourceFirst || 'Select at least one destination source.', 'err');
      return;
    }
    searching = true;
    searchError = '';
    chosenTarget = null;
    try {
      const activeOrder = orderedSources.map((s) => s.id).filter((id) => selectedSourceIds.includes(id));
      results = await onSearchSources(q, activeOrder, activeWork);
    } catch (e) {
      searchError = typeof e === 'string' ? e : (t.r25MigSearchError || 'Search failed.');
      results = [];
    } finally {
      searching = false;
    }
  }

  async function executeConfirmed() {
    if (!activeWork || !chosenTarget || running) return;
    running = true;
    cancelRequested = false;
    confirmOpen = false;
    const batchWorks = selectedOriginIds.length > 1
      ? works.filter((w) => selectedOriginIds.includes(w.stableId))
      : [activeWork];
    progressDone = 0;
    progressTotal = batchWorks.length;
    failureDetails = [];
    const statuses: Array<'success' | 'error' | 'skipped' | 'canceled'> = [];
    try {
      for (const w of batchWorks) {
        if (cancelRequested) {
          statuses.push('canceled');
          continue;
        }
        try {
          await onExecuteMigration(w, chosenTarget, {
            copyOnly,
            keepChapters,
            keepCategories,
            keepNotes,
            removeDownloads,
          });
          statuses.push('success');
        } catch (e) {
          statuses.push('error');
          failureDetails = [...failureDetails, `${w.title}: ${typeof e === 'string' ? e : 'Error'}`];
        }
        progressDone += 1;
      }
      summary = summarizeMigrationResults(statuses);
      if (summary.failed === 0 && !summary.canceled) {
        onNotify?.(t.r25MigSuccess || 'Migration completed.', 'ok');
      } else {
        onNotify?.(t.r25MigPartial || 'Migration completed with warnings.', 'info');
      }
    } finally {
      running = false;
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.key === 'Escape' && confirmOpen && !running) {
      confirmOpen = false;
    }
  }

  const pct = $derived(computeSafePercent(progressDone, progressTotal));
</script>

<svelte:window onkeydown={handleKeydown} />

<section class="r25-mig-root" data-testid="migration-view" aria-label={t.migrate || 'Migrate'}>
  {#if filteredWorks.length === 0 && !activeWork}
    <StatusState
      mode="empty"
      icon="swap"
      title={t.migrate || 'Migrate'}
      message={t.r25MigEmptyLibrary || 'Add entries to your library to migrate them between sources while keeping history and progress.'}
    />
  {:else if !activeWork}
    <div class="r25-mig-toolbar">
      <div class="search-box" style="flex:1;min-width:220px">
        <Icon name="search" size={18} />
        <input
          type="text"
          dir="auto"
          placeholder={t.r25MigFilterWorks || 'Filter library entries...'}
          bind:value={originSearch}
        />
        {#if originSearch}
          <button type="button" class="icon-btn" aria-label={t.close || 'Clear'} onclick={() => (originSearch = '')}>
            <Icon name="close" size={14} />
          </button>
        {/if}
      </div>
      {#if selectedOriginIds.length > 0}
        <span class="count-pill">{selectedOriginIds.length}</span>
        <button
          type="button"
          class="btn btn-primary btn-sm"
          onclick={() => {
            const first = filteredWorks.find((w) => selectedOriginIds.includes(w.stableId));
            if (first) startSingle(first);
          }}
        >
          <Icon name="swap" size={15} />
          <span>{t.r25MigStartSelected || 'Migrate selected'}</span>
        </button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (selectedOriginIds = [])}>
          {t.cancel || 'Cancel'}
        </button>
      {/if}
    </div>

    {#if orderedSources.length > 0}
      <div class="surface-card r25-mig-sources">
        <div class="r25-mig-sources-head">
          <strong>{t.r25MigDestSources || 'Destination sources'} ({selectedSourceIds.length}/{orderedSources.length})</strong>
          <div style="display:flex;gap:6px;flex-wrap:wrap">
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (selectedSourceIds = orderedSources.map((s) => s.id))}>
              {t.r25SelectAll || 'Select all'}
            </button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (selectedSourceIds = [])}>
              {t.r25SelectNone || 'Select none'}
            </button>
          </div>
        </div>
        <div class="r25-mig-source-chips">
          {#each orderedSources as src, idx (src.id)}
            {@const checked = selectedSourceIds.includes(src.id)}
            <div class="r25-src-pill" class:selected={checked}>
              <label class="r25-src-label">
                <input type="checkbox" checked={checked} onchange={() => toggleSource(src.id)} />
                <span dir="auto">{src.name}</span>
                {#if src.lang}<small>{src.lang.toUpperCase()}</small>{/if}
              </label>
              <button type="button" class="r25-mini-btn" disabled={idx === 0} aria-label="Move up" onclick={() => moveSource(src.id, -1)}>↑</button>
              <button type="button" class="r25-mini-btn" disabled={idx === orderedSources.length - 1} aria-label="Move down" onclick={() => moveSource(src.id, 1)}>↓</button>
            </div>
          {/each}
        </div>
      </div>
    {/if}

    <div class="chapter-list r25-mig-list">
      {#each filteredWorks as item (item.stableId)}
        {@const checked = selectedOriginIds.includes(item.stableId)}
        <div class="chapter-row r25-mig-row" class:selected={checked}>
          <input
            type="checkbox"
            checked={checked}
            aria-label={item.title}
            onchange={() => toggleOrigin(item.stableId)}
          />
          <div class="r25-mig-thumb">
            {#if coverDisplaySrc(item.coverUrl, true)}
              <img src={coverDisplaySrc(item.coverUrl, true)} alt={item.title} loading="lazy" />
            {:else}
              <span>{(item.title || 'N').slice(0, 1).toUpperCase()}</span>
            {/if}
          </div>
          <div class="r25-mig-meta">
            <strong dir="auto">{item.title}</strong>
            <div class="r25-mig-sub" dir="auto">
              {resolveSourceName(item.sourceId, item.contentType)} · {item.chaptersRead}/{item.chaptersTotal || '?'} · {item.category || 'Default'}
            </div>
          </div>
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => startSingle(item)}>
            {t.migrate || 'Migrate'}
          </button>
        </div>
      {/each}
    </div>
  {:else}
    <div class="r25-mig-head">
      <button type="button" class="btn btn-ghost btn-sm" disabled={running} onclick={() => { activeWork = null; results = []; chosenTarget = null; summary = null; }}>
        <Icon name="back" size={16} /> <span>{t.r25MigChangeWork || 'Change entry'}</span>
      </button>
      <strong dir="auto" style="flex:1">{activeWork.title}</strong>
      <span class="count-pill">{resolveSourceName(activeWork.sourceId, activeWork.contentType)}</span>
    </div>

    <div class="r25-mig-toolbar">
      <div class="search-box" style="flex:1;min-width:220px">
        <Icon name="search" size={18} />
        <input
          type="text"
          dir="auto"
          placeholder={t.r25MigSearchPlaceholder || 'Search equivalent title...'}
          bind:value={searchQuery}
          onkeydown={(e) => e.key === 'Enter' && runSearch()}
        />
        {#if searchQuery}
          <button type="button" class="icon-btn" aria-label={t.close || 'Clear'} onclick={() => (searchQuery = '')}>
            <Icon name="close" size={14} />
          </button>
        {/if}
      </div>
      <button type="button" class="btn btn-primary" disabled={searching || running || selectedSourceIds.length === 0} onclick={runSearch}>
        <Icon name="search" size={16} />
        <span>{searching ? (t.r25Searching || 'Searching...') : (t.r25MigSearchAction || 'Search sources')}</span>
      </button>
    </div>

    {#if running}
      <div class="surface-card r25-mig-progress" role="status" aria-live="polite">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:10px">
          <strong>{t.r25MigRunning || 'Migrating...'} ({progressDone}/{progressTotal} · {pct}%)</strong>
          <button type="button" class="btn btn-danger btn-sm" onclick={() => { cancelRequested = true; }}>
            {t.cancel || 'Cancel'}
          </button>
        </div>
        <div class="r25-progress-track"><div style="width:{pct}%"></div></div>
      </div>
    {/if}

    {#if summary}
      <div class="surface-card r25-mig-summary" data-testid="migration-summary">
        <strong>
          {summary.canceled
            ? (t.r25MigCanceled || 'Migration canceled')
            : summary.failed > 0
              ? (t.r25MigPartial || 'Migration completed with errors')
              : (t.r25MigSuccess || 'Migration completed')}
        </strong>
        <div class="r25-mig-sub">
          {summary.succeeded}/{summary.total} OK · {summary.failed} err · {summary.skipped} skipped
        </div>
        {#if failureDetails.length > 0}
          <ul class="r25-err-list">
            {#each failureDetails as line}
              <li dir="auto">{line}</li>
            {/each}
          </ul>
        {/if}
      </div>
    {/if}

    {#if chosenTarget}
      <div class="surface-card r25-compare-grid" data-testid="migration-compare">
        <div class="r25-compare-col">
          <div class="r25-compare-label">{t.r25MigOrigin || 'Origin'}</div>
          <div class="r25-compare-card">
            <div class="r25-compare-cover">
              {#if coverDisplaySrc(activeWork.coverUrl, true)}
                <img src={coverDisplaySrc(activeWork.coverUrl, true)} alt={activeWork.title} />
              {:else}
                <Icon name="manga" size={24} />
              {/if}
            </div>
            <div>
              <strong dir="auto">{activeWork.title}</strong>
              <div class="r25-mig-sub">{resolveSourceName(activeWork.sourceId, activeWork.contentType)}</div>
              <div class="r25-mig-sub">{activeWork.chaptersRead}/{activeWork.chaptersTotal || '?'}</div>
            </div>
          </div>
        </div>
        <div class="r25-compare-arrow" aria-hidden="true"><Icon name="forward" size={22} /></div>
        <div class="r25-compare-col">
          <div class="r25-compare-label">{t.r25MigDestination || 'Destination'}</div>
          <div class="r25-compare-card">
            <div class="r25-compare-cover">
              {#if coverDisplaySrc(chosenTarget.item.coverUrl || chosenTarget.item.thumbnailUrl, true)}
                <img src={coverDisplaySrc(chosenTarget.item.coverUrl || chosenTarget.item.thumbnailUrl, true)} alt={chosenTarget.item.title} />
              {:else}
                <Icon name="manga" size={24} />
              {/if}
            </div>
            <div>
              <strong dir="auto">{chosenTarget.item.title}</strong>
              <div class="r25-mig-sub">{chosenTarget.sourceName}</div>
              {#if chosenTarget.item.chapterCount}
                <div class="r25-mig-sub">{chosenTarget.item.chapterCount} {t.chapters || 'chapters'}</div>
              {/if}
            </div>
          </div>
        </div>
        <div class="r25-mig-flags">
          <label><input type="checkbox" bind:checked={keepChapters} /> {t.r25MigKeepChapters || 'Chapters & progress'}</label>
          <label><input type="checkbox" bind:checked={keepCategories} /> {t.categories || 'Categories'}</label>
          <label><input type="checkbox" bind:checked={keepNotes} /> {t.r25MigKeepNotes || 'Notes'}</label>
          <label><input type="checkbox" bind:checked={removeDownloads} /> {t.r25MigRemoveDownloads || 'Delete origin downloads'}</label>
        </div>
        <div class="r25-compare-actions">
          <button type="button" class="btn btn-tonal btn-sm" disabled={running} onclick={() => { copyOnly = true; confirmOpen = true; }}>
            {t.r25MigCopy || 'Copy'}
          </button>
          <button type="button" class="btn btn-primary btn-sm" disabled={running} onclick={() => { copyOnly = false; confirmOpen = true; }}>
            {t.migrate || 'Migrate'}
          </button>
        </div>
      </div>
    {/if}

    {#if searching}
      <StatusState mode="loading" title={t.r25Searching || 'Searching...'} message={t.r25MigSearchingSub || 'Checking selected destination sources.'} />
    {:else if searchError}
      <StatusState mode="error" title={t.r25MigSearchError || 'Search failed'} message={searchError} onRetry={runSearch} />
    {:else if results.length === 0}
      <StatusState mode="empty" icon="search" title={t.r25NoResults || 'No results found'} message={t.r25MigNoResultsSub || 'Adjust the query or select another source.'} onRetry={runSearch} />
    {:else}
      <div class="chapter-list r25-mig-list">
        {#each results as r (`${r.sourceId}:${r.item.url}`)}
          {@const selected = chosenTarget?.sourceId === r.sourceId && chosenTarget?.item.url === r.item.url}
          <button type="button" class="chapter-row r25-mig-row history-clickable" class:selected onclick={() => (chosenTarget = r)}>
            <div class="r25-mig-thumb">
              {#if coverDisplaySrc(r.item.coverUrl || r.item.thumbnailUrl, true)}
                <img src={coverDisplaySrc(r.item.coverUrl || r.item.thumbnailUrl, true)} alt={r.item.title} loading="lazy" />
              {:else}
                <span>{(r.item.title || 'N').slice(0, 1).toUpperCase()}</span>
              {/if}
            </div>
            <div class="r25-mig-meta">
              <strong dir="auto">{r.item.title}</strong>
              <div class="r25-mig-sub" dir="auto">
                {r.sourceName}{r.item.latestChapter ? ` · ${r.item.latestChapter}` : ''}{r.item.chapterCount ? ` · ${r.item.chapterCount}` : ''}
              </div>
            </div>
            <span class="btn btn-sm" class:btn-primary={selected} class:btn-tonal={!selected}>
              {selected ? (t.r25Selected || 'Selected') : (t.r25Select || 'Select')}
            </span>
          </button>
        {/each}
      </div>
    {/if}
  {/if}
</section>

{#if confirmOpen && activeWork && chosenTarget}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !running) confirmOpen = false; }}>
    <div class="modal-card" style="max-width:440px">
      <div class="modal-head">
        <h3>{copyOnly ? (t.r25MigCopy || 'Copy') : (t.migrate || 'Migrate')}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} disabled={running} onclick={() => (confirmOpen = false)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <p dir="auto" style="margin:0;color:var(--text-dim);font-size:0.9rem;line-height:1.45">
        {activeWork.title} → {chosenTarget.item.title} ({chosenTarget.sourceName})
      </p>
      <div style="display:flex;justify-content:flex-end;gap:8px;margin-top:8px">
        <button type="button" class="btn btn-ghost btn-sm" disabled={running} onclick={() => (confirmOpen = false)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-primary btn-sm" disabled={running} onclick={() => void executeConfirmed()}>
          {copyOnly ? (t.r25MigCopy || 'Copy') : (t.migrate || 'Migrate')}
        </button>
      </div>
    </div>
  </div>
{/if}

<style>
  .r25-mig-root { display: flex; flex-direction: column; gap: 12px; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-mig-toolbar, .r25-mig-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
  .r25-mig-sources { padding: 12px 14px; display: flex; flex-direction: column; gap: 8px; }
  .r25-mig-sources-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 0.9rem; }
  .r25-mig-source-chips { display: flex; flex-wrap: wrap; gap: 6px; }
  .r25-src-pill { display: inline-flex; align-items: center; gap: 4px; padding: 4px 8px; border-radius: 999px; border: 1px solid var(--outline-variant); background: var(--surface-low, var(--surface-high)); font-size: 0.8rem; }
  .r25-src-pill.selected { border-color: var(--accent); background: rgba(var(--primary-rgb, 147, 51, 234), 0.16); }
  .r25-src-label { display: inline-flex; align-items: center; gap: 6px; cursor: pointer; }
  .r25-src-label small { opacity: 0.7; font-size: 0.7rem; }
  .r25-mini-btn { border: none; background: transparent; color: var(--text-dim); cursor: pointer; padding: 0 3px; font-size: 0.8rem; }
  .r25-mini-btn:disabled { opacity: 0.3; cursor: default; }
  .r25-mig-list { width: 100%; }
  .r25-mig-row { gap: 10px; align-items: center; text-align: start; }
  .r25-mig-row.selected { border-color: var(--accent); background: rgba(var(--primary-rgb, 147, 51, 234), 0.12); }
  .r25-mig-thumb { width: 42px; height: 58px; border-radius: 8px; overflow: hidden; flex-shrink: 0; background: var(--surface-high); display: flex; align-items: center; justify-content: center; font-weight: 700; color: var(--accent); }
  .r25-mig-thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
  .r25-mig-meta { flex: 1; min-width: 0; }
  .r25-mig-meta strong { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-mig-sub { font-size: 0.78rem; color: var(--text-dim); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-compare-grid { display: grid; grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr); gap: 12px; padding: 14px; align-items: center; }
  .r25-compare-label { font-size: 0.72rem; text-transform: uppercase; letter-spacing: 0.06em; color: var(--accent); font-weight: 700; margin-bottom: 6px; }
  .r25-compare-card { display: flex; gap: 10px; align-items: center; min-width: 0; }
  .r25-compare-cover { width: 52px; height: 74px; border-radius: 8px; overflow: hidden; background: var(--surface-high); flex-shrink: 0; display: flex; align-items: center; justify-content: center; }
  .r25-compare-cover img { width: 100%; height: 100%; object-fit: cover; }
  .r25-mig-flags { grid-column: 1 / -1; display: flex; gap: 12px; flex-wrap: wrap; font-size: 0.85rem; padding-top: 6px; border-top: 1px solid var(--outline-variant); }
  .r25-mig-flags label { display: inline-flex; align-items: center; gap: 6px; cursor: pointer; }
  .r25-compare-actions { grid-column: 1 / -1; display: flex; justify-content: flex-end; gap: 8px; }
  .r25-mig-progress, .r25-mig-summary { padding: 14px; display: flex; flex-direction: column; gap: 8px; }
  .r25-progress-track { width: 100%; height: 8px; border-radius: 999px; background: rgba(255,255,255,0.1); overflow: hidden; }
  .r25-progress-track > div { height: 100%; background: var(--accent); transition: width 180ms ease; }
  .r25-err-list { margin: 4px 0 0; padding-inline-start: 18px; color: #fca5a5; font-size: 0.82rem; }
  @media (max-width: 680px) {
    .r25-compare-grid { grid-template-columns: 1fr; }
    .r25-compare-arrow { justify-self: center; transform: rotate(90deg); }
  }
</style>
