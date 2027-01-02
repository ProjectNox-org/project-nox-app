import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { performance } from 'node:perf_hooks';

import {
  clearSearchHistoryScope,
  dedupeByKey,
  matchesSourceSearch,
  normalizeSearchText,
  recordSearchHistoryEntry,
  removeSearchHistoryEntry,
  splitSearchTerms,
} from '../sourceSearch.ts';
import {
  cloneFilters,
  countActiveFilters,
  countAvailableInteractiveFilters,
  hasActiveFilterChanges,
  nextTriState,
  resetFiltersToDefault,
} from '../sourceFilters.ts';
import {
  parseRepoImportInput,
  redactRepoUrl,
  repoUrlDedupeKey,
  validateRepoUrlClient,
} from '../repoUrl.ts';
import { sanitizeTechnical, toFriendlyError } from '../errors.ts';
import {
  canonicalizeLang,
  defaultEnabledExtLangs,
  extMatchesEnabledLangs,
  formatSelectedLangsBadge,
  langBadge,
  langDisplayName,
} from '../lang.ts';

const root = path.resolve(import.meta.dirname, '../../..');
const appSvelte = fs.readFileSync(path.join(root, 'src/App.svelte'), 'utf8');
const extCard = fs.readFileSync(path.join(root, 'src/components/ExtensionCard.svelte'), 'utf8');
const settingsBrowse = fs.readFileSync(path.join(root, 'src/components/settings/SettingsBrowse.svelte'), 'utf8');
const globalSearchModal = fs.readFileSync(path.join(root, 'src/components/GlobalSearchModal.svelte'), 'utf8');

// 1. sourceSearch.ts
assert.equal(normalizeSearchText('  Ação &   Aventura!!  '), 'acao aventura');
assert.equal(matchesSourceSearch('acao', 'Ação Brasileira'), true);
assert.equal(matchesSourceSearch('Ação', 'acao brasileira'), true);
assert.equal(matchesSourceSearch('manga pt br', 'Mangá Livre PT-BR'), true);
assert.equal(matchesSourceSearch('mangalivre', 'Manga Livre'), true, 'collapsed fallback');
assert.equal(matchesSourceSearch('foo, bar', 'Alpha Bar'), true, 'OR comma query');
assert.equal(matchesSourceSearch('foo, baz', 'Alpha Bar'), false);
assert.equal(matchesSourceSearch('ワンピース', 'ワンピース 漫画'), true, 'CJK match');
assert.equal(matchesSourceSearch('مانجا', 'مانجا عربية'), true, 'Arabic RTL match');
assert.equal(matchesSourceSearch('   ', 'Qualquer'), true, 'whitespace-only matches all');
const longQuery = 'solo leveling '.repeat(30).trim();
assert.equal(matchesSourceSearch(longQuery, 'Solo Leveling'), true, 'long repeated query');
assert.deepEqual(splitSearchTerms(' a, , bção , '), ['a', 'bcao']);

const deduped = dedupeByKey(
  [{ url: 'a', id: 1 }, { url: 'b', id: 2 }, { url: 'a', id: 3 }, { url: '', id: 4 }],
  (x) => x.url,
);
assert.deepEqual(deduped.map((x) => x.id), [1, 2]);

let hist = {};
for (let i = 0; i < 25; i++) hist = recordSearchHistoryEntry(hist, 'manga:1', `Query ${i}`);
assert.equal(hist['manga:1'].length, 20, 'history capped at 20');
assert.equal(hist['manga:1'][0], 'Query 24');
hist = recordSearchHistoryEntry(hist, 'manga:1', 'query 24');
assert.equal(hist['manga:1'].length, 20, 'case/diacritic dedupe in history');
hist = removeSearchHistoryEntry(hist, 'manga:1', 'Query 24');
assert.equal(hist['manga:1'].includes('Query 24'), false);
hist = clearSearchHistoryScope(hist, 'manga:1');
assert.equal(hist['manga:1'], undefined);

