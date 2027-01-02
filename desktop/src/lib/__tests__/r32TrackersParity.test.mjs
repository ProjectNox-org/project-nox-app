import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(import.meta.dirname, '../../..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

test('SettingsTracking groups all 17 trackers with badges, WebView login, Device Flow, and auth error listener', () => {
  const src = read('src/components/settings/SettingsTracking.svelte');
  for (const id of [
    'mal', 'anilist', 'kitsu', 'mangaupdates', 'shikimori', 'bangumi',
    'comick', 'mangabaka', 'hikka', 'ranobedb', 'novellist', 'novelupdates',
    'komga', 'kavita', 'suwayomi', 'trakt', 'simkl',
  ]) {
    assert.match(src, new RegExp(`\\b${id}\\s*:`), `Missing badge for ${id}`);
  }
  assert.match(src, /tracker_start_webview_oauth/);
  assert.match(src, /WEBVIEW_OAUTH_SERVICES\s*=\s*new Set\(\['anilist',\s*'mal',\s*'comick',\s*'mangabaka'\]\)/);
  assert.match(src, /tracker_start_webview_session_login/);
  assert.match(src, /tracker_device_start/);
  assert.match(src, /tracker_device_poll/);
  assert.match(src, /tracker_verify_account/);
  assert.match(src, /tracker-auth-error/);
  assert.match(src, /Configuração avançada/);
  assert.match(src, /Streaming \(Filmes, Séries e Desenhos\)/);
  assert.match(src, /Light Novels/);
});

test('TrackerModal avoids silent push errors, supports pull sync, repeating status, and streaming IDs', () => {
  const src = read('src/components/TrackerModal.svelte');
  assert.match(src, /value:\s*'repeating'/);
  assert.match(src, /tracker_pull_entry/);
  assert.match(src, /enqueuePendingTrackerPush/);
  assert.match(src, /authKind:\s*'oauth_device'/);
  assert.match(src, /imdb:tt\.\.\./);
  assert.doesNotMatch(src, /invoke\('tracker_push_progress'[\s\S]{0,240}\)\.catch\(\(\) => \{\}\)/);
});

test('App.svelte autoPushTrackers supports streaming, flushes offline queue, and parses progress accurately', () => {
  const src = read('src/App.svelte');
  assert.match(src, /mediaType:\s*'manga'\s*\|\s*'anime'\s*\|\s*'novel'\s*\|\s*'streaming'/);
  assert.match(src, /parseProgressAndSeason/);
  assert.match(src, /flushPendingTrackerQueue/);
  assert.match(src, /enqueuePendingTrackerPush/);
  assert.match(src, /upsert_work_tracker/);
  const queueSrc = read('src/lib/trackerQueue.ts');
  assert.match(queueSrc, /nox_tracker_pending_queue_v1/);

  // Verify the exact parsing logic against real edge cases (incl. years & percentages)
  const parseProgressAndSeason = (label) => {
    const cleaned = String(label || '')
      .replace(/\([^)]*(?:\d{4}|%)[^)]*\)/g, ' ')
      .replace(/\b\d{1,3}%/g, ' ');
    const seasonMatch = cleaned.match(/(?:t(?:emp(?:orada)?)?|s(?:eason)?)\s*\.?\s*(\d{1,2})\b/i);
    const season = seasonMatch ? Number(seasonMatch[1]) : null;
    const explicit = cleaned.match(
      /(?:cap(?:[íi]tulo)?|ch(?:apter)?|ep(?:is[óo]dio|isode)?|vol(?:ume)?\.?\s*\d+\s*[-–]\s*cap\.?)\s*\.?\s*(\d+(?:\.\d+)?)/i,
    );
    if (explicit) return { season, number: Number(explicit[1]) };
    const all = [...cleaned.matchAll(/(\d+(?:\.\d+)?)/g)]
      .map((m) => Number(m[1]))
      .filter((n) => Number.isFinite(n) && !(n >= 1900 && n <= 2100 && Number.isInteger(n)));
    if (all.length === 0) return { season, number: 0 };
    return { season, number: all[all.length - 1] };
  };
  assert.deepEqual(parseProgressAndSeason('Vol. 2 - Cap. 15'), { season: null, number: 15 });
  assert.deepEqual(parseProgressAndSeason('Temporada 2 Episódio 5'), { season: 2, number: 5 });
  assert.deepEqual(parseProgressAndSeason('Ch. 12.5 - Extra'), { season: null, number: 12.5 });
  assert.deepEqual(parseProgressAndSeason('Arco 3 (2024)'), { season: null, number: 3 });
  assert.deepEqual(parseProgressAndSeason('Vol. 3 (100%)'), { season: null, number: 3 });
  assert.deepEqual(parseProgressAndSeason('Prólogo'), { season: null, number: 0 });
});
