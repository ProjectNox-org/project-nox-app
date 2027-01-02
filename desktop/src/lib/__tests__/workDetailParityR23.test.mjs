import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(import.meta.dirname, '..', '..', '..', '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

test('WorkDetail.svelte has no undefined mediaType bug, no raw @html, and keeps required testids', () => {
  const src = read('desktop/src/components/WorkDetail.svelte');
  assert.ok(!/\{#if\s+mediaType\b/.test(src), 'WorkDetail.svelte must use mediaTab, not undefined mediaType');
  assert.ok(!/\{@html\b/.test(src), 'WorkDetail.svelte must never render unsanitized HTML via {@html}');
  assert.ok(!/background-image:\s*var\(--glass-sheen/.test(src), 'Do not override wd-hero ambient gradient with --glass-sheen');
  for (const id of [
    'wd-hero',
    'wd-library-btn',
    'wd-interval-btn',
    'wd-tracker-btn',
    'wd-webview-btn',
    'wd-edit-meta-btn',
    'wd-primary-start-btn',
    'wd-chapter-filter-btn',
    'wd-chapter-filter-modal',
    'wd-toggle-dup-chapters',
    'wd-chapter-search',
    'wd-movie-no-episodes',
    'wd-selection-bar',
  ]) {
    assert.ok(src.includes(id), `Missing data-testid="${id}" in WorkDetail.svelte`);
  }
  assert.ok(src.includes('VirtualChapterList'), 'WorkDetail must use VirtualChapterList');
  assert.ok(src.includes('WorkDetailCoverModal'), 'WorkDetail must use WorkDetailCoverModal');
  assert.ok(src.includes('WorkDetailNotesModal'), 'WorkDetail must use WorkDetailNotesModal');
  assert.ok(src.includes('export function dismissOverlay'), 'WorkDetail must export dismissOverlay for Escape handling');
});

test('App.svelte integrates WorkDetail overlay dismissal, streaming isolation, and Ctrl+F chapter search', () => {
  const app = read('desktop/src/App.svelte');
  assert.ok(app.includes('workDetailRef?.dismissOverlay?.()'), 'dismissTopOverlay must check WorkDetail overlays');
  assert.ok(app.includes('[data-testid="wd-chapter-search"]'), 'Ctrl+F must prioritize WorkDetail chapter search');
  assert.ok(app.includes('openStreamingLibraryWork'), 'App.svelte must route streaming items to streaming details');
  assert.ok(app.includes('openStreamingChapter'), 'App.svelte must launch streaming episodes cleanly');
  assert.ok(app.includes('favoriteBusy'), 'toggleFavorite must guard against double clicks');
});

test('Rust backend preserves ChapterProgressDto compatibility, explicit unread, and Stremio Option<i32> season/episode', () => {
  const db = read('desktop/src-tauri/src/db.rs');
  const lib = read('desktop/src-tauri/src/lib.rs');
  const ext = read('desktop/crates/core-external/src/lib.rs');

  assert.ok(!db.includes('pub force_completed: bool'), 'ChapterProgressDto must stay backwards compatible without force_completed');
  assert.ok(db.includes('pub fn set_chapter_progress_explicit('), 'db.rs must define set_chapter_progress_explicit');
  assert.ok(db.includes('pub fn batch_set_chapters_read('), 'db.rs must define batch_set_chapters_read');
  assert.ok(lib.includes('set_chapter_read_state,'), 'lib.rs must register set_chapter_read_state');
  assert.ok(lib.includes('batch_set_chapters_read,'), 'lib.rs must register batch_set_chapters_read');
  assert.ok(lib.includes('get_work_detail_state_bundle,'), 'lib.rs must register get_work_detail_state_bundle');
  assert.ok(ext.includes('pub season: Option<i32>'), 'StremioVideoEpisode.season must be Option<i32>');
  assert.ok(ext.includes('pub episode: Option<i32>'), 'StremioVideoEpisode.episode must be Option<i32>');
});

test('R23.1 cover quality contracts: no transform scale lightbox, dock-aware left pane, has_custom_cover, thumbs_v3, ICC passthrough', () => {
  const cache = read('desktop/src-tauri/src/cache.rs');
  const db = read('desktop/src-tauri/src/db.rs');
  const lib = read('desktop/src-tauri/src/lib.rs');
  const modal = read('desktop/src/components/WorkDetailCoverModal.svelte');
  const wd = read('desktop/src/components/WorkDetail.svelte');

  assert.ok(cache.includes('THUMBS_DIR_NAME: &str = "thumbs_v3"'), 'cache.rs must bump thumbnail dir to thumbs_v3');
  assert.ok(cache.includes('b"cICP"'), 'cache.rs must detect PNG cICP/cHRM color chunks');
  assert.ok(!cache.includes('bytes.len() <= 2_500_000'), 'cache.rs must not drop ICC profiles above 2.5 MB');
  assert.ok(db.includes('has_custom_cover INTEGER NOT NULL DEFAULT 0'), 'db.rs must migrate has_custom_cover');
  assert.ok(db.includes('pub fn upgrade_library_item_source_cover('), 'db.rs must expose upgrade_library_item_source_cover');
  assert.ok(lib.includes('upgrade_work_cover_if_better,'), 'lib.rs must register upgrade_work_cover_if_better');
  assert.ok(lib.includes('get_cover_info,'), 'lib.rs must register get_cover_info');
  assert.ok(lib.includes('validate_cover_bytes(&bytes)'), 'lib.rs must validate bridge cover bytes too');
  assert.ok(modal.includes('data-testid="wd-cover-modal"'), 'WorkDetailCoverModal must expose wd-cover-modal testid');
  assert.ok(!modal.includes('transform: scale(${zoom})'), 'WorkDetailCoverModal must scale layout dims, not blurry transform');
  assert.ok(wd.includes('scroll-padding-bottom: var(--nox-nav-clearance'), 'WorkDetail must set dock-aware scroll-padding-bottom');
});

test('R23.1 WorkDetail overlays portal to .app to escape .content-scroll contain:layout style above NavigationBar', () => {
  const files = [
    'desktop/src/components/WorkDetailCoverModal.svelte',
    'desktop/src/components/WorkDetailNotesModal.svelte',
    'desktop/src/components/TrackerModal.svelte',
    'desktop/src/components/WorkDetail.svelte',
  ];
  for (const rel of files) {
    const src = read(rel);
    assert.ok(src.includes('function portalToApp(node: HTMLElement)'), `${rel} must define portalToApp`);
    assert.ok(src.includes("document.querySelector('.app') || document.body"), `${rel} must portal to .app to preserve theme/zoom tokens`);
  }
  const cover = read('desktop/src/components/WorkDetailCoverModal.svelte');
  const notes = read('desktop/src/components/WorkDetailNotesModal.svelte');
  const tracker = read('desktop/src/components/TrackerModal.svelte');
  const wd = read('desktop/src/components/WorkDetail.svelte');
  assert.ok(/class="wd-cover-lightbox"\s+use:portalToApp/.test(cover), 'WorkDetailCoverModal lightbox must use:portalToApp');
  assert.ok(/class="modal-backdrop"\s+use:portalToApp/.test(notes), 'WorkDetailNotesModal must use:portalToApp');
  assert.ok(/class="modal-backdrop"\s+use:portalToApp/.test(tracker), 'TrackerModal must use:portalToApp');
  assert.ok(/class="wd-ctx-backdrop"\s+use:portalToApp/.test(wd), 'WorkDetail row context backdrop must use:portalToApp');
  const backdrops = wd.match(/class="modal-backdrop"/g) || [];
  const portaledBackdrops = wd.match(/class="modal-backdrop"[\s\S]{0,40}use:portalToApp/g) || [];
  assert.ok(backdrops.length >= 7, `Expected >=7 modal-backdrops in WorkDetail.svelte, found ${backdrops.length}`);
  assert.equal(portaledBackdrops.length, backdrops.length, 'Every WorkDetail .modal-backdrop must apply use:portalToApp');
});
