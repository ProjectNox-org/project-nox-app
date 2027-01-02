import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';

const root = path.resolve(import.meta.dirname, '..', '..', '..', '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

test('R29 Nuvio language array handling exists identically in Rust and Android', () => {
  const rust = read('desktop/crates/core-external/src/lib.rs');
  const kt = read('app/src/main/java/eu/kanade/tachiyomi/extension/external/NuvioJsPluginEngine.kt');
  for (const key of ['contentLanguage', 'language', 'lang', 'languages']) {
    assert.ok(rust.includes(`"${key}"`), `Rust resolve_nuvio_language missing ${key}`);
    assert.ok(kt.includes(`"${key}"`), `Android resolveNuvioLanguage missing ${key}`);
  }
  assert.ok(kt.includes('JsonArray'), 'Android NuvioJsPluginEngine must parse array language fields safely');
  assert.ok(rust.includes('val.as_array()'), 'Rust resolve_nuvio_language must parse array language fields safely');
});

test('R29 nuvio_polyfill.js provides TextEncoder, TextDecoder, Buffer, and crypto-js shims on Desktop & Android without fs/net/child_process', () => {
  const desktopPoly = read('desktop/crates/core-external/src/nuvio_polyfill.js');
  const androidPoly = read('app/src/main/assets/nuvio_polyfill.js');

  for (const [label, src] of [['desktop', desktopPoly], ['android', androidPoly]]) {
    assert.ok(src.includes('TextEncoder'), `${label} polyfill missing TextEncoder`);
    assert.ok(src.includes('TextDecoder'), `${label} polyfill missing TextDecoder`);
    assert.ok(src.includes('Buffer'), `${label} polyfill missing Buffer`);
    assert.ok(src.includes('crypto-js/sha256') || src.includes('sha256'), `${label} polyfill missing crypto-js sha256 shim`);
    assert.ok(src.includes('crypto-js/md5') || src.includes('md5'), `${label} polyfill missing crypto-js md5 shim`);

    // Execute clean-room polyfill inside isolated vm context
    const ctx = vm.createContext({
      console,
      __noxHostFetch: () => JSON.stringify({ status: 200, ok: true, body: '{}', headers: {} }),
      __noxHostSleepMs: () => {},
    });
    vm.runInContext(src, ctx, { timeout: 1000 });
    const out = vm.runInContext(`
      (function () {
        var enc = new TextEncoder().encode('Olá 🌍');
        var dec = new TextDecoder('utf-8').decode(enc);
        var b = Buffer.from(enc);
        var b2 = Buffer.from('Nox', 'utf8').toString('base64');
        var a = Buffer.alloc(4);
        var cjs = require('crypto-js/enc-utf8');
        var sha = require('crypto-js/sha256')('abc').toString();
        return {
          dec: dec,
          isBuf: Buffer.isBuffer(b),
          b2: b2,
          allocLen: a.length,
          hasCjs: Boolean(cjs),
          sha: sha,
          hasFs: (function(){ try { require('fs'); return true; } catch (e) { return false; } })(),
          hasCp: (function(){ try { require('child_process'); return true; } catch (e) { return false; } })(),
          hasNet: (function(){ try { require('net'); return true; } catch (e) { return false; } })(),
        };
      })();
    `, ctx, { timeout: 1000 });

    assert.equal(out.dec, 'Olá 🌍', `${label} UTF-8 round-trip failed`);
    assert.equal(out.isBuf, true, `${label} Buffer.isBuffer failed`);
    assert.equal(out.b2, Buffer.from('Nox', 'utf8').toString('base64'), `${label} base64 failed`);
    assert.equal(out.allocLen, 4, `${label} Buffer.alloc failed`);
    assert.equal(out.hasCjs, true, `${label} crypto-js shim missing`);
    assert.equal(out.sha, 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad', `${label} pure-JS SHA-256 mismatch`);
    assert.equal(out.hasFs, false, `${label} must NOT expose fs`);
    assert.equal(out.hasCp, false, `${label} must NOT expose child_process`);
    assert.equal(out.hasNet, false, `${label} must NOT expose net`);
  }
});

test('R29 Stremio & CloudStream contracts: shared OkHttpClient, genre filtering, legitimate web URL, movie vs series separation', () => {
  const rustExt = read('desktop/crates/core-external/src/lib.rs');
  const tauriLib = read('desktop/src-tauri/src/lib.rs');
  const stremioKt = read('app/src/main/java/eu/kanade/tachiyomi/extension/external/StremioAddonProtocol.kt');
  const cs3Kt = read('app/src/main/java/eu/kanade/tachiyomi/extension/external/CloudStreamRuntimeShim.kt');
  const feedKt = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/StreamingFeedTab.kt');

  assert.ok(rustExt.includes('fetch_stremio_catalog_filtered'), 'Rust must expose genre-filtered catalog fetch');
  assert.ok(rustExt.includes('extract_legitimate_web_url'), 'Rust must validate legitimate HTTP(S) web URLs');
  assert.ok(rustExt.includes('execute_nuvio_catalog') && rustExt.includes('execute_nuvio_search') && rustExt.includes('execute_nuvio_meta'), 'Rust must expose Nuvio catalog/search/meta');
  assert.ok(tauriLib.includes('nuvio_catalog,') && tauriLib.includes('nuvio_search,') && tauriLib.includes('nuvio_meta,') && tauriLib.includes('nuvio_aggregate_streams,'), 'Tauri must register Nuvio commands');
  assert.ok(tauriLib.includes('JoinSet'), 'stremio/nuvio stream aggregation must run concurrently via JoinSet');
  assert.ok(stremioKt.includes('sharedHttpClient'), 'Android StremioAddonClient must reuse shared OkHttpClient (PC-R23-01)');
  assert.ok(stremioKt.includes('extractLegitimateWebUrl'), 'Android StremioAddonClient must validate legitimate web URLs');
  assert.ok(cs3Kt.includes('isMovie') && cs3Kt.includes('movieDataUrl'), 'CloudStreamRuntimeShim must not coerce movies into fake episodes');
  assert.ok(feedKt.includes('repoId'), 'StreamingFeedTab must carry repoId instead of splitting sourceId by colon');
});
