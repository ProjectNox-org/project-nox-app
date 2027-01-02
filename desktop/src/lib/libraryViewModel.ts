// R21: Pure Library ViewModel — display modes, adaptive columns, single-pass O(N) filtering,
// full 10-mode sorting (1:1 Android LibraryViewModel parity), empty states, and categorized settings.

import type { LibraryItem, HistoryEntry, WorkTrackerDto } from './types';
import { classifySmartShelf, type SmartShelfId } from './smartLibrary';

export type TriState = 'DISABLED' | 'INCLUDE' | 'EXCLUDE';

export type LibrarySortKey =
  | 'alpha'
  | 'total'
  | 'last_read'
  | 'last_update'
  | 'unread'
  | 'latest_chapter'
  | 'chapter_fetch_date'
  | 'date_added'
  | 'tracker_score'
  | 'random';

export type LibraryDisplayMode =
  | 'compact_grid'
  | 'comfortable_grid'
  | 'cover_only_grid'
  | 'list'
  | 'yokai_grid';

export interface LibraryFilterState {
  downloaded: TriState;
  unread: TriState;
  started: TriState;
  bookmarked: TriState;
  completed: TriState;
  tracked: TriState;
  translated?: TriState;
  translationState?: 'ANY' | 'FULL' | 'PARTIAL' | 'PENDING' | 'FAILED' | 'NONE';
  translationLang?: string;
  trackedServices?: Record<string, TriState>;
}

export type CanonicalDisplayMode =
  | 'compact_grid'
  | 'comfortable_grid'
  | 'cover_only_grid'
  | 'yokai_grid'
  | 'list';

export function normalizeDisplayMode(raw?: string | null): CanonicalDisplayMode {
  const v = String(raw || '').trim().toLowerCase();
  if (v === 'cover_only' || v === 'cover_only_grid') return 'cover_only_grid';
  if (v === 'comfortable_grid') return 'comfortable_grid';
  if (v === 'yokai_grid') return 'yokai_grid';
  if (v === 'list') return 'list';
  return 'compact_grid';
}

export function computeEffectiveColumns(
  mode: CanonicalDisplayMode | LibraryDisplayMode,
  compactCols: number,
  wideCols: number,
  containerWidth: number,
  uiScale = 1,
): number {
  const m = normalizeDisplayMode(mode);
  if (m === 'list') return 1;
  const safeScale = Number.isFinite(uiScale) && uiScale > 0 ? uiScale : 1;
  const logicalW = Math.max(0, containerWidth / safeScale);
  if (m === 'yokai_grid') {
    if (logicalW <= 0) return 4;
    return Math.max(4, Math.min(10, Math.floor(logicalW / 132)));
  }
  const chosen = logicalW < 900 ? compactCols : wideCols;
  if (Number.isFinite(chosen) && chosen > 0) {
    return Math.max(1, Math.min(12, Math.floor(chosen)));
  }
  return 0; // 0 => Auto (VirtualGrid calculates from minItemWidth)
}

export interface LibraryFilterContext {
  mediaTab: string;
  libraryAllMedia: boolean;
  singleList: boolean;
  hiddenCategories: string[];
  selectedCategory: string;
  searchQuery: string;
  downloadedOnly: boolean;
  filters: LibraryFilterState;
  smartShelf: SmartShelfId;
  sortMode: LibrarySortKey;
  sortAsc: boolean;
  randomSeed: number;
  locale: string;
  historyItems: HistoryEntry[];
  downloadedCountByWork?: Map<string, number>;
  trackerByWork?: Map<string, WorkTrackerDto[]>;
  verifiedTrByWork?: Record<string, any>;
}

