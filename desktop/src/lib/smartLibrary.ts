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

const _CH_NUM_RE = /([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?/gi;
const _CH_BASIC_RE = /(?:ch|cap|cap[íi]tulo|ep|epis[óo]dio)\.?\s*([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?/i;
const _CH_UNWANTED_TAGS_RE = /\b(?:v|ver|vol|volume|version|season|temporada|s)[^a-z]?[0-9]+\b/gi;
const _CH_UNWANTED_WS_RE = /\s+(?=extra|special|omake)/gi;

function _parseChNumFromMatch(m: RegExpMatchArray): number {
  const initial = Number(m[1] || '0');
  if (!Number.isFinite(initial)) return -1;
  let dec = 0;
  if (m[2]) {
    const val = Number(m[2]);
    dec = Number.isFinite(val) ? val : 0;
  } else if (m[3]) {
    const lower = m[3].toLowerCase();
    if (lower.includes('extra')) dec = 0.99;
    else if (lower.includes('omake')) dec = 0.98;
    else if (lower.includes('special')) dec = 0.97;
    else {
      const trimmed = lower.replace(/^\.+/, '');
      if (trimmed.length === 1 && trimmed >= 'a' && trimmed <= 'z') {
        const code = trimmed.charCodeAt(0) - ('a'.charCodeAt(0) - 1);
        dec = code >= 1 && code < 10 ? code / 10 : 0;
      }
    }
  }
  return Number((initial + dec).toFixed(4));
}

function _parseChNumSelfContained(workTitle: string, chapterName: string, explicitNumber: number | null): number {
  if (explicitNumber !== null && Number.isFinite(explicitNumber) && (explicitNumber === -2 || explicitNumber > -1)) {
    return explicitNumber;
  }
  const rawName = String(chapterName || '').trim();
  if (!rawName) return -1;
  let cleaned = rawName.toLowerCase();
  const wt = String(workTitle || '').trim().toLowerCase();
  if (wt) {
    cleaned = cleaned.replace(new RegExp(wt.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'gi'), ' ').trim();
  }
  cleaned = cleaned.replace(/,/g, '.').replace(/\s*[-–—]\s*/g, ' ').replace(_CH_UNWANTED_WS_RE, '');
  if (/\b(?:pr[óo]logo|prologue)\b/i.test(cleaned) && !/\d/.test(cleaned)) return 0;
  const direct = cleaned.match(_CH_BASIC_RE);
  if (direct) return _parseChNumFromMatch(direct);
  const normDot = cleaned.replace(/-/g, '.');
  const matches = Array.from(normDot.matchAll(_CH_NUM_RE));
  if (matches.length === 0) return explicitNumber !== null && Number.isFinite(explicitNumber) ? explicitNumber : -1;
  if (matches.length > 1) {
    const stripped = normDot.replace(_CH_UNWANTED_TAGS_RE, ' ');
    const afterBasic = stripped.match(_CH_BASIC_RE);
    if (afterBasic) return _parseChNumFromMatch(afterBasic);
    const afterMatches = Array.from(stripped.matchAll(_CH_NUM_RE));
    if (afterMatches.length > 0) return _parseChNumFromMatch(afterMatches[0]);
  }
  return _parseChNumFromMatch(matches[0]);
}

// Self-contained (zero runtime relative imports) so standalone transpiled tests like libraryViewModel.test.mjs pass.
export function detectDuplicateChapters(chapters: any[], workTitle = ''): Set<string> {
  const buckets = new Map<string, string[]>();
  for (let i = 0; i < (chapters || []).length; i++) {
    const c = chapters[i];
    const name = String(c?.name || c?.title || '');
    const url = String(c?.url || c?.id || '');
    const key = typeof c?.uniqueKey === 'string' && c.uniqueKey ? c.uniqueKey : url || name;
    const explicit = Number(c?.chapterNumber ?? c?.episodeNumber ?? NaN);
    const num = _parseChNumSelfContained(workTitle, name, Number.isFinite(explicit) ? explicit : null);
    if (!Number.isFinite(num) || num < 0) continue;
    const seasonTag = c?.season !== undefined && c?.season !== null ? `s${c.season}|` : '';
    const langTag = c?.language ? `l${String(c.language).toLowerCase()}|` : '';
    const bucketKey = `${seasonTag}${langTag}${Number(num.toFixed(3))}`;
    const arr = buckets.get(bucketKey) ?? [];
    arr.push(key);
    buckets.set(bucketKey, arr);
  }
  const dups = new Set<string>();
  for (const arr of buckets.values()) {
    if (arr.length > 1) {
      for (let i = 1; i < arr.length; i++) dups.add(arr[i]);
    }
  }
  return dups;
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
