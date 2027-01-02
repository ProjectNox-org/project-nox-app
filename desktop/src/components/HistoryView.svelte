<script lang="ts">
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import { calendarDayKey, formatCalendarDayHeading, formatNoxTime, type DateFormatPrefs } from '../lib/dateFormat';
  import { formatVideoTimestamp } from '../lib/r25InternalHelpers';
  import type { HistoryEntry, MediaTab } from '../lib/types';

  interface Props {
    t: Record<string, string>;
    items: HistoryEntry[];
    locale: string;
    datePrefs: DateFormatPrefs;
    mediaTab: MediaTab;
    historyAllMedia: boolean;
    isMediaVisible: (ct: string) => boolean;
    normalizeContentType: (ct: string) => MediaTab;
    coverDisplaySrc: (url?: string | null, thumb?: boolean) => string;
    onCoverError: (url?: string | null, pkg?: string, srcId?: string, thumb?: boolean) => void;
    onResume: (item: HistoryEntry, openDetailsOnly: boolean) => void;
    onDeleteOne: (item: HistoryEntry) => Promise<void> | void;
    onClearAll: () => Promise<void> | void;
  }

  let {
    t,
    items = [],
    locale = 'pt-BR',
    datePrefs,
    mediaTab,
    historyAllMedia,
    isMediaVisible,
    normalizeContentType,
    coverDisplaySrc,
    onCoverError,
    onResume,
    onDeleteOne,
    onClearAll,
  }: Props = $props();

  let searchQuery = $state('');
  let visibleLimit = $state(120);
  let pendingDelete = $state<HistoryEntry | null>(null);
  let confirmClearAll = $state(false);
  let contextItem = $state<HistoryEntry | null>(null);
  let busy = $state(false);

  const filtered = $derived.by(() => {
    const q = searchQuery.trim().toLowerCase();
    return items.filter((h) => {
      if (!isMediaVisible(h.contentType)) return false;
      if (!historyAllMedia && normalizeContentType(h.contentType) !== mediaTab) return false;
      if (!q) return true;
      return (
        h.mangaTitle.toLowerCase().includes(q) ||
        h.chapterName.toLowerCase().includes(q)
      );
    });
  });

  const windowed = $derived(filtered.slice(0, visibleLimit));

  const groups = $derived.by(() => {
    const map = new Map<string, { key: string; label: string; items: HistoryEntry[] }>();
    for (const h of windowed) {
      const k = calendarDayKey(h.readAt);
      if (!map.has(k)) {
        map.set(k, {
          key: k,
          label: formatCalendarDayHeading(h.readAt, { ...datePrefs, locale }),
          items: [],
        });
      }
      map.get(k)!.items.push(h);
    }
    return Array.from(map.values());
  });

  function mediaLabel(ct: string): string {
    const norm = normalizeContentType(ct);
    if (norm === 'anime') return t.anime || 'Anime';
    if (norm === 'novel') return t.novel || 'Light Novel';
    if (norm === 'streaming') return t.streaming || 'Streaming';
    return t.manga || 'Manga';
  }

  function progressText(h: HistoryEntry): string {
    const norm = normalizeContentType(h.contentType);
    if (norm === 'anime' || norm === 'streaming') {
      return (h.positionSec || 0) > 1 ? formatVideoTimestamp(h.positionSec || 0) : '';
    }
    if (norm === 'novel') {
      return (h.positionSec || 0) > 0.01 ? `${Math.min(100, Math.round((h.positionSec || 0) * 100))}%` : '';
    }
    return h.pageIndex > 0 ? `${t.r25PageShort || 'p.'} ${h.pageIndex + 1}` : '';
  }

  async function confirmDeleteOne() {
    if (!pendingDelete || busy) return;
    busy = true;
    try {
      await onDeleteOne(pendingDelete);
      pendingDelete = null;
    } finally {
      busy = false;
    }
  }

  async function confirmClear() {
    if (busy) return;
    busy = true;
    try {
      await onClearAll();
      confirmClearAll = false;
    } finally {
      busy = false;
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.key === 'Escape') {
      if (pendingDelete) pendingDelete = null;
      else if (confirmClearAll) confirmClearAll = false;
      else if (contextItem) contextItem = null;
      else if (searchQuery) searchQuery = '';
    }
  }
