/**
 * R22 — Port of Android SourceSearchMatcher.kt + ExtensionSearchHelper.kt
 * Handles accents/diacritics, Unicode, CJK, Arabic RTL, extra whitespace,
 * comma-separated OR terms, multi-word AND tokens, collapsed-space fallback,
 * list deduplication, and scoped search history.
 */

const COMBINING_MARKS_RE = /\p{M}+/gu;
const PUNCTUATION_RE = /[\p{P}\p{S}]+/gu;
const WHITESPACE_RE = /\s+/g;

export function normalizeSearchText(input: string | null | undefined): string {
  if (!input) return '';
  return String(input)
    .normalize('NFKD')
    .replace(COMBINING_MARKS_RE, '')
    .toLowerCase()
    .replace(PUNCTUATION_RE, ' ')
    .replace(WHITESPACE_RE, ' ')
    .trim();
}

export function splitSearchTerms(query: string | null | undefined): string[] {
  if (!query || !query.trim()) return [];
  return query
    .split(',')
    .map((part) => normalizeSearchText(part))
    .filter((part) => part.length > 0);
}

export function buildNormalizedBlob(...candidates: Array<string | null | undefined>): string {
  const parts: string[] = [];
  for (const c of candidates) {
    const n = normalizeSearchText(c);
    if (n) parts.push(n);
  }
  return parts.join(' ');
}

export function matchesPreNormalized(normalizedBlob: string, terms: string[]): boolean {
  if (terms.length === 0) return true;
  if (!normalizedBlob) return false;
  let collapsedBlob: string | null = null;
  for (const term of terms) {
    const tokens = term.split(WHITESPACE_RE).filter(Boolean);
    if (tokens.length > 0 && tokens.every((tok) => normalizedBlob.includes(tok))) {
      return true;
    }
    const collapsedTerm = term.replace(WHITESPACE_RE, '');
    if (collapsedTerm) {
      if (collapsedBlob === null) collapsedBlob = normalizedBlob.replace(WHITESPACE_RE, '');
      if (collapsedBlob.includes(collapsedTerm)) return true;
    }
  }
  return false;
}

export function matchesSourceSearch(
  query: string | null | undefined,
  ...candidates: Array<string | null | undefined>
): boolean {
  const terms = splitSearchTerms(query);
  if (terms.length === 0) return true;
  return matchesPreNormalized(buildNormalizedBlob(...candidates), terms);
}

export function dedupeByKey<T>(items: T[], keyFn: (item: T) => string): T[] {
  const seen = new Set<string>();
  const out: T[] = [];
  for (const item of items) {
    const k = keyFn(item);
    if (!k || seen.has(k)) continue;
    seen.add(k);
    out.push(item);
  }
  return out;
}

export const MAX_SEARCH_HISTORY_ITEMS = 20;

export type SearchHistoryMap = Record<string, string[]>;

export function recordSearchHistoryEntry(
  map: SearchHistoryMap,
  scope: string,
  rawQuery: string,
  limit = MAX_SEARCH_HISTORY_ITEMS,
): SearchHistoryMap {
  const clean = (rawQuery || '').trim().replace(/\s+/g, ' ');
  if (!clean) return map;
  const norm = normalizeSearchText(clean);
  const existing = Array.isArray(map[scope]) ? map[scope] : [];
  const next = [clean, ...existing.filter((x) => normalizeSearchText(x) !== norm)].slice(0, limit);
  return { ...map, [scope]: next };
}

export function removeSearchHistoryEntry(
  map: SearchHistoryMap,
  scope: string,
  rawQuery: string,
): SearchHistoryMap {
  const norm = normalizeSearchText(rawQuery);
  const existing = Array.isArray(map[scope]) ? map[scope] : [];
  return { ...map, [scope]: existing.filter((x) => normalizeSearchText(x) !== norm) };
}

export function clearSearchHistoryScope(map: SearchHistoryMap, scope: string): SearchHistoryMap {
  const next = { ...map };
  delete next[scope];
  return next;
}
