import test from 'node:test';
import assert from 'node:assert/strict';
import { sanitizeTechnical, toFriendlyError } from '../errors.ts';
import { canonicalizeLang, extMatchesEnabledLangs, formatSelectedLangsBadge } from '../lang.ts';
import { dedupeByKey, matchesSourceSearch } from '../sourceSearch.ts';

test('R27 toFriendlyError classifies bridge errors without masking compat or challenge as network', () => {
  const cf = toFriendlyError('[SOURCE_CLOUDFLARE_INTERACTIVE] Verificação interativa solicitada pela fonte.');
  assert.equal(cf.kind, 'challenge');

  const verify = toFriendlyError('[SOURCE_INCOMPATIBLE_RUNTIME] java.lang.VerifyError: Bad <init> method call');
  assert.equal(verify.kind, 'compat');

  const missingNetClass = toFriendlyError('NoClassDefFoundError: eu/kanade/tachiyomi/network/RequestsKt');
  assert.equal(missingNetClass.kind, 'compat');

  const loginPt = toFriendlyError('[SOURCE_AUTH_REQUIRED] A Coruja exige login para abrir capítulos.');
  assert.equal(loginPt.kind, 'auth');

  const credsPt = toFriendlyError('[SOURCE_AUTH_REQUIRED] Configure e-mail e senha nas preferências da extensão');
  assert.equal(credsPt.kind, 'auth');

  const wvApi = toFriendlyError('[UNSUPPORTED_API] Unsupported desktop API: android.webkit.WebView');
  assert.equal(wvApi.kind, 'compat');

  const dns = toFriendlyError('[SOURCE_DNS_FAILED] UnknownHostException: www.mangalivre.net');
  assert.equal(dns.kind, 'dns');

  const timeout = toFriendlyError('[SOURCE_TIMEOUT] Tempo limite excedido ao acessar a fonte');
  assert.equal(timeout.kind, 'timeout');

  const http404 = toFriendlyError('[SOURCE_HTTP_4XX] HTTP 404: Not Found');
  assert.equal(http404.kind, 'not_found');

  const http429 = toFriendlyError('[SOURCE_HTTP_4XX] HTTP 429: Too Many Requests');
  assert.equal(http429.kind, 'rate_limit');

  const htmlJson = toFriendlyError('JsonDecodingException: Unexpected JSON token at offset 0 (html/xml)');
  assert.equal(htmlJson.kind, 'invalid_response');

  const latest = toFriendlyError('[LATEST_NOT_SUPPORTED] Fonte não suporta lista de recentes');
  assert.equal(latest.kind, 'unsupported_latest');
});

test('R27 sanitizeTechnical redacts cookies, tokens, passwords, and embedded credentials', () => {
  const dirty =
    'https://user:secretpass@example.invalid/api?token=abc123&api_key=xyz\nAuthorization: Bearer eyJ123.456\nSet-Cookie: cf_clearance=supersecret; Path=/\npassword="my-secret"';
  const clean = sanitizeTechnical(dirty);
  assert.ok(!clean.includes('secretpass'));
  assert.ok(!clean.includes('abc123'));
  assert.ok(!clean.includes('xyz'));
  assert.ok(!clean.includes('eyJ123.456'));
  assert.ok(!clean.includes('supersecret'));
  assert.ok(!clean.includes('my-secret'));
  assert.ok(clean.includes('[redacted]'));
});

test('R27 language matching handles pt-BR, pt_BR, pt, and avoids duplicate PT badge', () => {
  assert.equal(canonicalizeLang('pt_BR'), 'pt-BR');
  assert.equal(canonicalizeLang('pt-br'), 'pt-BR');
  assert.equal(canonicalizeLang('pt'), 'pt');
  assert.equal(extMatchesEnabledLangs('pt_BR', ['pt-BR']), true);
  assert.equal(extMatchesEnabledLangs('pt', ['pt-BR']), true);
  assert.equal(extMatchesEnabledLangs('pt-BR', ['pt']), true);
  assert.equal(extMatchesEnabledLangs('ja', ['pt-BR']), false);
  assert.equal(formatSelectedLangsBadge(['pt-BR', 'pt']), 'PT-BR');
});

test('R27 global search deduplicates per modality+sourceIdStr and preserves >18 distinct sources', () => {
  const mangaSources = Array.from({ length: 30 }, (_, i) => ({
    modality: 'manga',
    sourceIdStr: String(9007199254741000n + BigInt(i)),
    name: `Fonte PT ${i + 1}`,
  }));
  const animeSources = Array.from({ length: 25 }, (_, i) => ({
    modality: 'anime',
    sourceIdStr: String(9007199254741000n + BigInt(i)), // colliding numeric ID across modalities
    name: `Fonte PT ${i + 1}`,
  }));
  const combined = [...mangaSources, ...animeSources, mangaSources[0]];
  const deduped = dedupeByKey(combined, (x) => `${x.modality}:${x.sourceIdStr}`);
  assert.equal(deduped.length, 55, 'homonymous manga and anime sources must coexist without deduplicating across modalities');
  assert.equal(matchesSourceSearch('acao rapida', 'Ação Rápida Mangás'), true);
  assert.equal(matchesSourceSearch('inexistente', 'Ação Rápida Mangás'), false);
});
