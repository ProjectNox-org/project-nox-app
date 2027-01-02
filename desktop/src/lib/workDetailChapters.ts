// Pure, deterministic chapter/episode parsing, formatting, grouping, duplicate detection,
// missing-gap computation, synopsis sanitization, and resume resolution for Desktop WorkDetail.
// Mirrors Android reference: ChapterRecognition.kt, ChapterNumberFormatter.kt, MissingChapters.kt, FetchInterval.kt.

export type WorkMediaType = 'manga' | 'anime' | 'novel' | 'streaming';
export type ChSortMode = 'source' | 'number' | 'upload_date' | 'alphabetical';

export interface NormalizedChapter {
  raw: any;
  url: string;
  name: string;
  chapterNumber: number; // -1 if unknown, -2 special sentinel
  rawNumber: number | null;
  season: number | null; // 0 = Specials/OVAs, null = unnumbered/no season
  episode: number | null; // null = unnumbered/movie
  volume: number | null;
  scanlator: string;
  language: string;
  dateUpload: number;
  durationSec: number;
  filler: boolean;
  summary: string;
  previewUrl: string;
  localPath: string;
  sourceOrder: number;
  uniqueKey: string;
}

const NUMBER_PATTERN = /([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?/gi;
const BASIC_CH_PATTERN = /(?:ch|cap|cap[íi]tulo|ep|epis[óo]dio)\.?\s*([0-9]+)(\.[0-9]+)?(\.?[a-z]+)?/i;
const UNWANTED_TAGS = /\b(?:v|ver|vol|volume|version|season|temporada|s)[^a-z]?[0-9]+\b/gi;
const UNWANTED_WS = /\s+(?=extra|special|omake)/gi;
const VOLUME_REGEX = /\b(?:vol(?:ume)?|v)\.?\s*([0-9]+(?:\.[0-9]+)?)\b/i;
const SEASON_EPISODE_NAME_REGEX =
  /(?:\bs\s*(\d{1,2})[\s._-]*e\s*(\d{1,3})\b|\b(\d{1,2})\s*x\s*(\d{1,3})\b|(?:temporada|season)\s*(\d{1,2})[^0-9]{0,20}ep(?:is[oó]dio|isode)?\.?\s*(\d{1,3})\b)/i;
const SEASON_ONLY_REGEX = /\b(?:season|temporada|t|s)\s*(\d{1,2})\b/i;

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function parseAlphaPostFix(alpha: string): number {
  const code = alpha.charCodeAt(0) - ('a'.charCodeAt(0) - 1);
  if (code < 1 || code >= 10) return 0;
  return code / 10;
}

function checkForDecimal(decimal: string | undefined, alpha: string | undefined): number {
  if (decimal) {
    const val = Number(decimal);
    return Number.isFinite(val) ? val : 0;
  }
  if (alpha) {
    const lower = alpha.toLowerCase();
    if (lower.includes('extra')) return 0.99;
    if (lower.includes('omake')) return 0.98;
    if (lower.includes('special')) return 0.97;
    const trimmed = lower.replace(/^\.+/, '');
    if (trimmed.length === 1 && trimmed >= 'a' && trimmed <= 'z') {
      return parseAlphaPostFix(trimmed);
    }
  }
  return 0;
}

function numberFromMatch(m: RegExpMatchArray): number {
  const initial = Number(m[1] || '0');
  if (!Number.isFinite(initial)) return -1;
  return Number((initial + checkForDecimal(m[2], m[3])).toFixed(4));
}

/**
 * Port of Android ChapterRecognition.kt, extended for PT-BR prefixes (`Cap.`, `Episódio`, `Prólogo`).
 * Never confuses numbers present in `workTitle` (e.g. "86", "Mob Psycho 100", "Ayame 14") with chapter numbers.
 */
export function parseChapterNumber(
  workTitle: string,
  chapterName: string,
  explicitNumber?: number | null
): number {
  if (
    explicitNumber !== null &&
    explicitNumber !== undefined &&
    Number.isFinite(explicitNumber) &&
    (explicitNumber === -2 || explicitNumber > -1)
  ) {
    return explicitNumber;
  }

  const rawName = String(chapterName || '').trim();
  if (!rawName) return -1;

  let cleaned = rawName.toLowerCase();
  const wt = String(workTitle || '').trim().toLowerCase();
  if (wt) {
    // Strip exact work title occurrences (whole phrase) so "86 - Chapter 1" leaves "- Chapter 1"
    const re = new RegExp(escapeRegExp(wt), 'gi');
    cleaned = cleaned.replace(re, ' ').trim();
  }
  cleaned = cleaned
    .replace(/,/g, '.')
    .replace(/\s*[-–—]\s*/g, ' ')
    .replace(UNWANTED_WS, '');

  // Explicit prologue with no number maps to 0
  if (/\b(?:pr[óo]logo|prologue)\b/i.test(cleaned) && !/\d/.test(cleaned)) {
    return 0;
  }

  // Prefer explicit chapter/episode prefix when present
  const direct = cleaned.match(BASIC_CH_PATTERN);
  if (direct) {
    return numberFromMatch(direct);
  }

  // Handle hyphen-attached decimals/alphas like "123-extra" or "122-a"
  const normDot = cleaned.replace(/-/g, '.');
  const matches = Array.from(normDot.matchAll(NUMBER_PATTERN));
  if (matches.length === 0) {
    return explicitNumber !== null && explicitNumber !== undefined && Number.isFinite(explicitNumber)
      ? explicitNumber
      : -1;
  }
  if (matches.length > 1) {
    const stripped = normDot.replace(UNWANTED_TAGS, ' ');
    const afterBasic = stripped.match(BASIC_CH_PATTERN);
    if (afterBasic) return numberFromMatch(afterBasic);
    const afterMatches = Array.from(stripped.matchAll(NUMBER_PATTERN));
    if (afterMatches.length > 0) return numberFromMatch(afterMatches[0]);
  }
  return numberFromMatch(matches[0]);
}

function tryDecodeSeasonEpisode(
  episodeNumber: number,
  episodeName?: string | null
): { season: number; episode: number } | null {
  if (!(episodeNumber >= 0 && Number.isFinite(episodeNumber))) return null;
  const season = Math.floor(episodeNumber);
  const fractional = episodeNumber - season;
  if (season >= 0 && season <= 99 && fractional > 0.0005) {
    const scaled = fractional * 1000;
    const rounded = Math.round(scaled);
    if (episodeName) {
      const m = episodeName.match(SEASON_EPISODE_NAME_REGEX);
      if (m) {
        const ps = Number(m[1] || m[3] || m[5]);
        const pe = Number(m[2] || m[4] || m[6]);
        if (Number.isFinite(ps) && Number.isFinite(pe) && ps === season && Math.abs(scaled - pe) < 0.5) {
          return { season: ps, episode: pe };
        }
      }
    }
    if (rounded >= 1 && rounded <= 99 && Math.abs(scaled - rounded) < 0.05) {
      return { season, episode: rounded };
    }
  }
  return null;
}

export function formatChapterNumber(num: number): string {
  if (!Number.isFinite(num) || num < 0) return '';
  return Number(num.toFixed(3)).toString();
}

export function decodeEpisodeNumber(episodeNumber: number, episodeName?: string | null): number {
  const decoded = tryDecodeSeasonEpisode(episodeNumber, episodeName);
  return decoded ? decoded.episode : episodeNumber;
}

export function formatEpisodeNumber(episodeNumber: number, episodeName?: string | null): string {
  const decoded = tryDecodeSeasonEpisode(episodeNumber, episodeName);
  if (decoded) {
    if (decoded.season === 0) return `OVA ${decoded.episode}`;
    return decoded.season > 1 ? `${decoded.episode} (S${decoded.season})` : String(decoded.episode);
  }
  return formatChapterNumber(episodeNumber);
}

export function extractVolumeNumber(name: string): number | null {
  const m = String(name || '').match(VOLUME_REGEX);
  if (!m) return null;
  const n = Number(m[1]);
  return Number.isFinite(n) && n >= 0 ? n : null;
}

export function extractSeasonNumber(raw: any): number | null {
  if (raw?.season === 0 || raw?.season === '0') return 0;
  // Preserve explicit `season: null` metadata (unseasoned Stremio/CS3 extras) instead of coercing to Season 0 (`Especiais`).
  if (raw && typeof raw === 'object' && Object.prototype.hasOwnProperty.call(raw, 'season') && raw.season === null) {
    return null;
  }
  if (raw?.season !== null && raw?.season !== undefined && raw?.season !== '') {
    const n = Number(raw.season);
    if (Number.isFinite(n) && n >= 0) return Math.floor(n);
  }
  const epNum = Number(raw?.episodeNumber ?? raw?.chapterNumber ?? -1);
  const decoded = tryDecodeSeasonEpisode(epNum, raw?.name || raw?.title || '');
  if (decoded) return decoded.season;
  const nm = String(raw?.name || raw?.title || '');
  const sm = nm.match(SEASON_EPISODE_NAME_REGEX);
  if (sm) {
    const ps = Number(sm[1] || sm[3] || sm[5]);
    if (Number.isFinite(ps) && ps >= 0) return ps;
  }
  const so = nm.match(SEASON_ONLY_REGEX);
  if (so) {
    const ps = Number(so[1]);
    if (Number.isFinite(ps) && ps >= 0) return ps;
  }
  if (/\b(?:ova|ona|special|especial|extra)\b/i.test(nm)) {
    return 0;
  }
  return null;
}

export function seasonLabel(season: number | null): string {
  if (season === null) return 'Sem temporada';
  if (season === 0) return 'Especiais';
  return `Temporada ${season}`;
}

export function uniqueRowKey(url: string, idx: number, seen: Map<string, number>): string {
  const base = String(url || `__row_${idx}`);
  const count = seen.get(base) ?? 0;
  seen.set(base, count + 1);
  return count === 0 ? base : `${base}#dup_${count}`;
}

export function normalizeChapterEntry(
  raw: any,
  workTitle: string,
  mediaTab: WorkMediaType,
  idx: number,
  seenKeys: Map<string, number>
): NormalizedChapter {
  const name = String(raw?.name || raw?.title || '').trim() || (mediaTab === 'anime' || mediaTab === 'streaming' ? `Episódio ${idx + 1}` : `Capítulo ${idx + 1}`);
  const url = String(raw?.url || raw?.id || '');
  const isEp = mediaTab === 'anime' || mediaTab === 'streaming';
  const rawExplicit = isEp
    ? (raw?.episodeNumber ?? raw?.episode ?? raw?.chapterNumber)
    : (raw?.chapterNumber ?? raw?.episodeNumber);
  const parsedExplicit = rawExplicit !== null && rawExplicit !== undefined && rawExplicit !== '' ? Number(rawExplicit) : null;
  const explicit = parsedExplicit !== null && Number.isFinite(parsedExplicit) ? parsedExplicit : null;
  const chapterNumber = parseChapterNumber(workTitle, name, explicit);
  const season = isEp ? extractSeasonNumber(raw) : null;
  const episode = isEp
    ? (raw?.episode !== null && raw?.episode !== undefined && raw?.episode !== '' && Number.isFinite(Number(raw.episode))
        ? Number(raw.episode)
        : (chapterNumber >= 0 ? decodeEpisodeNumber(chapterNumber, name) : null))
    : null;
  const volume = !isEp
    ? (raw?.volume !== null && raw?.volume !== undefined && Number.isFinite(Number(raw.volume))
        ? Number(raw.volume)
        : extractVolumeNumber(name))
    : null;
  return {
    raw,
    url,
    name,
    chapterNumber,
    rawNumber: explicit,
    season,
    episode,
    volume,
    scanlator: String(raw?.scanlator || raw?.group || raw?.dubLabel || '').trim(),
    language: String(raw?.lang || raw?.language || raw?.dubStatus || '').trim(),
    dateUpload: Number(raw?.dateUpload || (raw?.released ? Date.parse(raw.released) : 0) || 0) || 0,
    durationSec: Number(raw?.durationSec || raw?.totalSeconds || 0) || 0,
    filler: Boolean(raw?.filler || raw?.fillermark),
    summary: String(raw?.summary || raw?.overview || '').trim(),
    previewUrl: String(raw?.previewUrl || raw?.thumbnail || '').trim(),
    localPath: String(raw?.localPath || '').trim(),
    sourceOrder: Number.isFinite(Number(raw?.sourceOrder)) ? Number(raw.sourceOrder) : idx,
    uniqueKey: uniqueRowKey(url, idx, seenKeys),
  };
}

export function normalizeChapterList(
  chapters: any[],
  workTitle: string,
  mediaTab: WorkMediaType
): NormalizedChapter[] {
  const seen = new Map<string, number>();
  return (chapters || []).map((c, idx) => normalizeChapterEntry(c, workTitle, mediaTab, idx, seen));
}

/**
 * Smart duplicate detector: uses parseChapterNumber (with workTitle stripped!) and keeps distinct
 * volumes/seasons/scanlators/extras from colliding falsely.
 */
export function detectDuplicateChaptersSmart(chapters: any[], workTitle = ''): Set<string> {
  const buckets = new Map<string, string[]>();
  const seenKeys = new Map<string, number>();
  for (let i = 0; i < (chapters || []).length; i++) {
    const c = chapters[i];
    const name = String(c?.name || c?.title || '');
    const url = String(c?.url || c?.id || '');
    const key = typeof c?.uniqueKey === 'string' && c.uniqueKey ? c.uniqueKey : url || name;
    const explicit = Number(c?.chapterNumber ?? c?.episodeNumber ?? NaN);
    const num = parseChapterNumber(workTitle, name, Number.isFinite(explicit) ? explicit : null);
    if (!Number.isFinite(num) || num < 0) continue;
    const seasonTag = c?.season !== undefined && c?.season !== null ? `s${c.season}|` : '';
    const langTag = c?.language ? `l${String(c.language).toLowerCase()}|` : '';
    const bucketKey = `${seasonTag}${langTag}${Number(num.toFixed(3))}`;
    const arr = buckets.get(bucketKey) ?? [];
    arr.push(key);
    buckets.set(bucketKey, arr);
    seenKeys.set(key, i);
  }
  const dups = new Set<string>();
  for (const arr of buckets.values()) {
    if (arr.length > 1) {
      for (let i = 1; i < arr.length; i++) dups.add(arr[i]);
    }
  }
  return dups;
}

export function computeMissingChaptersCount(chapters: Array<{ chapterNumber: number }>): number {
  const nums = Array.from(
    new Set(
      (chapters || [])
        .map((c) => Number(c?.chapterNumber ?? -1))
        .filter((n) => Number.isFinite(n) && n >= 0)
        .map((n) => Math.floor(n))
    )
  ).sort((a, b) => a - b);
  if (nums.length === 0) return 0;
  let missing = 0;
  let prev = 0;
  for (const cur of nums) {
    if (cur > prev + 1) missing += cur - prev - 1;
    prev = cur;
  }
  return missing;
}

export function computeMissingGapBetween(
  cur: { chapterNumber: number } | undefined,
  next: { chapterNumber: number } | undefined,
  sortMode: ChSortMode,
  sortAsc: boolean,
  hasActiveFilters: boolean
): number {
  if (hasActiveFilters || !cur || !next) return 0;
  if (sortMode !== 'source' && sortMode !== 'number') return 0;
  const a = Number(cur.chapterNumber);
  const b = Number(next.chapterNumber);
  if (!Number.isFinite(a) || !Number.isFinite(b) || a < 0 || b < 0) return 0;
  const diff = sortAsc ? Math.floor(b) - Math.floor(a) - 1 : Math.floor(a) - Math.floor(b) - 1;
  return diff > 0 && diff < 500 ? diff : 0;
}

export function isSourceOrderDescending(chapters: Array<{ chapterNumber: number }>): boolean {
  if (chapters.length < 2) return true;
  const first = chapters.find((c) => c.chapterNumber >= 0)?.chapterNumber;
  const last = [...chapters].reverse().find((c) => c.chapterNumber >= 0)?.chapterNumber;
  if (first === undefined || last === undefined || first === last) return true;
  return first > last;
}

/**
 * Picks the true next chapter/episode to start or resume:
 * 1. If `lastReadChapterUrl` exists and is NOT completed, resume it.
 * 2. Any chapter with partial progress (`!completed && (pageIndex > 0 || positionSec > 0)`), resume most recent.
 * 3. Otherwise, the lowest-order unread chapter (respecting natural source direction!).
 * 4. Fallback to first chapter if all are read.
 */
export function resolveNextChapterToRead(
  chapters: NormalizedChapter[],
  readMap: Record<string, boolean>,
  progressMeta: Record<string, { completed?: boolean; pageIndex?: number; positionSec?: number; readAt?: string }>,
  lastReadChapterUrl = ''
): NormalizedChapter | null {
  if (!chapters || chapters.length === 0) return null;
  if (lastReadChapterUrl) {
    const found = chapters.find((c) => c.url === lastReadChapterUrl);
    if (found && !(readMap[found.url] ?? progressMeta[found.url]?.completed)) {
      return found;
    }
  }
  // Find most recent partially read/watched item
  let partial: NormalizedChapter | null = null;
  let partialTs = -1;
  for (const ch of chapters) {
    const pm = progressMeta[ch.url];
    const done = Boolean(readMap[ch.url] ?? pm?.completed);
    if (!done && pm && ((pm.pageIndex ?? 0) > 0 || (pm.positionSec ?? 0) > 0)) {
      const ts = pm.readAt ? Date.parse(pm.readAt) || 0 : 0;
      if (ts >= partialTs) {
        partialTs = ts;
        partial = ch;
      }
    }
  }
  if (partial) return partial;

  const desc = isSourceOrderDescending(chapters);
  const chronological = desc ? [...chapters].reverse() : chapters;
  const firstUnread = chronological.find((c) => !readMap[c.url]);
  return firstUnread ?? chronological[0] ?? null;
}

export function computeFetchIntervalDays(chapters: Array<{ dateUpload: number }>): number | null {
  const dated = chapters
    .map((c) => Number(c.dateUpload || 0))
    .filter((d) => d > 0)
    .map((d) => Math.floor(d / 86_400_000));
  const uniqueDays = Array.from(new Set(dated)).sort((a, b) => b - a);
  const windowSize = chapters.length <= 8 ? 3 : 10;
  const sample = uniqueDays.slice(0, windowSize);
  if (sample.length < 3) return null;
  const gaps: number[] = [];
  for (let i = 0; i < sample.length - 1; i++) {
    gaps.push(Math.max(1, sample[i] - sample[i + 1]));
  }
  gaps.sort((a, b) => a - b);
  return Math.min(28, Math.max(1, gaps[Math.floor((gaps.length - 1) / 2)]));
}

const NAMED_ENTITIES: Record<string, string> = {
  amp: '&',
  lt: '<',
  gt: '>',
  quot: '"',
  apos: "'",
  nbsp: ' ',
  hellip: '…',
  mdash: '—',
  ndash: '–',
  laquo: '«',
  raquo: '»',
  copy: '©',
};

/**
 * Safely converts external synopsis strings (with HTML tags/entities) into plain text.
 * Never uses `{@html}` or `innerHTML` — 100% XSS-safe! Preserves Unicode, emojis, and RTL text.
 */
export function sanitizeSynopsisText(raw: string | null | undefined): string {
  if (!raw) return '';
  let text = String(raw);
  // Strip script/style blocks completely before removing tags
  text = text.replace(/<\s*(script|style|iframe|object|embed)[^>]*>[\s\S]*?<\s*\/\s*\1\s*>/gi, '');
  // Convert structural tags to readable newlines / list bullets
  text = text
    .replace(/<\s*br\s*\/?\s*>/gi, '\n')
    .replace(/<\s*\/?\s*(?:p|div|h[1-6]|blockquote)\b[^>]*>/gi, '\n\n')
    .replace(/<\s*li\b[^>]*>/gi, '\n• ')
    .replace(/<\s*\/?\s*(?:ul|ol|li)\b[^>]*>/gi, '\n');
  // Remove remaining HTML tags
  text = text.replace(/<[^>]+>/g, '');
  // Decode HTML entities (numeric + named)
  text = text.replace(/&(#x[0-9a-f]+|#[0-9]+|[a-z]+);/gi, (m, code: string) => {
    if (code.startsWith('#x') || code.startsWith('#X')) {
      const cp = Number.parseInt(code.slice(2), 16);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : m;
    }
    if (code.startsWith('#')) {
      const cp = Number.parseInt(code.slice(1), 10);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : m;
    }
    return NAMED_ENTITIES[code.toLowerCase()] ?? m;
  });
  return text
    .replace(/\r\n/g, '\n')
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

export function formatDurationSeconds(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return '';
  const total = Math.floor(sec);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const pad = (n: number) => (n < 10 ? `0${n}` : String(n));
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`;
}
