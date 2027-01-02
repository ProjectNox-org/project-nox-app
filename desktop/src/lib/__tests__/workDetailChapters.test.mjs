import test from 'node:test';
import assert from 'node:assert/strict';
import {
  computeFetchIntervalDays,
  computeMissingChaptersCount,
  computeMissingGapBetween,
  detectDuplicateChaptersSmart,
  extractSeasonNumber,
  formatEpisodeNumber,
  normalizeChapterList,
  parseChapterNumber,
  resolveNextChapterToRead,
  sanitizeSynopsisText,
  seasonLabel,
  uniqueRowKey,
} from '../workDetailChapters.ts';
import {
  createAsyncGuard,
  invertVisibleSelection,
  selectAfterKey,
  selectBeforeKey,
  selectRangeKeys,
} from '../workDetailState.ts';

test('parseChapterNumber strips work titles with numbers (86, Mob Psycho 100, Ayame 14)', () => {
  assert.equal(parseChapterNumber('86', '86 - Chapter 1'), 1);
  assert.equal(parseChapterNumber('86', '86 Ch. 2.5'), 2.5);
  assert.equal(parseChapterNumber('Mob Psycho 100', 'Mob Psycho 100 - 12'), 12);
  assert.equal(parseChapterNumber('Ayame 14', 'Ayame 14 Vol. 1 Ch. 3'), 3);
  assert.equal(parseChapterNumber('Solo Leveling', 'Vol. 1 Ch. 4.extra'), 4.99);
  assert.equal(parseChapterNumber('Solo Leveling', 'Cap. 10.omake'), 10.98);
  assert.equal(parseChapterNumber('Solo Leveling', 'Capítulo 7.special'), 7.97);
  assert.equal(parseChapterNumber('Test', 'Prólogo'), 0);
  assert.equal(parseChapterNumber('Test', 'Epílogo sem número'), -1);
});

test('detectDuplicateChaptersSmart produces zero false positives on "86", "Vol. 1", and 10k chapters quickly', () => {
  const ch86 = Array.from({ length: 100 }, (_, i) => ({ name: `86 - Ch ${i + 1}`, url: `/ch/${i + 1}`, chapterNumber: -1 }));
  assert.equal(detectDuplicateChaptersSmart(ch86, '86').size, 0);

  const chVol = Array.from({ length: 50 }, (_, i) => ({ name: `Vol. 1 Ch. ${i + 1}`, url: `/v/${i + 1}`, chapterNumber: -1 }));
  assert.equal(detectDuplicateChaptersSmart(chVol, 'Obra').size, 0);

  const withRealDup = [
    { name: 'Ch. 10 (Group A)', url: '/10a', chapterNumber: 10 },
    { name: 'Ch. 10 (Group B)', url: '/10b', chapterNumber: 10 },
    { name: 'Ch. 11', url: '/11', chapterNumber: 11 },
  ];
  assert.equal(detectDuplicateChaptersSmart(withRealDup, 'Test').size, 1);

  const ch10k = Array.from({ length: 10000 }, (_, i) => ({
    name: `Vol. ${Math.floor(i / 10) + 1} Ch. ${i + 1}`,
    url: `/c/${i + 1}`,
    chapterNumber: -1,
  }));
  const t0 = performance.now();
  const dups10k = detectDuplicateChaptersSmart(ch10k, 'Title 100');
  const elapsed = performance.now() - t0;
  assert.equal(dups10k.size, 0);
  assert.ok(elapsed < 250, `Expected <250ms for 10k chapters, got ${elapsed.toFixed(1)}ms`);
});

test('episode formatting and Season 0 (Specials) preservation', () => {
  assert.equal(formatEpisodeNumber(1.007, 'S01E07'), '7');
  assert.equal(formatEpisodeNumber(2.018, '2x18'), '18 (S2)');
  assert.equal(formatEpisodeNumber(0.001, 'OVA 1'), 'OVA 1');
  assert.equal(formatEpisodeNumber(12.5, 'Recap 12.5'), '12.5');
  assert.equal(extractSeasonNumber({ season: 0, name: 'Special 1' }), 0);
  assert.equal(extractSeasonNumber({ season: null, name: 'OVA Sem Numeração' }), null);
  assert.equal(extractSeasonNumber({ season: undefined, name: 'Temporada 0 - Especial 1 — OVA Prólogo' }), 0);
  assert.equal(extractSeasonNumber({ name: 'Temporada 0 - Especial 1 — OVA Prólogo' }), 0);
  assert.equal(seasonLabel(0), 'Especiais');
  assert.equal(seasonLabel(null), 'Sem temporada');
  assert.equal(seasonLabel(2), 'Temporada 2');
});

