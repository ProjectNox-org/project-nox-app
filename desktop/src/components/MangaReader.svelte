<script lang="ts">
  import { untrack } from 'svelte';
  import { invoke } from '@tauri-apps/api/core';
  import { SvelteMap } from 'svelte/reactivity';
  import type { ReaderFitMode, ReaderMode } from '../lib/types';
  import { toFriendlyError, type FriendlyError } from '../lib/errors';
  import {
    DEFAULT_TELEMETRY,
    parseTelemetry,
    recordMangaPageDuration,
    estimateMangaRemainingMin,
    computeAdaptivePrefetchCount,
  } from '../lib/readingTelemetry';
  import { getCachedSmartCache } from '../lib/smartCache';
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';

  interface PageSlice {
    url: string;
    width: number;
    height: number;
  }

  interface PageItem {
    index: number;
    url: string;
    imageUrl?: string;
    dataUrl?: string;
    width?: number;
    height?: number;
    slices?: PageSlice[];
  }

  interface Props {
    title: string;
    chapterName: string;
    pkgName: string;
    sourceId: string;
    pages: PageItem[];
    initialIndex?: number;
    initialMode?: ReaderMode;
    initialFit?: ReaderFitMode;
    initialWidthPct?: number;
    preloadPages?: number;
    nextChapterName?: string;
    onClose: () => void;
    onPageChange?: (pageIndex: number) => void;
    onModeChange?: (mode: ReaderMode, fit: ReaderFitMode, widthPct: number) => void;
    onOpenWebView?: () => void;
    onOpenNextChapter?: () => void;
    onPrewarmNextChapter?: () => void;
  }

  let {
    title,
    chapterName,
    pkgName,
    sourceId,
    pages,
    initialIndex = 0,
    initialMode = 'webtoon',
    initialFit = 'auto',
    initialWidthPct = 78,
    preloadPages = 4,
    nextChapterName = '',
    onClose,
    onPageChange,
    onModeChange,
    onOpenWebView,
    onOpenNextChapter,
    onPrewarmNextChapter,
  }: Props = $props();

  let mode = $state<ReaderMode>(initialMode);
  let fit = $state<ReaderFitMode>(initialFit);
  let widthPct = $state(initialWidthPct);
  let currentIndex = $state(Math.max(0, Math.min(initialIndex, Math.max(0, pages.length - 1))));
  let zoom = $state(1);
  let panX = $state(0);
  let panY = $state(0);
  let brightness = $state(100);
  let contrast = $state(100);
  let saturate = $state(100);
  let grayscale = $state(false);
  let invertedColors = $state(false);
  let readerBgTheme = $state('black');
  let webtoonSidePad = $state(0);
  let showPageNumberPref = $state(true);
  let mouseWheelStep = $state(120);
  let showTranslationsPref = $state(true);
  let customBrightness = $state(false);
  let customBrightnessValue = $state(0);
  let colorFilter = $state(false);
  let colorFilterValue = $state(0);
  let colorFilterMode = $state(0);
  let levelsWhitePoint = $state(0);
  let levelsMidtoneGamma = $state(0);
  let levelsBlackPoint = $state(0);
  let imageSharpening = $state(0);
  let imageDenoise = $state(0);
  let imageAdaptiveBinarization = $state(0);
  let verticalNavigator = $state<string[]>(['rtl', 'ltr', 'vertical_paged', 'webtoon', 'double_page']);
  let seekbarPos = $state<'VERTICAL_RIGHT' | 'HORIZONTAL_BOTTOM'>('VERTICAL_RIGHT');
  let verticalNavOnLeft = $state(false);
  let webtoonVerticalNav = $state(true);
  let webtoonVerticalNavOnLeft = $state(false);
  let hardwareBitmapThreshold = $state(16000);
  let alwaysDecodeLongStripWithSSIV = $state(false);
  let verticalNavHeight = $state(100);
  let autoScrollSpeed = $state(60);
  let autoScrolling = $state(false);
  let hideThreshold = $state<'HIGHEST' | 'HIGH' | 'LOW' | 'LOWEST'>('LOW');
  let longTap = $state(true);
  let volumeKeys = $state(false);
  let volumeKeysInverted = $state(false);
  let pagerNavMode = $state('default');
  let webtoonNavMode = $state('default');
  let pagerTapInvert = $state('NONE');
  let webtoonTapInvert = $state('NONE');
  let navOverlayNewUser = $state(true);
  let navOverlayOnStart = $state(false);
  let navOverlaySeen = $state(false);
  let navOverlayVisible = $state(false);
  let reducedImageCache = $state(false);
  let lowConcurrency = $state(false);
  // R13 Adendo 01 §12: page bookmarks, border crop toggle, double-page split, cache-busting retry
  let pageBookmarks = $state<Record<string, number[]>>({});
  let cropBorders = $state(false);
  let cropMarginsCache = new SvelteMap<string, { topPct: number; rightPct: number; bottomPct: number; leftPct: number; hasCrop: boolean }>();
  const cropInFlight = new Set<string>();
  let splitDoublePages = $state(false);
  let splitHalf = $state<0 | 1>(0);
  let retryNonces = new SvelteMap<number, number>();
  // ADENDO 01 §06: reading telemetry EMA, adaptive prefetch, focus mode, next-chapter prewarm
  let telemetry = $state(DEFAULT_TELEMETRY);
  let lastTimedIdx = -1;
  let pageEnteredAt = Date.now();
  let pendingTelemetry: typeof DEFAULT_TELEMETRY | null = null;
  let telemetrySaveTimer: ReturnType<typeof setTimeout> | null = null;
  let prewarmedNext = false;
  let focusMode = $state(false);
  const etaMinutes = $derived(estimateMangaRemainingMin(Math.max(0, pages.length - currentIndex - 1), telemetry.mangaSecPerPage));
  const adaptiveAhead = $derived(computeAdaptivePrefetchCount(telemetry.mangaSecPerPage, getCachedSmartCache().recommendedPrefetchPages || preloadPages || 4));
  const bmKey = $derived(`${pkgName}:${sourceId}:${title}:${chapterName}`);
  const currentBookmarks = $derived(pageBookmarks[bmKey] ?? []);

  $effect(() => {
    invoke<string | null>('get_app_setting', { key: 'reader.telemetry.v1' })
      .then((raw) => { if (raw) telemetry = parseTelemetry(raw); })
      .catch(() => {});
    invoke<string | null>('get_app_setting', { key: 'reader.focusMode' })
      .then((raw) => { if (raw) focusMode = raw === 'true'; })
      .catch(() => {});
  });

  function flushTelemetry() {
    if (telemetrySaveTimer) {
      clearTimeout(telemetrySaveTimer);
      telemetrySaveTimer = null;
    }
    if (pendingTelemetry) {
      const toSave = pendingTelemetry;
      pendingTelemetry = null;
      invoke('set_app_setting', { key: 'reader.telemetry.v1', valueJson: JSON.stringify(toSave) }).catch(() => {});
    }
  }

  $effect(() => {
    const idx = currentIndex;
    const now = Date.now();
    if (lastTimedIdx >= 0 && lastTimedIdx !== idx) {
      const sec = (now - pageEnteredAt) / 1000;
      const currentTel = untrack(() => telemetry);
      const next = recordMangaPageDuration(currentTel, sec);
      if (next !== currentTel) {
        telemetry = next;
        pendingTelemetry = next;
        if (!telemetrySaveTimer) {
          telemetrySaveTimer = setTimeout(flushTelemetry, 2500);
        }
      }
    }
    lastTimedIdx = idx;
    pageEnteredAt = now;
    if (!prewarmedNext && onPrewarmNextChapter && pages.length > 0 && idx >= Math.floor(pages.length * 0.8)) {
      prewarmedNext = true;
      onPrewarmNextChapter();
    }
  });

  function requestCropMargins(url: string | undefined) {
    if (!cropBorders || !url || !url.startsWith('http://127.0.0.1:')) return;
    if (cropMarginsCache.has(url) || cropInFlight.has(url)) return;
    cropInFlight.add(url);
    invoke<{ topPct: number; rightPct: number; bottomPct: number; leftPct: number; hasCrop: boolean }>('detect_page_crop_margins', { pageUrl: url })
      .then((res) => {
        if (res && typeof res.leftPct === 'number') {
          cropMarginsCache.set(url, res);
        }
      })
      .catch(() => {})
      .finally(() => {
        cropInFlight.delete(url);
      });
  }

  function cropStyleFor(url: string | undefined): string {
    if (!cropBorders || !url) return '';
    const m = cropMarginsCache.get(url);
    if (!m || !m.hasCrop) return '';
    const remainW = Math.max(0.64, 1 - (m.leftPct + m.rightPct) / 100);
    const scale = Math.min(1.32, 1 / remainW);
    return `clip-path: inset(${m.topPct}% ${m.rightPct}% ${m.bottomPct}% ${m.leftPct}%); transform: scale(${scale.toFixed(3)}); transform-origin: center;`;
  }
  const isCurrentPageBookmarked = $derived(currentBookmarks.includes(currentIndex));
  function isWideSpread(idx: number): boolean {
    const d = pageDims.get(idx);
    return Boolean(d && d.width > 0 && d.height > 0 && d.width > d.height * 1.15);
  }
  let hudVisible = $state(true);
  let settingsOpen = $state(false);
  const TARGET_LANGUAGES = [
    { value: 'pt-BR', label: 'Português (BR)' },
    { value: 'pt', label: 'Português (PT)' },
    { value: 'en', label: 'Inglês' },
    { value: 'es', label: 'Espanhol' },
    { value: 'fr', label: 'Francês' },
    { value: 'de', label: 'Alemão' },
    { value: 'it', label: 'Italiano' },
    { value: 'ja', label: 'Japonês' },
    { value: 'ko', label: 'Coreano' },
    { value: 'zh', label: 'Chinês' },
    { value: 'ru', label: 'Russo' },
    { value: 'ar', label: 'Árabe (RTL)' },
    { value: 'id', label: 'Indonésio' },
    { value: 'tr', label: 'Turco' },
    { value: 'vi', label: 'Vietnamita' },
    { value: 'pl', label: 'Polonês' },
  ];

  function mapEngineOrdinalToProvider(engine: number): string {
    switch (engine) {
      case 0: return 'offline';
      case 1: return 'google_free';
      case 2: return 'gemini';
      case 3: return 'groq';
      case 4: return 'deepl';
      case 5: return 'azure';
      case 6: return 'deepseek';
      case 7: return 'libretranslate';
      case 8: return 'custom';
      case 9: return 'mymemory';
      case 10: return 'google_free';
      case 11: return 'grok';
      case 12: return 'openrouter';
      case 13: return 'openai';
      case 14: return 'anthropic';
      default: return 'google_free';
    }
  }

  function mapFallbackOrdinalToProvider(engine: number): string {
    switch (engine) {
      case 0: return 'none';
      case 1: return 'offline';
      case 2: return 'google_free';
      case 3: return 'mymemory';
      default: return 'offline';
    }
  }

  function parseGlossaryJson(raw: string): Record<string, string> {
    if (!raw || !raw.trim()) return {};
    try {
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
      const out: Record<string, string> = {};
      for (const [k, v] of Object.entries(parsed)) {
        if (k.trim() && v !== undefined && v !== null) out[k] = String(v);
      }
      return out;
    } catch {
      return {};
    }
  }

  let ocrOpen = $state(false);
  let ocrBusy = $state(false);
  let ocrMsg = $state('');
  let ocrTargetLang = $state('pt-BR');
  let ocrSourceLang = $state('auto');
  let ocrProvider = $state('google_free');
  let ocrForceTranslate = $state(false);
  let ocrGlossaryJson = $state('{}');
  let ocrTranslationEngine = $state(10);
  let ocrFallbackEngine = $state(1);
  let ocrTemperature = $state('0.3');
  let ocrMaxOutputTokens = $state('8192');
  let ocrStrictOfflineMode = $state(false);
  let ocrAllowPaidKeyFallback = $state(false);
  let ocrKeepStylizedOriginal = $state(true);
  let ocrFontPerBalloonType = $state(true);
  let ocrBlendLetteringIntoArt = $state(false);
  let ocrBalloonContourFitting = $state(true);
  let ocrHybridInpainting = $state(true);
  let ocrTranslationFont = $state(3);
  let ocrSaveInCbz = $state(false);
  let ocrLiveTranslateOnline = $state(false);
  let ocrLiveWholeChapter = $state(false);
  let ocrSkippedSameLang = $state(false);
  let ocrRegions = $state<Array<{ x: number; y: number; w: number; h: number; sourceText: string; translatedText: string; confidence?: number; isVertical?: boolean }>>([]);
  let translatedPages = $state<Record<number, string>>({});
  let fullscreen = $state(false);

  async function runOcrAndTranslateCurrent(forceOverride = false) {
    const src = imgCache.get(currentIndex);
    if (!src) {
      ocrMsg = 'Aguarde o carregamento da página atual.';
      return;
    }
    const useForce = forceOverride || ocrForceTranslate;
    ocrSkippedSameLang = false;
    ocrBusy = true;
    ocrMsg = 'Executando PP-OCRv6 local...';
    try {
      const regions = await invoke<typeof ocrRegions>('ocr_recognize_page', {
        imageBase64: src,
        isRtl: mode === 'rtl',
      });
      ocrRegions = regions;
      if (regions.length === 0) {
        ocrMsg = 'Nenhum balão de texto detectado nesta página.';
        return;
      }
      const joined = regions.map((r) => r.sourceText).join(' ');
      const verdict = await invoke<{ decision: string; detectedLang: string }>('ocr_detect_language', {
        sampleText: joined,
        targetLang: ocrTargetLang,
        hintLang: ocrSourceLang !== 'auto' ? ocrSourceLang : null,
        forceTranslate: useForce,
      });
      if (verdict.decision === 'SKIPPED_SAME_LANGUAGE' && !useForce) {
        ocrSkippedSameLang = true;
        ocrMsg = `Conteúdo já está em ${verdict.detectedLang}. Tradução dispensada.`;
        return;
      }
      if (ocrStrictOfflineMode || ocrProvider === 'offline') {
        ocrRegions = regions.map((r) => ({ ...r, translatedText: r.sourceText }));
        ocrMsg = `${ocrRegions.length} ${ocrRegions.length === 1 ? 'balão detectado' : 'balões detectados'} localmente. Tradução online bloqueada (modo offline).`;
        return;
      }
      ocrMsg = `Traduzindo ${regions.length} ${regions.length === 1 ? 'trecho' : 'trechos'}...`;
      const tr = await invoke<{ providerUsed: string; translations: string[] }>('ocr_translate_batch', {
        request: {
          texts: regions.map((r) => r.sourceText),
          sourceLang: ocrSourceLang !== 'auto' ? ocrSourceLang : (verdict.detectedLang || 'auto'),
          targetLang: ocrTargetLang,
          providerId: ocrProvider,
          glossary: parseGlossaryJson(ocrGlossaryJson),
        },
        prefs: {
          temperature: Number(ocrTemperature) || 0.3,
          maxOutputTokens: Number(ocrMaxOutputTokens) || 8192,
          fallbackEngine: mapFallbackOrdinalToProvider(ocrFallbackEngine),
          strictOfflineMode: ocrStrictOfflineMode,
          allowPaidKeyFallback: ocrAllowPaidKeyFallback,
          glossary: parseGlossaryJson(ocrGlossaryJson),
        },
      });
      ocrRegions = regions.map((r, i) => ({
        ...r,
        translatedText: tr.translations[i] ?? r.sourceText,
      }));
      const provLabel =
        tr.providerUsed === 'mymemory_rescue' || tr.providerUsed === 'ultra_mymemory_rescue'
          ? 'MyMemory (fallback gratuito)'
          : tr.providerUsed === 'google_free'
            ? 'Google Free (Ultra)'
            : tr.providerUsed === 'mymemory'
              ? 'MyMemory'
              : tr.providerUsed;
      ocrMsg = `${ocrRegions.length} ${ocrRegions.length === 1 ? 'trecho traduzido' : 'trechos traduzidos'} via ${provLabel}. Revise ou aplique na página.`;
    } catch (e) {
      ocrMsg = typeof e === 'string' ? e : 'Erro no OCR/tradução local.';
    } finally {
      ocrBusy = false;
    }
  }

  async function applyRenderedPage() {
    const src = imgCache.get(currentIndex);
    if (!src || ocrRegions.length === 0) return;
    ocrBusy = true;
    try {
      const renderedB64 = await invoke<string>('ocr_render_page', {
        imageBase64: src,
        regions: ocrRegions,
        useArabicFont: ocrTargetLang.startsWith('ar'),
        options: {
          keepStylizedOriginal: ocrKeepStylizedOriginal,
          fontPerBalloonType: ocrFontPerBalloonType,
          blendLetteringIntoArt: ocrBlendLetteringIntoArt,
          balloonContourFitting: ocrBalloonContourFitting,
          hybridInpainting: ocrHybridInpainting,
          fontPreset: ocrTranslationFont,
        },
      });
      translatedPages = { ...translatedPages, [currentIndex]: `data:image/png;base64,${renderedB64}` };
      ocrMsg = 'Página traduzida aplicada! Você pode reverter a qualquer momento.';
    } catch (e) {
      ocrMsg = typeof e === 'string' ? e : 'Falha ao renderizar balões.';
    } finally {
      ocrBusy = false;
    }
  }

  async function exportCurrentCbz() {
    const entries: Array<[string, string]> = [];
    for (let i = 0; i < pages.length; i++) {
      const dataUrl = translatedPages[i] || imgCache.get(i);
      if (!dataUrl) continue;
      entries.push([`page_${String(i + 1).padStart(3, '0')}.png`, dataUrl]);
    }
    if (entries.length === 0) {
      ocrMsg = 'Carregue ou traduza ao menos uma página antes de exportar.';
      return;
    }
    const safeTitle = title.replace(/[^a-zA-Z0-9_-]+/g, '_').slice(0, 48) || 'nox_chapter';
    const fileName = `${safeTitle}_traduzido.cbz`;
    ocrBusy = true;
    try {
      const res = await invoke<{ bytes: number; path: string }>('ocr_export_cbz_managed', { pages: entries, fileName });
      ocrMsg = `CBZ exportado (${Math.round(res.bytes / 1024)} KB) em ${res.path}`;
    } catch (e) {
      ocrMsg = typeof e === 'string' ? e : 'Falha ao exportar CBZ.';
    } finally {
      ocrBusy = false;
    }
  }

  // Chapters/pages kept behind the current page in memory to bound RAM & DOM usage.
  const KEEP_BEHIND = 2;

  // Fine-grained reactive SvelteMap caches so loading 1 page never re-renders all sibling pages!
  let imgCache = new SvelteMap<number, string>();
  let pageSlices = new SvelteMap<number, PageSlice[]>();
  let pageDims = new SvelteMap<number, { width: number; height: number }>();
  let imgErrors = new SvelteMap<number, FriendlyError>();
  let loadingSet = new SvelteMap<number, boolean>();
  let naturalRatios = new SvelteMap<number, number>();
  let pageHeights = new Map<number, number>();
  let slotHeights: number[] = [];
  let slotOffsets: number[] = [];
  let offsetsDirty = true;
  let lastStackWidth = 0;
  let ownedBlobUrls = new Set<string>();
  let inFlight = new Set<number>();
  const decodedImages = new Map<string, HTMLImageElement>();
  let readerRootEl: HTMLElement | undefined = $state();
  let scrollEl: HTMLElement | undefined = $state();
  let scrollingActive = $state(false);
  let cropFetchTimer: ReturnType<typeof setTimeout> | null = null;
  let scrollRafId = 0;
  let scrollIdleTimer: ReturnType<typeof setTimeout> | null = null;
  let pendingScrollTop = 0;
  let pageChangeTimer: ReturnType<typeof setTimeout> | null = null;
  let pendingReportIdx: number | null = null;
  let lastReportedIdx = -1;
  let dragging = false;
  let dragStartX = 0;
  let dragStartY = 0;
  let clickStartX = 0;
  let clickStartY = 0;
  let clickStartTime = 0;
  let hideTimer: ReturnType<typeof setTimeout> | null = null;
  let clickToggleTimer: ReturnType<typeof setTimeout> | null = null;
  let longTapTimer: ReturnType<typeof setTimeout> | null = null;
  let navOverlayTimer: ReturnType<typeof setTimeout> | null = null;
  let longTapTriggered = false;
  let autoScrollRaf = 0;
  let autoScrollLastMs = 0;
  let lastScrollTop = 0;
  let scrollDeltaAcc = 0;
  let navOverlayEvaluated = false;

  function flushPageChange() {
    flushTelemetry();
    if (pageChangeTimer) {
      clearTimeout(pageChangeTimer);
      pageChangeTimer = null;
    }
    if (pendingReportIdx !== null && pendingReportIdx !== lastReportedIdx) {
      lastReportedIdx = pendingReportIdx;
      const toSend = pendingReportIdx;
      pendingReportIdx = null;
      onPageChange?.(toSend);
    } else {
      pendingReportIdx = null;
    }
  }

  function schedulePageChange(idx: number) {
    if (idx === lastReportedIdx) return;
    pendingReportIdx = idx;
    if (pageChangeTimer) clearTimeout(pageChangeTimer);
    pageChangeTimer = setTimeout(() => {
      pageChangeTimer = null;
      flushPageChange();
    }, 1500);
  }

  function handleClose() {
    flushPageChange();
    onClose();
  }

  function preDecodeUrl(url: string, urgent = false) {
    if (!url || url.startsWith('data:')) return;
    if (decodedImages.has(url)) {
      const existing = decodedImages.get(url)!;
      decodedImages.delete(url);
      decodedImages.set(url, existing);
      return;
    }
    if (scrollingActive && !urgent) return;
    const isLite = typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true';
    const maxDecoded = reducedImageCache || isLite ? 8 : 10;
    while (decodedImages.size >= maxDecoded) {
      const oldestKey = decodedImages.keys().next().value;
      if (oldestKey === undefined) break;
      decodedImages.delete(oldestKey);
    }
    try {
      const im = new Image();
      im.decoding = 'async';
      im.src = url;
      decodedImages.set(url, im);
      if (typeof im.decode === 'function') {
        im.decode().catch(() => {
          decodedImages.delete(url);
        });
      }
    } catch {}
  }

  function estimateSlotHeight(idx: number): number {
    const measured = pageHeights.get(idx);
    if (measured && measured > 40) return measured;
    const p = pages[idx];
    const dims = pageDims.get(idx) ?? (p?.width && p?.height ? { width: p.width, height: p.height } : null);
    const refW = lastStackWidth > 120 ? lastStackWidth : 800;
    if (dims && dims.width > 0 && dims.height > 0) {
      return Math.max(120, Math.round((dims.height / dims.width) * refW)) + (mode !== 'webtoon' ? 18 : 0);
    }
    return 960;
  }

  function rebuildOffsetsIfNeeded() {
    if (!offsetsDirty && slotOffsets.length === pages.length) return;
    const nextH = new Array<number>(pages.length);
    const nextOff = new Array<number>(pages.length);
    let acc = 0;
    for (let i = 0; i < pages.length; i++) {
      nextOff[i] = acc;
      const h = estimateSlotHeight(i);
      nextH[i] = h;
      acc += h;
    }
    slotHeights = nextH;
    slotOffsets = nextOff;
    offsetsDirty = false;
  }

  function binarySearchPage(yPos: number): number {
    const n = slotOffsets.length;
    if (n <= 1) return 0;
    let lo = 0;
    let hi = n - 1;
    let ans = 0;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      if (slotOffsets[mid] <= yPos) {
        ans = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    return ans;
  }

  function slotStyleFor(idx: number): string {
    const p = pages[idx];
    const dims = pageDims.get(idx) ?? (p?.width && p?.height ? { width: p.width, height: p.height } : null);
    const estH = estimateSlotHeight(idx);
    if (dims && dims.width > 0 && dims.height > 0) {
      return `aspect-ratio:${dims.width} / ${dims.height};contain-intrinsic-size:auto ${estH}px;`;
    }
    return `contain-intrinsic-size:auto ${estH}px;`;
  }

  // Hydrate static dimensions/slices/URLs provided directly by open_offline_chapter_refs (zero IPC,
  // zero mount-time decode storm!). Only current page + next page are pre-decoded by the prefetch effect.
  $effect(() => {
    const list = pages;
    untrack(() => {
      for (let i = 0; i < list.length; i++) {
        const p = list[i];
        if (p.width && p.height && !pageDims.has(i)) {
          pageDims.set(i, { width: p.width, height: p.height });
          naturalRatios.set(i, p.height / p.width);
        }
        if (p.slices?.length && !pageSlices.has(i)) {
          pageSlices.set(i, p.slices);
        }
        if (p.dataUrl && !imgCache.has(i)) {
          imgCache.set(i, p.dataUrl);
        }
      }
      offsetsDirty = true;
    });
  });

  $effect(() => {
    return () => {
      flushPageChange();
      if (hideTimer) clearTimeout(hideTimer);
      if (clickToggleTimer) clearTimeout(clickToggleTimer);
      if (longTapTimer) clearTimeout(longTapTimer);
      if (navOverlayTimer) clearTimeout(navOverlayTimer);
      if (scrollIdleTimer) clearTimeout(scrollIdleTimer);
      if (cropFetchTimer) clearTimeout(cropFetchTimer);
      if (telemetrySaveTimer) clearTimeout(telemetrySaveTimer);
      if (pageChangeTimer) clearTimeout(pageChangeTimer);
      if (scrollRafId) cancelAnimationFrame(scrollRafId);
      if (autoScrollRaf) cancelAnimationFrame(autoScrollRaf);
      for (const k of Array.from(imgCache.keys())) {
        releaseCachedPage(k);
      }
      pageHeights.clear();
      pageSlices.clear();
      pageDims.clear();
      cropMarginsCache.clear();
      decodedImages.clear();
      ownedBlobUrls.clear();
      invoke('trim_reader_ram_cache').catch(() => {});
    };
  });

  const COLOR_BLEND_MODES = ['normal', 'multiply', 'screen', 'overlay', 'lighten', 'darken'] as const;
  const HIDE_THRESHOLD_PX: Record<string, number> = { HIGHEST: 5, HIGH: 13, LOW: 31, LOWEST: 47 };

  const isContinuous = $derived(mode === 'webtoon' || mode === 'vertical_paged');
  const activeNavMode = $derived(isContinuous ? webtoonNavMode : pagerNavMode);
  const activeTapInvert = $derived(isContinuous ? webtoonTapInvert : pagerTapInvert);
  const showVerticalNav = $derived(
    seekbarPos === 'VERTICAL_RIGHT'
    && (mode === 'webtoon' ? webtoonVerticalNav : true)
    && Array.isArray(verticalNavigator)
    && verticalNavigator.includes(mode)
    && pages.length > 1
  );
  const activeVerticalNavOnLeft = $derived(mode === 'webtoon' ? webtoonVerticalNavOnLeft : verticalNavOnLeft);
  const readerStageBg = $derived(
    readerBgTheme === 'white' ? '#ffffff'
    : readerBgTheme === 'gray' ? '#202124'
    : readerBgTheme === 'auto' ? 'var(--bg, #000000)'
    : '#000000'
  );
  const hasSvgEnhancement = $derived(
    levelsWhitePoint !== 0
    || levelsMidtoneGamma !== 0
    || levelsBlackPoint !== 0
    || imageSharpening !== 0
    || imageDenoise !== 0
    || imageAdaptiveBinarization !== 0
  );
  const needsTransferLut = $derived(
    levelsWhitePoint !== 0
    || levelsMidtoneGamma !== 0
    || levelsBlackPoint !== 0
    || imageAdaptiveBinarization !== 0
  );
  const transferTableValues = $derived.by(() => {
    if (!needsTransferLut) return '0 1';
    const b = Math.min(0.48, Math.max(0, (levelsBlackPoint / 100) * 0.48));
    const w = Math.max(b + 0.04, 1 - (levelsWhitePoint / 100) * 0.48);
    const gamma = Math.pow(2, -Math.max(-100, Math.min(100, levelsMidtoneGamma)) / 100);
    const bin = Math.max(0, Math.min(100, imageAdaptiveBinarization)) / 100;
    const steep = 1 + bin * 22;
    const sig0 = 1 / (1 + Math.exp(steep * 0.52));
    const sig1 = 1 / (1 + Math.exp(-steep * 0.48));
    const samples = 65;
    const vals: string[] = [];
    for (let i = 0; i < samples; i++) {
      const x = i / (samples - 1);
      let v = Math.max(0, Math.min(1, (x - b) / (w - b)));
      if (levelsMidtoneGamma !== 0) v = Math.pow(v, gamma);
      if (bin > 0) {
        const s = (1 / (1 + Math.exp(-steep * (v - 0.52))) - sig0) / Math.max(1e-5, sig1 - sig0);
        v = v * (1 - bin) + Math.max(0, Math.min(1, s)) * bin;
      }
      vals.push(v.toFixed(4));
    }
    return vals.join(' ');
  });
  const sharpenKernel = $derived.by(() => {
    const s = (Math.max(0, Math.min(100, imageSharpening)) / 100) * 1.1;
    const c = 1 + 4 * s;
    const n = (-s).toFixed(3);
    return `0 ${n} 0 ${n} ${c.toFixed(3)} ${n} 0 ${n} 0`;
  });
  const denoiseStd = $derived(((Math.max(0, Math.min(100, imageDenoise)) / 100) * 1.4).toFixed(3));
  const binSaturate = $derived(Math.max(0, 1 - Math.max(0, Math.min(100, imageAdaptiveBinarization)) / 100).toFixed(3));
  const customBrightBoost = $derived(
    customBrightness && customBrightnessValue > 0 ? 1 + customBrightnessValue * 0.005 : 1
  );
  const customDimOpacity = $derived(
    customBrightness && customBrightnessValue < 0
      ? Math.min(0.75, Math.abs(customBrightnessValue) / 100)
      : 0
  );
  const colorFilterOverlayStyle = $derived.by(() => {
    if (!colorFilter) return '';
    const v = colorFilterValue >>> 0;
    const a = (v >>> 24) & 0xff;
    if (a === 0) return '';
    const r = (v >>> 16) & 0xff;
    const g = (v >>> 8) & 0xff;
    const b = v & 0xff;
    const blend = COLOR_BLEND_MODES[Math.max(0, Math.min(COLOR_BLEND_MODES.length - 1, colorFilterMode))] || 'normal';
    return `background: rgba(${r}, ${g}, ${b}, ${(a / 255).toFixed(3)}); mix-blend-mode: ${blend};`;
  });
  const activeFilter = $derived.by(() => {
    const effBright = Math.round(brightness * customBrightBoost);
    const parts: string[] = [];
    if (effBright !== 100 || contrast !== 100 || saturate !== 100) {
      parts.push(`brightness(${effBright}%) contrast(${contrast}%) saturate(${saturate}%)`);
    }
    if (grayscale) parts.push('grayscale(100%)');
    if (invertedColors) parts.push('invert(100%)');
    if (hasSvgEnhancement) parts.push('url(#nox-reader-enhancements)');
    return parts.join(' ');
  });

  function releaseCachedPage(idx: number) {
    const url = imgCache.get(idx);
    if (url && (ownedBlobUrls.has(url) || (url.startsWith('blob:') && !pages.some((p) => p.dataUrl === url)))) {
      ownedBlobUrls.delete(url);
      try { URL.revokeObjectURL(url); } catch {}
    }
    imgCache.delete(idx);
    imgErrors.delete(idx);
  }

  function trimImageCache() {
    const isLite = typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true';
    const baseAhead = Math.max(1, Math.min(isLite ? 4 : 8, adaptiveAhead));
    const keepAhead = reducedImageCache || isLite ? Math.min(baseAhead, 4) : Math.max(baseAhead, 6);
    const minKeep = Math.max(0, currentIndex - KEEP_BEHIND);
    const maxKeep = currentIndex + keepAhead;
    for (const k of Array.from(imgCache.keys())) {
      if (k < minKeep || k > maxKeep) {
        releaseCachedPage(k);
      }
    }
    const maxSize = reducedImageCache || isLite ? 12 : 24;
    const keepSize = reducedImageCache || isLite ? 8 : 18;
    if (imgCache.size > maxSize) {
      const keys = Array.from(imgCache.keys())
        .sort((a, b) => Math.abs(b - currentIndex) - Math.abs(a - currentIndex));
      for (const k of keys.slice(0, Math.max(0, keys.length - keepSize))) {
        releaseCachedPage(k);
      }
    }
    if (cropMarginsCache.size > 160) {
      const excess = cropMarginsCache.size - 120;
      let removed = 0;
      for (const ck of Array.from(cropMarginsCache.keys())) {
        cropMarginsCache.delete(ck);
        if (++removed >= excess) break;
      }
    }
  }

  function applyReaderPref(key: string, value: any) {
    if (key === 'reader.brightness') brightness = Number(value);
    else if (key === 'reader.contrast') contrast = Number(value);
    else if (key === 'reader.grayscale') grayscale = Boolean(value);
    else if (key === 'reader.invertedColors') invertedColors = Boolean(value);
    else if (key === 'reader.theme') readerBgTheme = String(value);
    else if (key === 'reader.webtoonSidePadding') webtoonSidePad = Math.max(0, Math.min(25, Number(value) || 0));
    else if (key === 'reader.showPageNumber') showPageNumberPref = Boolean(value);
    else if (key === 'reader.mouseWheelStep') mouseWheelStep = Math.max(40, Number(value) || 120);
    else if (key === 'reader.showTranslations') showTranslationsPref = Boolean(value);
    else if (key === 'reader.customBrightness') customBrightness = Boolean(value);
    else if (key === 'reader.customBrightnessValue') customBrightnessValue = Math.max(-75, Math.min(100, Number(value) || 0));
    else if (key === 'reader.colorFilter') colorFilter = Boolean(value);
    else if (key === 'reader.colorFilterValue') colorFilterValue = Number(value) | 0;
    else if (key === 'reader.colorFilterMode') colorFilterMode = Math.max(0, Math.min(5, Number(value) || 0));
    else if (key === 'reader.levelsWhitePoint') levelsWhitePoint = Math.max(0, Math.min(100, Number(value) || 0));
    else if (key === 'reader.levelsMidtoneGamma') levelsMidtoneGamma = Math.max(-100, Math.min(100, Number(value) || 0));
    else if (key === 'reader.levelsBlackPoint') levelsBlackPoint = Math.max(0, Math.min(100, Number(value) || 0));
    else if (key === 'reader.imageSharpening') imageSharpening = Math.max(0, Math.min(100, Number(value) || 0));
    else if (key === 'reader.imageDenoise') imageDenoise = Math.max(0, Math.min(100, Number(value) || 0));
    else if (key === 'reader.imageAdaptiveBinarization') imageAdaptiveBinarization = Math.max(0, Math.min(100, Number(value) || 0));
    else if (key === 'reader.verticalNavigator' && Array.isArray(value)) verticalNavigator = value.map(String);
    else if (key === 'reader.seekbarPos') seekbarPos = value === 'HORIZONTAL_BOTTOM' ? 'HORIZONTAL_BOTTOM' : 'VERTICAL_RIGHT';
    else if (key === 'reader.verticalNavOnLeft') verticalNavOnLeft = Boolean(value);
    else if (key === 'reader.webtoonVerticalNav') webtoonVerticalNav = Boolean(value);
    else if (key === 'reader.webtoonVerticalNavOnLeft') webtoonVerticalNavOnLeft = Boolean(value);
    else if (key === 'perf.hardwareBitmapThreshold') hardwareBitmapThreshold = Math.max(4096, Math.min(32768, Number(value) || 16000));
    else if (key === 'reader.alwaysDecodeLongStripWithSSIV') alwaysDecodeLongStripWithSSIV = Boolean(value);
    else if (key === 'reader.verticalNavHeight') verticalNavHeight = Math.max(40, Math.min(100, Number(value) || 100));
    else if (key === 'reader.autoScrollSpeed') autoScrollSpeed = Math.max(20, Math.min(180, Number(value) || 60));
    else if (key === 'reader.hideThreshold') {
      const upper = String(value || 'LOW').toUpperCase();
      if (upper === 'HIGHEST' || upper === 'HIGH' || upper === 'LOW' || upper === 'LOWEST') hideThreshold = upper;
    } else if (key === 'reader.longTap') longTap = Boolean(value);
    else if (key === 'reader.volumeKeys') volumeKeys = Boolean(value);
    else if (key === 'reader.volumeKeysInverted') volumeKeysInverted = Boolean(value);
    else if (key === 'reader.pagerNavMode') pagerNavMode = String(value || 'default');
    else if (key === 'reader.webtoonNavMode') webtoonNavMode = String(value || 'default');
    else if (key === 'reader.pagerTapInvert') pagerTapInvert = String(value || 'NONE').toUpperCase();
    else if (key === 'reader.webtoonTapInvert') webtoonTapInvert = String(value || 'NONE').toUpperCase();
    else if (key === 'reader.navOverlayNewUser') navOverlayNewUser = Boolean(value);
    else if (key === 'reader.navOverlayOnStart') navOverlayOnStart = Boolean(value);
    else if (key === 'reader.navOverlaySeen') navOverlaySeen = Boolean(value);
    else if (key === 'reader.cropBorders') cropBorders = Boolean(value);
    else if (key === 'reader.dualPageSplit') splitDoublePages = Boolean(value);
    else if (key === 'reader.pageBookmarks.v1' && value && typeof value === 'object') pageBookmarks = value;
  }

  function togglePageBookmark() {
    const cur = [...(pageBookmarks[bmKey] ?? [])];
    const i = cur.indexOf(currentIndex);
    if (i >= 0) cur.splice(i, 1);
    else cur.push(currentIndex);
    cur.sort((a, b) => a - b);
    saveReaderPref('reader.pageBookmarks.v1', { ...pageBookmarks, [bmKey]: cur });
  }

  function retryPage(idx: number) {
    // Adapted from Komikku 6b5e905755 / e1622b99af (Apache-2.0): force single cache-busted redownload per retry.
    const nextNonce = (retryNonces.get(idx) ?? 0) + 1;
    retryNonces.set(idx, nextNonce);
    releaseCachedPage(idx);
    inFlight.delete(idx);
    void loadPage(idx, true);
  }

  function saveReaderPref(key: string, value: any) {
    applyReaderPref(key, value);
    invoke('set_app_setting', { key, valueJson: JSON.stringify(value) }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-reader-pref-changed', { detail: { key, value } }));
  }

  function showNavOverlayBriefly(markSeen = false) {
    navOverlayVisible = true;
    if (navOverlayTimer) clearTimeout(navOverlayTimer);
    navOverlayTimer = setTimeout(() => {
      navOverlayVisible = false;
      navOverlayTimer = null;
    }, 2600);
    if (markSeen && !navOverlaySeen) {
      saveReaderPref('reader.navOverlaySeen', true);
    }
  }

  function applyTranslationPref(key: string, value: any) {
    if (key === 'tr.translateToLanguage') ocrTargetLang = String(value);
    else if (key === 'tr.translateFromLanguage') ocrSourceLang = String(value);
    else if (key === 'tr.forceTranslate') ocrForceTranslate = Boolean(value);
    else if (key === 'tr.glossaryJson') ocrGlossaryJson = String(value ?? '{}');
    else if (key === 'tr.translationEngine') {
      ocrTranslationEngine = Number(value);
      ocrProvider = ocrStrictOfflineMode ? 'offline' : mapEngineOrdinalToProvider(ocrTranslationEngine);
    } else if (key === 'tr.translationFallbackEngine') ocrFallbackEngine = Number(value);
    else if (key === 'tr.translationEngineTemperature') ocrTemperature = String(value);
    else if (key === 'tr.translationEngineMaxOutputTokens') ocrMaxOutputTokens = String(value);
    else if (key === 'tr.strictOfflineMode') {
      ocrStrictOfflineMode = Boolean(value);
      ocrProvider = ocrStrictOfflineMode ? 'offline' : mapEngineOrdinalToProvider(ocrTranslationEngine);
    } else if (key === 'tr.allowPaidKeyFallback') ocrAllowPaidKeyFallback = Boolean(value);
    else if (key === 'tr.keepStylizedOriginal') ocrKeepStylizedOriginal = Boolean(value);
    else if (key === 'tr.fontPerBalloonType') ocrFontPerBalloonType = Boolean(value);
    else if (key === 'tr.blendLetteringIntoArt') ocrBlendLetteringIntoArt = Boolean(value);
    else if (key === 'tr.balloonContourFitting') ocrBalloonContourFitting = Boolean(value);
    else if (key === 'tr.hybridInpainting') ocrHybridInpainting = Boolean(value);
    else if (key === 'tr.translationFont') ocrTranslationFont = Number(value);
    else if (key === 'tr.saveTranslationDirectlyInCbz') ocrSaveInCbz = Boolean(value);
    else if (key === 'tr.liveTranslateOnline') ocrLiveTranslateOnline = Boolean(value);
    else if (key === 'tr.liveTranslateWholeChapter') ocrLiveWholeChapter = Boolean(value);
  }

  $effect(() => {
    invoke<Record<string, string>>('get_all_app_settings')
      .then((all) => {
        const readerKeys = [
          'reader.brightness', 'reader.contrast', 'reader.grayscale', 'reader.invertedColors',
          'reader.theme', 'reader.webtoonSidePadding', 'reader.showPageNumber', 'reader.mouseWheelStep',
          'reader.showTranslations', 'reader.customBrightness', 'reader.customBrightnessValue',
          'reader.colorFilter', 'reader.colorFilterValue', 'reader.colorFilterMode',
          'reader.levelsWhitePoint', 'reader.levelsMidtoneGamma', 'reader.levelsBlackPoint',
          'reader.imageSharpening', 'reader.imageDenoise', 'reader.imageAdaptiveBinarization',
          'reader.verticalNavigator', 'reader.seekbarPos', 'reader.verticalNavOnLeft', 'reader.webtoonVerticalNav', 'reader.webtoonVerticalNavOnLeft', 'perf.hardwareBitmapThreshold', 'reader.alwaysDecodeLongStripWithSSIV', 'reader.verticalNavHeight',
          'reader.autoScrollSpeed', 'reader.hideThreshold', 'reader.longTap',
          'reader.volumeKeys', 'reader.volumeKeysInverted',
          'reader.pagerNavMode', 'reader.webtoonNavMode', 'reader.pagerTapInvert', 'reader.webtoonTapInvert',
          'reader.navOverlayNewUser', 'reader.navOverlayOnStart', 'reader.navOverlaySeen',
          'reader.cropBorders', 'reader.dualPageSplit', 'reader.pageBookmarks.v1',
        ];
        for (const k of readerKeys) {
          if (all[k] !== undefined) {
            try { applyReaderPref(k, JSON.parse(all[k])); } catch {}
          }
        }
        try { if (all['perf.reducedImageCache'] !== undefined) reducedImageCache = Boolean(JSON.parse(all['perf.reducedImageCache'])); } catch {}
        try { if (all['perf.lowConcurrency'] !== undefined) lowConcurrency = Boolean(JSON.parse(all['perf.lowConcurrency'])); } catch {}
        try {
          if (all['reader.imageScaleType'] !== undefined) {
            const st = String(JSON.parse(all['reader.imageScaleType']));
            if (st === 'fit_width') fit = 'width';
            else if (st === 'fit_height') fit = 'height';
            else if (st === 'fit_screen') fit = 'page';
            else if (st === 'original') fit = 'original';
          }
        } catch {}
        if (!navOverlayEvaluated) {
          navOverlayEvaluated = true;
          const hasExplicitZone = activeNavMode !== 'default' && activeNavMode !== 'disabled';
          if (navOverlayOnStart) showNavOverlayBriefly(false);
          else if (navOverlayNewUser && !navOverlaySeen && hasExplicitZone) showNavOverlayBriefly(true);
        }
        const trKeys = [
          'tr.translateToLanguage',
          'tr.translateFromLanguage',
          'tr.forceTranslate',
          'tr.glossaryJson',
          'tr.translationEngine',
          'tr.translationFallbackEngine',
          'tr.translationEngineTemperature',
          'tr.translationEngineMaxOutputTokens',
          'tr.strictOfflineMode',
          'tr.allowPaidKeyFallback',
          'tr.keepStylizedOriginal',
          'tr.fontPerBalloonType',
          'tr.blendLetteringIntoArt',
          'tr.balloonContourFitting',
          'tr.hybridInpainting',
          'tr.translationFont',
          'tr.saveTranslationDirectlyInCbz',
          'tr.liveTranslateOnline',
          'tr.liveTranslateWholeChapter',
        ];
        for (const k of trKeys) {
          if (all[k] !== undefined) {
            try { applyTranslationPref(k, JSON.parse(all[k])); } catch {}
          }
        }
      })
      .catch(() => {});
    const onReaderPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (typeof key === 'string') applyReaderPref(key, value);
    };
    const onPerfPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'perf.reducedImageCache') { reducedImageCache = Boolean(value); trimImageCache(); }
      else if (key === 'perf.lowConcurrency') lowConcurrency = Boolean(value);
    };
    const onTrPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (typeof key === 'string') applyTranslationPref(key, value);
    };
    window.addEventListener('nox-reader-pref-changed', onReaderPref);
    window.addEventListener('nox-perf-changed', onPerfPref);
    window.addEventListener('nox-appearance-pref-changed', onPerfPref);
    window.addEventListener('nox-translation-pref-changed', onTrPref);
    return () => {
      window.removeEventListener('nox-reader-pref-changed', onReaderPref);
      window.removeEventListener('nox-perf-changed', onPerfPref);
      window.removeEventListener('nox-appearance-pref-changed', onPerfPref);
      window.removeEventListener('nox-translation-pref-changed', onTrPref);
    };
  });

  // Smooth continuous auto-scroll loop honoring `reader.autoScrollSpeed`
  $effect(() => {
    if (!autoScrolling || !isContinuous || !scrollEl) {
      if (autoScrollRaf) { cancelAnimationFrame(autoScrollRaf); autoScrollRaf = 0; }
      return;
    }
    autoScrollLastMs = performance.now();
    const tick = (now: number) => {
      if (!autoScrolling || !scrollEl) { autoScrollRaf = 0; return; }
      const dt = Math.min(0.1, Math.max(0, (now - autoScrollLastMs) / 1000));
      autoScrollLastMs = now;
      const maxTop = scrollEl.scrollHeight - scrollEl.clientHeight;
      if (scrollEl.scrollTop >= maxTop - 1) {
        autoScrolling = false;
        autoScrollRaf = 0;
        return;
      }
      scrollEl.scrollTop += autoScrollSpeed * dt;
      autoScrollRaf = requestAnimationFrame(tick);
    };
    autoScrollRaf = requestAnimationFrame(tick);
    return () => {
      if (autoScrollRaf) { cancelAnimationFrame(autoScrollRaf); autoScrollRaf = 0; }
    };
  });

  function effectiveFitFor(idx: number): ReaderFitMode {
    if (fit !== 'auto') return fit;
    if (mode === 'webtoon') return 'width';
    const ratio = naturalRatios.get(idx);
    if (ratio && ratio > 2.0) return 'width';
    return 'page';
  }

  function scheduleHudHide() {
    if (hideTimer) clearTimeout(hideTimer);
    if (settingsOpen) return;
    hideTimer = setTimeout(() => {
      hudVisible = false;
    }, 3200);
  }

  function showHud() {
    hudVisible = true;
    scheduleHudHide();
  }

  async function loadPage(idx: number, force = false) {
    if (idx < 0 || idx >= pages.length) return;
    if (!force && (imgCache.has(idx) || inFlight.has(idx))) {
      // Pre-decode ONLY current and immediately adjacent page to avoid decode storms on WebKitGTK.
      if (idx >= currentIndex && idx <= currentIndex + 1) {
        const urgent = idx === currentIndex;
        const sl = pageSlices.get(idx);
        if (sl?.length) {
          preDecodeUrl(sl[0].url, urgent);
          if (sl.length > 1 && !scrollingActive) preDecodeUrl(sl[1].url, false);
        } else {
          const existing = imgCache.get(idx);
          if (existing) preDecodeUrl(existing, urgent);
        }
      }
      return;
    }
    if (lowConcurrency && inFlight.size >= 1 && idx !== currentIndex) return;
    inFlight.add(idx);
    loadingSet.set(idx, true);
    imgErrors.delete(idx);
    try {
      const p = pages[idx];
      let src = p.dataUrl || '';
      if (!src) {
        try {
          const pref = await invoke<{ url: string; width?: number; height?: number; slices?: PageSlice[] }>('resolve_page_http', {
            pkgName,
            sourceId,
            page: { index: idx, url: p.url, imageUrl: p.imageUrl || '' },
            maxSliceHeight: Math.min(8192, hardwareBitmapThreshold || 8192),
          });
          src = pref.url;
          if (pref.width && pref.height) {
            pageDims.set(idx, { width: pref.width, height: pref.height });
            naturalRatios.set(idx, pref.height / pref.width);
            offsetsDirty = true;
          }
          if (pref.slices?.length) {
            pageSlices.set(idx, pref.slices);
            if (idx >= currentIndex && idx <= currentIndex + 1) {
              for (let si = 0; si < Math.min(2, pref.slices.length); si++) {
                preDecodeUrl(pref.slices[si].url, idx === currentIndex && si === 0);
              }
            }
          }
        } catch {
          src = await invoke<string>('resolve_page_url', {
            pkgName,
            sourceId,
            page: { index: idx, url: p.url, imageUrl: p.imageUrl || '' },
          });
        }
      }
      if (force && src && !src.startsWith('data:') && !src.startsWith('blob:')) {
        const sep = src.includes('?') ? '&' : '?';
        src = `${src}${sep}_nox_retry=${retryNonces.get(idx) ?? Date.now()}`;
      }
      if (src && !p.dataUrl && src.startsWith('blob:')) {
        ownedBlobUrls.add(src);
      }
      imgCache.set(idx, src);
      if (src && !pageSlices.has(idx)) preDecodeUrl(src);
      trimImageCache();
    } catch (e) {
      imgErrors.set(idx, toFriendlyError(e));
    } finally {
      inFlight.delete(idx);
      loadingSet.delete(idx);
    }
  }

  // Prefetch window around currentIndex honoring `perf.preloadPages`, `perf.lowConcurrency` and `KEEP_BEHIND`
  $effect(() => {
    const idx = currentIndex;
    const isDouble = mode === 'double_page';
    const lowConc = lowConcurrency;
    const baseAhead = Math.max(1, Math.min(12, adaptiveAhead));
    const ahead = lowConc ? 1 : baseAhead;
    untrack(() => {
      trimImageCache();
      loadPage(idx);
      for (let i = 1; i <= ahead; i++) loadPage(idx + i);
      if (isDouble) loadPage(idx + 1);
      if (idx > 0 && !lowConc) loadPage(idx - 1);
      schedulePageChange(idx);
    });
  });

  // Notify mode/fit changes so parent persists per work/category
  function updateMode(next: ReaderMode) {
    mode = next;
    if (next !== 'webtoon' && next !== 'vertical_paged') autoScrolling = false;
    zoom = 1;
    panX = 0;
    panY = 0;
    onModeChange?.(mode, fit, widthPct);
  }
  function updateFit(next: ReaderFitMode) {
    fit = next;
    zoom = 1;
    panX = 0;
    panY = 0;
    onModeChange?.(mode, fit, widthPct);
  }
  function updateWidth(val: number) {
    widthPct = Math.max(35, Math.min(100, val));
    onModeChange?.(mode, fit, widthPct);
  }

  function stepPage(delta: number) {
    // Adapted from TachiyomiSY / Komikku dual-page split: step left/right halves of wide spreads respecting RTL/LTR.
    if (!isContinuous && splitDoublePages && mode !== 'double_page' && isWideSpread(currentIndex)) {
      if (delta > 0 && splitHalf === 0) { splitHalf = 1; panX = 0; panY = 0; return; }
      if (delta < 0 && splitHalf === 1) { splitHalf = 0; panX = 0; panY = 0; return; }
    }
    const step = mode === 'double_page' ? 2 : 1;
    const next = Math.max(0, Math.min(pages.length - 1, currentIndex + delta * step));
    if (next !== currentIndex) {
      splitHalf = delta < 0 && splitDoublePages && mode !== 'double_page' && isWideSpread(next) ? 1 : 0;
    }
    currentIndex = next;
    panX = 0;
    panY = 0;
    if (isContinuous && scrollEl) {
      const target = scrollEl.querySelector(`[data-page-idx="${next}"]`) as HTMLElement | null;
      target?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  }

  function onWheel(e: WheelEvent) {
    if (e.ctrlKey || e.metaKey) {
      e.preventDefault();
      const factor = e.deltaY < 0 ? 1.12 : 0.89;
      zoom = Math.max(0.5, Math.min(4.0, +(zoom * factor).toFixed(2)));
      if (zoom === 1) { panX = 0; panY = 0; }
    }
  }

  function onPointerDown(e: PointerEvent) {
    clickStartX = e.clientX;
    clickStartY = e.clientY;
    clickStartTime = Date.now();
    longTapTriggered = false;
    if (longTapTimer) { clearTimeout(longTapTimer); longTapTimer = null; }
    const target = e.target as HTMLElement | null;
    if (longTap && e.button === 0 && !target?.closest('button, input, select, textarea, a, .reader-hud, .reader-settings, .reader-panel, .page-placeholder, .vertical-nav-rail')) {
      longTapTimer = setTimeout(() => {
        longTapTimer = null;
        longTapTriggered = true;
        if (clickToggleTimer) { clearTimeout(clickToggleTimer); clickToggleTimer = null; }
        hudVisible = true;
        settingsOpen = true;
        ocrOpen = false;
      }, 500);
    }
    if (zoom <= 1 && e.button !== 1) return;
    dragging = true;
    dragStartX = e.clientX - panX;
    dragStartY = e.clientY - panY;
  }
  function onPointerMove(e: PointerEvent) {
    if (longTapTimer && (Math.abs(e.clientX - clickStartX) > 8 || Math.abs(e.clientY - clickStartY) > 8)) {
      clearTimeout(longTapTimer);
      longTapTimer = null;
    }
    if (!dragging) return;
    panX = e.clientX - dragStartX;
    panY = e.clientY - dragStartY;
  }
  function onPointerUp() {
    if (longTapTimer) { clearTimeout(longTapTimer); longTapTimer = null; }
    dragging = false;
  }

  function resolveTapAction(relX: number, relY: number, navMode: string, invertMode: string): 'prev' | 'next' | 'menu' {
    if (navMode === 'default' || navMode === 'disabled') return 'menu';
    const x = invertMode === 'HORIZONTAL' || invertMode === 'BOTH' ? 1 - relX : relX;
    const y = invertMode === 'VERTICAL' || invertMode === 'BOTH' ? 1 - relY : relY;
    if (navMode === 'l_shape') {
      if (x < 0.34 && y < 0.66) return 'prev';
      if (y >= 0.66 || x > 0.66) return 'next';
      return 'menu';
    }
    if (navMode === 'kindle') {
      if (y < 0.22 && x > 0.25 && x < 0.75) return 'menu';
      return x < 0.30 ? 'prev' : 'next';
    }
    if (navMode === 'edge') {
      if (x < 0.28) return 'prev';
      if (x > 0.72) return 'next';
      return 'menu';
    }
    if (navMode === 'right_left') {
      if (x < 0.40) return 'prev';
      if (x > 0.60) return 'next';
      return 'menu';
    }
    return 'menu';
  }

  function onStageClick(e: MouseEvent) {
    if (e.button !== 0) return;
    if (longTapTriggered) { longTapTriggered = false; return; }
    if (navOverlayVisible) { navOverlayVisible = false; }
    const target = e.target as HTMLElement | null;
    if (target?.closest('button, [role="button"], input, select, textarea, a, .reader-hud, .reader-settings, .reader-panel, .page-placeholder, .vertical-nav-rail, .status-state')) {
      return;
    }
    const sel = window.getSelection?.()?.toString().trim();
    if (sel) return;
    const hasPointerStart = clickStartTime > 0;
    const dx = hasPointerStart ? Math.abs(e.clientX - clickStartX) : 0;
    const dy = hasPointerStart ? Math.abs(e.clientY - clickStartY) : 0;
    const dt = hasPointerStart ? Date.now() - clickStartTime : 0;
    clickStartTime = 0;
    if (dx > 8 || dy > 8 || dt > 450) return;

    // Ignore double-click zoom sequence cleanly without flickering HUD
    if (e.detail >= 2) {
      if (clickToggleTimer) { clearTimeout(clickToggleTimer); clickToggleTimer = null; }
      return;
    }

    // Issue 6.10: In default/disabled navigation mode, clicking free area always toggles HUD cleanly.
    // Explicit non-default tap-zone modes evaluate geometry + inversion while center/menu zones toggle HUD.
    const navMode = activeNavMode;
    const stageRect = scrollEl?.getBoundingClientRect();
    const action = stageRect && navMode !== 'default' && navMode !== 'disabled'
      ? resolveTapAction(
          (e.clientX - stageRect.left) / Math.max(1, stageRect.width),
          (e.clientY - stageRect.top) / Math.max(1, stageRect.height),
          navMode,
          activeTapInvert
        )
      : 'menu';

    const runAction = () => {
      if (action === 'menu') {
        if (hideTimer) clearTimeout(hideTimer);
        if (settingsOpen || ocrOpen) {
          settingsOpen = false;
          ocrOpen = false;
          hudVisible = true;
        } else {
          hudVisible = !hudVisible;
        }
      } else if (isContinuous && scrollEl) {
        const delta = Math.max(180, scrollEl.clientHeight * 0.8);
        scrollEl.scrollBy({ top: action === 'next' ? delta : -delta, behavior: 'smooth' });
      } else {
        const dir = action === 'next' ? 1 : -1;
        stepPage(mode === 'rtl' ? -dir : dir);
      }
    };

    if (clickToggleTimer) { clearTimeout(clickToggleTimer); clickToggleTimer = null; }
    if (isContinuous) {
      runAction();
    } else {
      clickToggleTimer = setTimeout(() => {
        clickToggleTimer = null;
        runAction();
      }, 180);
    }
  }

  function onKeydown(e: KeyboardEvent) {
    const tag = (e.target as HTMLElement | null)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    if (e.key === 'Escape') {
      if (autoScrolling) { autoScrolling = false; return; }
      if (settingsOpen) { settingsOpen = false; return; }
      if (ocrOpen) { ocrOpen = false; return; }
      handleClose();
    } else if (e.key === 'ArrowRight') {
      stepPage(mode === 'rtl' ? -1 : 1);
    } else if (e.key === 'ArrowLeft') {
      stepPage(mode === 'rtl' ? 1 : -1);
    } else if (e.key === 'z' || e.key === 'Z') {
      focusMode = !focusMode;
      invoke('set_app_setting', { key: 'reader.focusMode', valueJson: JSON.stringify(focusMode) }).catch(() => {});
    } else if (volumeKeys && (e.key === 'PageDown' || e.key === 'AudioVolumeDown')) {
      e.preventDefault();
      stepPage(volumeKeysInverted ? -1 : 1);
    } else if (volumeKeys && (e.key === 'PageUp' || e.key === 'AudioVolumeUp')) {
      e.preventDefault();
      stepPage(volumeKeysInverted ? 1 : -1);
    } else if (e.key.toLowerCase() === 'a' && isContinuous) {
      e.preventDefault();
      autoScrolling = !autoScrolling;
    } else if (e.key === '+' || e.key === '=') {
      zoom = Math.min(4, +(zoom + 0.15).toFixed(2));
    } else if (e.key === '-') {
      zoom = Math.max(0.5, +(zoom - 0.15).toFixed(2));
    } else if (e.key === '0') {
      zoom = 1; panX = 0; panY = 0;
    } else if (e.key.toLowerCase() === 'f') {
      toggleFullscreen();
    } else if (e.key === ' ') {
      if (tag === 'BUTTON' || tag === 'A') return;
      e.preventDefault();
      if (hideTimer) clearTimeout(hideTimer);
      hudVisible = !hudVisible;
    }
  }

  function toggleFullscreen() {
    if (!document.fullscreenElement) {
      document.documentElement.requestFullscreen?.().then(() => (fullscreen = true)).catch(() => {});
    } else {
      document.exitFullscreen?.().then(() => (fullscreen = false)).catch(() => {});
    }
  }

  function flushScrollFrame() {
    scrollRafId = 0;
    if (!scrollEl || !isContinuous) return;
    const curTop = pendingScrollTop;
    const dy = curTop - lastScrollTop;
    lastScrollTop = curTop;
    if (!settingsOpen && !ocrOpen && dy !== 0) {
      const thresh = HIDE_THRESHOLD_PX[hideThreshold] ?? 31;
      if ((dy > 0 && scrollDeltaAcc < 0) || (dy < 0 && scrollDeltaAcc > 0)) scrollDeltaAcc = 0;
      scrollDeltaAcc += dy;
      if (scrollDeltaAcc >= thresh && hudVisible && curTop > thresh) {
        hudVisible = false;
        scrollDeltaAcc = 0;
      } else if (scrollDeltaAcc <= -thresh * 2 && !hudVisible) {
        hudVisible = true;
        scrollDeltaAcc = 0;
      }
    }
    const clientW = scrollEl.clientWidth || 1000;
    const approxStackW = Math.min(mode === 'webtoon' ? 1120 : clientW, Math.round(clientW * (widthPct / 100)));
    if (Math.abs(approxStackW - lastStackWidth) > 16) {
      lastStackWidth = approxStackW;
      offsetsDirty = true;
    }
    rebuildOffsetsIfNeeded();
    let best = currentIndex;
    const atBottom = curTop + scrollEl.clientHeight >= scrollEl.scrollHeight - 24;
    if (atBottom && pages.length > 0) {
      best = pages.length - 1;
    } else {
      const probeY = Math.max(0, curTop - 62 + scrollEl.clientHeight * 0.35);
      best = binarySearchPage(probeY);
    }
    if (best !== currentIndex) currentIndex = best;
  }

  function onWebtoonScroll() {
    if (!scrollEl || !isContinuous) return;
    pendingScrollTop = scrollEl.scrollTop;
    if (!scrollingActive) scrollingActive = true;
    if (scrollIdleTimer) clearTimeout(scrollIdleTimer);
    scrollIdleTimer = setTimeout(() => {
      scrollingActive = false;
      scrollIdleTimer = null;
    }, 140);
    if (!scrollRafId) {
      scrollRafId = requestAnimationFrame(flushScrollFrame);
    }
  }

  function recordImgLoad(idx: number, e: Event) {
    const img = e.currentTarget as HTMLImageElement;
    if (img.naturalWidth > 0 && img.naturalHeight > 0 && !pageSlices.has(idx)) {
      const ratio = img.naturalHeight / img.naturalWidth;
      if (naturalRatios.get(idx) !== ratio) {
        naturalRatios.set(idx, ratio);
      }
      if (!pageDims.has(idx)) {
        pageDims.set(idx, { width: img.naturalWidth, height: img.naturalHeight });
        offsetsDirty = true;
      }
      const refW = lastStackWidth > 120 ? lastStackWidth : Math.min(1120, Math.round((scrollEl?.clientWidth || 1000) * (widthPct / 100)));
      const est = Math.round(ratio * refW) + (mode !== 'webtoon' ? 18 : 0);
      if (est > 40 && Math.abs((pageHeights.get(idx) ?? 0) - est) > 4) {
        pageHeights.set(idx, est);
        offsetsDirty = true;
      }
    }
  }

  $effect(() => {
    const root = readerRootEl;
    if (!root) return;
    let wheelAttached = false;
    const attach = () => {
      if (wheelAttached) return;
      wheelAttached = true;
      root.addEventListener('wheel', onWheel, { passive: false });
    };
    const detach = () => {
      if (!wheelAttached) return;
      wheelAttached = false;
      root.removeEventListener('wheel', onWheel);
    };
    const onModDown = (e: KeyboardEvent) => {
      if (e.key === 'Control' || e.key === 'Meta' || e.ctrlKey || e.metaKey) attach();
    };
    const onModUp = (e: KeyboardEvent) => {
      if (!e.ctrlKey && !e.metaKey) detach();
    };
    const onWinBlur = () => detach();
    window.addEventListener('keydown', onModDown);
    window.addEventListener('keyup', onModUp);
    window.addEventListener('blur', onWinBlur);
    return () => {
      detach();
      window.removeEventListener('keydown', onModDown);
      window.removeEventListener('keyup', onModUp);
      window.removeEventListener('blur', onWinBlur);
    };
  });

  $effect(() => {
    if (!cropBorders || scrollingActive) {
      if (cropFetchTimer) {
        clearTimeout(cropFetchTimer);
        cropFetchTimer = null;
      }
      return;
    }
    const start = winStart;
    const end = winEnd;
    cropFetchTimer = setTimeout(() => {
      cropFetchTimer = null;
      for (let i = start; i <= end; i++) {
        const sl = pageSlices.get(i);
        if (sl?.length) {
          for (const s of sl) requestCropMargins(s.url);
        } else {
          const u = imgCache.get(i);
          if (u) requestCropMargins(u);
        }
      }
    }, 180);
    return () => {
      if (cropFetchTimer) {
        clearTimeout(cropFetchTimer);
        cropFetchTimer = null;
      }
    };
  });

  const hasTransform = $derived(zoom !== 1 || panX !== 0 || panY !== 0);
  const imgFilterStyle = $derived(activeFilter ? ` filter: ${activeFilter};` : '');
  const stackStyle = $derived(
    `width: ${widthPct}%; max-width: ${mode === 'webtoon' ? '1120px' : '100%'};`
      + (webtoonSidePad > 0 ? ` padding-inline: ${webtoonSidePad}%;` : '')
      + (hasTransform ? ` transform: scale(${zoom}) translate(${panX / zoom}px, ${panY / zoom}px); transform-origin: top center;` : '')
  );
  const pagedStyle = $derived(
    (hasTransform ? `transform: scale(${zoom}) translate(${panX / zoom}px, ${panY / zoom}px);` : '')
  );
  const isLiteMode = $derived(typeof document !== 'undefined' && document.documentElement.dataset.noxPerfLite === 'true');
  const winBehind = $derived(mode === 'webtoon' ? (reducedImageCache || isLiteMode ? 1 : 2) : KEEP_BEHIND);
  const winAhead = $derived(mode === 'webtoon' ? (reducedImageCache || isLiteMode ? 2 : 3) : 3);
  const winStart = $derived(Math.max(0, currentIndex - winBehind));
  const winEnd = $derived(Math.min(pages.length - 1, currentIndex + winAhead));
</script>

<svelte:window onkeydown={onKeydown} />

<div
  class="reader-root"
  class:hud-hidden={(!hudVisible || focusMode) && !settingsOpen && !ocrOpen}
  class:focus-mode={focusMode}
  class:is-scrolling={scrollingActive}
  data-adaptive-ahead={adaptiveAhead}
  style={`background:${readerStageBg}`}
  bind:this={readerRootEl}
  role="region"
  aria-label={`Leitor: ${title} - ${chapterName}`}
>
  {#if hasSvgEnhancement}
    <svg width="0" height="0" style="position:fixed;pointer-events:none;overflow:hidden" aria-hidden="true">
      <defs>
        <filter id="nox-reader-enhancements" color-interpolation-filters="sRGB">
          {#if imageDenoise > 0}
            <feGaussianBlur stdDeviation={denoiseStd} />
          {/if}
          {#if imageAdaptiveBinarization > 0}
            <feColorMatrix type="saturate" values={binSaturate} />
          {/if}
          {#if needsTransferLut}
            <feComponentTransfer>
              <feFuncR type="table" tableValues={transferTableValues} />
              <feFuncG type="table" tableValues={transferTableValues} />
              <feFuncB type="table" tableValues={transferTableValues} />
            </feComponentTransfer>
          {/if}
          {#if imageSharpening > 0}
            <feConvolveMatrix order="3" kernelMatrix={sharpenKernel} preserveAlpha="true" />
          {/if}
        </filter>
      </defs>
    </svg>
  {/if}
  <!-- Top HUD -->
  <header class="reader-hud top">
    <div class="hud-left">
      <button type="button" class="icon-btn" onclick={handleClose} aria-label="Fechar leitor">
        <Icon name="back" size={22} />
      </button>
      <div class="hud-titles">
        <div class="hud-title">{title}</div>
        <div class="hud-sub">{chapterName}{#if showPageNumberPref}{' '}· {currentIndex + 1}/{pages.length}{/if}{#if etaMinutes > 0}{' '}· <span data-testid="reader-eta">~{etaMinutes} min</span>{/if}</div>
      </div>
    </div>
    <div class="hud-right">
      {#if isContinuous}
        <button type="button" class="btn btn-sm" class:btn-accent={autoScrolling} class:btn-tonal={!autoScrolling} onclick={() => (autoScrolling = !autoScrolling)} title="Rolagem automática (A)">
          {autoScrolling ? `Pausar (${autoScrollSpeed} px/s)` : 'Auto-scroll'}
        </button>
      {/if}
      <button type="button" class="icon-btn" onclick={togglePageBookmark} title={isCurrentPageBookmarked ? 'Remover marcador da página' : 'Marcar página'} aria-label="Marcar página">
        <Icon name={isCurrentPageBookmarked ? 'check' : 'bookmark'} size={18} />
      </button>
      <button type="button" class="btn btn-primary btn-sm" disabled={ocrBusy} onclick={async () => { ocrOpen = true; settingsOpen = false; await runOcrAndTranslateCurrent(false); if (ocrRegions.length > 0 && !ocrSkippedSameLang) await applyRenderedPage(); }} title="Traduzir página atual em tempo real">
        <Icon name="translate" size={16} /> {ocrBusy ? 'Traduzindo...' : 'Traduzir'}
      </button>
      <button type="button" class="btn btn-tonal btn-sm" onclick={() => { ocrOpen = !ocrOpen; if (ocrOpen) settingsOpen = false; }}>
        OCR &amp; Opções
      </button>
      <button type="button" class="btn btn-tonal btn-sm" onclick={() => { settingsOpen = !settingsOpen; if (settingsOpen) ocrOpen = false; }}>
        <Icon name="settings" size={16} /> Opções
      </button>
      <button type="button" class="icon-btn" onclick={toggleFullscreen} aria-label="Tela cheia">
        <Icon name="fullscreen" size={20} />
      </button>
    </div>
  </header>

  {#if ocrOpen}
    <aside class="reader-settings" style="width:min(380px,92vw);max-height:76vh;overflow:auto;">
      <div class="rs-section">
        <span class="rs-label">Ultra OCR &amp; Tradução (Local)</span>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <NoxSelect
            minWidth="150px"
            ariaLabel="Idioma de destino"
            value={ocrTargetLang}
            options={TARGET_LANGUAGES}
            onchange={(v) => (ocrTargetLang = String(v))}
          />
          <NoxSelect
            minWidth="10.5rem"
            ariaLabel="Provedor de tradução"
            value={ocrProvider}
            options={[
              { value: 'google_free', label: 'Google Free (Ultra)' },
              { value: 'mymemory', label: 'MyMemory' },
              { value: 'openai', label: 'OpenAI' },
              { value: 'openrouter', label: 'OpenRouter' },
              { value: 'groq', label: 'Groq' },
              { value: 'deepseek', label: 'DeepSeek' },
              { value: 'grok', label: 'Grok (xAI)' },
              { value: 'custom', label: 'Custom OpenAI' },
              { value: 'offline', label: 'Apenas OCR local' },
            ]}
            onchange={(v) => (ocrProvider = String(v))}
          />
        </div>
        {#if !showTranslationsPref && Object.keys(translatedPages).length > 0}
          <div style="font-size:11.5px;color:var(--accent);margin-top:2px">
            Sobreposição de traduções oculta nas configurações do leitor (<code>reader.showTranslations</code>).
          </div>
        {/if}
        {#if ocrStrictOfflineMode}
          <div style="font-size:11.5px;color:var(--accent);margin-top:2px">
            Modo estritamente offline ativo (tradução externa bloqueada).
          </div>
        {/if}
        <div style="font-size:11px;color:var(--text-dim);margin-top:2px">
          Fonte #{ocrTranslationFont} · Origem: {ocrSourceLang} · Fallback: #{ocrFallbackEngine} · Temp: {ocrTemperature} · Máx. tokens: {ocrMaxOutputTokens}
          {#if ocrForceTranslate} · Forçar ativo{/if}
          {#if ocrAllowPaidKeyFallback} · Fallback pago{/if}
          {#if ocrKeepStylizedOriginal} · Preservar estilizado{/if}
          {#if ocrFontPerBalloonType} · Fonte/balão{/if}
          {#if ocrBlendLetteringIntoArt} · Mesclar arte{/if}
          {#if ocrBalloonContourFitting} · Contorno{/if}
          {#if ocrHybridInpainting} · Inpaint híbrido{/if}
          {#if ocrSaveInCbz} · Salvar CBZ{/if}
          {#if ocrLiveWholeChapter} · Cap. inteiro{/if}
        </div>
        <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:6px">
          <button type="button" class="btn btn-primary btn-sm" disabled={ocrBusy} onclick={() => runOcrAndTranslateCurrent(false)}>
            {ocrBusy ? 'Processando...' : 'Traduzir página'}
          </button>
          {#if ocrSkippedSameLang}
            <button type="button" class="btn btn-accent btn-sm" disabled={ocrBusy} onclick={() => runOcrAndTranslateCurrent(true)}>
              Forçar tradução
            </button>
          {/if}
          <button type="button" class="btn btn-accent btn-sm" disabled={ocrBusy || ocrRegions.length === 0} onclick={applyRenderedPage}>
            Aplicar balões
          </button>
          <button type="button" class="btn btn-tonal btn-sm" disabled={ocrBusy} onclick={exportCurrentCbz}>
            Exportar CBZ
          </button>
          {#if translatedPages[currentIndex]}
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => {
              const next = { ...translatedPages };
              delete next[currentIndex];
              translatedPages = next;
            }}>
              Ver original
            </button>
          {/if}
        </div>
        {#if ocrMsg}
          <div style="font-size:12px;color:var(--text-muted);margin-top:4px">{ocrMsg}</div>
        {/if}
      </div>
      {#if ocrRegions.length > 0}
        <div class="rs-section">
          <span class="rs-label">Editor manual ({ocrRegions.length} balões)</span>
          <div style="display:flex;flex-direction:column;gap:8px">
            {#each ocrRegions as reg, ri}
              <div style="background:rgba(255,255,255,0.04);border-radius:8px;padding:6px">
                <div style="font-size:11px;color:var(--text-dim);margin-bottom:4px">#{ri + 1} · {reg.sourceText}</div>
                <input class="nox-input" style="padding:5px 8px;font-size:12px;width:100%" bind:value={reg.translatedText} />
              </div>
            {/each}
          </div>
        </div>
      {/if}
    </aside>
  {/if}

  <!-- Settings Popover -->
  {#if settingsOpen}
    <aside class="reader-settings">
      <div class="rs-section">
        <span class="rs-label">Modo de leitura</span>
        <div class="rs-chips">
          {#each [
            ['webtoon', 'Webtoon'],
            ['rtl', 'DIR → ESQ'],
            ['ltr', 'ESQ → DIR'],
            ['vertical_paged', 'Vertical'],
            ['double_page', 'Página dupla'],
          ] as [m, lbl]}
            <button type="button" class="chip" class:active={mode === m} onclick={() => updateMode(m as ReaderMode)}>{lbl}</button>
          {/each}
        </div>
      </div>

      <div class="rs-section">
        <span class="rs-label">Ajuste da imagem</span>
        <div class="rs-chips">
          {#each [
            ['auto', 'Automático'],
            ['width', 'Largura'],
            ['height', 'Altura'],
            ['page', 'Página'],
            ['original', 'Original'],
          ] as [f, lbl]}
            <button type="button" class="chip" class:active={fit === f} onclick={() => updateFit(f as ReaderFitMode)}>{lbl}</button>
          {/each}
        </div>
      </div>

      <div class="rs-section">
        <label class="rs-slider-row">
          <span>Largura de leitura</span>
          <span class="rs-val">{widthPct}%</span>
          <input type="range" min="35" max="100" step="1" value={widthPct} oninput={(e) => updateWidth(Number((e.currentTarget as HTMLInputElement).value))} />
        </label>
        <label class="rs-slider-row">
          <span>Zoom (Ctrl+Scroll)</span>
          <span class="rs-val">{Math.round(zoom * 100)}%</span>
          <input type="range" min="50" max="300" step="5" value={Math.round(zoom * 100)} oninput={(e) => (zoom = Number((e.currentTarget as HTMLInputElement).value) / 100)} />
        </label>
      </div>

      <div class="rs-section">
        <span class="rs-label">Cor e imagem</span>
        <label class="rs-slider-row">
          <span>Brilho</span>
          <span class="rs-val">{brightness}%</span>
          <input type="range" min="40" max="180" step="5" bind:value={brightness} />
        </label>
        <label class="rs-slider-row">
          <span>Contraste</span>
          <span class="rs-val">{contrast}%</span>
          <input type="range" min="50" max="200" step="5" bind:value={contrast} />
        </label>
        <label class="rs-slider-row">
          <span>Saturação</span>
          <span class="rs-val">{saturate}%</span>
          <input type="range" min="0" max="200" step="5" bind:value={saturate} />
        </label>
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:0.84rem;color:var(--text-muted)">
          <span>Brilho customizado</span>
          <button role="switch" aria-checked={customBrightness} type="button" aria-label="Brilho customizado" class="nox-switch" class:on={customBrightness} onclick={() => saveReaderPref('reader.customBrightness', !customBrightness)}></button>
        </div>
        {#if customBrightness}
          <label class="rs-slider-row">
            <span>Nível customizado</span>
            <span class="rs-val">{customBrightnessValue}</span>
            <input type="range" min="-75" max="100" step="5" value={customBrightnessValue} oninput={(e) => saveReaderPref('reader.customBrightnessValue', Number((e.currentTarget as HTMLInputElement).value))} />
          </label>
        {/if}
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:0.84rem;color:var(--text-muted)">
          <span>Filtro de cor</span>
          <button role="switch" aria-checked={colorFilter} type="button" aria-label="Filtro de cor" class="nox-switch" class:on={colorFilter} onclick={() => saveReaderPref('reader.colorFilter', !colorFilter)}></button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:0.84rem;color:var(--text-muted)">
          <span>Cortar bordas brancas</span>
          <button role="switch" aria-checked={cropBorders} type="button" aria-label="Cortar bordas brancas" class="nox-switch" class:on={cropBorders} onclick={() => saveReaderPref('reader.cropBorders', !cropBorders)}></button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:0.84rem;color:var(--text-muted)">
          <span>Modo foco (Z)</span>
          <button role="switch" aria-checked={focusMode} type="button" aria-label="Modo foco" class="nox-switch" class:on={focusMode} onclick={() => { focusMode = !focusMode; invoke('set_app_setting', { key: 'reader.focusMode', valueJson: JSON.stringify(focusMode) }).catch(() => {}); }}></button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between;font-size:0.84rem;color:var(--text-muted)">
          <span>Dividir páginas duplas</span>
          <button role="switch" aria-checked={splitDoublePages} type="button" aria-label="Dividir páginas duplas" class="nox-switch" class:on={splitDoublePages} onclick={() => { splitHalf = 0; saveReaderPref('reader.dualPageSplit', !splitDoublePages); }}></button>
        </div>
        {#if currentBookmarks.length > 0}
          <div style="display:flex;flex-direction:column;gap:4px">
            <span class="rs-label">Páginas marcadas ({currentBookmarks.length})</span>
            <div style="display:flex;gap:4px;flex-wrap:wrap">
              {#each currentBookmarks as bmIdx (bmIdx)}
                <button
                  type="button"
                  class="chip"
                  class:active={bmIdx === currentIndex}
                  onclick={() => {
                    currentIndex = bmIdx;
                    splitHalf = 0;
                    if (isContinuous && scrollEl) {
                      (scrollEl.querySelector(`[data-page-idx="${bmIdx}"]`) as HTMLElement | null)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
                    }
                  }}
                >
                  Pág. {bmIdx + 1}
                </button>
              {/each}
            </div>
          </div>
        {/if}
        {#if isContinuous}
          <label class="rs-slider-row">
            <span>Velocidade auto-scroll</span>
            <span class="rs-val">{autoScrollSpeed} px/s</span>
            <input type="range" min="20" max="180" step="10" value={autoScrollSpeed} oninput={(e) => saveReaderPref('reader.autoScrollSpeed', Number((e.currentTarget as HTMLInputElement).value))} />
          </label>
        {/if}
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => { settingsOpen = false; showNavOverlayBriefly(false); }}>
            Ver zonas
          </button>
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => {
            brightness = 100; contrast = 100; saturate = 100; zoom = 1; panX = 0; panY = 0;
            saveReaderPref('reader.customBrightness', false);
            saveReaderPref('reader.customBrightnessValue', 0);
            saveReaderPref('reader.colorFilter', false);
            saveReaderPref('reader.levelsWhitePoint', 0);
            saveReaderPref('reader.levelsMidtoneGamma', 0);
            saveReaderPref('reader.levelsBlackPoint', 0);
            saveReaderPref('reader.imageSharpening', 0);
            saveReaderPref('reader.imageDenoise', 0);
            saveReaderPref('reader.imageAdaptiveBinarization', 0);
          }}>
            Restaurar padrões
          </button>
        </div>
      </div>
    </aside>
  {/if}

  <!-- Stage -->
  <div
    class="reader-stage"
    class:continuous={isContinuous}
    class:double={mode === 'double_page'}
    style={`background:${readerStageBg}`}
    bind:this={scrollEl}
    onscroll={onWebtoonScroll}
    onpointerdown={onPointerDown}
    onpointermove={onPointerMove}
    onpointerup={onPointerUp}
    onpointercancel={onPointerUp}
    onclick={onStageClick}
    role="presentation"
  >
    {#if isContinuous}
      <div class="webtoon-stack" style={stackStyle}>
        {#each pages as p, idx (idx)}
          {@const slices = pageSlices.get(idx)}
          {@const pageSrc = showTranslationsPref ? (translatedPages[idx] || imgCache.get(idx)) : imgCache.get(idx)}
          <div class="webtoon-slot" class:gapless={mode === 'webtoon'} data-page-idx={idx} style={slotStyleFor(idx)}>
            {#if idx < winStart || idx > winEnd}
              <div class="webtoon-spacer" aria-hidden="true"></div>
            {:else if slices && slices.length > 0 && !(showTranslationsPref && translatedPages[idx])}
              {#each slices as sl, si (si)}
                <img
                  src={sl.url}
                  width={sl.width}
                  height={sl.height}
                  alt={`Página ${idx + 1} (${si + 1}/${slices.length})`}
                  class="webtoon-img gapless"
                  style={`${cropStyleFor(sl.url)}${imgFilterStyle}`}
                  decoding="async"
                />
              {/each}
            {:else if pageSrc}
              <img
                src={pageSrc}
                width={pageDims.get(idx)?.width ?? p.width}
                height={pageDims.get(idx)?.height ?? p.height}
                alt={`Página ${idx + 1}`}
                class="webtoon-img"
                class:gapless={mode === 'webtoon'}
                style={`${cropStyleFor(pageSrc)}${imgFilterStyle}`}
                decoding="async"
                onload={(e) => recordImgLoad(idx, e)}
              />
            {:else if imgErrors.get(idx)}
              <StatusState mode="error" error={imgErrors.get(idx)!} onRetry={() => retryPage(idx)} onOpenWebView={onOpenWebView} />
            {:else}
              <div class="page-placeholder" onclick={() => loadPage(idx)} role="button" tabindex="0" onkeydown={() => loadPage(idx)}>
                <div class="nox-spinner-sm"></div>
                <span>Carregando página {idx + 1}...</span>
              </div>
            {/if}
          </div>
        {/each}
      </div>
    {:else}
      {@const shown = mode === 'double_page' && currentIndex + 1 < pages.length ? [currentIndex, currentIndex + 1] : [currentIndex]}
      {@const ef = effectiveFitFor(currentIndex)}
      <div class="paged-wrap fit-{ef}" style={pagedStyle}>
        {#each shown as idx (idx)}
          {@const pageSrc = showTranslationsPref ? (translatedPages[idx] || imgCache.get(idx)) : imgCache.get(idx)}
          {@const splitActive = splitDoublePages && mode !== 'double_page' && isWideSpread(idx)}
          {@const showRightFirst = mode === 'rtl'}
          {@const posX = splitActive ? ((splitHalf === 0) === showRightFirst ? 'right' : 'left') : 'center'}
          {#if pageSrc}
            <img
              src={pageSrc}
              alt={`Página ${idx + 1}`}
              class="paged-img fit-{ef}"
              class:split-spread={splitActive}
              style={`${cropStyleFor(pageSrc)}${imgFilterStyle}${ef === 'width' ? `width: ${widthPct}%; max-width: 100%; height: auto;` : ''}${splitActive ? `object-fit: cover; object-position: ${posX} center; width: min(92vw, 920px); max-width: 100%;` : ''}`}
              onload={(e) => recordImgLoad(idx, e)}
              ondblclick={() => {
                if (clickToggleTimer) { clearTimeout(clickToggleTimer); clickToggleTimer = null; }
                zoom = zoom > 1.05 ? 1 : 2.0;
                panX = 0;
                panY = 0;
              }}
            />
          {:else if imgErrors.get(idx)}
            <StatusState mode="error" error={imgErrors.get(idx)!} onRetry={() => retryPage(idx)} onOpenWebView={onOpenWebView} />
          {:else}
            <StatusState mode="loading" title={`Carregando página ${idx + 1}...`} />
          {/if}
        {/each}
      </div>
    {/if}
    {#if onOpenNextChapter && pages.length > 0 && currentIndex >= pages.length - 1}
      <div class="reader-next-transition" data-testid="reader-next-transition" style="margin:24px auto 88px;padding:16px 20px;border-radius:14px;background:rgba(16,9,28,0.92);border:1px solid rgba(var(--accent-rgb,251,191,36),0.45);display:flex;align-items:center;justify-content:space-between;gap:14px;max-width:460px;">
        <div>
          <strong style="display:block;font-size:0.9rem;color:#fff">Fim do capítulo</strong>
          <span style="font-size:0.8rem;color:var(--text-dim)">{nextChapterName || 'Próximo capítulo disponível'}</span>
        </div>
        <button type="button" class="btn btn-accent btn-sm" onclick={onOpenNextChapter}>Próximo capítulo →</button>
      </div>
    {/if}
  </div>

  <!-- Non-blocking screen brightness dim & color filter overlays -->
  {#if customDimOpacity > 0}
    <div class="reader-overlay" style={`background:rgba(0,0,0,${customDimOpacity.toFixed(3)})`} aria-hidden="true"></div>
  {/if}
  {#if colorFilterOverlayStyle}
    <div class="reader-overlay" style={colorFilterOverlayStyle} aria-hidden="true"></div>
  {/if}
  {#if navOverlayVisible}
    <div class="reader-nav-guide" aria-hidden="true">
      <div class="ng-cell ng-prev">{activeNavMode === 'default' || activeNavMode === 'disabled' ? 'HUD' : 'Anterior'}</div>
      <div class="ng-cell ng-menu">HUD / Menu</div>
      <div class="ng-cell ng-next">{activeNavMode === 'default' || activeNavMode === 'disabled' ? 'HUD' : 'Próxima'}</div>
    </div>
  {/if}

  <!-- Vertical Page Navigator -->
  {#if showVerticalNav && hudVisible && !settingsOpen && !ocrOpen}
    <div
      class="vertical-nav-rail"
      class:left={activeVerticalNavOnLeft}
      data-ssiv={alwaysDecodeLongStripWithSSIV ? '1' : '0'}
      data-hw-limit={hardwareBitmapThreshold}
      style={`height:${Math.min(72, Math.round(verticalNavHeight * 0.72))}vh`}
    >
      {#if showPageNumberPref}
        <span class="vn-num">{currentIndex + 1}</span>
      {/if}
      <input
        type="range"
        class="vn-slider"
        aria-label="Navegador vertical de páginas"
        min="0"
        max={Math.max(0, pages.length - 1)}
        value={currentIndex}
        oninput={(e) => {
          const target = Number((e.currentTarget as HTMLInputElement).value);
          currentIndex = target;
          if (isContinuous && scrollEl) {
            (scrollEl.querySelector(`[data-page-idx="${target}"]`) as HTMLElement | null)?.scrollIntoView({ behavior: 'auto', block: 'start' });
          }
        }}
      />
      {#if showPageNumberPref}
        <span class="vn-num">{pages.length}</span>
      {/if}
    </div>
  {/if}

  <!-- Bottom HUD -->
  <footer class="reader-hud bottom">
    <button type="button" class="btn btn-tonal btn-sm" disabled={currentIndex === 0} onclick={() => stepPage(-1)}>
      ← Anterior
    </button>
    {#if !showVerticalNav}
      <input
        type="range"
        class="page-scrubber"
        min="0"
        max={Math.max(0, pages.length - 1)}
        value={currentIndex}
        oninput={(e) => {
          const target = Number((e.currentTarget as HTMLInputElement).value);
          currentIndex = target;
          if (isContinuous && scrollEl) {
            (scrollEl.querySelector(`[data-page-idx="${target}"]`) as HTMLElement | null)?.scrollIntoView({ behavior: 'auto', block: 'start' });
          }
        }}
      />
    {:else}
      <span style="flex:1"></span>
    {/if}
    {#if showPageNumberPref}
      <span class="hud-page-counter">{currentIndex + 1} / {pages.length}</span>
    {/if}
    <button type="button" class="btn btn-primary btn-sm" disabled={currentIndex >= pages.length - 1} onclick={() => stepPage(1)}>
      Próxima →
    </button>
  </footer>
</div>

<style>
  .reader-root {
    position: fixed;
    inset: 0;
    z-index: 80;
    background: #000000;
    color: #f5f2ff;
    display: flex;
    flex-direction: column;
  }
  .reader-hud {
    position: fixed;
    left: 0;
    right: 0;
    z-index: 90;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
    padding: 12px 20px;
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.96);
    transition: transform 200ms ease, opacity 200ms ease;
  }
  .reader-hud.top { top: 0; border-bottom: 1px solid rgba(var(--outline-rgb, 139, 116, 184), 0.25); }
  .reader-hud.bottom { bottom: 0; border-top: 1px solid rgba(var(--outline-rgb, 139, 116, 184), 0.25); }
  .reader-root.hud-hidden .reader-hud.top { transform: translateY(-100%); opacity: 0; pointer-events: none; }
  .reader-root.hud-hidden .reader-hud.bottom { transform: translateY(100%); opacity: 0; pointer-events: none; }
  .reader-root.is-scrolling .reader-hud { transition: none; }

  .hud-left, .hud-right { display: flex; align-items: center; gap: 12px; min-width: 0; }
  .hud-titles { min-width: 0; }
  .hud-title { font-size: 1rem; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .hud-sub { font-size: 0.82rem; color: var(--text-dim); }
  .page-scrubber { flex: 1; accent-color: var(--accent); max-width: 640px; }
  .hud-page-counter { font-size: 0.88rem; font-weight: 700; min-width: 62px; text-align: center; }

  .reader-settings {
    position: fixed;
    top: 66px;
    right: 18px;
    z-index: 95;
    width: min(360px, 92vw);
    max-height: calc(100vh - 140px);
    overflow-y: auto;
    background: rgba(var(--surface-rgb, 18, 11, 32), 0.96);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.38);
    border-radius: 18px;
    padding: 16px;
    display: flex;
    flex-direction: column;
    gap: 16px;
    box-shadow: 0 20px 50px rgba(0, 0, 0, 0.78);
  }
  .rs-section { display: flex; flex-direction: column; gap: 8px; }
  .rs-label { font-size: 0.82rem; font-weight: 700; color: var(--secondary); text-transform: uppercase; letter-spacing: 0.04em; }
  .rs-chips { display: flex; flex-wrap: wrap; gap: 6px; }
  .rs-slider-row { display: grid; grid-template-columns: 1fr auto; gap: 4px 10px; font-size: 0.86rem; color: var(--text-muted); }
  .rs-slider-row input { grid-column: 1 / -1; width: 100%; accent-color: var(--accent); }
  .rs-val { font-weight: 700; color: var(--accent); }

  .reader-stage {
    flex: 1;
    overflow: auto;
    display: flex;
    align-items: center;
    justify-content: center;
    background: #000000;
  }
  .reader-stage.continuous {
    align-items: flex-start;
    padding: 62px 0 76px;
    overflow-anchor: auto;
  }
  .webtoon-stack {
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 0;
    margin: 0 auto;
    min-width: 320px;
  }
  .webtoon-slot {
    width: 100%;
    margin: 0;
    padding: 0;
    line-height: 0;
    content-visibility: auto;
    contain: layout paint style;
  }
  .webtoon-slot:not(.gapless) {
    margin-bottom: 18px;
  }
  .webtoon-spacer {
    width: 100%;
    height: 100%;
  }
  .webtoon-img {
    width: 100%;
    height: auto;
    max-height: none !important;
    display: block;
    user-select: none;
    margin: 0 auto;
  }
  .page-placeholder {
    min-height: 360px;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 10px;
    color: var(--text-dim);
    background: var(--bg);
    line-height: 1.4;
    font-size: 0.9rem;
  }
  .nox-spinner-sm {
    width: 28px;
    height: 28px;
    border-radius: 50%;
    border: 3px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25);
    border-top-color: var(--accent);
    animation: rspin 0.8s linear infinite;
  }
  @keyframes rspin { to { transform: rotate(360deg); } }

  .paged-wrap {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
    width: 100%;
    min-height: 100%;
    padding: 64px 16px 76px;
  }
  .paged-wrap.fit-width {
    align-items: flex-start;
  }
  .paged-img {
    display: block;
    user-select: none;
    transition: transform 120ms ease;
  }
  .paged-img.fit-page {
    max-width: 100%;
    max-height: calc(100vh - 144px);
    width: auto;
    height: auto;
    object-fit: contain;
  }
  .paged-img.fit-height {
    height: calc(100vh - 144px);
    width: auto;
    max-width: none;
    object-fit: contain;
  }
  .paged-img.fit-width {
    width: 100%;
    height: auto;
    max-height: none;
  }
  .paged-img.fit-original {
    width: auto;
    height: auto;
    max-width: none;
    max-height: none;
  }
  .reader-overlay {
    position: fixed;
    inset: 0;
    z-index: 84;
    pointer-events: none;
  }
  .reader-nav-guide {
    position: fixed;
    inset: 60px 0 64px;
    z-index: 86;
    display: grid;
    grid-template-columns: 1fr 1.2fr 1fr;
    pointer-events: none;
    gap: 4px;
    padding: 8px;
  }
  .ng-cell {
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: 14px;
    border: 2px dashed color-mix(in srgb, var(--accent) 55%, transparent);
    font-weight: 700;
    font-size: 0.92rem;
    letter-spacing: 0.03em;
    color: #fff;
    text-shadow: 0 2px 8px rgba(0, 0, 0, 0.85);
  }
  .ng-prev { background: rgba(var(--primary-rgb, 147, 51, 234), 0.16); }
  .ng-menu { background: color-mix(in srgb, var(--accent) 14%, transparent); }
  .ng-next { background: rgba(56, 189, 248, 0.16); }
  .vertical-nav-rail {
    position: fixed;
    right: 12px;
    top: 50%;
    transform: translateY(-50%);
    z-index: 88;
    width: 34px;
    padding: 10px 4px;
    border-radius: 999px;
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.86);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.35);
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }
  .vertical-nav-rail.left { right: auto; left: 12px; }
  .vn-slider {
    flex: 1;
    width: 24px;
    writing-mode: vertical-lr;
    direction: ltr;
    accent-color: var(--accent);
    cursor: pointer;
  }
  .vn-num { font-size: 0.72rem; font-weight: 700; color: var(--accent); line-height: 1; }
  .split-spread { aspect-ratio: 0.71; height: calc(100vh - 144px); }
</style>
