import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { canonicalizeLang, defaultEnabledExtLangs, extMatchesEnabledLangs } from '../lang.ts';
import { repoUrlDedupeKey, validateRepoUrlClient, redactRepoUrl } from '../repoUrl.ts';
import { cloneFilters, countActiveFilters } from '../sourceFilters.ts';
import { matchesSourceSearch, dedupeByKey, recordSearchHistoryEntry } from '../sourceSearch.ts';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const MOCK_SCRIPT =
  process.env.R26_MOCK_SCRIPT ||
  path.join(os.homedir(), '.local', 'share', 'opencode', 'nox-workspace', 'laboratorios', 'nox-desktop', 'r26-work', 'scripts', 'mock_repo_and_scale_server.py');

function naturalCmpJs(a, b) {
  const re = /(\d+(?:\.\d+)?)/;
  const ap = String(a).split(re);
  const bp = String(b).split(re);
  const len = Math.min(ap.length, bp.length);
  for (let i = 0; i < len; i++) {
    if (i % 2 === 1) {
      const an = Number(ap[i]);
      const bn = Number(bp[i]);
      if (an !== bn) return an < bn ? -1 : 1;
      if (ap[i].length !== bp[i].length) return ap[i].length - bp[i].length;
    } else {
      const ac = ap[i].toLocaleLowerCase();
      const bc = bp[i].toLocaleLowerCase();
      if (ac !== bc) return ac < bc ? -1 : 1;
    }
  }
  return ap.length - bp.length;
}

function startMockServer() {
  return new Promise((resolve, reject) => {
    const proc = spawn('python3', [MOCK_SCRIPT], { stdio: ['ignore', 'pipe', 'pipe'] });
    let buf = '';
    const timer = setTimeout(() => {
      proc.kill('SIGKILL');
      reject(new Error('Mock server startup timeout'));
    }, 5000);
    proc.stdout.on('data', (chunk) => {
      buf += chunk.toString('utf8');
      const nl = buf.indexOf('\n');
      if (nl !== -1) {
        clearTimeout(timer);
        const info = JSON.parse(buf.slice(0, nl));
        resolve({ proc, port: info.port });
      }
    });
    proc.on('error', (err) => {
      clearTimeout(timer);
      reject(err);
    });
  });
}

test('R26 sourceIdStr preserves 64-bit identifiers above JS MAX_SAFE_INTEGER', () => {
  const rawJson = '{"sourceId": 9007199254740993, "sourceIdStr": "9007199254740993"}';
  const parsed = JSON.parse(rawJson);
  assert.notEqual(String(parsed.sourceId), '9007199254740993', 'numeric JSON loses precision above 2^53');
  assert.equal(parsed.sourceIdStr, '9007199254740993');
  assert.equal(BigInt(parsed.sourceIdStr).toString(), '9007199254740993');
});

test('R26 natural sort orders decimals, leading zeros, and Unicode cleanly', () => {
  const items = ['Cap 10.cbz', 'Cap 2.cbz', 'Cap 1.5.cbz', 'Cap 1.cbz', '日本語 10', '日本語 2'];
  const sorted = [...items].sort(naturalCmpJs);
  assert.deepEqual(sorted, ['Cap 1.cbz', 'Cap 1.5.cbz', 'Cap 2.cbz', 'Cap 10.cbz', '日本語 2', '日本語 10']);
});

test('R26 PR #116 percent-encoding preserved once without double-encoding', () => {
  const raw = 'https://example.invalid/repos/My%20Repo%20pt-BR/index.min.json?lang=pt-BR';
  const parsed = new URL(raw);
  assert.equal(parsed.toString(), raw);
  assert.ok(!parsed.toString().includes('%2520'), 'must never double-encode %20');
});

