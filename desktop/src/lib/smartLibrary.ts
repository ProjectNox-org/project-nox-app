// Local-only Smart Library engine: unified Continue Hub, Smart Shelves,
// Franchise/Season grouping, Release Calendar, Duplicate Chapters, and Advanced Stats.

import type { LibraryItem, HistoryEntry } from './types';
import type { ReadingTelemetry } from './readingTelemetry';

export type SmartShelfId = 'all' | 'in_progress' | 'unread' | 'completed' | 'abandoned_30d' | 'duplicates';

export interface SavedLibraryFilter {
  id: string;
  name: string;
  mediaTab: string;
  category: string;
  shelf: SmartShelfId;
  filters: Record<string, string>;
}

export interface CalendarBucket {
  id: 'today' | 'tomorrow' | 'this_week' | 'upcoming';
  label: string;
  items: Array<{ item: LibraryItem; nextLabel: string; daysUntil: number }>;
}

export interface AdvancedLibraryStats {
  streakDays: number;
  abandonedCount: number;
  inProgressCount: number;
  completedCount: number;
  totalChaptersRead: number;
  estimatedHours: number;
  byMedia: Record<string, number>;
}

function normTitleBase(raw: string): string {
  return String(raw || '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/\b(\d+(st|nd|rd|th|a|ª)?\s*(season|temporada|part|parte|cour)|season\s*\d+|temporada\s*\d+|part\s*\d+|cour\s*\d+|ova|ona|movie|filme|special|especial|recap)\b/g, ' ')
    .replace(/\b(ii|iii|iv|v|vi)\b$/g, ' ')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

export function computeDuplicateKeys(items: LibraryItem[]): Set<string> {
  const buckets = new Map<string, LibraryItem[]>();
  for (const it of items) {
    const base = `${it.contentType}:${normTitleBase(it.title)}`;
    if (!base.split(':')[1]) continue;
    const arr = buckets.get(base) ?? [];
    arr.push(it);
    buckets.set(base, arr);
  }
  const dupIds = new Set<string>();
  for (const arr of buckets.values()) {
    if (arr.length > 1) {
      for (const it of arr) dupIds.add(it.stableId);
    }
  }
  return dupIds;
}

export function classifySmartShelf(
  items: LibraryItem[],
  historyItems: HistoryEntry[],
  shelf: SmartShelfId
): LibraryItem[] {
  if (shelf === 'all') return items;
  if (shelf === 'duplicates') {
    const dupIds = computeDuplicateKeys(items);
    return items.filter((it) => dupIds.has(it.stableId));
  }
  const lastReadByUrl = new Map<string, number>();
  for (const h of historyItems) {
    const ts = Date.parse(h.readAt || '') || 0;
    const k = `${h.contentType}:${h.mangaUrl}`;
    if (ts > (lastReadByUrl.get(k) ?? 0)) lastReadByUrl.set(k, ts);
  }
  const thirtyDaysAgo = Date.now() - 30 * 24 * 60 * 60 * 1000;
  return items.filter((it) => {
    const read = Number(it.chaptersRead || 0);
    const total = Number(it.chaptersTotal || 0);
    if (shelf === 'unread') return read === 0;
    if (shelf === 'completed') return total > 0 && read >= total;
    if (shelf === 'in_progress') return read > 0 && (total === 0 || read < total);
    if (shelf === 'abandoned_30d') {
      if (read === 0 || (total > 0 && read >= total)) return false;
      const last = lastReadByUrl.get(`${it.contentType}:${it.url}`) || Date.parse(it.updatedAt || '') || 0;
      return last > 0 && last < thirtyDaysAgo;
    }
    return true;
  });
}

export function findRelatedFranchiseWorks(work: any, libraryItems: LibraryItem[]): LibraryItem[] {
  const base = normTitleBase(work?.title || '');
  if (base.length < 3) return [];
  const curUrl = String(work?.url || '');
  return libraryItems
    .filter((it) => it.url !== curUrl && normTitleBase(it.title) === base)
    .slice(0, 8);
}

export function buildReleaseCalendar(libraryItems: LibraryItem[], historyItems: HistoryEntry[]): CalendarBucket[] {
  const now = Date.now();
  const buckets: CalendarBucket[] = [
    { id: 'today', label: 'Hoje', items: [] },
    { id: 'tomorrow', label: 'Amanhã', items: [] },
    { id: 'this_week', label: 'Esta semana', items: [] },
    { id: 'upcoming', label: 'Próximos lançamentos', items: [] },
  ];
  const lastReadByUrl = new Map<string, number>();
  for (const h of historyItems) {
    const ts = Date.parse(h.readAt || '') || 0;
    const k = `${h.contentType}:${h.mangaUrl}`;
    if (ts > (lastReadByUrl.get(k) ?? 0)) lastReadByUrl.set(k, ts);
  }
  const active = libraryItems.filter((it) => it.chaptersTotal === 0 || it.chaptersRead < it.chaptersTotal);
  for (const it of active.slice(0, 48)) {
    const refTs = lastReadByUrl.get(`${it.contentType}:${it.url}`) || Date.parse(it.updatedAt || '') || now;
    const cadenceDays = it.contentType === 'anime' ? 7 : it.contentType === 'novel' ? 3 : 7;
    const elapsedDays = Math.max(0, (now - refTs) / (24 * 60 * 60 * 1000));
    const daysUntil = Math.max(0, Math.round(cadenceDays - (elapsedDays % cadenceDays)));
    const entry = {
      item: it,
      daysUntil,
      nextLabel: daysUntil === 0 ? 'Previsto hoje' : daysUntil === 1 ? 'Amanhã' : `Em ~${daysUntil}d`,
    };
    if (daysUntil === 0) buckets[0].items.push(entry);
    else if (daysUntil === 1) buckets[1].items.push(entry);
    else if (daysUntil <= 7) buckets[2].items.push(entry);
    else buckets[3].items.push(entry);
  }
  return buckets;
}

import { detectDuplicateChaptersSmart } from './workDetailChapters';

export function detectDuplicateChapters(chapters: any[], workTitle = ''): Set<string> {
  return detectDuplicateChaptersSmart(chapters, workTitle);
}

export function computeAdvancedStats(
  libraryItems: LibraryItem[],
  historyItems: HistoryEntry[],
  telemetry?: ReadingTelemetry
): AdvancedLibraryStats {
  const byMedia: Record<string, number> = { manga: 0, anime: 0, novel: 0, streaming: 0 };
  let totalChaptersRead = 0;
  let inProgressCount = 0;
  let completedCount = 0;
  let estMinutes = 0;
  const spp = telemetry?.mangaSecPerPage ?? 14;
  for (const it of libraryItems) {
    byMedia[it.contentType] = (byMedia[it.contentType] ?? 0) + 1;
    const r = Number(it.chaptersRead || 0);
    const t = Number(it.chaptersTotal || 0);
    totalChaptersRead += r;
    if (t > 0 && r >= t) completedCount++;
    else if (r > 0) inProgressCount++;
    if (it.contentType === 'anime' || it.contentType === 'streaming') estMinutes += r * 22;
    else if (it.contentType === 'novel') estMinutes += r * 12;
    else estMinutes += r * ((spp * 18) / 60);
  }
  const abandonedCount = classifySmartShelf(libraryItems, historyItems, 'abandoned_30d').length;
  const daysSet = new Set<string>();
  for (const h of historyItems) {
    const d = String(h.readAt || '').slice(0, 10);
    if (/^\d{4}-\d{2}-\d{2}$/.test(d)) daysSet.add(d);
  }
  let streakDays = 0;
  const cur = new Date();
  for (let i = 0; i < 365; i++) {
    const key = cur.toISOString().slice(0, 10);
    if (daysSet.has(key)) {
      streakDays++;
      cur.setDate(cur.getDate() - 1);
    } else if (i === 0) {
      cur.setDate(cur.getDate() - 1);
    } else {
      break;
    }
  }
  return {
    streakDays,
    abandonedCount,
    inProgressCount,
    completedCount,
    totalChaptersRead,
    estimatedHours: Number((estMinutes / 60).toFixed(1)),
    byMedia,
  };
}