</script>

<svelte:window onkeydown={handleKeydown} />

<section class="r25-hist-root" data-testid="history-view" aria-label={t.history || 'History'}>
  <div class="r25-hist-toolbar">
    <div class="search-box" style="flex:1;min-width:220px">
      <Icon name="search" size={18} />
      <input
        type="text"
        dir="auto"
        placeholder={t.r25HistSearchPlaceholder || 'Search history...'}
        bind:value={searchQuery}
        oninput={() => (visibleLimit = 120)}
      />
      {#if searchQuery}
        <button type="button" class="icon-btn" aria-label={t.close || 'Clear'} onclick={() => (searchQuery = '')}>
          <Icon name="close" size={15} />
        </button>
      {/if}
    </div>
    {#if items.length > 0}
      <button type="button" class="btn btn-danger btn-sm" onclick={() => (confirmClearAll = true)}>
        <Icon name="trash" size={15} />
        <span>{t.r25HistClearAll || 'Clear history'}</span>
      </button>
    {/if}
  </div>

  {#if filtered.length === 0}
    <StatusState
      mode="empty"
      icon="history"
      title={searchQuery ? (t.r25NoResults || 'No results found') : (t.noHistoryTitle || 'No recent history')}
      message={t.r25HistEmptySub || 'Entries you read or watch will appear here.'}
    />
  {:else}
    <div class="chapter-list r25-hist-list">
      {#each groups as group (group.key)}
        <div class="r25-hist-group-head">{group.label}</div>
        {#each group.items as h (`${h.contentType}:${h.sourcePkg}:${h.mangaUrl}`)}
          {@const norm = normalizeContentType(h.contentType)}
          {@const prog = progressText(h)}
          <div
            class="chapter-row history-clickable r25-hist-row"
            role="button"
            tabindex="0"
            onclick={() => onResume(h, false)}
            onkeydown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onResume(h, false); } }}
            oncontextmenu={(e) => { e.preventDefault(); contextItem = h; }}
          >
            <button
              type="button"
              class="r25-hist-cover"
              aria-label={h.mangaTitle}
              onclick={(e) => { e.stopPropagation(); onResume(h, true); }}
            >
              {#if h.coverUrl && coverDisplaySrc(h.coverUrl, true)}
                <img
                  src={coverDisplaySrc(h.coverUrl, true)}
                  alt={h.mangaTitle}
                  loading="lazy"
                  decoding="async"
                  onerror={() => onCoverError(h.coverUrl, h.sourcePkg, h.sourceId, true)}
                />
              {:else}
                <Icon name={norm === 'anime' ? 'anime' : norm === 'novel' ? 'novel' : norm === 'streaming' ? 'streaming' : 'manga'} size={18} />
              {/if}
            </button>
            <div class="r25-hist-meta">
              <div class="r25-hist-title-line">
                <strong dir="auto">{h.mangaTitle}</strong>
                <span class="r25-media-chip">{mediaLabel(h.contentType)}</span>
              </div>
              <div class="r25-hist-sub" dir="auto">
                {h.chapterName}{#if prog}{' · '}{prog}{/if}
              </div>
            </div>
            <span class="r25-hist-time">{formatNoxTime(h.readAt, { ...datePrefs, locale })}</span>
            <button
              type="button"
              class="icon-btn"
              title={t.r25OpenDetails || 'Details'}
              aria-label={t.r25OpenDetails || 'Details'}
              onclick={(e) => { e.stopPropagation(); onResume(h, true); }}
            >
              <Icon name="info" size={16} />
            </button>
            <button
              type="button"
              class="icon-btn"
              title={t.remove || 'Remove'}
              aria-label={t.remove || 'Remove'}
              onclick={(e) => { e.stopPropagation(); pendingDelete = h; }}
            >
              <Icon name="trash" size={16} />
            </button>
          </div>
        {/each}
      {/each}
      {#if filtered.length > windowed.length}
        <div style="display:flex;justify-content:center;padding:12px">
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => (visibleLimit += 120)}>
            {t.showMore || 'Show more'} ({windowed.length}/{filtered.length})
          </button>
        </div>
      {/if}
    </div>
  {/if}
</section>

{#if pendingDelete}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !busy) pendingDelete = null; }}>
    <div class="modal-card" style="max-width:400px">
      <div class="modal-head">
        <h3>{t.remove || 'Remove'}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (pendingDelete = null)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <p dir="auto" style="margin:0;color:var(--text-dim);font-size:0.9rem">{pendingDelete.mangaTitle} — {pendingDelete.chapterName}</p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button type="button" class="btn btn-ghost btn-sm" disabled={busy} onclick={() => (pendingDelete = null)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" disabled={busy} onclick={() => void confirmDeleteOne()}>{t.remove || 'Remove'}</button>
      </div>
    </div>
  </div>
{/if}

{#if confirmClearAll}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget && !busy) confirmClearAll = false; }}>
    <div class="modal-card" style="max-width:420px">
      <div class="modal-head">
        <h3>{t.r25HistClearAll || 'Clear history'}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (confirmClearAll = false)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">{t.r25HistClearConfirm || 'Remove all visible reading and watching history entries?'}</p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button type="button" class="btn btn-ghost btn-sm" disabled={busy} onclick={() => (confirmClearAll = false)}>{t.cancel || 'Cancel'}</button>
        <button type="button" class="btn btn-danger btn-sm" disabled={busy} onclick={() => void confirmClear()}>{t.r25HistClearAll || 'Clear history'}</button>
      </div>
    </div>
  </div>
{/if}

{#if contextItem}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) contextItem = null; }}>
    <div class="modal-card" style="max-width:340px">
      <div class="modal-head">
        <h3 dir="auto" style="margin:0;font-size:1rem">{contextItem.mangaTitle}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (contextItem = null)}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <button type="button" class="btn btn-primary" onclick={() => { const it = contextItem!; contextItem = null; onResume(it, false); }}>
        {t.continueReading || 'Continue'}
      </button>
      <button type="button" class="btn btn-tonal" onclick={() => { const it = contextItem!; contextItem = null; onResume(it, true); }}>
        {t.r25OpenDetails || 'Open details'}
      </button>
      <button type="button" class="btn btn-danger" onclick={() => { const it = contextItem!; contextItem = null; pendingDelete = it; }}>
        {t.remove || 'Remove'}
      </button>
    </div>
  </div>
{/if}

<style>
  .r25-hist-root { display: flex; flex-direction: column; gap: 12px; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-hist-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
  .r25-hist-list { width: 100%; }
  .r25-hist-group-head { font-size: 0.78rem; font-weight: 700; text-transform: uppercase; letter-spacing: 0.06em; color: var(--accent); padding: 12px 4px 4px; }
  .r25-hist-row { gap: 12px; align-items: center; cursor: pointer; }
  .r25-hist-cover { all: unset; cursor: pointer; width: 46px; height: 64px; border-radius: 8px; overflow: hidden; flex-shrink: 0; background: var(--surface-high); display: flex; align-items: center; justify-content: center; }
  .r25-hist-cover:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
  .r25-hist-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }
  .r25-hist-meta { flex: 1; min-width: 0; }
  .r25-hist-title-line { display: flex; align-items: center; gap: 8px; min-width: 0; }
  .r25-hist-title-line strong { font-size: 0.94rem; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-media-chip { font-size: 0.68rem; font-weight: 700; padding: 2px 7px; border-radius: 999px; background: var(--surface-high); color: var(--accent); flex-shrink: 0; }
  .r25-hist-sub { font-size: 0.8rem; color: var(--text-dim); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-hist-time { font-size: 0.78rem; color: var(--text-dim); white-space: nowrap; font-variant-numeric: tabular-nums; }
</style>