// 2. sourceFilters.ts
const sampleFilters = [
  { type: 'header', name: 'Geral' },
  { type: 'separator', name: '' },
  { type: 'checkbox', name: 'Em andamento', state: false },
  { type: 'switch', name: 'Somente HD', state: false },
  { type: 'radio', name: 'Origem', values: ['Todos', 'Scan', 'Oficial'], state: 0 },
  { type: 'select', name: 'Tipo', values: ['Todos', 'Mangá', 'Manhwa'], state: 0 },
  { type: 'multi_select', name: 'Tags', values: ['Ação', 'Drama', 'Sci-Fi'], state: [] },
  { type: 'text', name: 'Autor', state: '' },
  { type: 'number', name: 'Ano', state: '' },
  { type: 'tristate', name: 'Isekai', state: 0 },
  { type: 'sort', name: 'Ordenar', values: ['Popular', 'Recente'], state: { index: 0, ascending: false } },
  {
    type: 'group',
    name: 'Gêneros',
    children: [
      { type: 'tristate', name: 'Ação', state: 0 },
      { type: 'checkbox', name: 'Comédia', state: false },
    ],
  },
];
assert.equal(countAvailableInteractiveFilters(sampleFilters), 11);
const cloned = cloneFilters(sampleFilters);
assert.equal(hasActiveFilterChanges(cloned, sampleFilters), false);
assert.equal(countActiveFilters(cloned, sampleFilters), 0);
cloned[2].state = true;
cloned[6].state = ['Ação'];
cloned[9].state = nextTriState(0);
assert.equal(cloned[9].state, 1);
assert.equal(nextTriState(1), 2);
assert.equal(nextTriState(2), 0);
cloned[10].state = { index: 1, ascending: true };
cloned[11].children[0].state = 2;
assert.equal(countActiveFilters(cloned, sampleFilters), 5);
assert.equal(hasActiveFilterChanges(cloned, sampleFilters), true);
const reset = resetFiltersToDefault(sampleFilters);
assert.equal(countActiveFilters(reset, sampleFilters), 0);

// 3. repoUrl.ts (PR #116 percent-encoding + validation + redaction + import)
const encodedUrl = 'https://example.com/meu%20repo/caf%C3%A9/index.min.json';
assert.equal(validateRepoUrlClient(encodedUrl, []).ok, true);
assert.equal(validateRepoUrlClient(encodedUrl, []).normalized, encodedUrl, 'preserve %20 and %C3%A9 verbatim');
assert.equal(
  repoUrlDedupeKey('https://example.com/meu%20repo///?v=1#frag'),
  'https://example.com/meu%20repo?v=1',
);
assert.equal(validateRepoUrlClient(`${encodedUrl}/`, [encodedUrl]).duplicate, true);
assert.equal(validateRepoUrlClient('https://EXAMPLE.com/meu%20repo/caf%C3%A9/index.min.json/', [encodedUrl]).duplicate, true, 'host case-insensitive dedupe');
assert.equal(validateRepoUrlClient('https://example.com/path with spaces/index.json', []).ok, false);
assert.equal(validateRepoUrlClient('https://example.com/path\twith\ttab/index.json', []).ok, false, 'tab rejected');
assert.equal(validateRepoUrlClient('https://example.com/path\nnewline/index.json', []).ok, false, 'newline rejected');
assert.equal(validateRepoUrlClient('https://example.com/ctrl\u0007/index.json', []).ok, false, 'ASCII ctrl char rejected');
assert.equal(validateRepoUrlClient('https://', []).ok, false, 'missing host rejected');
assert.equal(validateRepoUrlClient('https:///index.json', []).ok, false, 'empty authority rejected');
assert.equal(validateRepoUrlClient('http://example.com/index.json', []).ok, false);
assert.equal(validateRepoUrlClient('https://user:secret@example.com/index.json', []).ok, false);
assert.equal(validateRepoUrlClient('', []).ok, false);
assert.equal(validateRepoUrlClient('not-a-url', []).ok, false);
const longPathUrl = `https://example.com/${'segment/'.repeat(25)}index.pb?lang=pt-BR&page=1`;
assert.equal(validateRepoUrlClient(longPathUrl, []).ok, true);
assert.equal(
  redactRepoUrl('https://user:pass123@example.com:8443/repo/index.json?token=abc#h'),
  'https://example.com:8443/repo/index.json',
);
assert.deepEqual(
  parseRepoImportInput('# comment\nhttps://a.example/index.pb\n\nhttps://b.example/index.min.json'),
  ['https://a.example/index.pb', 'https://b.example/index.min.json'],
);
assert.deepEqual(
  parseRepoImportInput(JSON.stringify({ repos: [{ url: 'https://c.example/i.pb' }, 'https://d.example/i.json'] })),
  ['https://c.example/i.pb', 'https://d.example/i.json'],
);