export function normalizeSearchText(raw: string): string {
  return String(raw || '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .trim();
}

function matchTri(state: TriState | undefined, cond: boolean): boolean {
  if (!state || state === 'DISABLED') return true;
  return state === 'INCLUDE' ? cond : !cond;
}

export function isLibraryItemLocal(it: LibraryItem): boolean {
  const url = String(it.url || '').trim();
  const sid = String(it.sourceIdStr ?? it.sourceId ?? '').trim().toLowerCase();
  if (it.category === 'Local' || sid === '0' || sid === 'local') return true;
  if (/^(local:|file:\/\/)/i.test(url)) return true;
  if (/^[A-Za-z]:[\\/]/.test(url)) return true;
  if (/^\/(home|mnt|media|storage|sdcard|tmp|var|opt|Users)\//i.test(url)) return true;
  if (/\.(cbz|cbr|epub|mobi|azw3?|pdf|txt|zip)$/i.test(url)) return true;
  return false;
}

export function buildLastReadMap(historyItems: HistoryEntry[]): Map<string, number> {
  const map = new Map<string, number>();
  for (let i = 0; i < historyItems.length; i++) {
    const h = historyItems[i];
    const ts = Date.parse(h.readAt || '') || 0;
    if (ts <= 0) continue;
    const key = `${h.contentType}::${h.mangaUrl}`;
    const prev = map.get(key) ?? 0;
    if (ts > prev) map.set(key, ts);
  }
  return map;
}

export function hasActiveLibraryFilters(filters: LibraryFilterState, smartShelf: SmartShelfId, downloadedOnly = false): boolean {
  if (downloadedOnly || smartShelf !== 'all') return true;
  if (
    filters.downloaded !== 'DISABLED' ||
    filters.unread !== 'DISABLED' ||
    filters.started !== 'DISABLED' ||
    filters.bookmarked !== 'DISABLED' ||
    filters.completed !== 'DISABLED' ||
    filters.tracked !== 'DISABLED'
  ) {
    return true;
  }
  if (
    (filters.translated && filters.translated !== 'DISABLED') ||
    (filters.translationState && filters.translationState !== 'ANY') ||
    Boolean(filters.translationLang)
  ) {
    return true;
  }
  if (filters.trackedServices) {
    for (const v of Object.values(filters.trackedServices)) {
      if (v !== 'DISABLED') return true;
    }
  }
  return false;
}

function hashSeeded(id: string, seed: number): number {
  let x = seed | 0;
  for (let i = 0; i < id.length; i++) {
    x = (Math.imul(x, 31) + id.charCodeAt(i)) | 0;
  }
  return x >>> 0;
}

export function filterAndSortLibrary(items: LibraryItem[], ctx: LibraryFilterContext): LibraryItem[] {
  const collator = new Intl.Collator(ctx.locale || 'pt-BR', { sensitivity: 'base', numeric: true });
  const hiddenSet = new Set(ctx.hiddenCategories || []);
  const qNorm = normalizeSearchText(ctx.searchQuery);
  const f = ctx.filters;
  const fTr = f.translated ?? 'DISABLED';
  const fTrSt = f.translationState || 'ANY';
  const fTrLang = String(f.translationLang || '').trim().toLowerCase();
  const svcEntries = Object.entries(f.trackedServices || {}).filter(([, v]) => v !== 'DISABLED');
  const dlMap = ctx.downloadedCountByWork;
  const trMap = ctx.trackerByWork;
  const needLastRead = ctx.sortMode === 'last_read';
  const lastReadMap = needLastRead ? buildLastReadMap(ctx.historyItems) : null;
  const shelfSource =
    ctx.smartShelf === 'all'
      ? items
      : classifySmartShelf(items, ctx.historyItems, ctx.smartShelf);

  const out: LibraryItem[] = [];
  for (let i = 0; i < shelfSource.length; i++) {
    const it = shelfSource[i];
    if (!ctx.libraryAllMedia && it.contentType !== ctx.mediaTab) continue;
    const cat = it.category || 'Default';
    if (!ctx.singleList && ctx.selectedCategory === 'ALL' && hiddenSet.has(cat)) continue;
    if (!ctx.singleList && ctx.selectedCategory !== 'ALL' && cat !== ctx.selectedCategory) continue;

    const local = isLibraryItemLocal(it);
    const dlCount = dlMap?.get(it.stableId) ?? 0;
    const isOffline = local || dlCount > 0;
    if (ctx.downloadedOnly && !isOffline) continue;
    if (f.downloaded !== 'DISABLED' && !matchTri(f.downloaded, isOffline)) continue;
    const unreadCount = Math.max(0, Number(it.chaptersTotal || 0) - Number(it.chaptersRead || 0));
    if (f.unread !== 'DISABLED' && !matchTri(f.unread, unreadCount > 0)) continue;
    if (f.started !== 'DISABLED' && !matchTri(f.started, Number(it.chaptersRead || 0) > 0)) continue;
    if (f.bookmarked !== 'DISABLED' && !matchTri(f.bookmarked, Boolean(it.favorite))) continue;
    if (f.completed !== 'DISABLED' && !matchTri(f.completed, it.chaptersTotal > 0 && it.chaptersRead >= it.chaptersTotal)) continue;

    if (f.tracked !== 'DISABLED' || svcEntries.length > 0) {
      const workTrackers = trMap?.get(it.stableId) ?? trMap?.get(it.title.toLowerCase()) ?? [];
      if (f.tracked !== 'DISABLED' && !matchTri(f.tracked, workTrackers.length > 0)) continue;
      let svcOk = true;
      for (let j = 0; j < svcEntries.length; j++) {
        const [svcId, state] = svcEntries[j];
        const hasSvc = workTrackers.some((w) => w.serviceId === svcId);
        if (!matchTri(state, hasSvc)) {
          svcOk = false;
          break;
        }
      }
      if (!svcOk) continue;
    }

    if (fTr !== 'DISABLED' || fTrSt !== 'ANY' || fTrLang) {
      const trInfo = ctx.verifiedTrByWork?.[it.title.toLowerCase()];
      const hasAnyTr = Boolean(trInfo && (trInfo.fullCount > 0 || trInfo.partialCount > 0));
      if (fTr !== 'DISABLED' && !matchTri(fTr, hasAnyTr)) continue;
      if (fTrLang && (!trInfo || !(trInfo.languages || []).some((l: string) => String(l).toLowerCase().startsWith(fTrLang)))) continue;
      if (fTrSt === 'FULL' && trInfo?.status !== 'FULL') continue;
      if (fTrSt === 'PARTIAL' && trInfo?.status !== 'PARTIAL') continue;
      if (fTrSt === 'PENDING' && !trInfo?.hasPending) continue;
      if (fTrSt === 'FAILED' && !trInfo?.hasFailed) continue;
      if (fTrSt === 'NONE' && hasAnyTr) continue;
    }

    if (qNorm) {
      const hayTitle = normalizeSearchText(it.title);
      const hayAuthor = it.author ? normalizeSearchText(it.author) : '';
      if (!hayTitle.includes(qNorm) && (!hayAuthor || !hayAuthor.includes(qNorm))) continue;
    }
    out.push(it);
  }

  const dir = ctx.sortAsc ? 1 : -1;
  const cmpAlpha = (a: LibraryItem, b: LibraryItem) => collator.compare(a.title, b.title);

  if (ctx.sortMode === 'random') {
    const cache = new Map<string, number>();
    for (let i = 0; i < out.length; i++) {
      cache.set(out[i].stableId, hashSeeded(out[i].stableId, ctx.randomSeed));
    }
    out.sort((a, b) => (cache.get(a.stableId)! - cache.get(b.stableId)!));
  } else if (ctx.sortMode === 'unread') {
    out.sort((a, b) => {
      const ua = Math.max(0, (a.chaptersTotal || 0) - (a.chaptersRead || 0));
      const ub = Math.max(0, (b.chaptersTotal || 0) - (b.chaptersRead || 0));
      if (ua === ub) return cmpAlpha(a, b);
      // Match Android LibraryViewModel: 0 unread items always sink to the end.
      if (ua === 0) return ctx.sortAsc ? 1 : -1;
      if (ub === 0) return ctx.sortAsc ? -1 : 1;
      return (ua - ub) * dir || cmpAlpha(a, b);
    });
  } else if (ctx.sortMode === 'total') {
    out.sort((a, b) => ((a.chaptersTotal || 0) - (b.chaptersTotal || 0)) * dir || cmpAlpha(a, b));
  } else if (ctx.sortMode === 'last_read' && lastReadMap) {
    out.sort((a, b) => {
      const ta = lastReadMap.get(`${a.contentType}::${a.url}`) ?? (Date.parse(a.updatedAt || '') || 0);
      const tb = lastReadMap.get(`${b.contentType}::${b.url}`) ?? (Date.parse(b.updatedAt || '') || 0);
      return (ta - tb) * dir || cmpAlpha(a, b);
    });
  } else if (ctx.sortMode === 'tracker_score') {
    const scoreOf = (it: LibraryItem): number => {
      const list = trMap?.get(it.stableId) ?? trMap?.get(it.title.toLowerCase()) ?? [];
      const scored = list.filter((w) => Number(w.score) > 0);
      if (scored.length === 0) return -1;
      return scored.reduce((acc, w) => acc + Number(w.score), 0) / scored.length;
    };
    const scoreCache = new Map<string, number>();
    for (let i = 0; i < out.length; i++) {
      scoreCache.set(out[i].stableId, scoreOf(out[i]));
    }
    out.sort((a, b) => (scoreCache.get(a.stableId)! - scoreCache.get(b.stableId)!) * dir || cmpAlpha(a, b));
  } else if (
    ctx.sortMode === 'last_update' ||
    ctx.sortMode === 'date_added' ||
    ctx.sortMode === 'latest_chapter' ||
    ctx.sortMode === 'chapter_fetch_date'
  ) {
    out.sort((a, b) => {
      const ta = String(a.updatedAt || '');
      const tb = String(b.updatedAt || '');
      return ta.localeCompare(tb) * dir || cmpAlpha(a, b);
    });
  } else {
    out.sort((a, b) => cmpAlpha(a, b) * dir);
  }

  return out;
}

export type EmptyStateKind =
  | 'empty_library'
  | 'no_search_results'
  | 'no_filter_match'
  | 'empty_category';

export function resolveEmptyStateKind(params: {
  totalInMedia: number;
  searchQuery: string;
  hasActiveFilters: boolean;
  selectedCategory: string;
}): EmptyStateKind {
  if (params.searchQuery.trim()) return 'no_search_results';
  if (params.hasActiveFilters) return 'no_filter_match';
  if (params.totalInMedia === 0) return 'empty_library';
  if (params.selectedCategory && params.selectedCategory !== 'ALL') return 'empty_category';
  return 'empty_library';
}

export function categorizedKey(mediaTab: string, category: string): string {
  return `${mediaTab || 'manga'}::${category || 'ALL'}`;
}