test('missing chapters and gap divider rules respect sort mode and active filters', () => {
  assert.equal(computeMissingChaptersCount([{ chapterNumber: 1 }, { chapterNumber: 4 }]), 2);
  assert.equal(computeMissingChaptersCount([{ chapterNumber: 1 }, { chapterNumber: 1.5 }, { chapterNumber: 2 }]), 0);
  assert.equal(computeMissingGapBetween({ chapterNumber: 10 }, { chapterNumber: 7 }, 'number', false, false), 2);
  assert.equal(computeMissingGapBetween({ chapterNumber: 7 }, { chapterNumber: 10 }, 'number', true, false), 2);
  assert.equal(computeMissingGapBetween({ chapterNumber: 10 }, { chapterNumber: 7 }, 'number', false, true), 0);
  assert.equal(computeMissingGapBetween({ chapterNumber: 10 }, { chapterNumber: 7 }, 'alphabetical', false, false), 0);
  assert.equal(computeMissingGapBetween({ chapterNumber: 10 }, { chapterNumber: 7 }, 'upload_date', false, false), 0);
});

test('resolveNextChapterToRead handles descending, ascending, and partial progress', () => {
  const desc = normalizeChapterList(
    [
      { url: '/3', name: 'Ch 3', chapterNumber: 3 },
      { url: '/2', name: 'Ch 2', chapterNumber: 2 },
      { url: '/1', name: 'Ch 1', chapterNumber: 1 },
    ],
    'Work',
    'manga'
  );
  assert.equal(resolveNextChapterToRead(desc, {}, {}, '')?.url, '/1');
  assert.equal(resolveNextChapterToRead(desc, { '/1': true }, {}, '/1')?.url, '/2');
  assert.equal(
    resolveNextChapterToRead(desc, { '/1': true }, { '/2': { completed: false, pageIndex: 8 } }, '')?.url,
    '/2'
  );
});

test('sanitizeSynopsisText strips unsafe HTML, decodes entities, preserves emoji and RTL', () => {
  const raw = '<script>alert(1)</script><p>Olá &amp; &quot;Mundo&quot; &#39;Nox&#39;!<br>Nova linha 🔥 مرحبا</p>';
  const clean = sanitizeSynopsisText(raw);
  assert.ok(!clean.includes('<script>'));
  assert.ok(!clean.includes('alert(1)'));
  assert.ok(!clean.includes('<p>'));
  assert.ok(clean.includes('Olá & "Mundo" \'Nox\'!'));
  assert.ok(clean.includes('\nNova linha 🔥 مرحبا'));
});

test('uniqueRowKey handles duplicate URLs safely', () => {
  const seen = new Map();
  assert.equal(uniqueRowKey('/dup', 0, seen), '/dup');
  assert.equal(uniqueRowKey('/dup', 1, seen), '/dup#dup_1');
  assert.equal(uniqueRowKey('/dup', 2, seen), '/dup#dup_2');
});

test('multi-select range, before, after, invert, and async guard work cleanly', () => {
  const keys = ['a', 'b', 'c', 'd', 'e'];
  assert.deepEqual(selectRangeKeys(keys, 'b', 'd', {}, true), { b: true, c: true, d: true });
  assert.deepEqual(selectBeforeKey(keys, 'c'), { a: true, b: true, c: true });
  assert.deepEqual(selectAfterKey(keys, 'c'), { c: true, d: true, e: true });
  assert.deepEqual(invertVisibleSelection(keys, { a: true, c: true }), { b: true, d: true, e: true });

  const guard = createAsyncGuard();
  const t1 = guard.next();
  const t2 = guard.next();
  assert.equal(guard.isCurrent(t1), false);
  assert.equal(guard.isCurrent(t2), true);
  guard.invalidate();
  assert.equal(guard.isCurrent(t2), false);
});

test('computeFetchIntervalDays mirrors median cadence calculation', () => {
  const day = 86_400_000;
  const now = 20_000 * day;
  const chs = [
    { dateUpload: now },
    { dateUpload: now - 7 * day },
    { dateUpload: now - 14 * day },
    { dateUpload: now - 21 * day },
  ];
  assert.equal(computeFetchIntervalDays(chs), 7);
  assert.equal(computeFetchIntervalDays([{ dateUpload: now }]), null);
});
