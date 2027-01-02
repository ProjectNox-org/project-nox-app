import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const __dirname = dirname(fileURLToPath(import.meta.url));
const desktopRoot = resolve(__dirname, '../../..');

async function loadCoverPipeline() {
  const src = readFileSync(resolve(__dirname, '../coverPipeline.ts'), 'utf8');
  const transpiled = ts.transpileModule(src, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const dataUrl = `data:text/javascript;base64,${Buffer.from(transpiled).toString('base64')}`;
  return import(dataUrl);
}

function relLuminance(hex) {
  const clean = hex.replace('#', '');
  const rgb = [0, 2, 4].map((i) => {
    const v = parseInt(clean.slice(i, i + 2), 16) / 255;
    return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
}

function contrastRatio(hexA, hexB) {
  const la = relLuminance(hexA);
  const lb = relLuminance(hexB);
  const [hi, lo] = la > lb ? [la, lb] : [lb, la];
  return (hi + 0.05) / (lo + 0.05);
}

test('shouldUseFullResCover handles tall height threshold and resize hysteresis', async () => {
  const {
    FULL_RES_PIXEL_THRESHOLD,
    FULL_RES_HEIGHT_THRESHOLD,
    FULL_RES_HYSTERESIS_RATIO,
    shouldUseFullResCover,
    stripCoverQuery,
    selectWorkDetailCoverSource,
  } = await loadCoverPipeline();

  assert.ok(FULL_RES_HEIGHT_THRESHOLD >= 900);
  assert.ok(FULL_RES_HYSTERESIS_RATIO > 0.8 && FULL_RES_HYSTERESIS_RATIO < 1);
  // Wide card at 1x below width threshold (450) but tall poster height (1080 > 1020)
  assert.equal(shouldUseFullResCover(450, 1, 1, 1080, false), true);
  assert.equal(shouldUseFullResCover(450, 1, 1, 650, false), false);
  // Hysteresis prevents flicker just below threshold when already full-res
  const justBelowW = (FULL_RES_PIXEL_THRESHOLD * 0.95);
  assert.equal(shouldUseFullResCover(justBelowW, 1, 1, 0, false), false);
  assert.equal(shouldUseFullResCover(justBelowW, 1, 1, 0, true), true);

  assert.equal(stripCoverQuery('noxcover://localhost/abc?v=123#top'), 'noxcover://localhost/abc');
  assert.equal(
    selectWorkDetailCoverSource({ hasCustomCover: true, coverUrl: 'noxcover://custom', thumbnailUrl: 'https://x/hd.jpg' }),
    'noxcover://custom',
  );
  assert.equal(
    selectWorkDetailCoverSource({ hasCustomCover: false, originalCoverUrl: 'https://x/240.jpg', thumbnailUrl: 'https://x/1600.jpg' }),
    'https://x/1600.jpg',
  );
});

test('global scroll tokens and LibraryCard light offline badge meet WCAG AA', () => {
  const tokens = readFileSync(resolve(desktopRoot, 'src/styles/tokens.css'), 'utf8');
  assert.ok(!/\.app\.scrolling[^{]*backdrop-filter\s*:\s*none/i.test(tokens), 'must not tear down backdrop-filter on .app.scrolling');
  assert.match(tokens, /\.content-scroll\.reader-occluded/);

  const card = readFileSync(resolve(desktopRoot, 'src/components/LibraryCard.svelte'), 'utf8');
  const langBlock = card.match(/\.lib-badge-lang\s*\{[^}]*\}/s)?.[0] || '';
  assert.ok(langBlock.length > 0 && !langBlock.includes('backdrop-filter'), '.lib-badge-lang must not use per-card backdrop-filter');
  assert.match(card, /:global\(\.app\.theme-light\)\s+\.lib-badge-dl\s*\{[^}]*#a14a06/s);
  assert.ok(contrastRatio('#a14a06', '#ffffff') >= 4.5, 'light offline badge must satisfy WCAG AA >= 4.5:1');
});

test('MangaReader and NovelReader preserve R21.1 scroll invariants', () => {
  const manga = readFileSync(resolve(desktopRoot, 'src/components/MangaReader.svelte'), 'utf8');
  assert.ok(!/\bonwheel=\{onWheel\}/.test(manga), 'permanent template onwheel must be removed');
  assert.match(manga, /root\.addEventListener\('wheel',\s*onWheel,\s*\{\s*passive:\s*false\s*\}\)/, 'trackpad pinch-to-zoom requires direct passive:false wheel listener on reader root');
  assert.ok(!/onModDown/.test(manga), 'wheel listener must not be gated behind keydown (breaks trackpad pinch)');
  assert.match(manga, /if\s*\(!e\.ctrlKey\s*&&\s*!e\.metaKey\)\s*return;/, 'onWheel must fast-return when no zoom modifier is active');
  assert.ok(!/decodedUrls\.clear\(\)/.test(manga), 'must use bounded LRU decodedImages map instead of clearing all');
  assert.match(manga, /const decodedImages = new Map<string, HTMLImageElement>\(\)/);
  assert.match(manga, /flushTelemetry/);
  assert.match(manga, /overflow-anchor:\s*auto/);
  assert.ok(!/class="webtoon-stack"[^>]*activeFilter/.test(manga));

  const novel = readFileSync(resolve(desktopRoot, 'src/components/NovelReader.svelte'), 'utf8');
  assert.match(novel, /\.nr-chrome-top\s*\{[^}]*position:\s*absolute/s);
  assert.match(novel, /\.nr-foot\s*\{[^}]*position:\s*absolute/s);
  assert.match(novel, /transform:scaleX\(/);
  assert.match(novel, /content-visibility:\s*auto/);
  assert.match(novel, /sanitizedHtmlCache/);
  assert.match(novel, /resolve_local_image_http/);
  const chromeStart = novel.indexOf('<div class="nr-chrome-top">');
  const drawerIdx = novel.indexOf('<aside class="nr-drawer"');
  const selIdx = novel.indexOf('{#if selectedText}');
  const closeIdx = novel.indexOf('</div>\n\n  {#if tocOpen}');
  assert.ok(chromeStart >= 0 && closeIdx > chromeStart && drawerIdx > closeIdx && selIdx > closeIdx, '.nr-drawer and selectedText must sit outside .nr-chrome-top');
});

test('NavigationBar, AchievementUnlockBanner and VirtualGrid isolate scroll blur & reactivity', () => {
  const nav = readFileSync(resolve(desktopRoot, 'src/components/NavigationBar.svelte'), 'utf8');
  assert.match(nav, /nav-glass-blur/);
  assert.match(nav, /nox-scroll-active/);
  assert.match(nav, /\.nox-nav\.scroll-light\s+\.nav-glass-blur/);

  const ach = readFileSync(resolve(desktopRoot, 'src/components/AchievementUnlockBanner.svelte'), 'utf8');
  assert.match(ach, /nox-scroll-active/);
  assert.match(ach, /\.ach-banner-card\.scroll-light/);

  const vg = readFileSync(resolve(desktopRoot, 'src/components/VirtualGrid.svelte'), 'utf8');
  assert.match(vg, /let rawScrollTop = 0;/);
  assert.match(vg, /overscanRows = 2/);
  assert.ok(!/let scrollTop = \$state/.test(vg), 'VirtualGrid scrollTop must stay non-reactive');
});
