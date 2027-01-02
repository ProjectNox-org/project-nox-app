<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import { calendarDayKey, formatCalendarDayHeading, type DateFormatPrefs } from '../lib/dateFormat';
  import { extractChapterSortKey } from '../lib/r25InternalHelpers';
  import type { MediaTab } from '../lib/types';

  export interface LibraryUpdateItem {
    id: string;
    contentType: string;
    sourceId: number;
    sourceName: string;
    workUrl: string;
    workTitle: string;
    chapterUrl: string;
    chapterName: string;
    coverUrl?: string | null;
    fetchedAt: string;
    isRead: boolean;
    isBookmarked: boolean;
  }

  interface Props {
    t: Record<string, string>;
    locale: string;
    datePrefs: DateFormatPrefs;
    mediaFilter: 'all' | MediaTab;
    errorsRaw?: string;
    refreshing?: boolean;
    refreshVersion?: number;
    groupByTitle?: boolean;
    isMediaVisible: (ct: string) => boolean;
    normalizeContentType: (ct: string) => MediaTab;
    coverDisplaySrc: (url?: string | null, thumb?: boolean) => string;
    onRefreshLibrary: () => Promise<void> | void;
    onClearErrors: () => void;
    onOpenUpdate?: (item: LibraryUpdateItem) => void;
    onNotify?: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let {
    t,
    locale = 'pt-BR',
    datePrefs,
    mediaFilter = 'all',
    errorsRaw = '',
    refreshing = false,
    refreshVersion = 0,
    groupByTitle = true,
    isMediaVisible,
    normalizeContentType,
    coverDisplaySrc,
    onRefreshLibrary,
    onClearErrors,
    onOpenUpdate,
    onNotify,
  }: Props = $props();

  let updates = $state<LibraryUpdateItem[]>([]);
  let loading = $state(true);
  let selectedSourceId = $state<number | null>(null);
  let onlyUnread = $state(false);
  let onlyBookmarked = $state(false);
  let selectedIds = $state<string[]>([]);
  let expandedGroups = $state<string[]>([]);
  let visibleLimit = $state(120);

  async function loadUpdates() {
    loading = true;
    try {
      const rows = await invoke<LibraryUpdateItem[]>('list_library_updates', {
        contentType: null,
        sourceId: null,
        unreadOnly: false,
        bookmarkedOnly: false,
        limit: 500,
        offset: 0,
      });
      updates = Array.isArray(rows) ? rows : [];
    } catch {
      updates = [];
    } finally {
      loading = false;
    }
  }

  $effect(() => {
    void refreshVersion;
    void loadUpdates();
  });

  $effect(() => {
    void mediaFilter;
    selectedSourceId = null;
  });

  const mediaFiltered = $derived(
    updates.filter((u) => {
      if (!isMediaVisible(u.contentType)) return false;
      if (mediaFilter !== 'all' && normalizeContentType(u.contentType) !== mediaFilter) return false;
      return true;
    })
  );

  const sourceOptions = $derived.by(() => {
    const map = new Map<number, string>();
    for (const u of mediaFiltered) {
      if (!map.has(u.sourceId)) map.set(u.sourceId, u.sourceName || `#${u.sourceId}`);
    }
    return Array.from(map.entries()).sort((a, b) => a[1].localeCompare(b[1]));
  });

  const filtered = $derived(
    mediaFiltered.filter((u) => {
      if (selectedSourceId !== null && u.sourceId !== selectedSourceId) return false;
      if (onlyUnread && u.isRead) return false;
      if (onlyBookmarked && !u.isBookmarked) return false;
      return true;
    })
  );

  const windowed = $derived(filtered.slice(0, visibleLimit));

  const dayGroups = $derived.by(() => {
    const days = new Map<string, { key: string; label: string; groups: Array<{ groupKey: string; first: LibraryUpdateItem; items: LibraryUpdateItem[] }> }>();
    for (const u of windowed) {
      const dk = calendarDayKey(u.fetchedAt);
      if (!days.has(dk)) {
        days.set(dk, { key: dk, label: formatCalendarDayHeading(u.fetchedAt, { ...datePrefs, locale }), groups: [] });
      }
      const d = days.get(dk)!;
      const gk = `${dk}:${u.workUrl}`;
      let g = d.groups.find((x) => x.groupKey === gk);
      if (!g) {
        g = { groupKey: gk, first: u, items: [] };
        d.groups.push(g);
      }
      g.items.push(u);
    }
    for (const d of days.values()) {
      for (const g of d.groups) {
        g.items.sort((a, b) => extractChapterSortKey(a.chapterName) - extractChapterSortKey(b.chapterName));
      }
    }
    return Array.from(days.values());
  });

  function isNew(iso: string): boolean {
    const ts = new Date(iso).getTime();
    return Number.isFinite(ts) && Date.now() - ts < 86_400_000;
  }

  function toggleSelect(id: string) {
    selectedIds = selectedIds.includes(id) ? selectedIds.filter((x) => x !== id) : [...selectedIds, id];
  }

  function toggleGroup(gk: string) {
    expandedGroups = expandedGroups.includes(gk) ? expandedGroups.filter((x) => x !== gk) : [...expandedGroups, gk];
  }

  async function markRead(ids: string[], read: boolean) {
    if (ids.length === 0) return;
    try {
      await invoke('set_updates_read', { ids, read });
      updates = updates.map((u) => (ids.includes(u.id) ? { ...u, isRead: read } : u));
      selectedIds = [];
    } catch (e) {
      onNotify?.(String(e), 'err');
    }
  }

  async function markBookmarked(ids: string[], bookmarked: boolean) {
    if (ids.length === 0) return;
    try {
      await invoke('set_updates_bookmarked', { ids, bookmarked });
      updates = updates.map((u) => (ids.includes(u.id) ? { ...u, isBookmarked: bookmarked } : u));
      selectedIds = [];
    } catch (e) {
      onNotify?.(String(e), 'err');
    }
  }

  const unreadCount = $derived(filtered.filter((u) => !u.isRead).length);
</script>

<section class="r25-upd-root" data-testid="updates-view" aria-label={t.updates || 'Updates'}>
  {#if errorsRaw.trim()}
    <div class="surface-card r25-upd-error">
      <div style="font-size:0.84rem;color:#fca5a5;word-break:break-word">
        <strong>{t.r25UpdErrors || 'Update errors'}:</strong> {errorsRaw}
      </div>
      <button type="button" class="btn btn-ghost btn-sm" onclick={onClearErrors}>{t.close || 'Clear'}</button>
    </div>
  {/if}

  <div class="r25-upd-toolbar">
    <div class="r25-upd-chips">
      <button type="button" class="chip" class:active={onlyUnread} onclick={() => (onlyUnread = !onlyUnread)}>
        {t.r25Unread || 'Unread'} ({unreadCount})
      </button>
      <button type="button" class="chip" class:active={onlyBookmarked} onclick={() => (onlyBookmarked = !onlyBookmarked)}>
        {t.r25Bookmarked || 'Bookmarked'}
      </button>
      {#if sourceOptions.length > 1}
        <button type="button" class="chip" class:active={selectedSourceId === null} onclick={() => (selectedSourceId = null)}>
          {t.r25All || 'All'}
        </button>
        {#each sourceOptions as [sid, sname] (sid)}
          <button type="button" class="chip" class:active={selectedSourceId === sid} onclick={() => (selectedSourceId = selectedSourceId === sid ? null : sid)}>
            {sname}
          </button>
        {/each}
      {/if}
    </div>
    <div style="display:flex;gap:8px;flex-wrap:wrap">
      {#if selectedIds.length > 0}
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void markRead(selectedIds, true)}>{t.r25MarkRead || 'Mark read'}</button>
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void markBookmarked(selectedIds, true)}>{t.r25Bookmark || 'Bookmark'}</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => (selectedIds = [])}>{t.cancel || 'Cancel'}</button>
      {:else if unreadCount > 0}
        <button type="button" class="btn btn-tonal btn-sm" onclick={() => void markRead(filtered.filter((u) => !u.isRead).map((u) => u.id), true)}>
          <Icon name="check" size={15} /> <span>{t.r25MarkAllRead || 'Mark all read'}</span>
        </button>
      {/if}
      <button type="button" class="btn btn-primary btn-sm" disabled={refreshing} onclick={async () => { await onRefreshLibrary(); await loadUpdates(); }}>
        <Icon name="refresh" size={15} /> <span>{refreshing ? (t.r25Refreshing || 'Updating...') : (t.refresh || 'Refresh')}</span>
      </button>
    </div>
  </div>

  {#if loading}
    <StatusState mode="loading" title={t.updates || 'Updates'} message={t.r25Loading || 'Loading...'} />
  {:else if filtered.length === 0}
    <StatusState
      mode="empty"
      icon="updates"
      title={updates.length === 0 ? (t.noUpdatesTitle || 'No pending updates') : (t.r25NoResults || 'No results found')}
      message={t.r25UpdEmptySub || 'New chapters and episodes from your favorites will appear here.'}
      onRetry={async () => { await onRefreshLibrary(); await loadUpdates(); }}
    />
  {:else}
    <div class="chapter-list">
      {#each dayGroups as day (day.key)}
        <div class="r25-upd-day">{day.label}</div>
        {#each day.groups as g (g.groupKey)}
          {#if groupByTitle && g.items.length > 1}
            {@const expanded = expandedGroups.includes(g.groupKey)}
            <button type="button" class="chapter-row r25-upd-row history-clickable" onclick={() => toggleGroup(g.groupKey)}>
              <div class="r25-upd-cover">
                {#if coverDisplaySrc(g.first.coverUrl, true)}
                  <img src={coverDisplaySrc(g.first.coverUrl, true)} alt={g.first.workTitle} loading="lazy" />
                {:else}
                  <Icon name="updates" size={16} />
                {/if}
              </div>
              <div class="r25-upd-meta">
                <strong dir="auto">{g.first.workTitle}</strong>
                <div class="r25-upd-sub">{g.items.length} · {g.first.sourceName}</div>
              </div>
              <Icon name={expanded ? 'arrowUp' : 'arrowDown'} size={18} />
            </button>
            {#if expanded}
              {#each g.items as u (u.id)}
                <div class="chapter-row r25-upd-row r25-upd-child" class:is-read={u.isRead}>
                  <input type="checkbox" checked={selectedIds.includes(u.id)} aria-label={u.chapterName} onchange={() => toggleSelect(u.id)} />
                  <button type="button" class="r25-upd-open" onclick={() => onOpenUpdate?.(u)}>
                    <span dir="auto">{u.chapterName}</span>
                    {#if !u.isRead && isNew(u.fetchedAt)}<span class="r25-new-badge">{t.r25NewBadge || 'NEW'}</span>{/if}
                  </button>
                  <button type="button" class="icon-btn" aria-label={t.r25MarkRead || 'Toggle read'} onclick={() => void markRead([u.id], !u.isRead)}>
                    <Icon name={u.isRead ? 'eyeOff' : 'check'} size={16} />
                  </button>
                </div>
              {/each}
            {/if}
          {:else}
            {@const u = g.items[0]}
            <div class="chapter-row r25-upd-row" class:is-read={u.isRead}>
              <input type="checkbox" checked={selectedIds.includes(u.id)} aria-label={u.chapterName} onchange={() => toggleSelect(u.id)} />
              <div class="r25-upd-cover">
                {#if coverDisplaySrc(u.coverUrl, true)}
                  <img src={coverDisplaySrc(u.coverUrl, true)} alt={u.workTitle} loading="lazy" />
                {:else}
                  <Icon name="updates" size={16} />
                {/if}
              </div>
              <button type="button" class="r25-upd-open" onclick={() => onOpenUpdate?.(u)}>
                <div class="r25-upd-title-line">
                  <strong dir="auto">{u.workTitle}</strong>
                  {#if !u.isRead && isNew(u.fetchedAt)}<span class="r25-new-badge">{t.r25NewBadge || 'NEW'}</span>{/if}
                </div>
                <div class="r25-upd-sub" dir="auto">{u.chapterName} · {u.sourceName}</div>
              </button>
              <button type="button" class="icon-btn" aria-label={t.r25Bookmark || 'Bookmark'} onclick={() => void markBookmarked([u.id], !u.isBookmarked)}>
                <Icon name="bookmark" size={16} filled={u.isBookmarked} />
              </button>
              <button type="button" class="icon-btn" aria-label={t.r25MarkRead || 'Toggle read'} onclick={() => void markRead([u.id], !u.isRead)}>
                <Icon name={u.isRead ? 'eyeOff' : 'check'} size={16} />
              </button>
            </div>
          {/if}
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

<style>
  .r25-upd-root { display: flex; flex-direction: column; gap: 12px; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-upd-error { padding: 12px 16px; display: flex; justify-content: space-between; align-items: center; gap: 10px; border-color: rgba(248, 113, 113, 0.45); }
  .r25-upd-toolbar { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
  .r25-upd-chips { display: flex; gap: 6px; flex-wrap: wrap; }
  .r25-upd-day { font-size: 0.78rem; font-weight: 700; text-transform: uppercase; letter-spacing: 0.06em; color: var(--accent); padding: 12px 4px 4px; }
  .r25-upd-row { gap: 10px; align-items: center; text-align: start; }
  .r25-upd-row.is-read { opacity: 0.78; }
  .r25-upd-child { padding-inline-start: 42px; }
  .r25-upd-cover { width: 40px; height: 54px; border-radius: 6px; overflow: hidden; flex-shrink: 0; background: var(--surface-high); display: flex; align-items: center; justify-content: center; }
  .r25-upd-cover img { width: 100%; height: 100%; object-fit: cover; }
  .r25-upd-meta, .r25-upd-open { all: unset; cursor: pointer; flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
  .r25-upd-open:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; border-radius: 6px; }
  .r25-upd-title-line { display: flex; align-items: center; gap: 6px; min-width: 0; }
  .r25-upd-title-line strong { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-upd-sub { font-size: 0.78rem; color: var(--text-dim); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .r25-new-badge { font-size: 0.65rem; font-weight: 800; padding: 1px 6px; border-radius: 6px; background: var(--primary-container); color: var(--accent); flex-shrink: 0; }
</style>