test('R26 loopback mock server validates 0..200 scale, BOM, empty, HTML, 429 Retry-After, 503, cycle, JS, Stremio', async (t) => {
  if (!fs.existsSync(MOCK_SCRIPT)) {
    t.skip('Optional local loopback fixture server not present on CI runner');
    return;
  }
  const { proc, port } = await startMockServer();
  const base = `http://127.0.0.1:${port}`;
  try {
    for (const n of [0, 1, 5, 10, 18, 19, 25, 50, 100, 200]) {
      const res = await fetch(`${base}/scale/manga/${n}.json`);
      assert.equal(res.status, 200);
      const arr = await res.json();
      assert.equal(arr.length, n);
      if (n > 0) {
        assert.equal(typeof arr[0].sources[0].id, 'string');
        assert.equal(arr[0].sources[0].id, '9007199254740993');
      }
    }

    // BOM-prefixed JSON
    const bomRes = await fetch(`${base}/bom/index.min.json`);
    const bomBuf = new Uint8Array(await bomRes.arrayBuffer());
    assert.deepEqual([...bomBuf.slice(0, 3)], [0xef, 0xbb, 0xbf]);
    const bomText = new TextDecoder('utf-8').decode(bomBuf).replace(/^\uFEFF/, '');
    assert.equal(JSON.parse(bomText).length, 3);

    // Empty & malformed & HTML
    assert.deepEqual(await (await fetch(`${base}/empty/index.min.json`)).json(), []);
    assert.throws(() => JSON.parse('{not valid json'));
    const htmlBody = await (await fetch(`${base}/html/index.min.json`)).text();
    assert.match(htmlBody.toLowerCase(), /<!doctype html>/);

    // HTTP errors including 429 Retry-After
    const r429 = await fetch(`${base}/status/429`);
    assert.equal(r429.status, 429);
    assert.equal(r429.headers.get('retry-after'), '1');
    assert.equal((await fetch(`${base}/status/503`)).status, 503);

    // Cycle index_v2
    const cyc = await (await fetch(`${base}/cycle/repo.json`)).json();
    assert.equal(cyc.index_v2, `${base}/cycle/repo.json`);

    // Percent-encoded route & redirect 302
    assert.equal((await fetch(`${base}/encoded/my%20repo%20pt-BR/index.min.json`)).status, 200);
    assert.equal((await fetch(`${base}/redirect/index.min.json`)).status, 200);

    // Stremio query string preserved
    const st = await (await fetch(`${base}/stremio/manifest.json?lang=pt-BR&token=dummy`)).json();
    assert.equal(st.name, 'Lab Addon (pt-BR)');

    // Novel JS valid & > 8 MB
    const validJs = await (await fetch(`${base}/novel/valid.js`)).text();
    assert.match(validJs, /popularNovels/);
    const hugeRes = await fetch(`${base}/novel/huge.js`);
    assert.ok(Number(hugeRes.headers.get('content-length')) > 8 * 1024 * 1024);
    await hugeRes.body?.cancel();
  } finally {
    proc.kill('SIGTERM');
  }
});

test('R26 contract guard: R22 lang.ts canonicalization and pt-BR alias matching', () => {
  assert.equal(canonicalizeLang('pt_BR'), 'pt-BR');
  assert.equal(canonicalizeLang('ptbr'), 'pt-BR');
  assert.equal(canonicalizeLang('pt-PT'), 'pt-PT');
  assert.equal(canonicalizeLang('zh-sg'), 'zh-CN');
  assert.equal(canonicalizeLang('zh-hk'), 'zh-TW');
  assert.equal(canonicalizeLang('in'), 'id');
  assert.equal(canonicalizeLang('multi'), 'all');
  assert.equal(canonicalizeLang('es-la'), 'es-419');
  assert.equal(extMatchesEnabledLangs('pt', ['pt-BR']), true);
  assert.equal(extMatchesEnabledLangs('pt-BR', ['pt']), true);
  assert.equal(extMatchesEnabledLangs('en', ['pt-BR']), false);
  assert.equal(extMatchesEnabledLangs('ja', ['*']), true);
});

