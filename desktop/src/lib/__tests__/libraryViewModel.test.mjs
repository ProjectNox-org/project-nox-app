import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const __dirname = dirname(fileURLToPath(import.meta.url));

function transpileToDataUrl(absPath, replacements = []) {
  let src = readFileSync(absPath, 'utf8');
  for (const [from, to] of replacements) {
    src = src.replace(from, to);
  }
  const transpiled = ts.transpileModule(src, {
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
    },
  }).outputText;
  return `data:text/javascript;base64,${Buffer.from(transpiled).toString('base64')}`;
}

async function loadLibraryViewModel() {
  const smartUrl = transpileToDataUrl(resolve(__dirname, '../smartLibrary.ts'));
  const vmUrl = transpileToDataUrl(resolve(__dirname, '../libraryViewModel.ts'), [
    ["from './smartLibrary'", `from '${smartUrl}'`],
  ]);
  return import(vmUrl);
}

const baseFilters = {
  downloaded: 'DISABLED',
  unread: 'DISABLED',
  started: 'DISABLED',
  bookmarked: 'DISABLED',
  completed: 'DISABLED',
  tracked: 'DISABLED',
  translated: 'DISABLED',
  translationState: 'ANY',
  translationLang: '',
};

function makeItem(i, extra = {}) {
  return {
    stableId: `id-${i}`,
    contentType: 'manga',
    sourceId: 1,
    url: `/work/${i}`,
    title: `Obra ${String(i).padStart(5, '0')}`,
    author: i % 2 === 0 ? 'Autor A' : 'Autor B',
    coverUrl: null,
    category: i % 3 === 0 ? 'Favoritos' : 'Default',
    favorite: i % 2 === 0,
    chaptersRead: i % 5,
    chaptersTotal: i % 7 === 0 ? i % 5 : 10,
    updatedAt: `2026-01-${String((i % 28) + 1).padStart(2, '0')}T00:00:00Z`,
    ...extra,
  };
}

test('normalizeDisplayMode maps legacy cover_only to cover_only_grid', async () => {
  const { normalizeDisplayMode } = await loadLibraryViewModel();
  assert.equal(normalizeDisplayMode('cover_only'), 'cover_only_grid');
  assert.equal(normalizeDisplayMode('cover_only_grid'), 'cover_only_grid');
  assert.equal(normalizeDisplayMode('yokai_grid'), 'yokai_grid');
  assert.equal(normalizeDisplayMode('comfortable_grid'), 'comfortable_grid');
  assert.equal(normalizeDisplayMode('list'), 'list');
  assert.equal(normalizeDisplayMode('unknown'), 'compact_grid');
});

test('computeEffectiveColumns adapts across modes, breakpoints, and scales', async () => {
  const { computeEffectiveColumns } = await loadLibraryViewModel();
  assert.equal(computeEffectiveColumns('list', 4, 6, 1920, 1), 1);
  assert.equal(computeEffectiveColumns('compact_grid', 3, 6, 800, 1), 3);
  assert.equal(computeEffectiveColumns('compact_grid', 3, 6, 1280, 1), 6);
  assert.equal(computeEffectiveColumns('compact_grid', 3, 6, 1280, 1.5), 3);
  assert.equal(computeEffectiveColumns('yokai_grid', 0, 0, 1920, 1), 10);
  assert.equal(computeEffectiveColumns('yokai_grid', 0, 0, 500, 1), 4);
  assert.equal(computeEffectiveColumns('comfortable_grid', 0, 0, 1280, 1), 0);
});

