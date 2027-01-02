<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { LOCALE_LIST } from '../../lib/i18n';
  import {
    DEFAULT_PRIMARY_HEX,
    DEFAULT_SECONDARY_HEX,
    contrastRatio,
    hexToRgbTuple,
    normalizeHex,
    pickReadableForeground,
  } from '../../lib/colorContrast';
  import { NOX_THEMES, applyFullThemeToDocument, getThemeDefinition } from '../../lib/themes';
  import type { LayoutStyle, LocaleCode, NavPosition, ThemeMode, UiScaleMode } from '../../lib/types';
  import Icon from '../Icon.svelte';
  import AmbientOverlay from '../AmbientOverlay.svelte';
  import NoxSelect from '../ui/NoxSelect.svelte';

  interface Props {
    t?: Record<string, string>;
    theme: ThemeMode;
    onThemeChange: (v: ThemeMode) => void;
    layout: LayoutStyle;
    onLayoutChange: (v: LayoutStyle) => void;
    navPosition: NavPosition;
    onNavPositionChange: (v: NavPosition) => void;
    navAutoHide: boolean;
    onNavAutoHideChange: (v: boolean) => void;
    uiScaleMode: UiScaleMode;
    effectiveUiScale: number;
    onUiScaleChange: (v: UiScaleMode) => void;
    locale: LocaleCode;
    onLocaleChange: (v: LocaleCode) => void;
    moveHistoryToMore: boolean;
    onMoveHistoryChange: (v: boolean) => void;
    hideFeedTab: boolean;
    onHideFeedChange: (v: boolean) => void;
    showSavedSearches: boolean;
    onShowSavedSearchesChange: (v: boolean) => void;
    feedTimeoutSeconds: number;
    onFeedTimeoutChange: (v: number) => void;
    hideMangas: boolean;
    onHideMangasChange: (v: boolean) => void;
    hideAnimes: boolean;
    onHideAnimesChange: (v: boolean) => void;
    hideNovels: boolean;
    onHideNovelsChange: (v: boolean) => void;
    hideStreaming: boolean;
    onHideStreamingChange: (v: boolean) => void;
    onOpenPerformance?: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  }

  let {
    t = {},
    theme,
    onThemeChange,
    layout,
    onLayoutChange,
    navPosition,
    onNavPositionChange,
    navAutoHide,
    onNavAutoHideChange,
    uiScaleMode,
    effectiveUiScale,
    onUiScaleChange,
    locale,
    onLocaleChange,
    moveHistoryToMore,
    onMoveHistoryChange,
    hideFeedTab,
    onHideFeedChange,
    showSavedSearches,
    onShowSavedSearchesChange,
    feedTimeoutSeconds = 45,
    onFeedTimeoutChange,
    hideMangas,
    onHideMangasChange,
    hideAnimes,
    onHideAnimesChange,
    hideNovels,
    onHideNovelsChange,
    hideStreaming,
    onHideStreamingChange,
    onOpenPerformance = () => {},
    onNotify,
  }: Props = $props();

  let appTheme = $state('NOX_OBSIDIAN_PURPLE');
  let accentPrimaryHex = $state('');
  let accentSecondaryHex = $state('');
  let primaryHexDraft = $state(DEFAULT_PRIMARY_HEX);
  let secondaryHexDraft = $state(DEFAULT_SECONDARY_HEX);
  let primaryHexError = $state('');
  let secondaryHexError = $state('');
  let primarySaveTimer: ReturnType<typeof setTimeout> | null = null;
  let secondarySaveTimer: ReturnType<typeof setTimeout> | null = null;
  let ambientStripEl: HTMLDivElement | undefined = $state();
  let visiblePreviewIds = $state<Set<number>>(new Set());
  let appearanceScrollPaused = $state(false);
  $effect(() => {
    const strip = ambientStripEl;
    if (!strip || typeof window === 'undefined') return;
    const onScrollAct = (e: Event) => {
      appearanceScrollPaused = Boolean((e as CustomEvent).detail);
    };
    window.addEventListener('nox-scroll-active', onScrollAct);
    let io: IntersectionObserver | null = null;
    if (typeof IntersectionObserver !== 'undefined') {
      io = new IntersectionObserver((entries) => {
        const next = new Set(visiblePreviewIds);
        let changed = false;
        for (const ent of entries) {
          const id = Number((ent.target as HTMLElement).dataset.effectId || '0');
          if (!id) continue;
          if (ent.isIntersecting && !next.has(id)) { next.add(id); changed = true; }
          else if (!ent.isIntersecting && next.has(id)) { next.delete(id); changed = true; }
        }
        if (changed) visiblePreviewIds = next;
      }, { rootMargin: '80px 0px' });
      for (const el of strip.querySelectorAll('[data-effect-id]')) io.observe(el);
    }
    return () => {
      window.removeEventListener('nox-scroll-active', onScrollAct);
      io?.disconnect();
    };
  });

  let bgStyle = $state('NOX_COSMIC');
  let bgAnimEnabled = $state(true);
  let customBgPath = $state('');
  let customBgGifPath = $state('');
  let customBgPngPath = $state('');
  let customBgPreview = $state('');
  let customBgDimAlpha = $state(45);
  let customBgBlurPx = $state(0);
  let themeSearch = $state('');
  let perfProfile = $state('AUTO');
  let bgAnimMode = $state('REDUCED');
  let reducedImageCache = $state(false);
  let lowConcurrencyMode = $state(false);
  let lastUsedLibraryMedia = $state('Manga');
  let lastUsedBrowseMedia = $state('Manga');
  let coverBasedTheme = $state(false);
  let workDetailStyle = $state<'nox' | 'cinematic' | 'centered' | 'compact'>('nox');
  let noxAmbientEnabled = $state(true);
  let noxAmbientIntensity = $state<'low' | 'medium' | 'high'>('medium');
  let bigPictureMode = $state(false);
  let tabletUiMode = $state('AUTOMATIC');
  let displayProfile = $state('default');
  let dateFormat = $state('');
  let timeFormat = $state('FOLLOW_LANGUAGE');
  let relativeTime = $state(true);
  let renderDescImages = $state(true);
  let panoramaCover = $state(false);
  let groupUpdates = $state(true);
  let pureAmoled = $state(true);
  let glassEnabled = $state(false);
  let profileEffects = $state(true);
  let ambientEffect = $state(0);
  let ambientIntensity = $state(2);

  const AMBIENT_EFFECTS = $derived([
    { id: 0, name: t.apEffectOff || 'Desativado' },
    { id: 1, name: t.apEffectSnow || 'Neve' },
    { id: 2, name: t.apEffectSakura || 'Sakura' },
    { id: 3, name: t.apEffectAurora || 'Aurora' },
    { id: 4, name: t.apEffectFireflies || 'Vagalumes' },
    { id: 5, name: t.apEffectRain || 'Chuva' },
    { id: 6, name: t.apEffectShootingStars || 'Estrelas cadentes' },
    { id: 7, name: t.apEffectEmbers || 'Brasas' },
    { id: 8, name: t.apEffectFireworks || 'Fogos' },
  ]);

  const LAYOUT_CARDS: Array<{ id: LayoutStyle; name: string; desc: string; cols: number; dock: string }> = $derived([
    { id: 'Nox', name: 'Nox', desc: t.apLayoutDescNox || 'Identidade Obsidian com barra flutuante e destaque editorial', cols: 3, dock: 'pill' },
    { id: 'Yōkai', name: 'Yōkai', desc: t.apLayoutDescYokai || 'Compacto e direto, histórico integrado', cols: 3, dock: 'flat' },
    { id: 'Tadami', name: 'Tadami', desc: t.apLayoutDescTadami || 'Clássico multi-mídia com capa lateral na obra', cols: 2, dock: 'pill' },
    { id: 'Komikku', name: 'Komikku', desc: t.apLayoutDescKomikku || 'Cabeçalho editorial e badges visuais ampliados', cols: 4, dock: 'flat' },
    { id: 'Mihon', name: 'Mihon', desc: t.apLayoutDescMihon || 'Minimalista fiel ao Material 3 original', cols: 3, dock: 'm3' },
  ]);

  const THEME_PALETTES = NOX_THEMES.map((td) => ({
    id: td.id,
    name: td.name,
    bg: td.dark.background,
    card: td.dark.surfaceContainerHigh,
    pri: td.dark.primary,
    sec: td.dark.secondary,
    acc: td.dark.tertiary,
    lightBg: td.light.background,
    lightCard: td.light.surfaceContainerHigh,
    lightPri: td.light.primary,
    lightSec: td.light.secondary,
    lightAcc: td.light.tertiary,
  }));

  const filteredPalettes = $derived(
    themeSearch.trim()
      ? THEME_PALETTES.filter((tp) => tp.name.toLowerCase().includes(themeSearch.trim().toLowerCase()))
      : THEME_PALETTES
  );

  const PRIMARY_COLOR_PRESETS = [
    DEFAULT_PRIMARY_HEX,
    '#7c3aed',
    '#c084fc',
    '#ec4899',
    '#3b82f6',
    '#06b6d4',
    '#10b981',
    '#f43f5e',
    '#f97316',
    '#6366f1',
  ];

  const SECONDARY_COLOR_PRESETS = [
    DEFAULT_SECONDARY_HEX,
    '#38bdf8',
    '#f472b6',
    '#4ade80',
    '#c4b5fd',
    '#fb923c',
    '#2dd4bf',
    '#fb7185',
    '#a3e635',
    '#93c5fd',
  ];

  function paletteEntry(id: string) {
    return THEME_PALETTES.find((t) => t.id === id) || THEME_PALETTES[0];
  }

  function palettePrimaryDefault(id = appTheme, currentTheme = theme): string {
    const def = getThemeDefinition(id);
    return currentTheme === 'light' ? def.light.primary : def.dark.primary;
  }

  function paletteSecondaryDefault(id = appTheme, currentTheme = theme): string {
    const def = getThemeDefinition(id);
    return currentTheme === 'light' ? def.light.tertiary : def.dark.tertiary;
  }

  const previewBgHex = $derived(
    theme === 'light'
      ? getThemeDefinition(appTheme).light.background
      : theme === 'amoled' || pureAmoled
        ? '#000000'
        : getThemeDefinition(appTheme).dark.background
  );
  const effectivePrimaryHex = $derived(normalizeHex(accentPrimaryHex) || palettePrimaryDefault(appTheme, theme));
  const effectiveSecondaryHex = $derived(normalizeHex(accentSecondaryHex) || paletteSecondaryDefault(appTheme, theme));
  const previewOnPrimary = $derived(
    effectivePrimaryHex === DEFAULT_PRIMARY_HEX ? '#faf5ff' : pickReadableForeground(effectivePrimaryHex)
  );
  const previewOnSecondary = $derived(
    effectiveSecondaryHex === DEFAULT_SECONDARY_HEX ? '#1f1402' : pickReadableForeground(effectiveSecondaryHex)
  );
  const previewPrimaryRgb = $derived(hexToRgbTuple(effectivePrimaryHex));
  const previewSecondaryRgb = $derived(hexToRgbTuple(effectiveSecondaryHex));
  const primaryBgContrast = $derived(contrastRatio(effectivePrimaryHex, previewBgHex));
  const secondaryBgContrast = $derived(contrastRatio(effectiveSecondaryHex, previewBgHex));
  const primaryBtnContrast = $derived(contrastRatio(previewOnPrimary, effectivePrimaryHex));
  const secondaryBtnContrast = $derived(contrastRatio(previewOnSecondary, effectiveSecondaryHex));
  const hasLowContrast = $derived(primaryBgContrast < 3.0 || secondaryBgContrast < 3.0);

  const BG_ANIMATED = $derived([
    { id: 'NOX_COSMIC', name: t.apBgNameCosmic || 'Nox Cósmico', grad: 'radial-gradient(circle at 20% 25%, #3b0764, #000 72%)' },
    { id: 'AMOLED_STARS', name: t.apBgNameAmoledStars || 'Estrelas AMOLED', grad: 'radial-gradient(circle at 70% 20%, #1e1b4b, #000 75%)' },
    { id: 'AURORA_AMBIENT', name: t.apBgNameAurora || 'Aurora', grad: 'linear-gradient(135deg, #064e3b, #3b0764, #000)' },
    { id: 'PETAL_STORM', name: t.apBgNamePetalStorm || 'Tempestade de Pétalas', grad: 'linear-gradient(135deg, #4a044e, #1f0a1a, #000)' },
    { id: 'NEON_ORBIT', name: t.apBgNameNeonOrbit || 'Órbita Neon', grad: 'linear-gradient(135deg, #0c4a6e, #4c1d95, #000)' },
    { id: 'TRINITY_CONSTELLATION', name: t.apBgNameTrinity || 'Constelação da Trindade', grad: 'radial-gradient(circle at 25% 28%, #4c1d95, #0f172a 48%, #000)' },
    { id: 'DEEP_SPACE_ARCHIVE', name: t.apBgNameDeepSpace || 'Arquivo do Espaço Profundo', grad: 'radial-gradient(circle at 72% 18%, #1e1b4b, #09091a 52%, #000)' },
    { id: 'SHADOW_REALM', name: t.apBgNameShadowRealm || 'Reino das Sombras', grad: 'radial-gradient(circle at 50% 20%, #2e1065, #090510 58%, #000)' },
    { id: 'EVENT_HORIZON', name: t.apBgNameEventHorizon || 'Horizonte de Eventos', grad: 'radial-gradient(circle at 50% 50%, #7e22ce, #1e0a3c 45%, #000)' },
    { id: 'VOID_WEEPING_RED', name: t.apBgNameVoidRed || 'Void Red', grad: 'radial-gradient(circle at 50% 35%, #7f1d1d, #090304 75%)' },
    { id: 'INK_WATER', name: t.apBgNameInkWater || 'Tinta e Água', grad: 'linear-gradient(135deg, #1e293b, #020617)' },
  ]);

  const BG_STATIC = $derived([
    { id: 'NONE', name: t.apBgNameSolid || 'Sólido (padrão do tema)', grad: 'var(--bg)' },
    { id: 'PNG_LATTICE_CITADEL', name: t.apBgNameLattice || 'Cidadela em Grade', grad: 'linear-gradient(160deg,#1e1b4b,#312e81,#000)' },
    { id: 'PNG_OBSIDIAN_NEBULA', name: t.apBgNameNebula || 'Nebulosa Obsidiana', grad: 'linear-gradient(160deg,#3b0764,#1e0f34,#000)' },
    { id: 'PNG_GOLD_ECLIPSE', name: t.apBgNameGoldEclipse || 'Eclipse Dourado', grad: 'radial-gradient(circle at 60% 30%,#b45309,#18100a,#000)' },
    { id: 'PNG_AMETHYST_HORIZON', name: t.apBgNameAmethyst || 'Horizonte Ametista', grad: 'linear-gradient(180deg,#581c87,#0f071c)' },
    { id: 'PNG_MIDNIGHT_PRISM', name: t.apBgNameMidnightPrism || 'Prisma da Meia-Noite', grad: 'linear-gradient(135deg,#0f172a,#4c1d95,#000)' },
  ]);

  async function save(key: string, value: any) {
    try {
      await invoke('set_app_setting', { key, valueJson: JSON.stringify(value) });
    } catch {}
    window.dispatchEvent(new CustomEvent('nox-appearance-pref-changed', { detail: { key, value } }));
  }

  function applyPerfDomAttrs() {
    if (typeof document !== 'undefined') {
      document.documentElement.dataset.noxPerfProfile = perfProfile;
      document.documentElement.dataset.noxBgAnimMode = bgAnimMode;
    }
  }

  function setPerfProfile(p: string) {
    perfProfile = p;
    save('perf.profile', p);
    window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.profile', value: p } }));
    if (p === 'MAX_PERFORMANCE') {
      bgAnimMode = 'DISABLED';
      reducedImageCache = true;
      lowConcurrencyMode = true;
    } else if (p === 'BALANCED') {
      bgAnimMode = 'REDUCED';
      reducedImageCache = false;
      lowConcurrencyMode = false;
    } else if (p === 'VISUAL_QUALITY') {
      bgAnimMode = 'FULL';
      reducedImageCache = false;
      lowConcurrencyMode = false;
    }
    if (p !== 'AUTO' && p !== 'CUSTOM') {
      bgAnimEnabled = bgAnimMode !== 'DISABLED';
      save('perf.bgAnimMode', bgAnimMode);
      save('perf.reducedImageCache', reducedImageCache);
      save('perf.lowConcurrency', lowConcurrencyMode);
      save('ui.backgroundAnimationsEnabled', bgAnimEnabled);
      window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.bgAnimMode', value: bgAnimMode } }));
      window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.reducedImageCache', value: reducedImageCache } }));
      window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.lowConcurrency', value: lowConcurrencyMode } }));
      window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { bgStyle, animated: bgStyle === 'CUSTOM_GIF' ? true : bgAnimEnabled } }));
    }
    applyPerfDomAttrs();
  }

  function setBgAnimMode(m: string) {
    bgAnimMode = m;
    perfProfile = 'CUSTOM';
    bgAnimEnabled = m !== 'DISABLED';
    save('perf.profile', 'CUSTOM');
    save('perf.bgAnimMode', m);
    save('ui.backgroundAnimationsEnabled', bgAnimEnabled);
    window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.profile', value: 'CUSTOM' } }));
    window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.bgAnimMode', value: m } }));
    window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { bgStyle, animated: bgStyle === 'CUSTOM_GIF' ? true : bgAnimEnabled } }));
    applyPerfDomAttrs();
  }

  function togglePerfFlag(key: 'perf.reducedImageCache' | 'perf.lowConcurrency', next: boolean) {
    if (key === 'perf.reducedImageCache') reducedImageCache = next;
    else lowConcurrencyMode = next;
    perfProfile = 'CUSTOM';
    save('perf.profile', 'CUSTOM');
    save(key, next);
    window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.profile', value: 'CUSTOM' } }));
    window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key, value: next } }));
    applyPerfDomAttrs();
  }

  async function loadPref(key: string, apply: (v: any) => void) {
    try {
      const raw = await invoke<string | null>('get_app_setting', { key });
      if (raw !== null && raw !== undefined) apply(JSON.parse(raw));
    } catch {}
  }

  async function readPrefValue(key: string): Promise<any> {
    try {
      const raw = await invoke<string | null>('get_app_setting', { key });
      if (raw !== null && raw !== undefined) return JSON.parse(raw);
    } catch {}
    return undefined;
  }

  $effect(() => {
    return () => {
      if (primarySaveTimer) clearTimeout(primarySaveTimer);
      if (secondarySaveTimer) clearTimeout(secondarySaveTimer);
    };
  });

  $effect(() => {
    void theme;
    void pureAmoled;
    void appTheme;
    applyFullThemeToDocument(
      appTheme,
      theme,
      pureAmoled,
      accentPrimaryHex || undefined,
      accentSecondaryHex || undefined,
    );
  });

  $effect(() => {
    Promise.all([
      readPrefValue('ui.appTheme'),
      readPrefValue('ui.themePreset'),
      readPrefValue('ui.accentPrimaryHex'),
      readPrefValue('ui.accentSecondaryHex'),
      readPrefValue('ui.customAccentHex'),
    ]).then(([savedTheme, savedPreset, savedPrimary, savedSecondary, legacyAccent]) => {
      const resolvedTheme = savedTheme || savedPreset;
      if (resolvedTheme) appTheme = String(resolvedTheme);
      const normP = savedPrimary ? normalizeHex(String(savedPrimary)) : null;
      const normS = savedSecondary
        ? normalizeHex(String(savedSecondary))
        : legacyAccent
          ? normalizeHex(String(legacyAccent))
          : null;
      accentPrimaryHex = normP || '';
      accentSecondaryHex = normS || '';
      primaryHexDraft = normP || palettePrimaryDefault(appTheme, theme);
      secondaryHexDraft = normS || paletteSecondaryDefault(appTheme, theme);
      applyThemeVars(appTheme);
    });
    loadPref('ui.backgroundStyle', (v) => { bgStyle = v; });
    loadPref('ui.backgroundAnimationsEnabled', (v) => { bgAnimEnabled = Boolean(v); });
    loadPref('ui.customBgDimAlpha', (v) => {
      const n = Number(v);
      customBgDimAlpha = Number.isFinite(n) ? Math.max(0, Math.min(85, Math.round(n))) : 45;
    });
    loadPref('ui.customBgBlurPx', (v) => {
      const n = Number(v);
      customBgBlurPx = Number.isFinite(n) ? Math.max(0, Math.min(16, Math.round(n))) : 0;
    });
    loadPref('ui.customBgGifPath', (v) => { customBgGifPath = String(v || ''); });
    loadPref('ui.customBgPngPath', (v) => { customBgPngPath = String(v || ''); });
    loadPref('ui.customBgPath', async (v) => {
      customBgPath = v || '';
      if (customBgPath) {
        customBgPreview = await invoke<string>('load_local_image_data_url', { path: customBgPath }).catch(() => '');
      }
    });
    loadPref('perf.profile', (v) => { perfProfile = String(v || 'AUTO'); applyPerfDomAttrs(); });
    loadPref('perf.bgAnimMode', (v) => { bgAnimMode = String(v || 'REDUCED'); applyPerfDomAttrs(); });
    loadPref('perf.reducedImageCache', (v) => { reducedImageCache = Boolean(v); });
    loadPref('perf.lowConcurrency', (v) => { lowConcurrencyMode = Boolean(v); });
    loadPref('ui.lastUsedLibraryMedia', (v) => { lastUsedLibraryMedia = String(v || 'Manga'); });
    loadPref('ui.lastUsedBrowseMedia', (v) => { lastUsedBrowseMedia = String(v || 'Manga'); });
    loadPref('ui.coverBasedTheme', (v) => { coverBasedTheme = Boolean(v); });
    loadPref('ui.tabletUiMode', (v) => { tabletUiMode = v; });
    loadPref('ui.displayProfile', (v) => {
      displayProfile = String(v || 'default');
      if (typeof document !== 'undefined') document.documentElement.dataset.displayProfile = displayProfile;
    });
    loadPref('ui.dateFormat', (v) => { dateFormat = v; });
    loadPref('ui.timeFormat', (v) => { timeFormat = v; });
    loadPref('ui.relativeTime', (v) => { relativeTime = Boolean(v); });
    loadPref('ui.renderDescImages', (v) => { renderDescImages = Boolean(v); });
    loadPref('ui.panoramaCover', (v) => { panoramaCover = Boolean(v); });
    loadPref('ui.groupUpdates', (v) => { groupUpdates = Boolean(v); });
    loadPref('ui.pureAmoled', (v) => { pureAmoled = Boolean(v); });
    loadPref('ui.glassEnabled', (v) => { glassEnabled = Boolean(v); });
    loadPref('ui.profileEffects', (v) => { profileEffects = Boolean(v); });
    loadPref('ui.ambientEffect', (v) => { ambientEffect = Math.max(0, Math.min(8, Math.round(Number(v) || 0))); });
    loadPref('ui.ambientIntensity', (v) => { ambientIntensity = Math.max(1, Math.min(3, Math.round(Number(v) || 2))); });
    loadPref('ui.workDetailStyle', (v) => { const s = String(v || 'nox'); workDetailStyle = (s === 'cinematic' || s === 'centered' || s === 'compact') ? s : 'nox'; });
    loadPref('ui.noxAmbientEnabled', (v) => { noxAmbientEnabled = Boolean(v); });
    loadPref('ui.noxAmbientIntensity', (v) => { const s = String(v || 'medium'); noxAmbientIntensity = (s === 'low' || s === 'high') ? s : 'medium'; });
    loadPref('ui.bigPictureMode', (v) => { bigPictureMode = Boolean(v); });
  });

  function applyThemeVars(id: string) {
    applyFullThemeToDocument(
      id,
      theme,
      pureAmoled,
      normalizeHex(accentPrimaryHex) || undefined,
      normalizeHex(accentSecondaryHex) || undefined,
    );
  }

  function selectPalette(id: string) {
    appTheme = id;
    save('ui.appTheme', id);
    if (!accentPrimaryHex) primaryHexDraft = palettePrimaryDefault(id, theme);
    if (!accentSecondaryHex) secondaryHexDraft = paletteSecondaryDefault(id, theme);
    applyThemeVars(id);
    onNotify(`${paletteEntry(id).name}`, 'ok');
  }

  function setPrimaryAccent(hex: string, persist = true, debounce = false) {
    if (!hex) {
      accentPrimaryHex = '';
      primaryHexDraft = palettePrimaryDefault(appTheme, theme);
      primaryHexError = '';
      if (primarySaveTimer) { clearTimeout(primarySaveTimer); primarySaveTimer = null; }
      applyThemeVars(appTheme);
      if (persist) save('ui.accentPrimaryHex', '');
      return;
    }
    const norm = normalizeHex(hex);
    if (!norm) {
      primaryHexError = t.apInvalidHex || 'Informe um código hexadecimal válido (#RRGGBB ou #RGB).';
      return;
    }
    accentPrimaryHex = norm;
    primaryHexDraft = norm;
    primaryHexError = '';
    applyThemeVars(appTheme);
    if (persist) {
      if (debounce) {
        if (primarySaveTimer) clearTimeout(primarySaveTimer);
        primarySaveTimer = setTimeout(() => { save('ui.accentPrimaryHex', norm); primarySaveTimer = null; }, 140);
      } else {
        if (primarySaveTimer) { clearTimeout(primarySaveTimer); primarySaveTimer = null; }
        save('ui.accentPrimaryHex', norm);
      }
    }
  }

  function setSecondaryAccent(hex: string, persist = true, debounce = false) {
    if (!hex) {
      accentSecondaryHex = '';
      secondaryHexDraft = paletteSecondaryDefault(appTheme, theme);
      secondaryHexError = '';
      if (secondarySaveTimer) { clearTimeout(secondarySaveTimer); secondarySaveTimer = null; }
      applyThemeVars(appTheme);
      if (persist) {
        save('ui.accentSecondaryHex', '');
        save('ui.customAccentHex', '');
      }
      return;
    }
    const norm = normalizeHex(hex);
    if (!norm) {
      secondaryHexError = t.apInvalidHex || 'Informe um código hexadecimal válido (#RRGGBB ou #RGB).';
      return;
    }
    accentSecondaryHex = norm;
    secondaryHexDraft = norm;
    secondaryHexError = '';
    applyThemeVars(appTheme);
    if (persist) {
      if (debounce) {
        if (secondarySaveTimer) clearTimeout(secondarySaveTimer);
        secondarySaveTimer = setTimeout(() => {
          save('ui.accentSecondaryHex', norm);
          save('ui.customAccentHex', norm);
          secondarySaveTimer = null;
        }, 140);
      } else {
        if (secondarySaveTimer) { clearTimeout(secondarySaveTimer); secondarySaveTimer = null; }
        save('ui.accentSecondaryHex', norm);
        save('ui.customAccentHex', norm);
      }
    }
  }

  function applyPrimaryDraft() {
    const norm = normalizeHex(primaryHexDraft);
    if (!norm) {
      primaryHexError = 'Informe um código hexadecimal válido (#RRGGBB ou #RGB).';
      onNotify(primaryHexError, 'err');
      return;
    }
    setPrimaryAccent(norm, true, false);
    onNotify(`Cor principal atualizada para ${norm.toUpperCase()}.`, 'ok');
  }

  function applySecondaryDraft() {
    const norm = normalizeHex(secondaryHexDraft);
    if (!norm) {
      secondaryHexError = 'Informe um código hexadecimal válido (#RRGGBB ou #RGB).';
      onNotify(secondaryHexError, 'err');
      return;
    }
    setSecondaryAccent(norm, true, false);
    onNotify(`Cor secundária atualizada para ${norm.toUpperCase()}.`, 'ok');
  }

  function restoreDefaultColors(notify = true) {
    appTheme = 'NOX_OBSIDIAN_PURPLE';
    accentPrimaryHex = '';
    accentSecondaryHex = '';
    primaryHexDraft = DEFAULT_PRIMARY_HEX;
    secondaryHexDraft = DEFAULT_SECONDARY_HEX;
    primaryHexError = '';
    secondaryHexError = '';
    if (primarySaveTimer) { clearTimeout(primarySaveTimer); primarySaveTimer = null; }
    if (secondarySaveTimer) { clearTimeout(secondarySaveTimer); secondarySaveTimer = null; }
    save('ui.appTheme', 'NOX_OBSIDIAN_PURPLE');
    save('ui.accentPrimaryHex', '');
    save('ui.accentSecondaryHex', '');
    save('ui.customAccentHex', '');
    applyFullThemeToDocument('NOX_OBSIDIAN_PURPLE', theme, pureAmoled);
    if (notify) onNotify('Cores padrão restauradas.', 'ok');
  }

  function selectBg(id: string) {
    bgStyle = id;
    save('ui.backgroundStyle', id);
    if (id === 'AURORA_AMBIENT') invoke('showcase_record_event', { eventId: 'aurora_heart' }).catch(() => {});
    if (id === 'PNG_LATTICE_CITADEL') invoke('showcase_record_event', { eventId: 'lattice_resonance' }).catch(() => {});
    if (id === 'VOID_WEEPING_RED') invoke('showcase_record_event', { eventId: 'void_broadcast_unlocked' }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { bgStyle: id, animated: bgAnimEnabled, customDataUrl: customBgPreview, dimAlpha: customBgDimAlpha, blurPx: customBgBlurPx } }));
  }

  function updateCustomDim(val: number) {
    customBgDimAlpha = Math.max(0, Math.min(85, Math.round(val)));
    save('ui.customBgDimAlpha', customBgDimAlpha);
    window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { dimAlpha: customBgDimAlpha } }));
  }

  function updateCustomBlur(val: number) {
    customBgBlurPx = Math.max(0, Math.min(16, Math.round(val)));
    save('ui.customBgBlurPx', customBgBlurPx);
    window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { blurPx: customBgBlurPx } }));
  }

  async function pickCustomBg() {
    try {
      const res = await invoke<any>('pick_image_as_data_url', { kind: 'background' });
      if (!res) return;
      customBgPath = res.path;
      customBgPreview = res.dataUrl;
      if (res.isGif) {
        // Issue 6.13: keep GIF animation active smoothly on its compositor layer during scroll
        customBgGifPath = res.path;
        bgStyle = 'CUSTOM_GIF';
        bgAnimEnabled = true;
        if (bgAnimMode === 'DISABLED') {
          bgAnimMode = 'REDUCED';
          await save('perf.bgAnimMode', 'REDUCED');
          window.dispatchEvent(new CustomEvent('nox-perf-changed', { detail: { key: 'perf.bgAnimMode', value: 'REDUCED' } }));
        }
        await save('ui.customBgGifPath', customBgGifPath);
        await save('ui.backgroundAnimationsEnabled', true);
      } else {
        customBgPngPath = res.path;
        bgStyle = 'CUSTOM_PNG';
        await save('ui.customBgPngPath', customBgPngPath);
      }
      await save('ui.customBgPath', customBgPath);
      await save('ui.backgroundStyle', bgStyle);
      window.dispatchEvent(new CustomEvent('nox-bg-changed', {
        detail: { bgStyle, animated: res.isGif ? true : bgAnimEnabled, customDataUrl: customBgPreview, dimAlpha: customBgDimAlpha, blurPx: customBgBlurPx },
      }));
      applyPerfDomAttrs();
      onNotify(res.isGif ? (t.apCustomGifApplied || 'GIF personalizado aplicado (animação mantida durante rolagem).') : (t.apCustomBgApplied || 'Imagem de fundo personalizada aplicada.'), 'ok');
    } catch (e) {
      onNotify(String(e), 'err');
    }
  }

  async function activateSavedBg(kind: 'gif' | 'png') {
    const targetPath = kind === 'gif' ? customBgGifPath : customBgPngPath;
    if (!targetPath) return;
    const dataUrl = await invoke<string>('load_local_image_data_url', { path: targetPath }).catch(() => '');
    if (!dataUrl) {
      onNotify(t.apSavedBgNotFound || 'Arquivo de fundo salvo não encontrado.', 'err');
      return;
    }
    customBgPath = targetPath;
    customBgPreview = dataUrl;
    bgStyle = kind === 'gif' ? 'CUSTOM_GIF' : 'CUSTOM_PNG';
    if (kind === 'gif') {
      bgAnimEnabled = true;
      await save('ui.backgroundAnimationsEnabled', true);
    }
    await save('ui.customBgPath', targetPath);
    await save('ui.backgroundStyle', bgStyle);
    window.dispatchEvent(new CustomEvent('nox-bg-changed', {
      detail: { bgStyle, animated: kind === 'gif' ? true : bgAnimEnabled, customDataUrl: dataUrl, dimAlpha: customBgDimAlpha, blurPx: customBgBlurPx },
    }));
    onNotify(kind === 'gif' ? 'GIF salvo reativado.' : 'Imagem estática salva reativada.', 'ok');
  }

  async function removeCustomBg() {
    if (customBgPath) {
      await invoke('remove_local_image', { path: customBgPath }).catch(() => {});
      if (customBgPath === customBgGifPath) { customBgGifPath = ''; await save('ui.customBgGifPath', ''); }
      if (customBgPath === customBgPngPath) { customBgPngPath = ''; await save('ui.customBgPngPath', ''); }
    }
    customBgPath = '';
    customBgPreview = '';
    await save('ui.customBgPath', '');
    selectBg('NOX_COSMIC');
    onNotify(t.apCustomBgRemoved || 'Fundo personalizado removido. Restaurado Nox Cósmico.', 'ok');
  }

  async function restoreDefaults() {
    restoreDefaultColors(false);
    onThemeChange('amoled');
    onLayoutChange('Nox');
    pureAmoled = true;
    save('ui.pureAmoled', true);
    bgAnimEnabled = true;
    save('ui.backgroundAnimationsEnabled', true);
    glassEnabled = false;
    save('ui.glassEnabled', false);
    ambientEffect = 0;
    save('ui.ambientEffect', 0);
    ambientIntensity = 2;
    save('ui.ambientIntensity', 2);
    customBgDimAlpha = 45;
    save('ui.customBgDimAlpha', 45);
    customBgBlurPx = 0;
    save('ui.customBgBlurPx', 0);
    await removeCustomBg();
  }
