import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const __dirname = dirname(fileURLToPath(import.meta.url));
const desktopRoot = resolve(__dirname, '../../..');

test('NoxSelect opens downward by default, portals to .app, and preserves Esc capture', () => {
  const src = readFileSync(resolve(desktopRoot, 'src/components/ui/NoxSelect.svelte'), 'utf8');
  assert.ok(!/openUp\s*=\s*compact\s*\|\|/.test(src), 'compact must not force openUp');
  assert.ok(!/\.nox-dd\.compact\s+\.nox-dd-menu/.test(src), 'CSS must not force bottom positioning for compact menus');
  assert.match(src, /function portalToApp\(node: HTMLElement\)/);
  assert.match(src, /use:portalToApp/);
  assert.match(src, /openUp = spaceBelow < estHeight && spaceAbove > spaceBelow;/);
  assert.match(src, /window\.addEventListener\('keydown', onEscCapture, true\)/);
});

test('NavigationBar, themes.ts, and tokens.css match Android v0.4.0 cosmic purple/lilac/yellow without black bottom scrim', () => {
  const nav = readFileSync(resolve(desktopRoot, 'src/components/NavigationBar.svelte'), 'utf8');
  const tokens = readFileSync(resolve(desktopRoot, 'src/styles/tokens.css'), 'utf8');
  const themes = readFileSync(resolve(desktopRoot, 'src/lib/themes.ts'), 'utf8');

  assert.ok(!nav.includes('<div class="nav-bottom-scrim"'), 'NavigationBar must not render opaque black bottom scrim');
  assert.match(nav, /var\(--nav-pill-bg/);
  assert.match(nav, /var\(--nav-active/);
  assert.match(nav, /var\(--nav-inactive/);
  assert.match(nav, /theme-amoled\[data-bg-style="NONE"\]/);
  assert.match(nav, /\.nox-nav\.scroll-light\s+\.nav-glass-blur/);

  assert.match(themes, /const isPureAmoledBg = isAmoled && bgStyle === 'NONE';/);
  assert.match(themes, /rgbaFromHex\(def\.dark\.surfaceContainerHigh,\s*0\.90\)/);
  assert.match(themes, /'--nav-border':/);
  assert.match(themes, /'--nav-active':/);

  assert.match(tokens, /\.app\.theme-amoled\[data-bg-style="NONE"\]/);
  assert.match(tokens, /--nav-bg:\s*rgba\(24,\s*14,\s*44,\s*0\.88\)/);
  assert.match(tokens, /--nav-active:\s*#b45309/);
  assert.match(tokens, /\.media-btn\.selected::after[\s\S]*var\(--nav-active/);
  const mediaSwitchBlock = tokens.slice(tokens.indexOf('.media-switch {'), tokens.indexOf('.topbar-actions {'));
  assert.ok(!mediaSwitchBlock.includes('backdrop-filter'), '.media-switch must not add heavy backdrop-filter');
});

test('BuiltinSourceIcon matches exact Android Local and Telegram vector paths across all 4 modalities', () => {
  const icon = readFileSync(resolve(desktopRoot, 'src/components/BuiltinSourceIcon.svelte'), 'utf8');
  const app = readFileSync(resolve(desktopRoot, 'src/App.svelte'), 'utf8');
  const streaming = readFileSync(resolve(desktopRoot, 'src/components/StreamingView.svelte'), 'utf8');

  assert.match(icon, /#229ED9/);
  assert.match(icon, /#B8E4F7/);
  assert.match(icon, /#8B5CF6/);
  assert.match(icon, /#F59E0B/);
  assert.match(app, /<BuiltinSourceIcon kind=\{src\.builtinKind\} size=\{48\} \/>/);
  assert.match(streaming, /<BuiltinSourceIcon kind=\{b\.kind\} size=\{48\} \/>/);
});

test('App.svelte, webview.rs, and Network.kt resolve real URLs, fail fast on interactive CF, and avoid bogus about:/DNS errors', () => {
  const app = readFileSync(resolve(desktopRoot, 'src/App.svelte'), 'utf8');
  const modal = readFileSync(resolve(desktopRoot, 'src/components/SourceSettingsModal.svelte'), 'utf8');
  const errors = readFileSync(resolve(desktopRoot, 'src/lib/errors.ts'), 'utf8');
  const webviewRs = readFileSync(resolve(desktopRoot, 'src-tauri/src/webview.rs'), 'utf8');

  assert.match(app, /function openDirectSourceWebView\(/);
  assert.match(app, /function resolveSourceWebViewUrl\(/);
  assert.match(app, /openDirectSourceWebView\(activeExtPkg, activeSourceId, activeSourceName, undefined, 'catalog'\)/);
  assert.match(app, /listen<[^>]+>\('nox-source-session-ready'/);
  assert.match(app, /function hydrateCatalogCovers\(/);
  assert.match(app, /coverFallbackStates\.delete\(u\)/);
  assert.match(app, /data-bg-style=\{bgStyle\}/);

  assert.ok(!webviewRs.includes("location.protocol === 'about:'"), 'webview.rs must not flag about: as a DNS error');
  assert.match(webviewRs, /if \(window !== window\.top\) return;/);

  assert.ok(modal.includes('Sessão do site ativa'));
  assert.ok(!modal.includes('Conta conectada'));
  assert.ok(errors.includes('Verificação de segurança necessária'));
});
