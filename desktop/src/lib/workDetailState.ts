// Per-work detail preferences, async stale-request guard, and multi-select range helpers.

import type { ChSortMode } from './workDetailChapters';

export type ChReadFilter = 'all' | 'unread' | 'read';
export type ChDlFilter = 'all' | 'downloaded' | 'not_downloaded';
export type ChBmFilter = 'all' | 'bookmarked' | 'not_bookmarked';
export type ChTrFilter = 'all' | 'translated' | 'not_translated';
export type ChDisplayMode = 'name' | 'number';

export interface WorkDetailPrefs {
  filterRead: ChReadFilter;
  filterDl: ChDlFilter;
  filterBm: ChBmFilter;
  filterTr: ChTrFilter;
  filterScanlator: string;
  filterSeason: string; // 'all' | '0' | '1' | ... | 'none'
  sortMode: ChSortMode;
  sortAsc: boolean;
  displayMode: ChDisplayMode;
  hideDuplicates: boolean;
}

export const DEFAULT_WORK_DETAIL_PREFS: WorkDetailPrefs = {
  filterRead: 'all',
  filterDl: 'all',
  filterBm: 'all',
  filterTr: 'all',
  filterScanlator: 'all',
  filterSeason: 'all',
  sortMode: 'source',
  sortAsc: false,
  displayMode: 'name',
  hideDuplicates: false,
};

export function createAsyncGuard() {
  let gen = 0;
  return {
    next(): number {
      return ++gen;
    },
    isCurrent(token: number): boolean {
      return token === gen;
    },
    invalidate(): void {
      gen++;
    },
  };
}

export function buildWorkDetailKey(mediaTab: string, sourcePkg: string, workUrl: string): string {
  const pkg = (sourcePkg || '').trim() || 'local';
  return `${mediaTab || 'manga'}|${pkg}|${workUrl || ''}`;
}

export function mergeWorkDetailPrefs(
  defaults: Partial<WorkDetailPrefs> | null | undefined,
  perWork: Partial<WorkDetailPrefs> | null | undefined
): WorkDetailPrefs {
  const d = defaults || {};
  const p = perWork || {};
  return {
    filterRead: (p.filterRead ?? d.filterRead ?? 'all') as ChReadFilter,
    filterDl: (p.filterDl ?? d.filterDl ?? 'all') as ChDlFilter,
    filterBm: (p.filterBm ?? d.filterBm ?? 'all') as ChBmFilter,
    filterTr: (p.filterTr ?? d.filterTr ?? 'all') as ChTrFilter,
    filterScanlator: String(p.filterScanlator ?? d.filterScanlator ?? 'all'),
    filterSeason: String(p.filterSeason ?? 'all'),
    sortMode: (p.sortMode ?? d.sortMode ?? 'source') as ChSortMode,
    sortAsc: typeof p.sortAsc === 'boolean' ? p.sortAsc : Boolean(d.sortAsc ?? false),
    displayMode: (p.displayMode ?? d.displayMode ?? 'name') as ChDisplayMode,
    hideDuplicates: typeof p.hideDuplicates === 'boolean' ? p.hideDuplicates : false,
  };
}

export function selectRangeKeys(
  orderedKeys: string[],
  anchorKey: string | null,
  targetKey: string,
  current: Record<string, boolean>,
  value = true
): Record<string, boolean> {
  if (!anchorKey) return { ...current, [targetKey]: value };
  const iA = orderedKeys.indexOf(anchorKey);
  const iB = orderedKeys.indexOf(targetKey);
  if (iA < 0 || iB < 0) return { ...current, [targetKey]: value };
  const start = Math.min(iA, iB);
  const end = Math.max(iA, iB);
  const next = { ...current };
  for (let i = start; i <= end; i++) {
    next[orderedKeys[i]] = value;
  }
  return next;
}

export function selectBeforeKey(orderedKeys: string[], targetKey: string): Record<string, boolean> {
  const idx = orderedKeys.indexOf(targetKey);
  if (idx < 0) return {};
  const next: Record<string, boolean> = {};
  for (let i = 0; i <= idx; i++) next[orderedKeys[i]] = true;
  return next;
}

export function selectAfterKey(orderedKeys: string[], targetKey: string): Record<string, boolean> {
  const idx = orderedKeys.indexOf(targetKey);
  if (idx < 0) return {};
  const next: Record<string, boolean> = {};
  for (let i = idx; i < orderedKeys.length; i++) next[orderedKeys[i]] = true;
  return next;
}

export function invertVisibleSelection(
  orderedKeys: string[],
  current: Record<string, boolean>
): Record<string, boolean> {
  const next: Record<string, boolean> = {};
  for (const k of orderedKeys) {
    if (!current[k]) next[k] = true;
  }
  return next;
}