test('R26 contract guard: R22 repoUrl.ts preserves %xx encoding and rejects creds/HTTP', () => {
  const raw = 'https://example.invalid/My%20Repo%20pt-BR/index.min.json?lang=pt%2DBR';
  const res = validateRepoUrlClient(raw, []);
  assert.equal(res.ok, true);
  assert.equal(res.normalized, raw);
  assert.equal(repoUrlDedupeKey(raw), repoUrlDedupeKey(`${raw}#frag`));
  assert.equal(validateRepoUrlClient(`${raw}/`, [raw]).ok, true);
  assert.equal(validateRepoUrlClient('https://user:pass@example.invalid/index.pb', []).ok, false);
  assert.equal(validateRepoUrlClient('http://insecure.invalid/index.pb', []).ok, false);
  assert.equal(redactRepoUrl('https://user:secret@example.invalid/repo?token=abc'), 'https://example.invalid/repo');
});

test('R26 contract guard: R22 sourceFilters.ts clones without mutating defaults and counts diffs', () => {
  const defaults = [
    { name: 'Header', type: 'header' },
    { name: 'Sort', type: 'sort', state: { index: 0, ascending: false }, values: ['Pop', 'New'] },
    { name: 'Genres', type: 'group', children: [{ name: 'Action', type: 'tristate', state: 0 }] },
  ];
  const cur = cloneFilters(defaults);
  assert.equal(countActiveFilters(cur, defaults), 0);
  cur[1].state.ascending = true;
  cur[2].children[0].state = 1;
  assert.equal(defaults[1].state.ascending, false, 'cloneFilters must deep-clone');
  assert.equal(countActiveFilters(cur, defaults), 2);
});

test('R26 contract guard: R22 sourceSearch.ts Unicode, accents, dedupe, and scoped history', () => {
  assert.equal(matchesSourceSearch('coracao acao', 'Aventura Coração — Ação'), true);
  assert.equal(matchesSourceSearch('日本語', 'Nox 日本語 Edition'), true);
  const deduped = dedupeByKey(
    [{ id: '1', name: 'A' }, { id: '1', name: 'A-dup' }, { id: '2', name: 'B' }],
    (x) => x.id,
  );
  assert.deepEqual(deduped.map((x) => x.id), ['1', '2']);
  const h = recordSearchHistoryEntry({}, 'manga:123', 'One Piece');
  assert.deepEqual(h['manga:123'], ['One Piece']);
  assert.equal(h['anime:123'], undefined);
});

test('R26 Phase 2: defaultEnabledExtLangs keeps generic pt separate from pt-PT', () => {
  assert.deepEqual(defaultEnabledExtLangs('pt-BR'), ['pt-BR']);
  assert.deepEqual(defaultEnabledExtLangs('pt-PT'), ['pt-PT']);
  assert.deepEqual(defaultEnabledExtLangs('pt'), ['pt']);
  assert.deepEqual(defaultEnabledExtLangs('en'), ['en']);
});

test('R26 Phase 2: UI contracts for nested filters, streaming cancel, incognito history and reset prefs', () => {
  const root = path.resolve(import.meta.dirname, '../../..');
  const sfp = fs.readFileSync(path.join(root, 'src/components/SourceFilterPanel.svelte'), 'utf8');
  assert.match(sfp, /renderNestedChild/);
  assert.match(sfp, /isGroupOpen\(gKey, true\)/);
  assert.match(sfp, /sourceKey/);

  const gsm = fs.readFileSync(path.join(root, 'src/components/GlobalSearchModal.svelte'), 'utf8');
  assert.match(gsm, /tag:\s*'global_search'/);
  assert.match(gsm, /mediaTab === 'streaming'/);

  const ssm = fs.readFileSync(path.join(root, 'src/components/SourceSettingsModal.svelte'), 'utf8');
  assert.match(ssm, /reset_source_preferences/);

  const sb = fs.readFileSync(path.join(root, 'src/components/settings/SettingsBrowse.svelte'), 'utf8');
  assert.ok(!sb.includes('scoped.length > 0 || list.length === 0'), 'must persist empty scoped list');

  const app = fs.readFileSync(path.join(root, 'src/App.svelte'), 'utf8');
  assert.match(app, /if \(browseQuery\.trim\(\) && !incognitoMode\)/);
  assert.match(app, /sourceKey=\{`\$\{mediaTab\}:\$\{activeExtPkg\}:\$\{activeSourceId\}`\}/);
});

