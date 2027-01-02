import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const tsPath = path.resolve('src/lib/achievementsI18n.ts');
const src = fs.readFileSync(tsPath, 'utf8');

const expectedLocales = [
  'pt-BR', 'en', 'pt', 'es', 'ar', 'fr', 'de', 'it', 'ja', 'ko',
  'zh-CN', 'zh-TW', 'ru', 'uk', 'pl', 'tr', 'id', 'vi',
];
const startMarker = 'const ACH_TEXTS: Record<string, Record<string, [string, string]>> = {';
const startIdx = src.indexOf(startMarker);
assert(startIdx >= 0, 'Missing ACH_TEXTS block');
const achBlock = src.slice(startIdx);
const blockLines = achBlock.split('\n');

const lineEn = blockLines.find((l) => l.startsWith('  "en": '));
assert(lineEn, 'Missing en line in ACH_TEXTS');
const parsedEn = JSON.parse(lineEn.slice('  "en": '.length).replace(/,\s*$/, ''));
const ids = Object.keys(parsedEn);
assert.equal(ids.length, 354, `Expected 354 achievements in en, got ${ids.length}`);

for (const lc of expectedLocales) {
  const line = blockLines.find((l) => l.startsWith(`  "${lc}": `));
  assert(line, `Missing locale line ${lc} in ACH_TEXTS`);
  const obj = JSON.parse(line.slice(`  "${lc}": `.length).replace(/,\s*$/, ''));
  assert.equal(Object.keys(obj).length, 354, `Locale ${lc} missing keys: ${Object.keys(obj).length}/354`);
  let sameDesc = 0;
  let sameTitle = 0;
  const badDescSamples = [];
  for (const id of ids) {
    assert(obj[id] && obj[id][0] && obj[id][1], `Empty title/desc for ${lc}/${id}`);
    if (lc !== 'en') {
      if (parsedEn[id][1].length > 6 && obj[id][1].trim() === parsedEn[id][1].trim()) {
        sameDesc++;
        if (badDescSamples.length < 3) badDescSamples.push(id);
      }
      if (parsedEn[id][0].length > 3 && obj[id][0].trim() === parsedEn[id][0].trim()) {
        sameTitle++;
      }
    }
  }
  if (lc !== 'en') {
    assert.equal(sameDesc, 0, `Locale ${lc} still has ${sameDesc} untranslated English descriptions (e.g. ${badDescSamples.join(', ')})`);
    assert(sameTitle <= 12, `Locale ${lc} has too many English-identical titles: ${sameTitle}`);
  }
}

// R20.5 guard: Appearance & Navigation section headers must be localized in all non-English locales.
const uiI18nSrc = fs.readFileSync(path.resolve('src/lib/i18n.ts'), 'utf8');
const requiredUiKeys = ['apColorCustomization', 'apPerfSection', 'apNavVisSection'];
for (const lc of ['ar', 'de', 'es', 'fr', 'id', 'it', 'ja', 'ko', 'pl', 'ru', 'tr', 'uk', 'vi', 'zh-CN', 'zh-TW']) {
  const m = lc === 'ar'
    ? uiI18nSrc.match(/ar:\s*\{([\s\S]*?)\n  \},/)
    : uiI18nSrc.match(new RegExp(`^\\s*'?${lc.replace('-', '\\-')}'?:\\s*\\{([^\\n]+)\\}`, 'm'));
  assert(m, `Missing locale block ${lc} in src/lib/i18n.ts`);
  for (const key of requiredUiKeys) {
    assert(new RegExp(`\\b${key}\\s*:`).test(m[1]), `Locale ${lc} missing ${key} in src/lib/i18n.ts`);
  }
}