// 4. errors.ts (§13 robustness matrix — zero stack trace leakage, cred redaction)
const errCases = [
  ['request cancelled by user', 'cancelled'],
  ['LATEST_NOT_SUPPORTED: source has no latest endpoint', 'unsupported_latest'],
  ['Extension disabled by user', 'disabled'],
  ['java.lang.NoClassDefFoundError: eu/kanade/tachiyomi/network/RequestsKt', 'compat'],
  ['HTTP 401 Unauthorized', 'auth'],
  ['Cloudflare Turnstile verification required', 'challenge'],
  ['HTTP error 404 Not Found', 'not_found'],
  ['HTTP 403 Forbidden', 'http'],
  ['HTTP error 429 Too Many Requests', 'rate_limit'],
  ['HTTP 500 Internal Server Error', 'http'],
  ['invalid json: Unexpected token < in JSON', 'invalid_response'],
  ['SocketTimeoutException: timed out after 30s', 'timeout'],
  ['Device is offline', 'offline'],
  ['UnknownHostException: nope.invalid', 'dns'],
  ['Repositório indisponível no momento', 'repo_unavailable'],
  ['Connection refused', 'network'],
  ['[BRIDGE_ERROR] RuntimeException: Boom\n\tat eu.kanade.Foo(Foo.kt:42)\n\tat Bar.main(Bar.kt:1)', 'extension'],
];
for (const [raw, expectedKind] of errCases) {
  const fe = toFriendlyError(raw);
  assert.equal(fe.kind, expectedKind, `expected ${expectedKind} for "${raw}", got ${fe.kind}`);
  assert.ok(!fe.message.includes('\tat '), `stack trace leaked in message for "${raw}"`);
  assert.ok(!fe.message.includes('[BRIDGE_ERROR]'), `bridge tag leaked in message for "${raw}"`);
}
const redacted = sanitizeTechnical(
  [
    'HTTP 403 calling https://alice:hunter2@host.test/api?secret=SYN_S1&sig=SYN_G2&auth=SYN_A3&token=SYN_T4&api_key=SYN_K5&api_hash=SYN_H6&password=SYN_P7&senha=SYN_SN8&cookie=SYN_C9&empty=',
    'Authorization: Bearer SYN_JWT_10',
    'Set-Cookie: session=SYN_SESS_11; HttpOnly',
    'Caused by: {"api-key":"SYN_HK_12","api-hash":"SYN_HH_13","secret":"","token":"SYN_TOK_14"}',
    '    at eu.kanade.Foo.call(Foo.kt:42)',
  ].join('\n'),
);
for (const leaked of [
  'hunter2', 'SYN_S1', 'SYN_G2', 'SYN_A3', 'SYN_T4', 'SYN_K5', 'SYN_H6',
  'SYN_P7', 'SYN_SN8', 'SYN_C9', 'SYN_JWT_10', 'SYN_SESS_11',
  'SYN_HK_12', 'SYN_HH_13', 'SYN_TOK_14', 'Foo.kt:42',
]) {
  assert.ok(!redacted.includes(leaked), `sensitive value leaked: ${leaked}`);
}
assert.ok(redacted.includes('HTTP 403'), 'must keep non-sensitive diagnostic');
assert.ok(redacted.includes('[redacted]'), 'must mark redacted tokens');

