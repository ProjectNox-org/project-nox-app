import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DESKTOP_SRC = path.resolve(__dirname, '../..');
const APP_SVELTE = path.join(DESKTOP_SRC, 'App.svelte');
const NOVEL_READER = path.join(DESKTOP_SRC, 'components', 'NovelReader.svelte');

const MASK_63 = 0x7fffffffffffffffn;

function matchesSourceIdForMedia(a, b, contentType = 'manga') {
  const sa = String(a ?? '').trim();
  const sb = String(b ?? '').trim();
  if (!sa || !sb) return false;
  if (sa === sb) return true;
  if (contentType === 'anime' || contentType === 'novel') {
    try {
      return (BigInt(sa) & MASK_63) === (BigInt(sb) & MASK_63);
    } catch {
      return false;
    }
  }
  return false;
}

function classifyImageToken(raw) {
  const m = String(raw || '').trim().match(/^\[\[IMG:(.+)\]\]$/);
  if (!m) return { kind: 'text', value: null };
  const value = m[1].trim();
  if (/^https?:\/\//i.test(value)) {
    return { kind: 'remote', value, safeDirectFallback: /^https:\/\//i.test(value) };
  }
  return { kind: 'local', value, safeDirectFallback: false };
}

const SAFE_NOVEL_TAGS = new Set([
  'b', 'i', 'em', 'strong', 'u', 's', 'br', 'span', 'small', 'sup', 'sub', 'blockquote',
  'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'a',
]);

function hasInlineNovelHtml(raw) {
  return /<\/?(p|b|i|em|strong|u|s|br|span|small|sup|sub|blockquote|h[1-6]|a)\b/i.test(raw);
}

function isSafeTag(tag) {
  return SAFE_NOVEL_TAGS.has(String(tag || '').toLowerCase());
}

test('R28 63-bit MD5 novel source ID precision matches BigInt and exposes IEEE-754 rounding', () => {
  const exact63 = '9223372036854775805';
  const neighbor63 = '9223372036854775804';
  const rounded = JSON.parse(`{"sourceId": ${exact63}, "sourceIdStr": "${exact63}"}`);

  assert.notEqual(String(rounded.sourceId), exact63, 'IEEE-754 Number rounds 63-bit IDs above 2^53 - 1');
  assert.equal(rounded.sourceIdStr, exact63);
  assert.equal(BigInt(exact63) & MASK_63, BigInt(exact63));
  assert.notEqual(BigInt(exact63) & MASK_63, BigInt(neighbor63) & MASK_63);
  assert.equal(matchesSourceIdForMedia(exact63, String(rounded.sourceId), 'novel'), false);
});

test('R28 matchesSourceIdForMedia handles novel, anime, and manga rules', () => {
  const pos = '1234567890123456789';
  const withSignBit = (BigInt(pos) | (1n << 63n)).toString();

  assert.equal(matchesSourceIdForMedia(pos, withSignBit, 'novel'), true);
  assert.equal(matchesSourceIdForMedia(pos, withSignBit, 'anime'), true);
  assert.equal(matchesSourceIdForMedia(pos, withSignBit, 'manga'), false);
  assert.equal(matchesSourceIdForMedia('novel:42', 'novel:42', 'novel'), true);
  assert.equal(matchesSourceIdForMedia('novel:42', pos, 'novel'), false);
  assert.equal(matchesSourceIdForMedia('', pos, 'novel'), false);
});

test('R28 novel_source ID format contract accepts legacy novel:<id> and numeric 63-bit MD5 strings', () => {
  const isValidNovelSourceId = (id) => /^novel:\S+$/.test(id) || /^\d{1,19}$/.test(id);

  assert.equal(isValidNovelSourceId('novel:royalroad'), true);
  assert.equal(isValidNovelSourceId('novel:12345'), true);
  assert.equal(isValidNovelSourceId('9007199254740993'), true);
  assert.equal(isValidNovelSourceId('9223372036854775807'), true);
  assert.equal(isValidNovelSourceId(''), false);
  assert.equal(isValidNovelSourceId('novel:'), false);
});

test('R28 image token classification distinguishes remote https/http from local file paths', () => {
  assert.deepEqual(
    classifyImageToken('[[IMG:https://cdn.example.invalid/ch1/page.webp]]'),
    { kind: 'remote', value: 'https://cdn.example.invalid/ch1/page.webp', safeDirectFallback: true },
  );
  assert.deepEqual(
    classifyImageToken('[[IMG:http://cdn.example.invalid/ch1/page.jpg]]'),
    { kind: 'remote', value: 'http://cdn.example.invalid/ch1/page.jpg', safeDirectFallback: false },
  );
  assert.deepEqual(
    classifyImageToken('[[IMG:file:///ebook/images/plate01.png]]'),
    { kind: 'local', value: 'file:///ebook/images/plate01.png', safeDirectFallback: false },
  );
  assert.deepEqual(classifyImageToken('Plain paragraph text'), { kind: 'text', value: null });
});

test('R28 safe tag allowlist and inline HTML detector cover sup/sub footnotes and block unsafe tags', () => {
  assert.equal(isSafeTag('sup'), true);
  assert.equal(isSafeTag('sub'), true);
  assert.equal(isSafeTag('small'), true);
  assert.equal(isSafeTag('script'), false);
  assert.equal(isSafeTag('iframe'), false);
  assert.equal(isSafeTag('object'), false);
  assert.equal(hasInlineNovelHtml('See note<sup>1</sup> and H<sub>2</sub>O'), true);
  assert.equal(hasInlineNovelHtml('Plain text without markup'), false);
});

test('R28 App.svelte and NovelReader.svelte preserve structural R28 fixes', () => {
  const appSrc = fs.readFileSync(APP_SVELTE, 'utf8');
  const readerSrc = fs.readFileSync(NOVEL_READER, 'utf8');

  assert.match(appSrc, /contentType === 'anime' \|\| contentType === 'novel'/);
  assert.match(appSrc, /matchesSourceIdForMedia\(it\.sourceIdStr \|\| String\(it\.sourceId\), sid, ct\)/);
  assert.match(readerSrc, /\.replace\(\/"\/g,\s*'&quot;'\)/);
  assert.match(readerSrc, /\.replace\(\/'\/g,\s*'&#39;'\)/);
  assert.match(readerSrc, /SAFE_ANCHOR_HREF_RE\s*=\s*\/\^#\[A-Za-z0-9_\.:-\]\+\$\//);
  assert.match(readerSrc, /SAFE_ANCHOR_HREF_RE\.test\(href\)/);
  assert.match(readerSrc, /if \(\/\^https\?:\\\/\\\/\/i\.test\(imgPath\)\)/);
  assert.match(readerSrc, /invoke<string>\('resolve_cover_url'/);
  assert.match(readerSrc, /resolve_local_image_http/);
  assert.match(readerSrc, /'sup',\s*'sub'/);
  assert.match(readerSrc, /small\|sup\|sub\|blockquote/);
  assert.match(readerSrc, /tag === 'script' \|\| tag === 'style' \|\| tag === 'iframe' \|\| tag === 'object'/);
});

test('R28-17 escapeHtmlText and anchor href regex block attribute breakout XSS', () => {
  const escapeHtmlText = (str) =>
    str
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  const SAFE_ANCHOR_HREF_RE = /^#[A-Za-z0-9_.:-]+$/;

  assert.equal(escapeHtmlText(`a"b'c<d>e&f`), 'a&quot;b&#39;c&lt;d&gt;e&amp;f');
  assert.equal(SAFE_ANCHOR_HREF_RE.test('#nota-1.2:a_b'), true);
  assert.equal(SAFE_ANCHOR_HREF_RE.test('#x" autofocus onfocus="alert(1)'), false);
  assert.equal(SAFE_ANCHOR_HREF_RE.test('javascript:alert(1)'), false);
  assert.equal(SAFE_ANCHOR_HREF_RE.test('#'), false);
});
