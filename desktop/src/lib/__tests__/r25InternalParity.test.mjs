import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {
  computeSafePercent,
  computeSafeProgress,
  extractChapterSortKey,
  firstGraphemeInitial,
  formatBytesSafe,
  formatVideoTimestamp,
  safeMeanScore,
  safeStatNumber,
  summarizeMigrationResults,
  takeCodePoints,
  validateCategoryName,
  validateProfileImageFile,
} from '../r25InternalHelpers.ts';
import {
  calendarDayKey,
  formatCalendarDayHeading,
  formatLocalizedDuration,
  formatLocalizedNumber,
  formatNoxDate,
  formatRelativeDay,
} from '../dateFormat.ts';

// 1. Progress / NaN / Infinity safety
assert.equal(computeSafeProgress(0, 0), 0);
assert.equal(computeSafeProgress(5, -2), 0);
assert.equal(computeSafePercent(1, 4), 25);
assert.equal(computeSafePercent(10, 4), 100);
assert.equal(computeSafePercent(Number.NaN, 10), 0);
assert.equal(safeStatNumber(Number.NaN), 0);
assert.equal(safeStatNumber(Number.POSITIVE_INFINITY), 0);
assert.equal(safeStatNumber(-5), 0);
assert.equal(safeStatNumber(42), 42);
assert.equal(safeMeanScore([]), null);
assert.equal(safeMeanScore([Number.NaN, 0]), null);
assert.equal(safeMeanScore([8, 10]), 9);

// 2. Unicode / emoji / RTL safe initial & truncation
assert.equal(firstGraphemeInitial('🦊NoxUser'), '🦊');
assert.equal(firstGraphemeInitial('   '), 'N');
assert.equal(firstGraphemeInitial('مرحبا'), 'م');
assert.equal(takeCodePoints('🦊NoxUser', 2), '🦊N');
assert.equal(takeCodePoints('日本語テスト', 3), '日本語');

// 3. Category validation (trim, case-insensitive dup, reserved)
assert.equal(validateCategoryName('   ', ['Favoritos']), 'empty');
assert.equal(validateCategoryName('Default', ['Favoritos']), 'reserved');
assert.equal(validateCategoryName('Padrão', ['Favoritos']), 'reserved');
assert.equal(validateCategoryName('  favoritos ', ['Favoritos']), 'duplicate');
assert.equal(validateCategoryName('Favoritos', ['Favoritos'], 'Favoritos'), null);
assert.equal(validateCategoryName('Sci-Fi', ['Favoritos']), null);

// 4. Bytes, duration, video timestamps, chapter sort, migration summary, profile image validation
assert.equal(formatBytesSafe(0), '0 B');
assert.equal(formatBytesSafe(Number.NaN), '0 B');
assert.equal(formatBytesSafe(1024 * 1024), '1.0 MB');
assert.equal(formatVideoTimestamp(0), '00:00');
assert.equal(formatVideoTimestamp(75), '01:15');
assert.equal(formatVideoTimestamp(3661), '1:01:01');
assert.equal(formatLocalizedDuration(-10, 'pt-BR'), '0m');
assert.equal(formatLocalizedDuration(3660, 'en'), '1h 1m');
assert.equal(formatLocalizedDuration(0, 'ar'), `${formatLocalizedNumber(0, 'ar')}د`);
assert.equal(formatLocalizedDuration(5940, 'ar'), `${formatLocalizedNumber(1, 'ar')}س ${formatLocalizedNumber(39, 'ar')}د`);
assert.equal(typeof formatLocalizedNumber(12345, 'pt-BR'), 'string');

const sortedCh = ['Vol. 1 Ch. 10', 'Vol. 2 Ch. 1', 'Ep. 5.5'].sort(
  (a, b) => extractChapterSortKey(a) - extractChapterSortKey(b)
);
assert.deepEqual(sortedCh, ['Vol. 2 Ch. 1', 'Ep. 5.5', 'Vol. 1 Ch. 10']);