// R20.5 §12 guard: SettingsAppearance nav/vis/display/detail keys in core locales + no hardcoded PT strings.
const r205NavKeys = [
  'apPerfTitle', 'apCoverDynamicColor', 'apLiquidGlass', 'apProfileEffects',
  'apNavPosition', 'apNavAutoHide', 'apHideMangas', 'apHideAnimes', 'apHideNovels', 'apHideStreaming',
  'apHideFeedTab', 'apShowSavedSearches', 'apFeedTimeout', 'apMoveHistoryToMore',
  'apDisplayProfile', 'apDateFormat', 'apTimeFormat', 'apRelativeTime',
  'apDetailStyle', 'apNoxAmbient', 'apBigPicture', 'apDefaultLibMedia', 'apDefaultBrowseMedia',
];
for (const lc of ['ar', 'de', 'es', 'ja', 'ko', 'zh-CN', 'zh-TW']) {
  const m = lc === 'ar'
    ? uiI18nSrc.match(/ar:\s*\{([\s\S]*?)\n  \},/)
    : uiI18nSrc.match(new RegExp(`^\\s*'?${lc.replace('-', '\\-')}'?:\\s*\\{([^\\n]+)\\}`, 'm'));
  assert(m, `Missing locale block ${lc} for R20.5 nav keys`);
  for (const key of r205NavKeys) {
    assert(new RegExp(`\\b${key}\\s*:`).test(m[1]), `Locale ${lc} missing ${key} in src/lib/i18n.ts`);
  }
}
const arBlock = uiI18nSrc.match(/ar:\s*\{([\s\S]*?)\n  \},/)[1];
assert(arBlock.includes('صفحة التفاصيل و Nox Ambient'), 'Arabic apDetailAndAmbient missing space after و');

// R25 + R25.1 guard: internal screen & stats unit label keys across ALL 18 locales
const r25StatsKeys = [
  'r25StatsRepoOne', 'r25StatsRepoMany', 'r25StatsTrackedOne', 'r25StatsTrackedMany',
  'r25StatsInProgressOne', 'r25StatsInProgressMany', 'r25StatsCompletedOne', 'r25StatsCompletedMany',
  'r25StatsDayOne', 'r25StatsDayMany', 'r25StatsSecPerPage',
];
const r25Keys = [
  'mainNav', 'moreQuickModes', 'moreManagement', 'moreSettingsInfo',
  'r25NewBadge', 'r25HistClearAll', 'r25MigDestSources', 'r25ProfReset', 'r25SupportLivePix',
  ...r25StatsKeys,
];
for (const lc of ['ar', 'de', 'es', 'fr', 'id', 'it', 'ja', 'ko', 'pl', 'ru', 'tr', 'uk', 'vi', 'zh-CN', 'zh-TW']) {
  const m = lc === 'ar'
    ? uiI18nSrc.match(/ar:\s*\{([\s\S]*?)\n  \},/)
    : uiI18nSrc.match(new RegExp(`^\\s*'?${lc.replace('-', '\\-')}'?:\\s*\\{([^\\n]+)\\}`, 'm'));
  assert(m, `Missing locale block ${lc} for R25 keys`);
  for (const key of r25Keys) {
    assert(new RegExp(`\\b${key}\\s*:`).test(m[1]), `Locale ${lc} missing ${key} in src/lib/i18n.ts`);
  }
}
const ptLine = uiI18nSrc.match(/^\s*pt:\s*\{([^\n]+)\}/m);
assert(ptLine && ptLine[1].includes('...ptBR'), 'Locale pt must inherit from ptBR');
for (const key of r25StatsKeys) {
  assert(new RegExp(`\\b${key}\\s*:`).test(ptLine[1]), `Locale pt missing ${key} in src/lib/i18n.ts`);
}
const sapSrc = fs.readFileSync(path.resolve('src/components/settings/SettingsAppearance.svelte'), 'utf8');
for (const bad of ['>Desempenho e otimização<', '>Posição da barra de navegação<', '>Ocultar light novels<', '>Mover Histórico para Mais<', '>Perfil de exibição<', '>Mídia padrão da Biblioteca<']) {
  assert(!sapSrc.includes(bad), `Hardcoded PT string leaked in SettingsAppearance.svelte: ${bad}`);
}

console.log(`I18N_COMPLETENESS_GUARD=PASS locales=${expectedLocales.length} achievements=${ids.length} uiKeys=${requiredUiKeys.length}`);
