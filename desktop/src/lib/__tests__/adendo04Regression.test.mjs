import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(import.meta.dirname, '../../..');
const videoPlayer = fs.readFileSync(path.join(root, 'src/components/VideoPlayer.svelte'), 'utf8');
const settingsPlayer = fs.readFileSync(path.join(root, 'src/components/settings/SettingsPlayer.svelte'), 'utf8');
const iconsTs = fs.readFileSync(path.join(root, 'src/lib/icons.ts'), 'utf8');
const appSvelte = fs.readFileSync(path.join(root, 'src/App.svelte'), 'utf8');
const addonsStore = fs.readFileSync(path.join(root, 'src/components/AddonsStoreView.svelte'), 'utf8');
const streamingView = fs.readFileSync(path.join(root, 'src/components/StreamingView.svelte'), 'utf8');
const streamingFeed = fs.readFileSync(path.join(root, 'src/components/StreamingFeedView.svelte'), 'utf8');
const stylesCss = fs.readFileSync(path.join(root, 'src/styles.css'), 'utf8');

// AD04-01: Player controls centered (Alternative B default + Alternative A configurable)
assert.ok(iconsTs.includes('rewind10:'), 'rewind10 SVG icon must exist');
assert.ok(iconsTs.includes('forward10:'), 'forward10 SVG icon must exist');
assert.ok(videoPlayer.includes("'bottom_centered'"), 'bottom_centered default must exist');
assert.ok(videoPlayer.includes("'center_overlay'"), 'center_overlay configurable option must exist');
assert.ok(videoPlayer.includes('data-testid="player-bottom-centered-controls"'), 'bottom centered controls testid must exist');
assert.ok(videoPlayer.includes('data-testid="player-center-overlay-controls"'), 'center overlay controls testid must exist');
assert.ok(videoPlayer.includes('class="btn-play-hero"'), 'large hero play button must exist');
assert.ok(settingsPlayer.includes("'player.controlsLayout': 'bottom_centered'"), 'SettingsPlayer must default controlsLayout to bottom_centered');

// AD04-03: Unified continuous extensions list — NO Disponíveis/Instaladas/Atualizações buttons
assert.ok(!appSvelte.includes("onclick={() => (extSubTab = 'available')}"), 'App.svelte must not render Disponíveis tab button');
assert.ok(!appSvelte.includes("onclick={() => (extSubTab = 'installed')}"), 'App.svelte must not render Instaladas tab button');
assert.ok(!appSvelte.includes("onclick={() => (extSubTab = 'updates')}"), 'App.svelte must not render Atualizações tab button');
assert.ok(!addonsStore.includes("onclick={() => (storeTab = 'available')}"), 'AddonsStoreView must not render Disponíveis tab button');
assert.ok(!addonsStore.includes("storeTab === 'installed'"), 'AddonsStoreView must not switch on Instaladas tab');
assert.ok(!addonsStore.includes("storeTab === 'updates'"), 'AddonsStoreView must not switch on Atualizações tab');
assert.ok(appSvelte.includes('data-testid="ext-section-updates"'), 'App.svelte must have Updates section');
assert.ok(appSvelte.includes('data-testid="ext-section-installed"'), 'App.svelte must have Installed section');
assert.ok(appSvelte.includes('data-testid="ext-section-available"'), 'App.svelte must have Available section');
assert.ok(addonsStore.includes('data-testid="streaming-ext-section-updates"'), 'AddonsStoreView must have Updates section');
assert.ok(addonsStore.includes('data-testid="streaming-ext-section-installed"'), 'AddonsStoreView must have Installed section');
assert.ok(addonsStore.includes('data-testid="streaming-ext-section-available"'), 'AddonsStoreView must have Available section');

// AD04-02 & R16 §09: Streaming detail parity (nox default + cinematic/centered/compact) & search-only catalogs
assert.ok(streamingView.includes('style-nox'), 'StreamingView must support Nox Original layout');
assert.ok(streamingView.includes('style-cinematic'), 'StreamingView must support cinematic layout');
assert.ok(streamingView.includes('style-centered'), 'StreamingView must support centered layout');
assert.ok(streamingView.includes('style-compact'), 'StreamingView must support compact layout');
assert.ok(streamingView.includes('ui.workDetailStyle'), 'StreamingView must persist ui.workDetailStyle');
assert.ok(streamingView.includes('Nox Original'), 'StreamingView must label default layout as Nox Original');
assert.ok(streamingView.includes('extra_required'), 'StreamingView must handle Stremio search-only catalogs');
assert.ok(!addonsStore.includes('let storeTab'), 'AddonsStoreView must have zero dead storeTab state');