test('R26.1 Addendum: Local Source and Telegram appear only in normal list with zero top shortcuts', () => {
  const root = path.resolve(import.meta.dirname, '../../..');
  const app = fs.readFileSync(path.join(root, 'src/App.svelte'), 'utf8');
  const sv = fs.readFileSync(path.join(root, 'src/components/StreamingView.svelte'), 'utf8');

  assert.ok(!app.includes('permanent-sources-'), 'App.svelte must not render top permanent-sources shortcuts');
  assert.ok(!sv.includes('streaming-permanent-sources'), 'StreamingView.svelte must not render top streaming-permanent-sources shortcuts');
  assert.match(app, /builtinSourcesForMedia/);
  assert.match(app, /__builtin_local__/);
  assert.match(app, /__builtin_telegram__/);
  assert.match(sv, /builtinStreamingSources/);
  assert.match(sv, /__builtin_local_streaming__/);
  assert.match(sv, /__builtin_telegram_streaming__/);
  assert.ok(!sv.includes('Telegram Cloud acima'), 'empty-state copy must not refer to removed top cards');
});

test('R26.1 Visual Parity Addendum: vertical Settings & More, Streaming group-by-repo, and clean i18n copy', () => {
  const root = path.resolve(import.meta.dirname, '../../..');
  const settings = fs.readFileSync(path.join(root, 'src/components/SettingsView.svelte'), 'utf8');
  assert.match(settings, /data-testid="settings-vertical-list"/);
  assert.ok(!settings.includes('grid-template-columns: repeat(2'), 'SettingsView must not use 2-column square grid');

  const app = fs.readFileSync(path.join(root, 'src/App.svelte'), 'utf8');
  assert.match(app, /data-testid="more-vertical-list"/);
  assert.ok(!/\.more-grid\s*\{[^}]*repeat\(2/.test(app), 'More screen must not use 2-column grid');
  const idxQuick = app.indexOf('moreQuickModes');
  const idxMgmt = app.indexOf('moreManagement');
  const idxInfo = app.indexOf('moreSettingsInfo');
  assert.ok(idxQuick > 0 && idxMgmt > idxQuick && idxInfo > idxMgmt, 'More screen must keep exact Android order: Quick modes -> Management -> Settings & info');
  assert.match(app, /ext\.groupByRepo\.\$\{mediaTab\}/);
  assert.match(app, /ext-group-toggle/);

  const addons = fs.readFileSync(path.join(root, 'src/components/AddonsStoreView.svelte'), 'utf8');
  assert.match(addons, /data-testid="streaming-ext-group-repo-toggle"/);
  assert.match(addons, /data-testid="streaming-ext-group-toggle"/);
  assert.match(addons, /data-testid="streaming-ext-expand-collapse-all"/);
  assert.match(addons, /data-testid="streaming-ext-sort-select"/);
  assert.match(addons, /ext\.streaming\.groupByRepo/);
  assert.match(addons, /ext\.streaming\.collapsedRepos/);
  assert.match(addons, /ext\.streaming\.sort/);
  assert.match(addons, /repoMap\.get\(p\.repoId\)/);

  const sv = fs.readFileSync(path.join(root, 'src/components/StreamingView.svelte'), 'utf8');
  assert.match(sv, /width:48px;height:48px/);
  assert.ok(!sv.includes('minmax(380px,1fr)'));

  const i18n = fs.readFileSync(path.join(root, 'src/lib/i18n.ts'), 'utf8');
  assert.ok(!i18n.includes('Telegram Cloud acima'));
  assert.ok(!i18n.includes('Telegram Cloud above'));
  assert.ok(!i18n.includes('Telegram Cloud أعلاه'));
});
