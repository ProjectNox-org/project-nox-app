import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(import.meta.dirname, '..', '..', '..', '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

test('R24 WorkDetail keeps all 4 mandatory buttons visible in Animes order incl. disabled WebView & N/A interval', () => {
  const wd = read('desktop/src/components/WorkDetail.svelte');
  const idxLib = wd.indexOf('wd-library-btn');
  const idxInt = wd.indexOf('wd-interval-btn');
  const idxTrk = wd.indexOf('wd-tracker-btn');
  const idxWeb = wd.indexOf('wd-webview-btn');
  assert.ok(idxLib > 0 && idxInt > 0 && idxTrk > 0 && idxWeb > 0, 'all 4 mandatory buttons must exist');
  assert.ok(idxLib < idxInt && idxInt < idxTrk && idxTrk < idxWeb, 'buttons must stay in exact Animes order');
  assert.ok(wd.includes('webViewDisabledReason'), 'WorkDetail must accept contextual webViewDisabledReason');
  assert.ok(wd.includes('intervalDisabledReason'), 'WorkDetail must accept contextual intervalDisabledReason');
  assert.ok(wd.includes('is-unavailable'), 'disabled WebView button must stay visually present with unavailable state');
  assert.ok(wd.includes('wd-stream-options-panel'), 'WorkDetail must show stream options panel for movies/episodes');
  assert.ok(!wd.includes('javascript:'), 'must never synthesize javascript: URLs');
});

test('R24 TrackerModal includes Trakt and Simkl for streaming with proper labels', () => {
  const tm = read('desktop/src/components/TrackerModal.svelte');
  assert.ok(tm.includes("'trakt'") || tm.includes('trakt'), 'TrackerModal must include Trakt');
  assert.ok(tm.includes("'simkl'") || tm.includes('simkl'), 'TrackerModal must include Simkl');
  assert.ok(tm.includes("'streaming'"), 'TrackerModal must support streaming mediaType');
  assert.ok(tm.includes('Streaming'), 'TrackerModal must render Streaming label');
  assert.ok(tm.includes('totalUnits'), 'TrackerModal should display filme/ep. count badge when available');
});

test('R24 StreamingView preserves Season 0 and null, Escape handler, generation guard, and R26.1 Outras parity', () => {
  const sv = read('desktop/src/components/StreamingView.svelte');
  const sfv = read('desktop/src/components/StreamingFeedView.svelte');
  assert.ok(sv.includes('handleEscape'), 'StreamingView must export handleEscape');
  assert.ok(sv.includes('reqGen'), 'StreamingView must guard async requests with generation counter');
  assert.ok(sv.includes('onInitialAddonConsumed'), 'StreamingView must consume initialAddon to prevent Back loop');
  assert.ok(sv.includes('builtinStreamingSection'), 'StreamingView must keep R26.1 builtinStreamingSection under Outras');
  assert.ok(!sv.includes('streaming-permanent-sources'), 'must NOT restore top shortcut cards removed by R26.1');
  assert.ok(!/season\s*\|\|\s*1/.test(sv), 'StreamingView must NOT coerce season 0 to 1');
  assert.ok(sfv.includes('feedGen'), 'StreamingFeedView must guard async feed loads with generation counter');
  assert.ok(sfv.includes('onOpenWork'), 'StreamingFeedView must delegate card clicks to unified detail view');
});

test('R24 App.svelte wires Streaming detail, 4 buttons, canonical schemes, Escape, and migrate fixes', () => {
  const app = read('desktop/src/App.svelte');
  assert.ok(app.includes('streamingViewRef'), 'App.svelte must bind streamingViewRef for Escape dismissal');
  assert.ok(app.includes('canonicalStreamingUrl'), 'App.svelte must preserve canonical stremio://, cs3://, nuvio:// URLs');
  assert.ok(app.includes('webViewDisabledReason='), 'App.svelte must pass webViewDisabledReason to WorkDetail');
  assert.ok(app.includes('intervalDisabledReason='), 'App.svelte must pass intervalDisabledReason to WorkDetail');
  assert.ok(app.includes('streamOptions='), 'App.svelte must pass aggregated streamOptions to WorkDetail');
  assert.ok(!app.includes('nuvio_run_plugin'), 'App.svelte must NOT call nonexistent nuvio_run_plugin');
  assert.ok(app.includes('nuvio_search'), 'App.svelte migrate must call nuvio_search');
  assert.ok(app.includes('cs3://') && app.includes('nuvio://'), 'openLibraryWork must recognize cs3:// and nuvio://');
  assert.ok(app.includes('streamingStreamsGen'), 'stream aggregation must guard against stale responses');
  assert.ok(app.includes('streaming::canonical::'), 'App.svelte must match canonical streaming URLs across numeric MD5 round-trip');
  const db = read('desktop/src-tauri/src/db.rs');
  assert.ok(db.includes('strip_prefix("stremio:")') && db.includes('strip_prefix("cs3:")') && db.includes('strip_prefix("nuvio:")'), 'db.rs must convert streaming string sourceIds to deterministic MD5 i64');
});

test('R24 Android reuses Animes components, routes streaming schemes to StreamingDetailScreen, and hoists BackHandler', () => {
  const sd = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/StreamingDetailScreen.kt');
  const mih = read('app/src/main/java/eu/kanade/presentation/manga/components/MangaInfoHeader.kt');
  const ms = read('app/src/main/java/eu/kanade/tachiyomi/ui/manga/MangaScreen.kt');
  const ti = read('app/src/main/java/eu/kanade/tachiyomi/ui/manga/track/TrackInfoDialog.kt');
  const gs = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/GlobalStreamingSearchScreen.kt');
  const ast = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/AddonsStoreTab.kt');

  for (const comp of [
    'MangaInfoBox(',
    'MangaActionRow(',
    'ExpandableMangaDescription(',
    'ChapterHeader(',
    'MangaCoverDialog(',
    'SetIntervalDialog(',
    'ChangeCategoryDialog(',
    'TrackInfoDialogHomeScreen(',
    'ContentType.STREAMING',
    'showDisabledWebView =',
    'intervalLabelOverride =',
    'updateManga.await(',
    'tachiyomi.domain.manga.repository.EntryMediaTypeRepository',
  ]) {
    assert.ok(sd.includes(comp), `StreamingDetailScreen.kt missing ${comp}`);
  }
  assert.ok(sd.includes('hasCustomCover()'), 'StreamingDetailScreen must preserve custom cover state');
  assert.ok(!sd.includes('updateManga.awaitUpdate('), 'StreamingDetailScreen must use UpdateManga.await');
  assert.ok(mih.includes('showDisabledWebView: Boolean = false'), 'MangaActionRow must support disabled 4th WebView button');
  assert.ok(mih.includes('disabledReason: String? = null'), 'MangaActionButton must expose disabledReason semantics');
  assert.ok(ms.includes('StreamingDetailScreen('), 'MangaScreen must route streaming URLs to StreamingDetailScreen');
  assert.ok(ti.includes('mediaType == ContentType.ANIME || mediaType == ContentType.STREAMING'), 'TrackInfoDialog must treat STREAMING as audiovisual');
  assert.ok(gs.includes('detailGen') && gs.includes('StreamingDetailScreen('), 'GlobalStreamingSearchScreen must have detailGen guard and open StreamingDetailScreen');
  const backIdx = ast.indexOf('BackHandler(enabled = selectedManifest != null || selectedPlugin != null)');
  const lazyIdx = ast.indexOf('LazyColumn(', Math.max(0, backIdx - 200));
  assert.ok(backIdx > 0 && backIdx < lazyIdx, 'AddonsStoreTab BackHandler must be hoisted outside LazyColumn');
  assert.ok(ast.includes('streamingLoadGen'), 'AddonsStoreTab must guard streaming async loads with generation counter');
  assert.ok(!ast.includes('streaming-details-native-back') || !ast.slice(ast.indexOf('streaming-details-native-back'), ast.indexOf('streaming-details-native-back') + 300).includes('BackHandler('), 'no duplicate BackHandler inside LazyColumn item');
});

test('R24.1 season collapse, explicit null preservation, Android multi-select/progress/menu, and Nuvio repo-scoped filenames', () => {
  const wd = read('desktop/src/components/WorkDetail.svelte');
  const wdc = read('desktop/src/lib/workDetailChapters.ts');
  const sd = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/StreamingDetailScreen.kt');
  const ep = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/ExternalStreamPlayerActivity.kt');
  const ast = read('app/src/main/java/eu/kanade/tachiyomi/ui/browse/external/AddonsStoreTab.kt');

  assert.ok(wdc.includes("hasOwnProperty.call(raw, 'season') && raw.season === null"), 'extractSeasonNumber must preserve explicit null');
  assert.ok(wd.includes('wd-season-group-toggle') && wd.includes('collapsedSeasons'), 'Desktop WorkDetail must provide collapsible season headers');
  assert.ok(wd.includes('`Especial ${ch.episode}`'), 'Desktop WorkDetail must format Season 0 as Especial N');
  assert.ok(sd.includes('collapsedSeasons') && sd.includes('Text("Todos")') && sd.includes('Text("Inverter")') && sd.includes('Text("Anteriores")'), 'Android StreamingDetailScreen must provide season collapse + full multi-select');
  assert.ok(sd.includes('LinearProgressIndicator') && sd.includes('DropdownMenu(') && sd.includes('combinedClickable('), 'Android StreamingDetailScreen must render episode progress bar and contextual menu');
  assert.ok(ep.includes('loadSavedProgress(') && ep.includes('DUR_SUFFIX'), 'ExternalStreamPlayerActivity must persist duration alongside resume position');
  assert.ok(ast.includes('nuvioScriptFileName(') && ast.includes('next.none { it.localPath == path }'), 'Android Nuvio install/uninstall must prevent filename collisions for repeated IDs');
});