const migSum = summarizeMigrationResults(['success', 'error', 'skipped', 'canceled']);
assert.deepEqual(migSum, { total: 4, succeeded: 1, failed: 1, skipped: 1, canceled: true });

assert.equal(validateProfileImageFile('banner.png', 1024), 'ok');
assert.equal(validateProfileImageFile('shell.exe', 1024), 'invalid_type');
assert.equal(validateProfileImageFile('huge.png', 20 * 1024 * 1024), 'too_large');

// 5. PR #113 localized month formatting + relative day heading across locales
const sampleDate = new Date(2026, 2, 15, 14, 30, 0);
const ptFormatted = formatNoxDate(sampleDate, { dateFormat: 'dd MMM yyyy', timeFormat: 'HOURS_24', relativeTime: false, locale: 'pt-BR' });
assert(ptFormatted.startsWith('15 ') && ptFormatted.endsWith(' 2026'), `Unexpected PR#113 date: ${ptFormatted}`);
assert.equal(calendarDayKey(sampleDate), '2026-03-15');
assert(formatRelativeDay(0, 'pt-BR').length > 0);
assert(formatRelativeDay(1, 'es').length > 0);
assert(formatRelativeDay(0, 'ar').length > 0);
assert(formatCalendarDayHeading(new Date(), { dateFormat: 'dd MMM yyyy', timeFormat: 'HOURS_24', relativeTime: true, locale: 'en' }).length > 0);

// 6. R25 + R25.1 i18n keys present across all 18 locales & fallback order fixed
const i18nSrc = fs.readFileSync(path.resolve('src/lib/i18n.ts'), 'utf8');
for (const k of [
  'mainNav', 'moreQuickModes', 'moreManagement', 'moreSettingsInfo', 'moreQueueOne', 'r25NewBadge',
  'r25HistClearAll', 'r25MigDestSources', 'r25ProfReset', 'r25SupportLivePix',
  'r25StatsRepoOne', 'r25StatsRepoMany', 'r25StatsTrackedOne', 'r25StatsTrackedMany',
  'r25StatsInProgressOne', 'r25StatsInProgressMany', 'r25StatsCompletedOne', 'r25StatsCompletedMany',
  'r25StatsDayOne', 'r25StatsDayMany', 'r25StatsSecPerPage',
]) {
  assert(i18nSrc.includes(`${k}:`), `Missing key ${k} in src/lib/i18n.ts`);
}
const arBlockR251 = i18nSrc.match(/ar:\s*\{([\s\S]*?)\n  \},/)[1];
for (const engLeak of [
  'Completed chapters / episodes',
  'Watch time',
  'Installed extensions',
  'Reading streak',
  'Estimated reading time',
  'Library breakdown',
]) {
  assert(!arBlockR251.includes(engLeak), `English leak in ar block: ${engLeak}`);
}
assert(!i18nSrc.includes('item(ns)') && !i18nSrc.includes('item(s)'), 'Ambiguous item(s)/item(ns) must be replaced by pluralized keys');
const achSrc = fs.readFileSync(path.resolve('src/lib/achievementsI18n.ts'), 'utf8');
assert(achSrc.includes("ACH_TEXTS[locale] || ACH_TEXTS['en']"), 'achievementsI18n fallback must prefer en over pt-BR');

// 7. R25.1: stats pluralization across zero, singular, plural, and large numbers
import { selectPluralCategory } from '../pluralize.ts';
assert.equal(selectPluralCategory(0, 'pt-BR'), 'other');
assert.equal(selectPluralCategory(1, 'pt-BR'), 'one');
assert.equal(selectPluralCategory(2, 'pt-BR'), 'other');
assert.equal(selectPluralCategory(0, 'en'), 'other');
assert.equal(selectPluralCategory(1, 'en'), 'one');
assert.equal(selectPluralCategory(1000000, 'en'), 'other');
assert.equal(selectPluralCategory(0, 'fr'), 'one');
assert.equal(selectPluralCategory(2, 'fr'), 'other');

console.log('R25_INTERNAL_PARITY_TEST=PASS');