// AD04-04: Standardized search bar width & real Streaming Feed
assert.ok(stylesCss.includes('.nox-browse-search-box'), 'Shared .nox-browse-search-box style must exist');
assert.ok(appSvelte.includes('nox-browse-search-box'), 'App.svelte must use standardized search box');
assert.ok(addonsStore.includes('nox-browse-search-box'), 'AddonsStoreView must use standardized search box');
assert.ok(streamingView.includes('nox-browse-search-box'), 'StreamingView must use standardized search box');
assert.ok(streamingView.includes('sd-search-row'), 'StreamingView must use symmetric grid search row');
assert.ok(streamingView.includes('grid-template-columns: 1fr minmax(180px, 680px) 1fr'), 'StreamingView search row must keep search input centered');
assert.ok(streamingFeed.includes('data-testid="streaming-feed-panel"'), 'StreamingFeedView must render real catalog panel');
assert.ok(streamingFeed.includes('stremio_catalog'), 'StreamingFeedView must fetch real Stremio catalogs');

// R15 §16: Deduplicated movie title across StreamingView, VideoPlayer, and App.svelte
assert.ok(videoPlayer.includes('function formatMediaTitle('), 'VideoPlayer must define formatMediaTitle helper');
assert.ok(!videoPlayer.includes('episodeName ? `${title} — ${episodeName}` : title'), 'VideoPlayer must not concatenate title and episodeName blindly');
assert.ok(streamingView.includes('videoTitle.toLowerCase() !== metaName.toLowerCase()'), 'StreamingView must deduplicate movie title');
assert.ok(appSvelte.includes("playerEpisodeName = '';"), 'App.svelte onPlayStream must reset playerEpisodeName');

// R16 §08: Configurable Streaming cover titles reusing browse.sourceDisplayMode / SourcePreferences.sourceDisplayMode
assert.ok(videoPlayer.includes('grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr)'), 'Mode B controls must use 1fr auto 1fr grid');
assert.ok(videoPlayer.includes('function compactStreamLabel('), 'VideoPlayer must compact multi-line stream labels');
assert.ok(streamingView.includes("activeDisplayMode === 'compact_grid'"), 'StreamingView must default/render compact_grid overlay');
assert.ok(streamingView.includes("activeDisplayMode === 'comfortable_grid'"), 'StreamingView must render comfortable_grid title below cover');
assert.ok(streamingView.includes('sd-title-below'), 'StreamingView must define below-cover title style');
assert.ok(streamingView.includes("activeDisplayMode === 'list'"), 'StreamingView must render list mode');
assert.ok(streamingView.includes('browse.sourceDisplayMode'), 'StreamingView must persist browse.sourceDisplayMode');
const libraryCardSvelte = fs.readFileSync(path.join(root, 'src/components/LibraryCard.svelte'), 'utf8');
assert.ok(appSvelte.includes('cover-title-below') || libraryCardSvelte.includes('cover-title-below'), 'Library comfortable_grid must render title below cover');

// R15-CICLO-02/03 & R16 §08/§09 parity & visual polish
const androidAddonsStore = fs.readFileSync(path.join(root, '../app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/AddonsStoreTab.kt'), 'utf8');
const androidStreamPlayer = fs.readFileSync(path.join(root, '../app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/ExternalStreamPlayerActivity.kt'), 'utf8');
assert.ok(androidAddonsStore.includes('StreamingCatalogCard('), 'Android AddonsStoreTab must share StreamingCatalogCard across Stremio & CloudStream');
assert.ok(androidAddonsStore.includes('sourcePrefs.sourceDisplayMode'), 'Android AddonsStoreTab must observe SourcePreferences.sourceDisplayMode');
assert.ok(androidAddonsStore.includes('LibraryDisplayMode.ComfortableGrid'), 'Android AddonsStoreTab must support ComfortableGrid below-cover titles');
assert.ok(androidAddonsStore.includes('LibraryDisplayMode.CoverOnlyGrid'), 'Android AddonsStoreTab must support CoverOnlyGrid');
assert.ok(androidAddonsStore.includes('LibraryDisplayMode.List'), 'Android AddonsStoreTab must support List mode');
assert.ok(androidAddonsStore.includes('isNoxOriginal'), 'Android AddonsStoreTab must support Nox Original layout');
assert.ok(androidStreamPlayer.includes('contentColor = Color.White'), 'Android ExternalStreamPlayerActivity must give Trocar servidor high-contrast white text');
assert.ok(androidStreamPlayer.includes('withContext(Dispatchers.IO)'), 'Android ExternalStreamPlayerActivity must poll MPV properties off Dispatchers.Main');
assert.ok(androidStreamPlayer.includes('activeCloseLatch'), 'Android ExternalStreamPlayerActivity must serialize MPV teardown before reopen');
assert.ok(appSvelte.includes('&& !showShowcaseModal'), 'Desktop NavigationBar must hide while showcase modal is open');
assert.ok(appSvelte.includes('z-index:9999;background:rgba(4,2,10,0.88)'), 'Desktop showcase modal must sit above floating dock with opaque backdrop');
assert.ok(appSvelte.includes('background:var(--surface-container);border:1px solid var(--outline-variant)'), 'Desktop showcase modal card must use solid theme-aware surface');
assert.ok(appSvelte.includes('min-height:240px;margin-bottom:108px'), 'Desktop Browse empty-state must clear floating dock');

console.log('ADENDO04_DESKTOP_REGRESSION=PASS');