test('filterAndSortLibrary supports tracked services, unread zero-sink, last_read, and diacritic-insensitive search', async () => {
  const { filterAndSortLibrary, hasActiveLibraryFilters } = await loadLibraryViewModel();
  const items = [
    makeItem(1, { title: 'Café com Leite', chaptersRead: 10, chaptersTotal: 10, url: '/cafe' }),
    makeItem(2, { title: 'Berserk', chaptersRead: 2, chaptersTotal: 10, url: '/berserk' }),
    makeItem(3, { title: 'Ária', chaptersRead: 0, chaptersTotal: 5, url: '/aria' }),
  ];
  const history = [
    { contentType: 'manga', mangaUrl: '/aria', mangaTitle: 'Ária', chapterName: '1', chapterUrl: '/1', sourcePkg: '', sourceId: '1', pageIndex: 0, readAt: '2026-12-30T10:00:00Z' },
    { contentType: 'manga', mangaUrl: '/cafe', mangaTitle: 'Café', chapterName: '10', chapterUrl: '/10', sourcePkg: '', sourceId: '1', pageIndex: 0, readAt: '2026-12-01T10:00:00Z' },
  ];
  const trackerByWork = new Map([
    ['id-2', [{ id: 't1', workKey: 'k', serviceId: 'anilist', remoteTitle: 'Berserk', remoteId: '2', status: 'reading', progress: 2, totalUnits: 10, score: 9.5, startedAt: '', finishedAt: '', updatedAt: '' }]],
  ]);

  const qRes = filterAndSortLibrary(items, {
    mediaTab: 'manga', libraryAllMedia: false, singleList: false, hiddenCategories: [],
    selectedCategory: 'ALL', searchQuery: 'cafe', downloadedOnly: false,
    filters: baseFilters, smartShelf: 'all', sortMode: 'alpha', sortAsc: true,
    randomSeed: 0, locale: 'pt-BR', historyItems: history,
  });
  assert.deepEqual(qRes.map((x) => x.stableId), ['id-1']);

  const trFilters = { ...baseFilters, tracked: 'INCLUDE', trackedServices: { anilist: 'INCLUDE' } };
  assert.equal(hasActiveLibraryFilters(trFilters, 'all'), true);
  const trRes = filterAndSortLibrary(items, {
    mediaTab: 'manga', libraryAllMedia: false, singleList: false, hiddenCategories: [],
    selectedCategory: 'ALL', searchQuery: '', downloadedOnly: false,
    filters: trFilters, smartShelf: 'all', sortMode: 'tracker_score', sortAsc: false,
    randomSeed: 0, locale: 'pt-BR', historyItems: history, trackerByWork,
  });
  assert.deepEqual(trRes.map((x) => x.stableId), ['id-2']);

  const unRes = filterAndSortLibrary(items, {
    mediaTab: 'manga', libraryAllMedia: false, singleList: false, hiddenCategories: [],
    selectedCategory: 'ALL', searchQuery: '', downloadedOnly: false,
    filters: baseFilters, smartShelf: 'all', sortMode: 'unread', sortAsc: true,
    randomSeed: 0, locale: 'pt-BR', historyItems: history,
  });
  assert.deepEqual(unRes.map((x) => x.stableId), ['id-3', 'id-2', 'id-1']);

  const lrRes = filterAndSortLibrary(items, {
    mediaTab: 'manga', libraryAllMedia: false, singleList: false, hiddenCategories: [],
    selectedCategory: 'ALL', searchQuery: '', downloadedOnly: false,
    filters: baseFilters, smartShelf: 'all', sortMode: 'last_read', sortAsc: false,
    randomSeed: 0, locale: 'pt-BR', historyItems: history,
  });
  assert.equal(lrRes[0].stableId, 'id-3');
});

test('resolveEmptyStateKind differentiates all 4 empty states', async () => {
  const { resolveEmptyStateKind } = await loadLibraryViewModel();
  assert.equal(resolveEmptyStateKind({ totalInMedia: 0, searchQuery: '', hasActiveFilters: false, selectedCategory: 'ALL' }), 'empty_library');
  assert.equal(resolveEmptyStateKind({ totalInMedia: 10, searchQuery: 'abc', hasActiveFilters: false, selectedCategory: 'ALL' }), 'no_search_results');
  assert.equal(resolveEmptyStateKind({ totalInMedia: 10, searchQuery: '', hasActiveFilters: true, selectedCategory: 'ALL' }), 'no_filter_match');
  assert.equal(resolveEmptyStateKind({ totalInMedia: 10, searchQuery: '', hasActiveFilters: false, selectedCategory: 'Favoritos' }), 'empty_category');
});

test('filterAndSortLibrary handles 10,000 items quickly (< 150ms)', async () => {
  const { filterAndSortLibrary } = await loadLibraryViewModel();
  const big = Array.from({ length: 10000 }, (_, i) => makeItem(i));
  const t0 = performance.now();
  const out = filterAndSortLibrary(big, {
    mediaTab: 'manga', libraryAllMedia: false, singleList: true, hiddenCategories: [],
    selectedCategory: 'ALL', searchQuery: '', downloadedOnly: false,
    filters: baseFilters, smartShelf: 'all', sortMode: 'alpha', sortAsc: true,
    randomSeed: 0, locale: 'pt-BR', historyItems: [],
  });
  const elapsed = performance.now() - t0;
  assert.equal(out.length, 10000);
  assert.ok(elapsed < 150, `Expected <150ms for 10k items, got ${elapsed.toFixed(1)}ms`);
});

test('isLibraryItemLocal ignores source-relative URLs and detects genuine local paths', async () => {
  const { isLibraryItemLocal } = await loadLibraryViewModel();
  assert.equal(isLibraryItemLocal(makeItem(1, { url: '/m/srgb', sourceId: 1, category: 'Lendo' })), false);
  assert.equal(isLibraryItemLocal(makeItem(2, { url: '/work/1', sourceId: 1, category: 'Default' })), false);
  assert.equal(isLibraryItemLocal(makeItem(3, { url: '/m/local', sourceId: 1, category: 'Local' })), true);
  assert.equal(isLibraryItemLocal(makeItem(4, { url: '/anything', sourceId: 0, category: 'Default' })), true);
  assert.equal(isLibraryItemLocal(makeItem(5, { url: 'local:obra', sourceId: 1, category: 'Default' })), true);
  assert.equal(isLibraryItemLocal(makeItem(6, { url: '/home/user/book.cbz', sourceId: 1, category: 'Default' })), true);
  assert.equal(isLibraryItemLocal(makeItem(7, { url: 'C:\\Books\\a.epub', sourceId: 1, category: 'Default' })), true);
});