</script>

<div class="ap-wrap">
  <!-- 1. Visual Layout Selector Cards (Android AppLayoutStylePreferenceWidget) -->
  <div class="group-label" data-setting-id="appearance.layout">{t.apLayoutStyle || 'Estilo de layout'}</div>
  <div class="layout-cards">
    {#each LAYOUT_CARDS as lc (lc.id)}
      <button class="layout-card" class:selected={layout === lc.id} onclick={() => onLayoutChange(lc.id)}>
        <div class="mini-screen mini-{lc.id === 'Yōkai' ? 'yokai' : lc.id.toLowerCase()}">
          {#if lc.id === 'Yōkai'}
            <div class="mini-body-row">
              <div class="mini-rail"></div>
              <div class="mini-grid" style={`grid-template-columns:repeat(${lc.cols},1fr)`}>
                {#each Array(lc.cols * 2) as _}<div class="mini-cover"></div>{/each}
              </div>
            </div>
          {:else if lc.id === 'Tadami'}
            <div class="mini-top wide"></div>
            <div class="mini-tadami">
              <div class="mini-hero-cover"></div>
              <div class="mini-lines"><span></span><span></span><span></span></div>
            </div>
            <div class="mini-dock pill"></div>
          {:else if lc.id === 'Komikku'}
            <div class="mini-top banner"></div>
            <div class="mini-grid" style={`grid-template-columns:repeat(${lc.cols},1fr)`}>
              {#each Array(lc.cols * 2) as _}<div class="mini-cover badge"></div>{/each}
            </div>
            <div class="mini-dock flat"></div>
          {:else if lc.id === 'Mihon'}
            <div class="mini-top left"></div>
            <div class="mini-grid" style={`grid-template-columns:repeat(${lc.cols},1fr)`}>
              {#each Array(lc.cols * 2) as _}<div class="mini-cover"></div>{/each}
            </div>
            <div class="mini-dock m3"></div>
          {:else}
            <div class="mini-top"></div>
            <div class="mini-grid" style={`grid-template-columns:repeat(${lc.cols},1fr)`}>
              {#each Array(lc.cols * 2) as _}<div class="mini-cover"></div>{/each}
            </div>
            <div class="mini-dock pill"></div>
          {/if}
        </div>
        <div class="lc-name">{lc.name}</div>
        <div class="lc-desc">{lc.desc}</div>
        {#if layout === lc.id}<span class="selected-dot">✓</span>{/if}
      </button>
    {/each}
  </div>

  <!-- 2. Theme Mode + Pure AMOLED -->
  <div class="group-label">{t.theme || 'Tema'}</div>
  <div class="more-group-card">
    <div class="pref-row" data-setting-id="appearance.themeMode" style="flex-wrap:wrap;gap:12px">
      <div class="pref-copy"><span class="pref-title">{t.apThemeMode || 'Modo do tema'}</span><span class="pref-sub">{t.apThemeModeSub || 'Claro, escuro ou preto puro AMOLED'}</span></div>
      <div class="seg-row">
        {#each [
          { id: 'amoled', label: 'AMOLED' },
          { id: 'obsidian', label: t.apDark || 'Escuro' },
          { id: 'light', label: t.lightTheme || 'Claro' },
        ] as m}
          <button class="chip" class:active={theme === m.id} onclick={() => onThemeChange(m.id as ThemeMode)}>{m.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apPureBlack || 'Preto puro no modo escuro'}</span><span class="pref-sub">{t.apPureBlackSub || 'Fundo totalmente preto para máximo contraste'}</span></div>
      <button type="button" role="switch" aria-checked={pureAmoled} aria-label={t.apPureBlack || 'Preto puro no modo escuro'} class="nox-switch" class:on={pureAmoled} onclick={() => { pureAmoled = !pureAmoled; save('ui.pureAmoled', pureAmoled); applyThemeVars(appTheme); }}></button>
    </div>
  </div>

  <!-- 3. Illustrated Theme Palette Cards (All 46 Android-parity themes) -->
  <div class="palette-head-row">
    <div class="group-label" style="margin-top:0">{t.apThemePalettes || 'Paletas de tema'} ({filteredPalettes.length}/{THEME_PALETTES.length})</div>
    <input
      type="search"
      class="nox-input palette-search"
      placeholder={t.apFilterPalette || 'Filtrar paleta...'}
      aria-label={t.apFilterPalette || 'Filtrar paleta de tema'}
      bind:value={themeSearch}
    />
  </div>
  <div class="theme-strip">
    {#each filteredPalettes as tp (tp.id)}
      {@const pvBg = theme === 'light' ? tp.lightBg : (theme === 'amoled' || pureAmoled ? '#000000' : tp.bg)}
      {@const pvPri = theme === 'light' ? tp.lightPri : tp.pri}
      {@const pvSec = theme === 'light' ? tp.lightSec : tp.sec}
      {@const pvAcc = theme === 'light' ? tp.lightAcc : tp.acc}
      {@const pvCard = theme === 'light' ? tp.lightCard : tp.card}
      <button type="button" class="theme-card" data-theme-id={tp.id} class:selected={appTheme === tp.id} onclick={() => selectPalette(tp.id)}>
        <div class="tp-preview" style={`background:${pvBg};border-color:${appTheme === tp.id ? pvPri : 'rgba(139,116,184,0.28)'}`}>
          <div class="tp-swatches">
            <span style={`background:linear-gradient(180deg, ${pvPri}, color-mix(in srgb, ${pvPri} 22%, transparent))`}></span>
            <span style={`background:linear-gradient(180deg, ${pvSec}, color-mix(in srgb, ${pvSec} 22%, transparent))`}></span>
            <span style={`background:linear-gradient(180deg, ${pvAcc}, color-mix(in srgb, ${pvAcc} 22%, transparent))`}></span>
          </div>
          <div class="tp-bottom-bar" style={`background:${pvCard}`}>
            <span class="tp-dot" style={`background:${pvPri}`}></span>
            <span class="tp-pill"></span>
          </div>
        </div>
        <div class="tp-name">{tp.name}</div>
      </button>
    {/each}
  </div>

  <!-- 4. Personalização de cores (Cor Principal e Cor Secundária independentes) -->
  <div class="group-label">{t.apColorCustomization || 'Personalização de cores'}</div>
  <div class="more-group-card color-custom-card">
    <div class="color-custom-intro">
      <div class="pref-copy">
        <span class="pref-title">{t.apColorIndependent || 'Cores independentes da interface'}</span>
        <span class="pref-sub">{t.apColorIndependentSub || 'Escolha a cor principal e a cor secundária separadamente, com validação hexadecimal e contraste WCAG em tempo real.'}</span>
      </div>
      <button type="button" class="btn btn-tonal btn-sm" onclick={() => restoreDefaultColors(true)}>
        {t.apRestoreColors || 'Restaurar cores padrão'}
      </button>
    </div>

    <div class="color-columns">
      <!-- COR PRINCIPAL -->
      <section class="color-block" aria-label="Cor principal">
        <div class="color-block-head">
          <span class="color-block-title">{t.apPrimaryColor || 'COR PRINCIPAL'}</span>
          <span class="color-hex-chip">
            <span class="color-dot" style={`background:${effectivePrimaryHex}`}></span>
            {effectivePrimaryHex.toUpperCase()}{accentPrimaryHex ? '' : ` · ${t.apDefaultSuffix || 'Padrão'}`}
          </span>
        </div>
        <span class="pref-sub">{t.apPrimaryDesc || 'Botões principais, seleções, switches ativos e contornos estruturais'}</span>
        <div class="swatch-row">
          {#each PRIMARY_COLOR_PRESETS as hex}
            <button
              type="button"
              class="swatch"
              class:active={effectivePrimaryHex.toUpperCase() === hex.toUpperCase()}
              style={`background:${hex}`}
              title={hex.toUpperCase()}
              aria-label={`Cor principal ${hex.toUpperCase()}`}
              onclick={() => setPrimaryAccent(hex, true, false)}
            ></button>
          {/each}
        </div>
        <div class="color-controls-row">
          <label class="color-picker-wrap" title="Selecionar cor principal">
            <input
              type="color"
              class="color-picker-input"
              aria-label="Seletor visual da cor principal"
              value={effectivePrimaryHex}
              oninput={(e) => setPrimaryAccent((e.currentTarget as HTMLInputElement).value, true, true)}
              onchange={(e) => setPrimaryAccent((e.currentTarget as HTMLInputElement).value, true, false)}
            />
          </label>
          <input
            class="nox-input hex-input"
            bind:value={primaryHexDraft}
            placeholder={DEFAULT_PRIMARY_HEX.toUpperCase()}
            aria-label="Código hexadecimal da cor principal"
            oninput={() => { primaryHexError = ''; }}
            onkeydown={(e) => e.key === 'Enter' && applyPrimaryDraft()}
          />
          <button type="button" class="btn btn-tonal btn-sm" onclick={applyPrimaryDraft}>{t.apApply || 'Aplicar'}</button>
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => setPrimaryAccent('', true, false)}>{t.apThemeDefault || 'Padrão do tema'}</button>
        </div>
        {#if primaryHexError}
          <span class="color-field-error" role="alert">{primaryHexError}</span>
        {/if}
      </section>

      <!-- COR SECUNDÁRIA -->
      <section class="color-block" aria-label="Cor secundária">
        <div class="color-block-head">
          <span class="color-block-title">{t.apSecondaryColor || 'COR SECUNDÁRIA'}</span>
          <span class="color-hex-chip">
            <span class="color-dot" style={`background:${effectiveSecondaryHex}`}></span>
            {effectiveSecondaryHex.toUpperCase()}{accentSecondaryHex ? '' : ` · ${t.apDefaultSuffix || 'Padrão'}`}
          </span>
        </div>
        <span class="pref-sub">{t.apSecondaryDesc || 'Badges, indicadores ativos, títulos de seção e realces de foco'}</span>
        <div class="swatch-row">
          {#each SECONDARY_COLOR_PRESETS as hex}
            <button
              type="button"
              class="swatch"
              class:active={effectiveSecondaryHex.toUpperCase() === hex.toUpperCase()}
              style={`background:${hex}`}
              title={hex.toUpperCase()}
              aria-label={`Cor secundária ${hex.toUpperCase()}`}
              onclick={() => setSecondaryAccent(hex, true, false)}
            ></button>
          {/each}
        </div>
        <div class="color-controls-row">
          <label class="color-picker-wrap" title="Selecionar cor secundária">
            <input
              type="color"
              class="color-picker-input"
              aria-label="Seletor visual da cor secundária"
              value={effectiveSecondaryHex}
              oninput={(e) => setSecondaryAccent((e.currentTarget as HTMLInputElement).value, true, true)}
              onchange={(e) => setSecondaryAccent((e.currentTarget as HTMLInputElement).value, true, false)}
            />
          </label>
          <input
            class="nox-input hex-input"
            bind:value={secondaryHexDraft}
            placeholder={DEFAULT_SECONDARY_HEX.toUpperCase()}
            aria-label="Código hexadecimal da cor secundária"
            oninput={() => { secondaryHexError = ''; }}
            onkeydown={(e) => e.key === 'Enter' && applySecondaryDraft()}
          />
          <button type="button" class="btn btn-tonal btn-sm" onclick={applySecondaryDraft}>{t.apApply || 'Aplicar'}</button>
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => setSecondaryAccent('', true, false)}>{t.apThemeDefault || 'Padrão do tema'}</button>
        </div>
        {#if secondaryHexError}
          <span class="color-field-error" role="alert">{secondaryHexError}</span>
        {/if}
      </section>
    </div>

    <!-- PRÉ-VISUALIZAÇÃO -->
    <div
      class="color-preview-box"
      style={`--pv-bg:${previewBgHex};--pv-pri:${effectivePrimaryHex};--pv-pri-rgb:${previewPrimaryRgb};--pv-on-pri:${previewOnPrimary};--pv-sec:${effectiveSecondaryHex};--pv-sec-rgb:${previewSecondaryRgb};--pv-on-sec:${previewOnSecondary};--pv-text:${theme === 'light' ? '#160d26' : '#f5f2ff'};--pv-dim:${theme === 'light' ? '#4b3b6b' : '#b3a7cf'};`}
    >
      <div class="color-preview-head">
        <span class="color-block-title">{t.apPreview || 'PRÉ-VISUALIZAÇÃO'}</span>
        <span class="color-preview-bg-tag">{t.apActiveBgLabel || 'Fundo ativo'}: {theme === 'light' ? (t.lightTheme || 'Claro') : theme === 'amoled' || pureAmoled ? 'AMOLED' : (t.apDark || 'Escuro')} ({previewBgHex.toUpperCase()})</span>
      </div>
      <div class="color-preview-stage">
        <button type="button" class="pv-btn-primary">{t.apPvBtnPrimary || 'Botão principal'}</button>
        <button type="button" class="pv-btn-secondary">{t.apPvBtnSecondary || 'Destaque secundário'}</button>
        <span class="pv-chip">{t.apPvChip || 'Aba ativa'}</span>
        <span class="pv-badge">12</span>
        <span class="pv-section-title">{t.apPvSection || 'SEÇÃO EXEMPLO'}</span>
      </div>
      <div class="pv-progress-track">
        <div class="pv-progress-fill"></div>
      </div>
      <div class="wcag-row">
        <span class="wcag-pill" class:warn={primaryBgContrast < 3.0} class:ok={primaryBgContrast >= 4.5}>
          {t.apWcagPrimaryBg || 'Principal vs fundo'}: {primaryBgContrast.toFixed(2)}:1 {primaryBgContrast >= 4.5 ? '(AA)' : primaryBgContrast >= 3.0 ? '(OK)' : '(Baixo)'}
        </span>
        <span class="wcag-pill" class:warn={secondaryBgContrast < 3.0} class:ok={secondaryBgContrast >= 4.5}>
          {t.apWcagSecondaryBg || 'Secundária vs fundo'}: {secondaryBgContrast.toFixed(2)}:1 {secondaryBgContrast >= 4.5 ? '(AA)' : secondaryBgContrast >= 3.0 ? '(OK)' : '(Baixo)'}
        </span>
        <span class="wcag-pill" class:ok={primaryBtnContrast >= 4.5} class:warn={primaryBtnContrast < 3.0}>
          {t.apWcagPrimaryBtn || 'Texto botão principal'}: {primaryBtnContrast.toFixed(2)}:1
        </span>
        <span class="wcag-pill" class:ok={secondaryBtnContrast >= 4.5} class:warn={secondaryBtnContrast < 3.0}>
          {t.apWcagSecondaryBtn || 'Texto destaque'}: {secondaryBtnContrast.toFixed(2)}:1
        </span>
      </div>
      {#if hasLowContrast}
        <div class="contrast-alert" role="alert">
          {t.apWcagAlert || 'Atenção: uma ou mais cores escolhidas têm contraste abaixo de 3.0:1 em relação ao fundo atual.'} ({previewBgHex.toUpperCase()})
        </div>
      {/if}
    </div>
  </div>

  <!-- 5. Contiguous Background & Ambient Effects Section (§8 owner request) -->
  <!-- 5.1 Fundo do aplicativo -->
  <div class="group-label">{t.apBgAnimated || 'Fundo do aplicativo — Animados'}</div>
  <div class="bg-strip">
    {#each BG_ANIMATED as b (b.id)}
      <button type="button" class="bg-card" class:selected={bgStyle === b.id} onclick={() => selectBg(b.id)}>
        <div class="bg-swatch" style={`background:${b.grad}`}></div>
        <span>{b.name}</span>
      </button>
    {/each}
  </div>
  <div class="group-label">{t.apBgStatic || 'Fundo do aplicativo — Estáticos'}</div>
  <div class="bg-strip">
    {#each BG_STATIC as b (b.id)}
      <button type="button" class="bg-card" class:selected={bgStyle === b.id} onclick={() => selectBg(b.id)}>
        <div class="bg-swatch" style={`background:${b.grad}`}></div>
        <span>{b.name}</span>
      </button>
    {/each}
  </div>

  <!-- 5.2 Fundo personalizado + 5.3 Configurações da imagem e do fundo -->
  <div class="group-label">{t.apCustomBgAndImage || 'Fundo personalizado e configurações da imagem'}</div>
  <div class="more-group-card">
    <div class="pref-row" style="flex-wrap:wrap;gap:10px">
      <div class="pref-copy">
        <span class="pref-title">{t.apCustomBg || 'Fundo personalizado'}</span>
        <span class="pref-sub">{customBgPath ? (t.apCustomBgActive || 'Imagem personalizada ativa') : (t.apCustomBgHint || 'Escolha uma imagem PNG, JPEG, WebP ou GIF (máx. 24 MB)')}</span>
      </div>
      <div style="display:flex;gap:8px;flex-wrap:wrap">
        <button type="button" class="btn btn-primary btn-sm" onclick={pickCustomBg}>{customBgPath ? (t.apReplaceImage || 'Substituir') : (t.apChooseImageGif || 'Escolher imagem / GIF')}</button>
        {#if customBgGifPath && bgStyle !== 'CUSTOM_GIF'}
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => activateSavedBg('gif')}>{t.apUseSavedGif || 'Usar GIF salvo'}</button>
        {/if}
        {#if customBgPngPath && bgStyle !== 'CUSTOM_PNG'}
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => activateSavedBg('png')}>{t.apUseSavedImage || 'Usar imagem salva'}</button>
        {/if}
        {#if customBgPath}<button type="button" class="btn btn-danger btn-sm" onclick={removeCustomBg}>{t.remove || 'Remover'}</button>{/if}
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => selectBg('NOX_COSMIC')}>{t.apRestoreDefault || 'Restaurar padrão'}</button>
      </div>
    </div>
    {#if customBgGifPath || customBgPngPath}
      <div class="pref-row" style="padding-top:0">
        <div class="pref-copy">
          <span class="pref-sub">
            {t.apSavedGifMeta || 'GIF salvo'}: {customBgGifPath ? (t.apConfigured || 'configurado') : (t.apNone || 'nenhum')} · {t.apSavedStaticMeta || 'Imagem estática salva'}: {customBgPngPath ? (t.apConfigured || 'configurada') : (t.apNone || 'nenhuma')}
          </span>
        </div>
      </div>
    {/if}
    {#if customBgPreview}
      <div style="padding:0 16px 14px;position:relative">
        <div style="position:relative;overflow:hidden;border-radius:12px;border:1px solid var(--outline-variant);background-color:var(--bg);background-image:linear-gradient(45deg,rgba(148,163,184,0.16) 25%,transparent 25%),linear-gradient(-45deg,rgba(148,163,184,0.16) 25%,transparent 25%),linear-gradient(45deg,transparent 75%,rgba(148,163,184,0.16) 75%),linear-gradient(-45deg,transparent 75%,rgba(148,163,184,0.16) 75%);background-size:16px 16px;background-position:0 0,0 8px,8px -8px,-8px 0">
          <img
            src={customBgPreview}
            alt="Prévia fundo"
            style={`display:block;width:100%;max-height:140px;object-fit:cover;filter:${customBgBlurPx > 0 ? `blur(${Math.min(8, customBgBlurPx)}px)` : 'none'};transform:${customBgBlurPx > 0 ? 'scale(1.04)' : 'none'};`}
          />
          {#if customBgDimAlpha > 0}
            <div
              aria-hidden="true"
              style={`position:absolute;inset:0;pointer-events:none;background:${theme === 'light' ? `rgba(255,255,255,${customBgDimAlpha / 100})` : `rgba(0,0,0,${customBgDimAlpha / 100})`};`}
            ></div>
          {/if}
        </div>
      </div>
    {/if}
    <div class="pref-row" style="flex-wrap:wrap;gap:12px">
      <div class="pref-copy">
        <span class="pref-title">{t.apBgOverlayOpacity || 'Opacidade da camada do fundo'} ({customBgDimAlpha}%)</span>
        <span class="pref-sub">{t.apBgOverlayOpacitySub || 'Véu escuro no tema escuro/AMOLED e claro no tema claro (0% = sem camada)'}</span>
      </div>
      <input
        type="range"
        min="0"
        max="85"
        step="5"
        style="width:180px"
        aria-label={t.apBgOverlayOpacity || 'Opacidade da camada do fundo'}
        value={customBgDimAlpha}
        oninput={(e) => updateCustomDim(Number((e.currentTarget as HTMLInputElement).value))}
      />
    </div>
    <div class="pref-row" style="flex-wrap:wrap;gap:12px">
      <div class="pref-copy">
        <span class="pref-title">{t.apBgBlur || 'Desfoque da imagem de fundo'} ({customBgBlurPx}px)</span>
        <span class="pref-sub">{t.apBgBlurSub || 'Suaviza detalhes da imagem personalizada (0 = nítido)'}</span>
      </div>
      <input
        type="range"
        min="0"
        max="16"
        step="1"
        style="width:180px"
        aria-label={t.apBgBlur || 'Desfoque da imagem de fundo'}
        value={customBgBlurPx}
        oninput={(e) => updateCustomBlur(Number((e.currentTarget as HTMLInputElement).value))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apBgAnimations || 'Animações e partículas do fundo'}</span><span class="pref-sub">{t.apBgAnimationsSub || 'Pequenos flocos brancos com pausa automática quando oculto'}</span></div>
      <button type="button" role="switch" aria-checked={bgAnimEnabled} aria-label={t.apBgAnimations || 'Animações e partículas do fundo'} class="nox-switch" class:on={bgAnimEnabled} onclick={() => { bgAnimEnabled = !bgAnimEnabled; save('ui.backgroundAnimationsEnabled', bgAnimEnabled); window.dispatchEvent(new CustomEvent('nox-bg-changed', { detail: { bgStyle, animated: bgAnimEnabled } })); }}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apBgAnimMode || 'Modo de animação de fundo'}</span><span class="pref-sub">{t.apGifScrollNote || 'GIFs personalizados permanecem animados suavemente durante rolagem'}</span></div>
      <NoxSelect
        value={bgAnimMode}
        options={[
          { value: 'DISABLED', label: t.apModeDisabled || 'Desativado' },
          { value: 'REDUCED', label: t.apModeReduced || 'Reduzido' },
          { value: 'FULL', label: t.apModeFull || 'Completo' },
        ]}
        onchange={(v) => setBgAnimMode(String(v))}
      />
    </div>
  </div>

  <!-- 5.4 Efeitos de fundo + 5.5 Configurações dos efeitos disponíveis -->
  <div class="group-label">{t.apBgEffects || 'Efeitos de fundo'}</div>
  <div class="bg-strip" bind:this={ambientStripEl}>
    {#each AMBIENT_EFFECTS as eff (eff.id)}
      <button type="button" class="bg-card ambient-card" data-effect-id={eff.id} class:selected={ambientEffect === eff.id} onclick={() => { ambientEffect = eff.id; save('ui.ambientEffect', eff.id); }}>
        <div class="bg-swatch ambient-preview">
          {#if eff.id > 0}
            <AmbientOverlay effectId={eff.id} intensity={ambientIntensity} preview={true} paused={appearanceScrollPaused || !visiblePreviewIds.has(eff.id)} />
          {/if}
        </div>
        <span>{eff.name}</span>
      </button>
    {/each}
  </div>
  {#if ambientEffect > 0}
    <div class="more-group-card">
      <div class="pref-row" style="flex-wrap:wrap;gap:10px">
        <div class="pref-copy"><span class="pref-title">{t.apEffectIntensity || 'Intensidade do efeito'}</span><span class="pref-sub">{t.apEffectPauseNote || 'Pausa automaticamente em leitores, player, janela oculta e movimento reduzido'}</span></div>
        <div class="seg-row">
          {#each [{ id: 1, label: t.apLevelLow || 'Baixa' }, { id: 2, label: t.apLevelMedium || 'Média' }, { id: 3, label: t.apLevelHigh || 'Alta' }] as lvl}
            <button type="button" class="chip" class:active={ambientIntensity === lvl.id} onclick={() => { ambientIntensity = lvl.id; save('ui.ambientIntensity', lvl.id); }}>{lvl.label}</button>
          {/each}
        </div>
      </div>
    </div>
  {/if}

  <!-- 5.6 Desempenho da interface e efeitos visuais -->
  <div class="group-label">{t.apPerfSection || 'Aparência e efeitos'}</div>
  <div class="more-group-card">
    <button type="button" class="pref-row" data-setting-id="appearance.openPerf" onclick={() => onOpenPerformance()}>
      <div class="pref-copy"><span class="pref-title">{t.apPerfTitle}</span><span class="pref-sub">{t.apPerfSub.replace('{profile}', perfProfile)}</span></div>
      <Icon name="forward" size={18} />
    </button>
    <div class="pref-row" data-setting-id="appearance.coverBasedTheme">
      <div class="pref-copy"><span class="pref-title">{t.apCoverDynamicColor}</span><span class="pref-sub">{t.apCoverDynamicColorSub}</span></div>
      <button type="button" role="switch" aria-checked={coverBasedTheme} aria-label={t.apCoverDynamicColor} class="nox-switch" class:on={coverBasedTheme} onclick={() => { coverBasedTheme = !coverBasedTheme; save('ui.coverBasedTheme', coverBasedTheme); }}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.glass">
      <div class="pref-copy"><span class="pref-title">{t.apLiquidGlass}</span><span class="pref-sub">{t.apLiquidGlassSub}</span></div>
      <button type="button" role="switch" aria-checked={glassEnabled} aria-label={t.apLiquidGlass} class="nox-switch" class:on={glassEnabled} onclick={() => { glassEnabled = !glassEnabled; save('ui.glassEnabled', glassEnabled); }}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.profileEffects">
      <div class="pref-copy"><span class="pref-title">{t.apProfileEffects}</span><span class="pref-sub">{t.apProfileEffectsSub}</span></div>
      <button type="button" role="switch" aria-checked={profileEffects} aria-label={t.apProfileEffects} class="nox-switch" class:on={profileEffects} onclick={() => { profileEffects = !profileEffects; save('ui.profileEffects', profileEffects); }}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.restoreDefaults">
      <div class="pref-copy"><span class="pref-title">{t.apRestoreNoxDefaults || 'Restaurar padrões Nox'}</span><span class="pref-sub">{t.apRestoreNoxSub || 'Volta para Obsidian Purple + AMOLED #000000 + Nox Cósmico'}</span></div>
      <button type="button" class="btn btn-tonal btn-sm" onclick={restoreDefaults}>{t.apRestore || 'Restaurar'}</button>
    </div>
  </div>

  <!-- 6. Navigation Visibility & Desktop Bar -->
  <div class="group-label">{t.apNavVisSection || 'Navegação e visibilidade'}</div>
  <div class="more-group-card">
    <div class="pref-row" data-setting-id="appearance.navPosition" style="flex-wrap:wrap;gap:10px">
      <div class="pref-copy"><span class="pref-title">{t.apNavPosition}</span><span class="pref-sub">{t.apNavPositionSub}</span></div>
      <div style="display:flex;gap:6px;flex-wrap:wrap">
        {#each [{id:'bottom_floating',label:t.apNavBottomFloating},{id:'top',label:t.apNavTop},{id:'left',label:t.apNavLeft},{id:'right',label:t.apNavRight}] as np}
          <button class="chip" class:active={navPosition === np.id} onclick={() => onNavPositionChange(np.id as NavPosition)}>{np.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" data-setting-id="appearance.navAutoHide"><div class="pref-copy"><span class="pref-title">{t.apNavAutoHide}</span></div><button role="switch" aria-checked={navAutoHide} type="button" aria-label={t.apNavAutoHide} class="nox-switch" class:on={navAutoHide} onclick={() => onNavAutoHideChange(!navAutoHide)}></button></div>
    <div class="pref-row" data-setting-id="appearance.hideMangas">
      <div class="pref-copy"><span class="pref-title">{t.apHideMangas}</span><span class="pref-sub">{!hideMangas && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1 ? t.apMinOneCategory : t.apHideMangasSub}</span></div>
      <button role="switch" aria-checked={hideMangas} type="button" aria-label={t.apHideMangas} class="nox-switch" class:on={hideMangas} disabled={!hideMangas && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1} onclick={() => onHideMangasChange(!hideMangas)}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.hideAnimes">
      <div class="pref-copy"><span class="pref-title">{t.apHideAnimes}</span><span class="pref-sub">{!hideAnimes && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1 ? t.apMinOneCategory : t.apHideAnimesSub}</span></div>
      <button role="switch" aria-checked={hideAnimes} type="button" aria-label={t.apHideAnimes} class="nox-switch" class:on={hideAnimes} disabled={!hideAnimes && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1} onclick={() => onHideAnimesChange(!hideAnimes)}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.hideNovels">
      <div class="pref-copy"><span class="pref-title">{t.apHideNovels}</span><span class="pref-sub">{!hideNovels && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1 ? t.apMinOneCategory : t.apHideNovelsSub}</span></div>
      <button role="switch" aria-checked={hideNovels} type="button" aria-label={t.apHideNovels} class="nox-switch" class:on={hideNovels} disabled={!hideNovels && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1} onclick={() => onHideNovelsChange(!hideNovels)}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.hideStreaming">
      <div class="pref-copy"><span class="pref-title">{t.apHideStreaming}</span><span class="pref-sub">{!hideStreaming && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1 ? t.apMinOneCategory : t.apHideStreamingSub}</span></div>
      <button role="switch" aria-checked={hideStreaming} type="button" aria-label={t.apHideStreaming} class="nox-switch" class:on={hideStreaming} disabled={!hideStreaming && [hideMangas, hideAnimes, hideNovels, hideStreaming].filter((x) => !x).length <= 1} onclick={() => onHideStreamingChange(!hideStreaming)}></button>
    </div>
    <div class="pref-row" data-setting-id="appearance.hideFeedTab"><div class="pref-copy"><span class="pref-title">{t.apHideFeedTab}</span><span class="pref-sub">{t.apHideFeedTabSub}</span></div><button type="button" role="switch" aria-checked={hideFeedTab} class="nox-switch" class:on={hideFeedTab} onclick={() => onHideFeedChange(!hideFeedTab)}></button></div>
    <div class="pref-row" data-setting-id="appearance.showSavedSearches"><div class="pref-copy"><span class="pref-title">{t.apShowSavedSearches}</span><span class="pref-sub">{t.apShowSavedSearchesSub}</span></div><button type="button" role="switch" aria-checked={showSavedSearches} class="nox-switch" class:on={showSavedSearches} onclick={() => onShowSavedSearchesChange(!showSavedSearches)}></button></div>
    <div class="pref-row" data-setting-id="appearance.feedTimeoutSeconds">
      <div class="pref-copy">
        <span class="pref-title">{t.apFeedTimeout}</span>
        <span class="pref-sub">{t.apFeedTimeoutSub.replace('{seconds}', String(feedTimeoutSeconds))}</span>
      </div>
      <NoxSelect
        value={String(feedTimeoutSeconds)}
        options={[
          { value: '15', label: `15 ${t.apSecondsUnit}` },
          { value: '30', label: `30 ${t.apSecondsUnit}` },
          { value: '45', label: `45 ${t.apSecondsUnit} (${t.apDefaultBadge})` },
          { value: '60', label: `60 ${t.apSecondsUnit}` },
          { value: '90', label: `90 ${t.apSecondsUnit}` },
          { value: '120', label: `120 ${t.apSecondsUnit}` },
        ]}
        onchange={(v) => onFeedTimeoutChange?.(Number(v) || 45)}
      />
    </div>
    <div class="pref-row" data-setting-id="appearance.moveHistoryToMore"><div class="pref-copy"><span class="pref-title">{t.apMoveHistoryToMore}</span></div><button type="button" role="switch" aria-checked={moveHistoryToMore} class="nox-switch" class:on={moveHistoryToMore} onclick={() => onMoveHistoryChange(!moveHistoryToMore)}></button></div>
  </div>

  <!-- 7. Display Group -->
  <div class="group-label">{t.apDisplaySection || 'Exibição'}</div>
  <div class="more-group-card">
    <div class="pref-row" data-setting-id="appearance.locale">
      <div class="pref-copy"><span class="pref-title">{t.apAppLanguage || 'Idioma do aplicativo'}</span><span class="pref-sub">{t.apLanguagesCountSub}</span></div>
      <NoxSelect
        value={locale}
        options={LOCALE_LIST.map((l) => ({ value: l.code, label: l.label }))}
        onchange={(v) => onLocaleChange(String(v) as LocaleCode)}
      />
    </div>
    <div class="pref-row" data-setting-id="appearance.uiScale" style="flex-wrap:wrap;gap:10px">
      <div class="pref-copy"><span class="pref-title">{t.apUiScale || 'Escala da interface'}</span><span class="pref-sub">{Math.round(effectiveUiScale * 100)}%</span></div>
      <NoxSelect
        value={uiScaleMode}
        options={[
          { value: 'auto', label: t.apAutoRecommended },
          { value: '100', label: '100%' },
          { value: '110', label: '110%' },
          { value: '125', label: '125%' },
          { value: '150', label: '150%' },
          { value: '175', label: '175%' },
          { value: '200', label: '200%' },
        ]}
        onchange={(v) => onUiScaleChange(String(v) as UiScaleMode)}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy">
        <span class="pref-title">{t.apDisplayProfile}</span>
        <span class="pref-sub">{t.apDisplayProfileSub}</span>
      </div>
      <NoxSelect
        value={displayProfile}
        options={[
          { value: 'default', label: t.apProfileDefault },
          { value: 'compact', label: t.apProfileCompact },
          { value: 'comfortable', label: t.apProfileComfortable },
          { value: 'wide', label: t.apProfileWide },
        ]}
        onchange={(v) => {
          displayProfile = String(v);
          save('ui.displayProfile', displayProfile);
          if (typeof document !== 'undefined') document.documentElement.dataset.displayProfile = displayProfile;
        }}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apDateFormat}</span></div>
      <NoxSelect
        value={dateFormat}
        options={[
          { value: '', label: t.apSystemDefault },
          { value: 'dd/MM/yy', label: 'DD/MM/AA' },
          { value: 'MM/dd/yy', label: 'MM/DD/AA' },
          { value: 'yyyy-MM-dd', label: 'AAAA-MM-DD' },
          { value: 'dd MMM yyyy', label: 'DD MMM AAAA' },
        ]}
        onchange={(v) => { dateFormat = String(v); save('ui.dateFormat', dateFormat); }}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apTimeFormat}</span></div>
      <NoxSelect
        value={timeFormat}
        options={[
          { value: 'FOLLOW_LANGUAGE', label: t.apFollowLanguage },
          { value: 'FOLLOW_SYSTEM', label: t.apFollowSystem },
          { value: 'HOURS_24', label: t.apHours24 },
          { value: 'HOURS_12', label: t.apHours12 },
        ]}
        onchange={(v) => { timeFormat = String(v); save('ui.timeFormat', timeFormat); }}
      />
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">{t.apRelativeTime}</span><span class="pref-sub">{t.apRelativeTimeSub}</span></div><button type="button" role="switch" aria-checked={relativeTime} class="nox-switch" class:on={relativeTime} onclick={() => { relativeTime = !relativeTime; save('ui.relativeTime', relativeTime); }}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">{t.apRenderDescImages}</span></div><button type="button" role="switch" aria-checked={renderDescImages} class="nox-switch" class:on={renderDescImages} onclick={() => { renderDescImages = !renderDescImages; save('ui.renderDescImages', renderDescImages); }}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">{t.apPanoramaCover}</span></div><button type="button" role="switch" aria-checked={panoramaCover} class="nox-switch" class:on={panoramaCover} onclick={() => { panoramaCover = !panoramaCover; save('ui.panoramaCover', panoramaCover); }}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">{t.apGroupUpdates}</span></div><button role="switch" aria-checked={groupUpdates} type="button" aria-label={t.apGroupUpdates} class="nox-switch" class:on={groupUpdates} onclick={() => { groupUpdates = !groupUpdates; save('ui.groupUpdates', groupUpdates); }}></button></div>
  </div>

  <!-- 8. Página de detalhes da obra & Nox Ambient (Adendo 01 §03/§04) -->
  <div class="group-label">{t.apDetailAndAmbient || 'Página de detalhes e Nox Ambient'}</div>
  <div class="more-group-card">
    <div class="pref-row" style="flex-wrap:wrap;gap:12px">
      <div class="pref-copy">
        <span class="pref-title">{t.apDetailStyle}</span>
        <span class="pref-sub">{t.apDetailStyleSub}</span>
      </div>
      <div class="seg-row">
        {#each [
          { id: 'nox', label: t.apStyleNox },
          { id: 'cinematic', label: t.apStyleCinematic },
          { id: 'centered', label: t.apStyleCentered },
          { id: 'compact', label: t.apStyleCompact },
        ] as st}
          <button
            type="button"
            class="chip"
            data-testid={`detail-style-${st.id}`}
            class:active={workDetailStyle === st.id}
            onclick={() => { workDetailStyle = st.id as any; save('ui.workDetailStyle', st.id); }}
          >{st.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row">
      <div class="pref-copy">
        <span class="pref-title">{t.apNoxAmbient}</span>
        <span class="pref-sub">{t.apNoxAmbientSub}</span>
      </div>
      <button role="switch" aria-checked={noxAmbientEnabled} type="button" aria-label={t.apNoxAmbient} data-testid="nox-ambient-toggle" class="nox-switch" class:on={noxAmbientEnabled} onclick={() => { noxAmbientEnabled = !noxAmbientEnabled; save('ui.noxAmbientEnabled', noxAmbientEnabled); }}></button>
    </div>
    {#if noxAmbientEnabled}
      <div class="pref-row" style="flex-wrap:wrap;gap:10px">
        <div class="pref-copy"><span class="pref-title">{t.apNoxAmbientIntensity}</span></div>
        <div class="seg-row">
          {#each [{ id: 'low', label: t.apLevelLow }, { id: 'medium', label: t.apLevelMedium }, { id: 'high', label: t.apLevelHigh }] as lv}
            <button type="button" class="chip" class:active={noxAmbientIntensity === lv.id} onclick={() => { noxAmbientIntensity = lv.id as any; save('ui.noxAmbientIntensity', lv.id); }}>{lv.label}</button>
          {/each}
        </div>
      </div>
    {/if}
    <div class="pref-row">
      <div class="pref-copy">
        <span class="pref-title">{t.apBigPicture}</span>
        <span class="pref-sub">{t.apBigPictureSub}</span>
      </div>
      <button role="switch" aria-checked={bigPictureMode} type="button" aria-label={t.apBigPicture} data-testid="big-picture-toggle" class="nox-switch" class:on={bigPictureMode} onclick={() => { bigPictureMode = !bigPictureMode; save('ui.bigPictureMode', bigPictureMode); }}></button>
    </div>
  </div>
  <div class="more-group-card" data-setting-id="appearance.defaultMedia">
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apDefaultLibMedia}</span><span class="pref-sub">{t.apDefaultLibMediaSub}</span></div>
      <NoxSelect
        value={lastUsedLibraryMedia}
        options={[
          ...(!hideMangas ? [{ value: 'Manga', label: t.manga }] : []),
          ...(!hideAnimes ? [{ value: 'Anime', label: t.anime }] : []),
          ...(!hideNovels ? [{ value: 'Novel', label: t.novel }] : []),
          ...(!hideStreaming ? [{ value: 'Streaming', label: t.streaming }] : []),
        ]}
        onchange={(v) => { lastUsedLibraryMedia = String(v); save('ui.lastUsedLibraryMedia', lastUsedLibraryMedia); }}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{t.apDefaultBrowseMedia}</span><span class="pref-sub">{t.apDefaultBrowseMediaSub}</span></div>
      <NoxSelect
        value={lastUsedBrowseMedia}
        options={[
          ...(!hideMangas ? [{ value: 'Manga', label: t.manga }] : []),
          ...(!hideAnimes ? [{ value: 'Anime', label: t.anime }] : []),
          ...(!hideNovels ? [{ value: 'Novel', label: t.novel }] : []),
          ...(!hideStreaming ? [{ value: 'Streaming', label: t.streaming }] : []),
        ]}
        onchange={(v) => { lastUsedBrowseMedia = String(v); save('ui.lastUsedBrowseMedia', lastUsedBrowseMedia); }}
      />
    </div>
  </div>
</div>

<style>
  .ap-wrap { display: flex; flex-direction: column; gap: 14px; }
  .group-label { font-size: 0.82rem; font-weight: 750; letter-spacing: 0.04em; text-transform: uppercase; color: var(--accent-text, var(--accent)); margin-top: 8px; padding-left: 4px; }
  .layout-cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(132px, 100%), 1fr)); gap: 10px; width: 100%; align-items: stretch; }
  .layout-card { position: relative; text-align: left; padding: 12px; border-radius: 16px; border: 1px solid var(--outline-variant); background: var(--surface-glass); color: var(--text); cursor: pointer; display: flex; flex-direction: column; gap: 8px; height: 100%; }
  .layout-card.selected { border-color: var(--accent); background: rgba(var(--primary-rgb), 0.24); box-shadow: 0 0 0 1px rgba(var(--accent-rgb), 0.4); }
  :global(.app.theme-light) .layout-card.selected {
    background: color-mix(in srgb, var(--primary) 12%, #ffffff);
    border-color: var(--primary);
    color: #160d26;
    box-shadow: 0 0 0 1px rgba(var(--primary-rgb), 0.35);
  }
  :global(.app.theme-light) .layout-card.selected .lc-desc {
    color: #4b3b6b;
  }
  :global(.app.theme-light) .selected-dot {
    background: var(--primary);
    color: var(--on-primary);
  }
  .mini-screen { height: 92px; min-height: 92px; max-height: 92px; overflow: hidden; flex-shrink: 0; width: 100%; border-radius: 10px; background: #000; border: 1px solid rgba(255,255,255,0.12); padding: 6px; display: flex; flex-direction: column; gap: 5px; }
  .mini-top { height: 8px; width: 55%; border-radius: 4px; background: rgba(var(--primary-rgb), 0.55); margin: 0 auto; }
  .mini-top.wide { width: 92%; }
  .mini-top.left { width: 42%; margin: 0; }
  .mini-top.banner { width: 100%; height: 14px; background: linear-gradient(90deg, rgba(var(--primary-rgb), 0.75), rgba(var(--accent-rgb), 0.35)); }
  .mini-body-row { flex: 1; display: flex; gap: 5px; min-height: 0; }
  .mini-rail { width: 12px; border-radius: 5px; background: rgba(var(--accent-rgb), 0.5); }
  .mini-screen > .mini-tadami { flex: 1; display: flex; gap: 6px; align-items: stretch; min-height: 0; }
  .mini-hero-cover { width: 32%; min-height: 100%; border-radius: 4px; background: linear-gradient(145deg, rgba(var(--primary-rgb), 0.85), rgba(var(--primary-rgb), 0.32)); }
  .mini-lines { flex: 1; display: flex; flex-direction: column; justify-content: center; gap: 5px; }
  .mini-lines span { height: 6px; border-radius: 3px; background: rgba(196,181,253,0.42); }
  .mini-lines span:last-child { width: 65%; }
  .mini-grid { flex: 1; display: grid; gap: 4px; }
  .mini-cover { border-radius: 3px; background: linear-gradient(145deg, rgba(var(--primary-rgb), 0.55), #1e0f34); }
  .mini-cover.badge { position: relative; }
  .mini-cover.badge::after { content: ''; position: absolute; top: 2px; right: 2px; width: 6px; height: 4px; border-radius: 2px; background: rgba(var(--accent-rgb), 0.8); }
  .mini-dock { height: 9px; border-radius: 2px; background: rgba(var(--accent-rgb), 0.55); }
  .mini-dock.pill { width: 72%; margin: 0 auto; border-radius: 999px; }
  .mini-dock.flat { width: 100%; height: 7px; border-radius: 3px; background: rgba(var(--primary-rgb), 0.65); }
  .mini-dock.m3 { width: 100%; height: 10px; border-radius: 4px; background: rgba(196,181,253,0.35); }
  .lc-name { font-weight: 700; font-size: 0.96rem; }
  .lc-desc { font-size: 0.76rem; color: var(--text-dim); line-height: 1.3; }
  .selected-dot { position: absolute; top: 8px; right: 10px; width: 22px; height: 22px; border-radius: 50%; background: var(--accent); color: var(--on-accent); font-size: 0.8rem; font-weight: 900; display: flex; align-items: center; justify-content: center; }
  .palette-head-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-top: 8px; }
  .palette-search { width: min(200px, 100%); padding: 6px 12px; font-size: var(--type-body-sm); border-radius: var(--radius-pill); }
  .theme-strip { display: grid; grid-template-columns: repeat(auto-fill, minmax(126px, 1fr)); gap: 10px; max-height: 360px; overflow-y: auto; padding: 2px; }
  .theme-card { padding: 8px; border-radius: 14px; border: 2px solid var(--outline-variant); background: var(--surface-glass); color: var(--text); cursor: pointer; display: flex; flex-direction: column; gap: 6px; align-items: center; transition: border-color 220ms cubic-bezier(0.2, 0, 0, 1), box-shadow 220ms ease, transform 140ms ease; }
  .theme-card:active { transform: scale(0.965); }
  .theme-card.selected { border-color: var(--primary); box-shadow: 0 0 0 1px var(--active-color); }
  .tp-preview { width: 100%; height: 82px; border-radius: 11px; border: 2px solid; padding: 6px; display: flex; flex-direction: column; justify-content: space-between; gap: 5px; overflow: hidden; }
  .tp-swatches { flex: 1; display: grid; grid-template-columns: repeat(3, 1fr); gap: 4px; min-height: 0; }
  .tp-swatches span { border-radius: 5px; display: block; }
  .tp-bottom-bar { height: 18px; border-radius: 6px; padding: 0 6px; display: flex; align-items: center; gap: 5px; }
  .tp-dot { width: 9px; height: 9px; border-radius: 50%; flex-shrink: 0; }
  .tp-pill { flex: 1; height: 6px; border-radius: 999px; background: currentColor; opacity: 0.35; }
  .tp-name { font-size: var(--type-label-sm); font-weight: 600; text-align: center; line-height: 1.25; }
  .ambient-preview { position: relative; overflow: hidden; background: radial-gradient(circle at 50% 45%, #1e1038, #07040e 85%); }
  .color-custom-card { padding: 16px; gap: 14px; }
  .color-custom-intro { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
  .color-columns { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr)); gap: 12px; }
  .color-block { display: flex; flex-direction: column; gap: 10px; padding: 14px; border-radius: 14px; background: var(--surface-container); border: 1px solid var(--outline-variant); }
  .color-block-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
  .color-block-title { font-size: 0.76rem; font-weight: 800; letter-spacing: 0.06em; color: var(--text-muted); }
  .color-hex-chip { display: inline-flex; align-items: center; gap: 6px; padding: 3px 9px; border-radius: 999px; font-family: var(--font-mono); font-size: 0.74rem; font-weight: 600; color: var(--text); background: var(--surface-high); border: 1px solid var(--outline-variant); }
  .color-dot { width: 10px; height: 10px; border-radius: 50%; border: 1px solid rgba(255,255,255,0.28); flex-shrink: 0; }
  .color-controls-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  .color-picker-wrap { position: relative; display: inline-flex; width: 34px; height: 34px; border-radius: 10px; overflow: hidden; border: 1px solid var(--outline-variant); cursor: pointer; flex-shrink: 0; }
  .color-picker-input { width: 46px; height: 46px; padding: 0; border: none; background: transparent; cursor: pointer; margin: -6px; }
  .hex-input { width: 108px; height: 34px; padding: 4px 10px; font-family: var(--font-mono); font-size: 0.84rem; text-transform: uppercase; }
  .color-field-error { font-size: 0.78rem; color: var(--error); }
  .color-preview-box { display: flex; flex-direction: column; gap: 12px; padding: 14px; border-radius: 14px; background: var(--pv-bg); border: 1px solid rgba(var(--pv-pri-rgb), 0.4); color: var(--pv-text); }
  .color-preview-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
  .color-preview-bg-tag { font-size: 0.74rem; color: var(--pv-dim); font-family: var(--font-mono); }
  .color-preview-stage { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
  .pv-btn-primary { border: none; border-radius: 999px; padding: 7px 15px; font-size: 0.82rem; font-weight: 700; background: var(--pv-pri); color: var(--pv-on-pri); }
  .pv-btn-secondary { border: none; border-radius: 999px; padding: 7px 15px; font-size: 0.82rem; font-weight: 700; background: var(--pv-sec); color: var(--pv-on-sec); }
  .pv-chip { padding: 5px 11px; border-radius: 999px; font-size: 0.78rem; font-weight: 600; background: rgba(var(--pv-pri-rgb), 0.28); border: 1px solid var(--pv-pri); color: var(--pv-sec); }
  .pv-badge { display: inline-flex; align-items: center; justify-content: center; min-width: 24px; height: 20px; padding: 0 7px; border-radius: 999px; font-size: 0.74rem; font-weight: 800; background: var(--pv-sec); color: var(--pv-on-sec); }
  .pv-section-title { font-size: 0.76rem; font-weight: 800; letter-spacing: 0.05em; color: var(--pv-sec); }
  .pv-progress-track { width: 100%; height: 6px; border-radius: 999px; background: rgba(var(--pv-pri-rgb), 0.2); overflow: hidden; }
  .pv-progress-fill { width: 64%; height: 100%; border-radius: 999px; background: linear-gradient(90deg, var(--pv-pri), var(--pv-sec)); }
  .wcag-row { display: flex; flex-wrap: wrap; gap: 6px; }
  .wcag-pill { font-size: 0.73rem; font-weight: 600; padding: 3px 9px; border-radius: 999px; border: 1px solid var(--outline-variant); color: var(--pv-dim); background: rgba(255,255,255,0.04); font-variant-numeric: tabular-nums; }
  .wcag-pill.ok { border-color: rgba(52, 211, 153, 0.45); color: var(--ok); background: rgba(6, 78, 59, 0.22); }
  .wcag-pill.warn { border-color: rgba(251, 113, 133, 0.6); color: var(--error); background: rgba(94, 17, 37, 0.3); }
  .contrast-alert { font-size: 0.8rem; line-height: 1.45; padding: 9px 12px; border-radius: 10px; border: 1px solid rgba(251, 113, 133, 0.58); background: rgba(94, 17, 37, 0.35); color: var(--on-error-container); }
  .swatch-row { display: flex; gap: 8px; flex-wrap: wrap; }
  .swatch { width: 28px; height: 28px; border-radius: 50%; border: 2px solid transparent; cursor: pointer; }
  .swatch.active { border-color: #fff; transform: scale(1.12); box-shadow: 0 0 0 2px var(--primary); }
  .bg-strip { display: grid; grid-template-columns: repeat(auto-fill, minmax(140px, 1fr)); gap: 10px; }
  .bg-card { padding: 6px; border-radius: 12px; border: 1px solid var(--outline-variant); background: var(--surface-glass); color: var(--text); font-size: 0.78rem; font-weight: 600; cursor: pointer; display: flex; flex-direction: column; gap: 6px; align-items: center; }
  .bg-card.selected { border-color: var(--accent); box-shadow: 0 0 0 1px var(--accent); }
  .bg-swatch { width: 100%; height: 56px; border-radius: 8px; }
  .seg-row { display: flex; gap: 6px; flex-wrap: wrap; }
</style>
