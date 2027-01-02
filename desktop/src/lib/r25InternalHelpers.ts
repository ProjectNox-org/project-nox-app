/**
 * Pure, testable helpers for R25 internal screens:
 * Migration, Profile/Unicode, Categories, Stats, Downloads, and Updates.
 */

export function computeSafeProgress(completed: number, total: number): number {
  if (!Number.isFinite(total) || total <= 0) return 0;
  if (!Number.isFinite(completed) || completed <= 0) return 0;
  return Math.max(0, Math.min(1, completed / total));
}

export function computeSafePercent(completed: number, total: number): number {
  return Math.round(computeSafeProgress(completed, total) * 100);
}

export function firstGraphemeInitial(raw: string, fallback = 'N'): string {
  const trimmed = (raw || '').trim();
  if (!trimmed) return fallback;
  if (typeof Intl !== 'undefined' && typeof (Intl as any).Segmenter === 'function') {
    const seg = new (Intl as any).Segmenter(undefined, { granularity: 'grapheme' });
    for (const part of seg.segment(trimmed)) {
      if (part.segment) return part.segment.toLocaleUpperCase();
    }
  }
  const cp = Array.from(trimmed)[0];
  return cp ? cp.toLocaleUpperCase() : fallback;
}

export function takeCodePoints(raw: string, maxCodePoints: number): string {
  if (!raw || maxCodePoints <= 0) return '';
  const cps = Array.from(raw);
  return cps.length <= maxCodePoints ? raw : cps.slice(0, maxCodePoints).join('');
}

export function isReservedCategoryName(name: string): boolean {
  const norm = (name || '').trim().toLowerCase();
  return norm === 'default' || norm === 'padrão' || norm === 'padrao';
}

export type CategoryValidationError = 'empty' | 'reserved' | 'duplicate' | null;

export function validateCategoryName(
  candidate: string,
  existing: string[],
  ignoreOriginal?: string
): CategoryValidationError {
  const trimmed = (candidate || '').trim();
  if (!trimmed) return 'empty';
  if (isReservedCategoryName(trimmed)) return 'reserved';
  const low = trimmed.toLowerCase();
  const ignoreLow = (ignoreOriginal || '').trim().toLowerCase();
  const dup = existing.some((c) => {
    const cLow = (c || '').trim().toLowerCase();
    return cLow === low && (!ignoreLow || cLow !== ignoreLow);
  });
  return dup ? 'duplicate' : null;
}

export function formatBytesSafe(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function safeStatNumber(value: unknown): number {
  const n = Number(value);
  return Number.isFinite(n) && n >= 0 ? n : 0;
}

export function safeMeanScore(values: number[]): number | null {
  const finite = values.filter((v) => Number.isFinite(v) && v > 0);
  if (finite.length === 0) return null;
  const sum = finite.reduce((acc, v) => acc + v, 0);
  const avg = sum / finite.length;
  return Number.isFinite(avg) ? avg : null;
}

export function formatVideoTimestamp(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return '00:00';
  const total = Math.floor(seconds);
  const hrs = Math.floor(total / 3600);
  const mins = Math.floor((total % 3600) / 60);
  const secs = total % 60;
  const mm = String(mins).padStart(2, '0');
  const ss = String(secs).padStart(2, '0');
  return hrs > 0 ? `${hrs}:${mm}:${ss}` : `${mm}:${ss}`;
}

export interface MigrationSummary {
  total: number;
  succeeded: number;
  failed: number;
  skipped: number;
  canceled: boolean;
}

export function summarizeMigrationResults(
  entries: Array<'success' | 'error' | 'skipped' | 'canceled'>
): MigrationSummary {
  let succeeded = 0;
  let failed = 0;
  let skipped = 0;
  let canceled = false;
  for (const e of entries) {
    if (e === 'success') succeeded++;
    else if (e === 'error') failed++;
    else if (e === 'skipped') skipped++;
    else if (e === 'canceled') canceled = true;
  }
  return { total: entries.length, succeeded, failed, skipped, canceled };
}

export function validateProfileImageFile(
  fileName: string,
  sizeBytes: number,
  maxBytes = 8 * 1024 * 1024
): 'ok' | 'invalid_type' | 'too_large' {
  const okExt = /\.(png|jpe?g|webp|gif)$/i.test((fileName || '').trim());
  if (!okExt) return 'invalid_type';
  if (!Number.isFinite(sizeBytes) || sizeBytes <= 0) return 'invalid_type';
  if (sizeBytes > maxBytes) return 'too_large';
  return 'ok';
}

export function extractChapterSortKey(name: string): number {
  const s = String(name || '');
  const explicit = /(?:ch(?:ap(?:ter)?)?|cap(?:[ií]tulo)?|ep(?:is[oó]dio)?)\.?\s*(\d+(?:\.\d+)?)/i.exec(s);
  if (explicit) {
    const n = Number(explicit[1]);
    if (Number.isFinite(n)) return n;
  }
  const all = [...s.matchAll(/\d+(?:\.\d+)?/g)];
  if (all.length > 0) {
    const n = Number(all[all.length - 1][0]);
    if (Number.isFinite(n)) return n;
  }
  return Number.MAX_SAFE_INTEGER;
}