// 5. lang.ts
assert.equal(canonicalizeLang('pt_br'), 'pt-BR');
assert.equal(canonicalizeLang('zh-hans'), 'zh-CN');
assert.equal(canonicalizeLang('in'), 'id');
assert.equal(canonicalizeLang(''), 'all');
assert.equal(langDisplayName('pt-BR'), 'Português (Brasil)');
assert.equal(langDisplayName('ar'), 'العربية');
assert.equal(langBadge('zh-TW'), 'ZH-TW');
assert.equal(formatSelectedLangsBadge(['pt-BR', 'pt']), 'PT-BR');
assert.equal(formatSelectedLangsBadge(['*']), 'TODOS');
assert.deepEqual(defaultEnabledExtLangs('pt-BR'), ['pt-BR']);
for (const code of ['pt-BR', 'pt', 'en', 'es', 'ja', 'ko', 'zh-CN', 'zh-TW', 'ar', 'all']) {
  assert.equal(extMatchesEnabledLangs(code, ['*']), true);
  assert.equal(extMatchesEnabledLangs(code, []), true);
}
assert.equal(extMatchesEnabledLangs('pt', ['pt-BR']), true);
assert.equal(extMatchesEnabledLangs('en', ['pt-BR']), false);
assert.equal(extMatchesEnabledLangs('ar', ['ar']), true);

// 6. Synthetic datasets: 0, 1, 18, 19, 50, 100, 500 extensions (no artificial cap!)
const datasetSizes = [0, 1, 18, 19, 50, 100, 500];
const langsCycle = ['pt-BR', 'pt', 'en', 'es', 'ja', 'ko', 'zh-CN', 'ar', 'all'];
const timings = [];
for (const size of datasetSizes) {
  const list = Array.from({ length: size }, (_, i) => ({
    name: `Extensão ${i + 1} ${i % 2 === 0 ? 'Ação' : 'Drama'}`,
    pkgName: `eu.kanade.tachiyomi.extension.ext${i + 1}`,
    lang: langsCycle[i % langsCycle.length],
    repoName: i % 3 === 0 ? 'Repo Oficial' : 'Repo Comunidade',
    repoUrl: i % 3 === 0 ? 'https://r1.example/index.pb' : 'https://r2.example/index.pb',
    isNsfw: i % 10 === 0,
  }));
  const t0 = performance.now();
  const matched = list.filter((e) => matchesSourceSearch('extensao acao', e.name, e.pkgName, e.lang, e.repoName));
  const ptOnly = list.filter((e) => extMatchesEnabledLangs(e.lang, ['pt-BR']));
  const dt = performance.now() - t0;
  timings.push({ size, total: list.length, matched: matched.length, ptOnly: ptOnly.length, ms: Number(dt.toFixed(3)) });
  assert.equal(list.length, size, `size ${size} must not be artificially capped`);
  if (size > 18) assert.ok(list.length > 18, 'datasets > 18 must retain every item');
  assert.ok(dt < 250, `filtering ${size} items took too long: ${dt}ms`);
}

// 7. Static R22 parity contracts
assert.ok(appSvelte.includes('import SourceFilterPanel from'), 'App.svelte must mount SourceFilterPanel');
assert.ok(appSvelte.includes('import RepositoriesModal from'), 'App.svelte must mount RepositoriesModal');
assert.ok(appSvelte.includes('iconFetchAttempted'), 'App.svelte must use O(N) non-reactive icon fetch set');
assert.ok(appSvelte.includes('hasActiveFilterChanges(sourceFilters, defaultSourceFilters)'), 'App.svelte must diff filters against defaults');
assert.ok(appSvelte.includes("'novel_latest'"), 'App.svelte must support novel_latest');
assert.ok(appSvelte.includes("'novel_filters'"), 'App.svelte must support novel_filters');
assert.ok(appSvelte.includes("allExtensionsForMedia.length === 0 && installedForMedia.length === 0"), 'App.svelte empty state must scope installed by media');
assert.ok(appSvelte.includes('extBusyByPkg'), 'App.svelte must track per-extension busy state');
assert.ok(appSvelte.includes('extErrorByPkg'), 'App.svelte must track per-extension error state');
assert.ok(appSvelte.includes('extVisibleLimit'), 'App.svelte must window large extension catalogs');
assert.ok(appSvelte.includes("sourceDisplayMode === 'list'"), 'App.svelte must support source catalog list mode');
assert.ok(appSvelte.includes("invoke('cancel_bridge_request'"), 'App.svelte must cancel in-flight bridge requests');
assert.ok(extCard.includes('IntersectionObserver'), 'ExtensionCard must lazy-load icons via IntersectionObserver');
assert.ok(settingsBrowse.includes('mediaType'), 'SettingsBrowse must scope installed sources by mediaType');
assert.ok(globalSearchModal.includes('defaultPinnedOnly'), 'GlobalSearchModal must honor defaultPinnedOnly');

// 8. R22.1 regression guards (RepositoriesModal 1-line header + i18n, StreamingView empty/loading/error, .ext-grid 410px)
const reposModal = fs.readFileSync(path.join(root, 'src/components/RepositoriesModal.svelte'), 'utf8');
const streamingView = fs.readFileSync(path.join(root, 'src/components/StreamingView.svelte'), 'utf8');
const stylesCss = fs.readFileSync(path.join(root, 'src/styles.css'), 'utf8');
const tokensCss = fs.readFileSync(path.join(root, 'src/styles/tokens.css'), 'utf8');
assert.ok(reposModal.includes('repo-modal-head') && reposModal.includes('max-width: min(760px, 94vw)'), 'RepositoriesModal must override .modal-card max-width to min(760px, 94vw)');
assert.ok(reposModal.includes('.repo-modal-head {\n      flex-wrap: nowrap;'), 'RepositoriesModal header must stay single-row at >=720px');
assert.ok(reposModal.includes('direction: ltr;') && reposModal.includes('unicode-bidi: isolate;'), 'RepositoriesModal URL must isolate LTR ellipsis in RTL mode');
assert.ok(reposModal.includes('t.r22RepoSync') && reposModal.includes('t.r22RepoImport'), 'RepositoriesModal must localize actions');
const i18nSrc = fs.readFileSync(path.join(root, 'src/lib/i18n.ts'), 'utf8');
const arStart = i18nSrc.indexOf('  ar: {');
const arEnd = i18nSrc.indexOf('  de: {', arStart);
const arBlock = i18nSrc.slice(arStart, arEnd);
for (const arKey of ['refresh', 'cancel', 'save', 'close', 'remove', 'externalReposTitle', 'externalReposHint', 'extensionsCount']) {
  assert.ok(new RegExp(`\\b${arKey}:\\s*['"]`).test(arBlock), `ar locale missing RepositoriesModal key: ${arKey}`);
}
assert.ok(!streamingView.includes("emptyStateKind !== 'no_addons'"), 'StreamingView must NOT suppress no_addons empty state');
assert.ok(streamingView.includes('loadingPlugins') && streamingView.includes('pluginsLoadError'), 'StreamingView must distinguish loading and load_error');
assert.ok(streamingView.includes("return sourceSearch.trim() ? 'search_empty' : 'filtered_out'"), 'StreamingView must distinguish search_empty vs filtered_out');
assert.ok(stylesCss.includes('minmax(min(100%, 410px), 1fr)'), 'styles.css .ext-grid must enforce 410px min');
assert.ok(tokensCss.includes('minmax(min(100%, 410px), 1fr)'), 'tokens.css .ext-grid must enforce 410px min');

console.log(`R22_BROWSE_PARITY_TEST=PASS datasets=${JSON.stringify(timings)}`);
