<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { SvelteMap } from 'svelte/reactivity';
  import { DEFAULT_TELEMETRY, parseTelemetry, recordNovelReadingRate, estimateNovelRemainingMin } from '../lib/readingTelemetry';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';

  interface TocEntry {
    title: string;
    chapterIndex: number;
    level: number;
  }

  interface SearchHit {
    chapterIndex: number;
    chapterTitle: string;
    snippet: string;
    matchCount: number;
  }

  interface BookmarkEntry {
    id: string;
    chapterIndex: number;
    chapterTitle: string;
    ratio: number;
    createdAt: string;
  }

  interface Props {
    workTitle: string;
    chapterTitle: string;
    text: string;
    ebookPath?: string;
    toc?: TocEntry[];
    currentChapterIndex?: number;
    totalChapters?: number;
    documentPath?: string;
    documentKind?: string;
    documentFilename?: string;
    initialScrollRatio?: number;
    initialPageIndex?: number;
    hasPrev?: boolean;
    hasNext?: boolean;
    loading?: boolean;
    runtimeLabel?: string;
    onBack: () => void;
    onPrev?: () => void;
    onNext?: () => void;
    onSelectChapter?: (index: number, ratio?: number) => void;
    onPageChange?: (pageIndex: number, totalPages: number) => void;
    onProgress?: (scrollRatio: number) => void;
  }

  let {
    workTitle,
    chapterTitle,
    text,
    ebookPath = '',
    toc = [],
    currentChapterIndex = 0,
    totalChapters = 0,
    documentPath = '',
    documentKind = '',
    documentFilename = '',
    initialScrollRatio = 0,
    initialPageIndex = 0,
    hasPrev = false,
    hasNext = false,
    loading = false,
    runtimeLabel = '',
    onBack,
    onPrev,
    onNext,
    onSelectChapter,
    onPageChange,
    onProgress,
  }: Props = $props();

  let fontFamily = $state<'serif' | 'sans' | 'mono'>('serif');
  let fontSize = $state(19);
  let lineHeight = $state(1.75);
  let maxWidth = $state(740);
  let marginX = $state(28);
  let textAlign = $state<'justify' | 'left' | 'center'>('justify');
  let readMode = $state<'scroll' | 'paged'>('scroll');
  let currentPage = $state(0);
  let totalPages = $state(1);
  let readerTheme = $state<'amoled' | 'obsidian' | 'sepia' | 'light'>('amoled');
  let controlsOpen = $state(false);
  let tocOpen = $state(false);
  let tocTab = $state<'toc' | 'bookmarks' | 'notes'>('toc');
  let searchOpen = $state(false);
  let searchQuery = $state('');
  let searchBusy = $state(false);
  let searchHits = $state<SearchHit[]>([]);
  let allBookmarks = $state<Record<string, BookmarkEntry[]>>({});
  // ADENDO 01 §07: WPM telemetry, annotations/highlights + Markdown export, selection translate, auto-scroll, focus mode
  interface NoteEntry { id: string; chapterIndex: number; chapterTitle: string; quote: string; note: string; createdAt: string; }
  let telemetry = $state(DEFAULT_TELEMETRY);
  let allAnnotations = $state<Record<string, NoteEntry[]>>({});
  let selectedText = $state('');
  let selectionTranslateBusy = $state(false);
  let selectionTranslateResult = $state('');
  let autoScrolling = $state(false);
  let autoScrollSpeed = $state(36);
  let autoScrollRaf = 0;
  let focusMode = $state(false);
  let chapterOpenedAt = Date.now();
  const bookNotes = $derived(allAnnotations[ebookPath || workTitle] ?? []);
  // Integrated PDF viewer (pdfjs-dist legacy, lazy-loaded only when documentKind === 'pdf')
  const isPdfMode = $derived(documentKind === 'pdf' && Boolean(documentPath));
  let pdfDoc = $state<any>(null);
  let pdfDocRef: any = null;
  let pdfLoading = $state(false);
  let pdfError = $state('');
  let pdfPage = $state(1);
  let pdfTotalPages = $state(0);
  let pdfScale = $state(1.0);
  let pdfFitWidth = $state(true);
  let pdfOutlineToc = $state<TocEntry[]>([]);
  let pdfCanvasEl: HTMLCanvasElement | undefined = $state();
  let pdfRenderTask: any = null;
  let pdfLoadGen = 0;
  let pdfLastSavedKey = '';
  const effectiveToc = $derived(isPdfMode ? pdfOutlineToc : toc);

  function emitPdfProgress(page: number, total: number) {
    const safeTotal = Math.max(1, total);
    const ratio = safeTotal > 1 ? Math.max(0, Math.min(1, (page - 1) / (safeTotal - 1))) : 1;
    progressPct = Math.round(ratio * 100);
    const key = `${documentPath}:${page}`;
    if (key !== pdfLastSavedKey) {
      pdfLastSavedKey = key;
      onPageChange?.(page - 1, safeTotal);
      onProgress?.(ratio);
    }
  }

  function goToPdfPage(next: number) {
    if (!pdfTotalPages) return;
    const clamped = Math.max(1, Math.min(pdfTotalPages, next));
    if (clamped !== pdfPage) {
      pdfPage = clamped;
      emitPdfProgress(clamped, pdfTotalPages);
      if (scrollEl) scrollEl.scrollTop = 0;
    }
  }

  function destroyPdfDoc() {
    if (pdfRenderTask) {
      try { pdfRenderTask.cancel(); } catch {}
      pdfRenderTask = null;
    }
    if (pdfDocRef) {
      const old = pdfDocRef;
      pdfDocRef = null;
      void old.destroy().catch(() => {});
    }
    pdfDoc = null;
  }

  async function loadPdfDocument(path: string, startPageIdx: number, startRatio: number) {
    const gen = ++pdfLoadGen;
    pdfLoading = true;
    pdfError = '';
    pdfOutlineToc = [];
    pdfTotalPages = 0;
    pdfLastSavedKey = '';
    try {
      const [pdfjs, workerMod] = await Promise.all([
        import('pdfjs-dist/legacy/build/pdf.mjs'),
        import('pdfjs-dist/legacy/build/pdf.worker.min.mjs?url'),
      ]);
      if (gen !== pdfLoadGen) return;
      pdfjs.GlobalWorkerOptions.workerSrc = workerMod.default;
      const buf = await invoke<ArrayBuffer>('read_cached_novel_document_bytes', { path });
      if (gen !== pdfLoadGen) return;
      const data = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
      const loadingTask = pdfjs.getDocument({ data });
      const doc = await loadingTask.promise;
      if (gen !== pdfLoadGen) {
        await doc.destroy().catch(() => {});
        return;
      }
      if (pdfDocRef && pdfDocRef !== doc) {
        void pdfDocRef.destroy().catch(() => {});
      }
      pdfDocRef = doc;
      pdfDoc = doc;
      const numPages = Math.max(1, Number(doc.numPages) || 1);
      pdfTotalPages = numPages;
      const entries: TocEntry[] = [];
      try {
        const outline = await doc.getOutline();
        if (Array.isArray(outline) && outline.length > 0) {
          const flatten = async (nodes: any[], level: number) => {
            for (const n of nodes) {
              if (!n) continue;
              let pageIdx = 0;
              try {
                let dest = n.dest;
                if (typeof dest === 'string') dest = await doc.getDestination(dest);
                if (Array.isArray(dest) && dest[0]) {
                  pageIdx = await doc.getPageIndex(dest[0]);
                }
              } catch {
                pageIdx = 0;
              }
              entries.push({
                title: String(n.title || `Seção ${entries.length + 1}`),
                chapterIndex: Math.max(0, Math.min(numPages - 1, pageIdx)),
                level: Math.min(3, level),
              });
              if (Array.isArray(n.items) && n.items.length > 0 && entries.length < 400) {
                await flatten(n.items, level + 1);
              }
            }
          };
          await flatten(outline, 0);
        }
      } catch {}
      if (entries.length === 0) {
        if (numPages <= 200) {
          for (let i = 0; i < numPages; i++) {
            entries.push({ title: `Página ${i + 1}`, chapterIndex: i, level: 0 });
          }
        } else {
          const step = Math.ceil(numPages / 100);
          for (let i = 0; i < numPages; i += step) {
            entries.push({ title: `Página ${i + 1}`, chapterIndex: i, level: 0 });
          }
          if (entries[entries.length - 1]?.chapterIndex !== numPages - 1) {
            entries.push({ title: `Página ${numPages}`, chapterIndex: numPages - 1, level: 0 });
          }
        }
      }
      if (gen !== pdfLoadGen) return;
      pdfOutlineToc = entries;
      const targetPage =
        startPageIdx > 0
          ? Math.max(1, Math.min(numPages, startPageIdx + 1))
          : startRatio > 0
            ? Math.max(1, Math.min(numPages, Math.round(startRatio * (numPages - 1)) + 1))
            : 1;
      pdfPage = targetPage;
      pdfFitWidth = true;
      emitPdfProgress(targetPage, numPages);
    } catch (e: any) {
      if (gen !== pdfLoadGen) return;
      pdfError = typeof e === 'string' ? e : (e?.message || 'Falha ao abrir PDF.');
    } finally {
      if (gen === pdfLoadGen) pdfLoading = false;
    }
  }

  $effect(() => {
    if (!isPdfMode) {
      ++pdfLoadGen;
      destroyPdfDoc();
      pdfOutlineToc = [];
      pdfTotalPages = 0;
      pdfError = '';
      pdfLoading = false;
      return;
    }
    const path = documentPath;
    const startIdx = initialPageIndex;
    const startRatio = initialScrollRatio;
    void loadPdfDocument(path, startIdx, startRatio);
    return () => {
      ++pdfLoadGen;
      destroyPdfDoc();
    };
  });

  $effect(() => {
    const doc = pdfDoc;
    const pageNum = pdfPage;
    const canvas = pdfCanvasEl;
    const fit = pdfFitWidth;
    const manualScale = pdfScale;
    if (!isPdfMode || !doc || !canvas) return;
    let cancelled = false;
    (async () => {
      try {
        if (pdfRenderTask) {
          try { pdfRenderTask.cancel(); } catch {}
          pdfRenderTask = null;
        }
        const page = await doc.getPage(pageNum);
        if (cancelled) return;
        const baseVp = page.getViewport({ scale: 1 });
        let scale = manualScale;
        if (fit) {
          const containerW = scrollEl ? Math.max(320, scrollEl.clientWidth - marginX * 2 - 24) : 820;
          scale = Math.max(0.5, Math.min(2.5, containerW / Math.max(1, baseVp.width)));
          pdfScale = Number(scale.toFixed(2));
        }
        const dpr = Math.max(1, Math.min(2.5, window.devicePixelRatio || 1));
        const vp = page.getViewport({ scale });
        canvas.width = Math.floor(vp.width * dpr);
        canvas.height = Math.floor(vp.height * dpr);
        canvas.style.width = `${Math.floor(vp.width)}px`;
        canvas.style.height = `${Math.floor(vp.height)}px`;
        const ctx = canvas.getContext('2d');
        if (!ctx) return;
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        const task = page.render({ canvasContext: ctx, viewport: vp });
        pdfRenderTask = task;
        await task.promise;
        if (pdfRenderTask === task) pdfRenderTask = null;
      } catch (e: any) {
        if (cancelled || e?.name === 'RenderingCancelledException') return;
        pdfError = typeof e === 'string' ? e : (e?.message || 'Erro ao renderizar página do PDF.');
      }
    })();
    return () => {
      cancelled = true;
      if (pdfRenderTask) {
        try { pdfRenderTask.cancel(); } catch {}
        pdfRenderTask = null;
      }
    };
  });
  // R13-P2 §13.4: OS-native local TTS backend (espeak-ng/SAPI WAV) with Web Speech fallback
  let ttsActive = $state(false);
  let ttsPaused = $state(false);
  let ttsRate = $state(1.0);
  let ttsParaIdx = $state(-1);
  let ttsBackend = $state<'native' | 'web' | 'none'>('none');
  let ttsBackendName = $state('');
  let ttsVoices = $state<Array<{ id: string; name: string; lang: string }>>([]);
  let ttsVoice = $state('');
  let ttsError = $state('');
  const ttsWebSupported = typeof window !== 'undefined' && 'speechSynthesis' in window;
  const ttsSupported = $derived(ttsBackend !== 'none');
  let ttsRunGen = 0;
  let ttsAudioEl: HTMLAudioElement | null = null;
  let ttsAudioUrl: string | null = null;
  const ttsPrefetchCache = new Map<string, string>();

  function revokeTtsUrl() {
    if (ttsAudioEl) {
      try { ttsAudioEl.pause(); ttsAudioEl.src = ''; } catch {}
      ttsAudioEl = null;
    }
    if (ttsAudioUrl) {
      try { URL.revokeObjectURL(ttsAudioUrl); } catch {}
      ttsAudioUrl = null;
    }
  }

  function clearTtsPrefetch() {
    for (const u of ttsPrefetchCache.values()) {
      try { URL.revokeObjectURL(u); } catch {}
    }
    ttsPrefetchCache.clear();
  }

  $effect(() => {
    let alive = true;
    invoke<{ available: boolean; backend: string; detail: string }>('tts_get_status')
      .then((st) => {
        if (!alive) return;
        if (st?.available) {
          ttsBackend = 'native';
          ttsBackendName = st.backend || 'native';
          invoke<Array<{ id: string; name: string; lang: string }>>('tts_list_voices')
            .then((vs) => {
              if (!alive) return;
              ttsVoices = Array.isArray(vs) ? vs : [];
              if (!ttsVoice && ttsVoices.length > 0) {
                const pt = ttsVoices.find((v) => v.lang.toLowerCase().startsWith('pt'));
                ttsVoice = pt ? pt.id : ttsVoices[0].id;
              }
            })
            .catch(() => {});
        } else if (ttsWebSupported) {
          ttsBackend = 'web';
          ttsBackendName = 'web-speech';
        }
      })
      .catch(() => {
        if (!alive) return;
        if (ttsWebSupported) {
          ttsBackend = 'web';
          ttsBackendName = 'web-speech';
        }
      });
    return () => { alive = false; };
  });

  function base64WavToObjectUrl(b64: string, mime = 'audio/wav'): string {
    const bin = atob(b64);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return URL.createObjectURL(new Blob([bytes], { type: mime }));
  }

  function stopTts() {
    ++ttsRunGen;
    ttsActive = false;
    ttsPaused = false;
    ttsParaIdx = -1;
    ttsError = '';
    revokeTtsUrl();
    clearTtsPrefetch();
    if (ttsWebSupported) {
      try { window.speechSynthesis.cancel(); } catch {}
    }
  }

  async function prefetchNativePara(idx: number, rate: number, voice: string) {
    if (ttsBackend !== 'native' || idx >= paragraphs.length) return;
    const raw = paragraphs[idx] || '';
    const txt = raw.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
    if (!txt || isImageToken(raw)) return;
    const key = `${idx}|${rate}|${voice}`;
    if (ttsPrefetchCache.has(key)) return;
    try {
      const res = await invoke<{ wavBase64: string; mime: string }>('tts_synthesize_wav', {
        text: txt,
        lang: trNovelToLang || 'pt-BR',
        rate,
        voice: voice || null,
      });
      if (res?.wavBase64) {
        ttsPrefetchCache.set(key, base64WavToObjectUrl(res.wavBase64, res.mime || 'audio/wav'));
      }
    } catch {}
  }

  function speakFrom(idx: number) {
    if (!ttsSupported) return;
    const myGen = ++ttsRunGen;
    revokeTtsUrl();
    if (ttsWebSupported) {
      try { window.speechSynthesis.cancel(); } catch {}
    }
    if (idx >= paragraphs.length) {
      stopTts();
      return;
    }
    const raw = paragraphs[idx] || '';
    const txt = raw.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
    if (!txt || isImageToken(raw)) {
      speakFrom(idx + 1);
      return;
    }
    ttsActive = true;
    ttsPaused = false;
    ttsParaIdx = idx;
    ttsError = '';
    const rate = Math.max(0.7, Math.min(2.0, ttsRate));

    if (ttsBackend === 'native') {
      const key = `${idx}|${rate}|${ttsVoice}`;
      const cachedUrl = ttsPrefetchCache.get(key);
      if (cachedUrl) ttsPrefetchCache.delete(key);
      const startAudio = (objUrl: string) => {
        if (myGen !== ttsRunGen || !ttsActive) {
          try { URL.revokeObjectURL(objUrl); } catch {}
          return;
        }
        ttsAudioUrl = objUrl;
        const audio = new Audio(objUrl);
        ttsAudioEl = audio;
        audio.onended = () => {
          if (myGen !== ttsRunGen || !ttsActive || ttsPaused) return;
          speakFrom(idx + 1);
        };
        audio.onerror = () => {
          if (myGen !== ttsRunGen) return;
          ttsError = 'Falha ao reproduzir áudio TTS.';
          stopTts();
        };
        void prefetchNativePara(idx + 1, rate, ttsVoice);
        audio.play().catch((err) => {
          if (myGen !== ttsRunGen) return;
          ttsError = String(err?.message || 'Reprodução TTS bloqueada.');
        });
      };
      if (cachedUrl) {
        startAudio(cachedUrl);
      } else {
        invoke<{ wavBase64: string; mime: string }>('tts_synthesize_wav', {
          text: txt,
          lang: trNovelToLang || 'pt-BR',
          rate,
          voice: ttsVoice || null,
        })
          .then((res) => startAudio(base64WavToObjectUrl(res.wavBase64, res.mime || 'audio/wav')))
          .catch((e) => {
            if (myGen !== ttsRunGen) return;
            ttsError = typeof e === 'string' ? e : 'Erro na síntese de voz.';
            stopTts();
          });
      }
      return;
    }

    const utt = new SpeechSynthesisUtterance(txt);
    utt.lang = trNovelToLang || 'pt-BR';
    utt.rate = rate;
    utt.onend = () => {
      if (myGen !== ttsRunGen || !ttsActive || ttsPaused) return;
      speakFrom(idx + 1);
    };
    utt.onerror = () => {
      if (myGen !== ttsRunGen) return;
      stopTts();
    };
    window.speechSynthesis.speak(utt);
  }

  function toggleTts() {
    if (!ttsSupported) return;
    if (!ttsActive) {
      speakFrom(Math.max(0, ttsParaIdx >= 0 ? ttsParaIdx : 0));
    } else if (ttsPaused) {
      ttsPaused = false;
      if (ttsBackend === 'native' && ttsAudioEl) {
        ttsAudioEl.play().catch(() => {});
      } else if (ttsWebSupported) {
        try { window.speechSynthesis.resume(); } catch {}
      }
    } else {
      ttsPaused = true;
      if (ttsBackend === 'native' && ttsAudioEl) {
        try { ttsAudioEl.pause(); } catch {}
      } else if (ttsWebSupported) {
        try { window.speechSynthesis.pause(); } catch {}
      }
    }
  }

  $effect(() => () => {
    stopTts();
    if (scrollRafId) cancelAnimationFrame(scrollRafId);
  });
  const imgDataUrls = new SvelteMap<string, string>();
  const imgLoadingSet = new Set<string>();
  const sanitizedHtmlCache = new Map<string, string>();
  const MAX_SANITIZED_CACHE = 4000;
  let scrollRafId = 0;
  let hudVisible = $state(true);
  let hideThreshold = $state<'HIGHEST' | 'HIGH' | 'LOW' | 'LOWEST'>('LOW');
  let scrollEl: HTMLElement | undefined = $state();
  let progressPct = $state(0);
  let lastSaved = 0;
  let lastScrollTop = 0;
  let scrollDeltaAcc = 0;
  let clickStartX = 0;
  let clickStartY = 0;
  let clickStartTime = 0;
  const HIDE_THRESHOLD_PX: Record<string, number> = { HIGHEST: 5, HIGH: 13, LOW: 31, LOWEST: 47 };

  let trAutoTranslateNovels = $state(false);
  let trNovelToLang = $state('pt-BR');
  let trNovelFromLang = $state('auto');
  let trNovelEngine = $state(10);
  let trNovelPreserveHtml = $state(true);
  let trNovelAutoGlossary = $state(true);
  let trNovelStrictOffline = $state(false);
  let trForceTranslate = $state(false);
  let trNovelTranslationFont = $state(3);
  let trGlossaryJson = $state('{}');

  // Chapters kept on each side of the current chapter in memory.
  const KEEP_AROUND = 2;

  let translating = $state(false);
  let translatedParagraphs = $state<string[] | null>(null);
  let showTranslated = $state(false);
  let trBanner = $state<{ msg: string; kind: 'ok' | 'info' | 'err'; allowForce?: boolean } | null>(null);
  let lastChapterKey = '';
  let translateGen = 0;
  let chapterOrder: string[] = [];
  let chapterCache = new Map<string, { translatedParagraphs: string[] | null; showTranslated: boolean }>();

  function trimChapterCache(currentKey: string) {
    let at = chapterOrder.indexOf(currentKey);
    if (at < 0) {
      chapterOrder.push(currentKey);
      at = chapterOrder.length - 1;
    }
    const from = Math.max(0, at - KEEP_AROUND);
    const to = Math.min(chapterOrder.length, at + KEEP_AROUND + 1);
    if (from === 0 && to === chapterOrder.length) return;
    const kept = chapterOrder.slice(from, to);
    const keptSet = new Set(kept);
    for (const k of Array.from(chapterCache.keys())) {
      if (!keptSet.has(k)) chapterCache.delete(k);
    }
    chapterOrder = kept;
  }

  const sourceParagraphs = $derived(
    text
      .split(/\n{2,}|\r\n\r\n/)
      .map((p) => p.trim())
      .filter(Boolean)
  );
  const paragraphs = $derived(
    showTranslated && translatedParagraphs && translatedParagraphs.length > 0
      ? translatedParagraphs
      : sourceParagraphs
  );
  const totalWords = $derived(text.split(/\s+/).filter(Boolean).length);
  const estMinutes = $derived(estimateNovelRemainingMin(Math.round(totalWords * Math.max(0.05, 1 - progressPct / 100)), telemetry.novelWpm));

  function mapEngineOrdinalToProvider(engine: number): string {
    switch (engine) {
      case 0: return 'offline';
      case 3: return 'groq';
      case 6: return 'deepseek';
      case 8: return 'custom';
      case 9: return 'mymemory';
      case 11: return 'grok';
      case 12: return 'openrouter';
      case 13: return 'openai';
      default: return 'google_free';
    }
  }

  function formatProviderLabel(id: string): string {
    switch (id) {
      case 'google_free': return 'Google Free (Ultra)';
      case 'mymemory': return 'MyMemory';
      case 'mymemory_rescue':
      case 'ultra_mymemory_rescue': return 'MyMemory (fallback gratuito)';
      case 'offline': return 'Offline';
      default: return id;
    }
  }

  const SAFE_NOVEL_TAGS = new Set([
    'b', 'i', 'em', 'strong', 'u', 's', 'br', 'span', 'small', 'sup', 'sub', 'blockquote',
    'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'a',
  ]);

  function isImageToken(raw: string): string | null {
    const m = raw.trim().match(/^\[\[IMG:(.+)\]\]$/);
    return m ? m[1].trim() : null;
  }

  const bookKey = $derived(ebookPath || workTitle || chapterTitle);
  const bookBookmarks = $derived(allBookmarks[bookKey] ?? []);

  function normalizeLocalImgPath(raw: string): string {
    if (!raw.startsWith('file://')) return raw;
    let p = raw.slice('file://'.length);
    if (/^\/[A-Za-z]:/.test(p)) p = p.slice(1);
    try { return decodeURIComponent(p); } catch { return p; }
  }

  $effect(() => {
    for (const p of sourceParagraphs) {
      const imgPath = isImageToken(p);
      if (imgPath && !imgDataUrls.has(imgPath) && !imgLoadingSet.has(imgPath)) {
        imgLoadingSet.add(imgPath);
        if (/^https?:\/\//i.test(imgPath)) {
          invoke<string>('resolve_cover_url', {
            pkgName: '',
            sourceId: 'local',
            url: imgPath,
            thumb: false,
            upgradeIfBetter: false,
          })
            .catch(() => '')
            .then((protoUrl) => {
              if (protoUrl) {
                imgDataUrls.set(imgPath, protoUrl);
              } else if (/^https:\/\//i.test(imgPath)) {
                imgDataUrls.set(imgPath, imgPath);
              }
            })
            .finally(() => {
              imgLoadingSet.delete(imgPath);
            });
          continue;
        }
        const normalized = normalizeLocalImgPath(imgPath);
        invoke<string>('resolve_local_image_http', { path: normalized })
          .catch(() => '')
          .then((httpUrl) => {
            if (httpUrl) {
              imgDataUrls.set(imgPath, httpUrl);
              return;
            }
            return invoke<string>('load_local_image_data_url', { path: normalized }).then((url) => {
              if (url) imgDataUrls.set(imgPath, url);
            });
          })
          .catch(() => {})
          .finally(() => {
            imgLoadingSet.delete(imgPath);
          });
      }
    }
  });

  function toggleBookmark() {
    const curRatio = progressPct / 100;
    const list = [...(allBookmarks[bookKey] ?? [])];
    const existingIdx = list.findIndex(
      (b) => b.chapterIndex === currentChapterIndex && Math.abs(b.ratio - curRatio) < 0.05
    );
    if (existingIdx >= 0) {
      list.splice(existingIdx, 1);
    } else {
      list.unshift({
        id: `${Date.now()}_${currentChapterIndex}`,
        chapterIndex: currentChapterIndex,
        chapterTitle,
        ratio: curRatio,
        createdAt: new Date().toISOString(),
      });
    }
    const next = { ...allBookmarks, [bookKey]: list };
    allBookmarks = next;
    savePref('novel.bookmarks.v1', next);
  }

  function removeBookmark(id: string) {
    const list = (allBookmarks[bookKey] ?? []).filter((b) => b.id !== id);
    const next = { ...allBookmarks, [bookKey]: list };
    allBookmarks = next;
    savePref('novel.bookmarks.v1', next);
  }

  async function runBookSearch() {
    const q = searchQuery.trim();
    if (!q) { searchHits = []; return; }
    searchBusy = true;
    try {
      if (ebookPath) {
        const res = await invoke<SearchHit[]>('search_ebook_chapters', { path: ebookPath, query: q });
        searchHits = Array.isArray(res) ? res : [];
      } else {
        const ql = q.toLowerCase();
        const hits: SearchHit[] = [];
        for (const p of sourceParagraphs) {
          const pl = p.toLowerCase();
          const idx = pl.indexOf(ql);
          if (idx >= 0) {
            hits.push({
              chapterIndex: currentChapterIndex,
              chapterTitle,
              snippet: p.slice(Math.max(0, idx - 35), Math.min(p.length, idx + q.length + 75)),
              matchCount: 1,
            });
            if (hits.length >= 25) break;
          }
        }
        searchHits = hits;
      }
    } catch {
      searchHits = [];
    } finally {
      searchBusy = false;
    }
  }

  function escapeHtmlText(str: string): string {
    return str
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  const SAFE_ANCHOR_HREF_RE = /^#[A-Za-z0-9_.:-]+$/;

  function hasInlineNovelHtml(raw: string): boolean {
    return /<\/?(p|b|i|em|strong|u|s|br|span|small|sup|sub|blockquote|h[1-6]|a)\b/i.test(raw);
  }

  function sanitizeNovelParagraphHtml(raw: string): string {
    const cached = sanitizedHtmlCache.get(raw);
    if (cached !== undefined) return cached;
    const trimmed = raw.trim();
    const unwrapped = trimmed.replace(/^<p\b[^>]*>([\s\S]*)<\/p>$/i, '$1');
    let result: string;
    if (typeof DOMParser === 'undefined') {
      result = escapeHtmlText(unwrapped.replace(/<[^>]+>/g, ''));
    } else {
      const doc = new DOMParser().parseFromString(`<div>${unwrapped}</div>`, 'text/html');
      const container = doc.body.firstElementChild;
      if (!container) {
        result = escapeHtmlText(unwrapped);
      } else {
        const serialize = (node: Node): string => {
          if (node.nodeType === Node.TEXT_NODE) return escapeHtmlText(node.textContent || '');
          if (node.nodeType !== Node.ELEMENT_NODE) return '';
          const el = node as Element;
          const tag = el.tagName.toLowerCase();
          if (tag === 'script' || tag === 'style' || tag === 'iframe' || tag === 'object') return '';
          const inner = Array.from(el.childNodes).map(serialize).join('');
          if (tag === 'br') return '<br>';
          if (tag === 'a') {
            const href = (el.getAttribute('href') || '').trim();
            if (SAFE_ANCHOR_HREF_RE.test(href)) {
              return `<a href="${escapeHtmlText(href)}" class="nr-anchor">${inner}</a>`;
            }
            return inner;
          }
          if (!SAFE_NOVEL_TAGS.has(tag)) return inner;
          return `<${tag}>${inner}</${tag}>`;
        };
        result = Array.from(container.childNodes).map(serialize).join('');
      }
    }
    if (sanitizedHtmlCache.size >= MAX_SANITIZED_CACHE) {
      const oldest = sanitizedHtmlCache.keys().next().value;
      if (oldest !== undefined) sanitizedHtmlCache.delete(oldest);
    }
    sanitizedHtmlCache.set(raw, result);
    return result;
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

  function maskHtmlTags(raw: string): { masked: string; tags: Array<[string, string]> } {
    const tags: Array<[string, string]> = [];
    const masked = raw.replace(/<[^>]+>/g, (tag) => {
      const token = `NOXHTML${String(tags.length).padStart(4, '0')}ZXQ`;
      tags.push([token, tag]);
      return token;
    });
    return { masked, tags };
  }

  function restoreHtmlTags(translated: string, tags: Array<[string, string]>): string {
    let out = translated;
    for (const [token, tag] of tags) {
      out = out.replace(token, tag);
    }
    return out;
  }

  function applyTranslationPref(key: string, value: any) {
    if (key === 'tr.autoTranslateNovels') trAutoTranslateNovels = Boolean(value);
    else if (key === 'tr.novelTranslateToLanguage') trNovelToLang = String(value);
    else if (key === 'tr.novelTranslateFromLanguage') trNovelFromLang = String(value);
    else if (key === 'tr.novelTranslationEngine') trNovelEngine = Number(value);
    else if (key === 'tr.novelTranslationPreserveHtml') trNovelPreserveHtml = Boolean(value);
    else if (key === 'tr.novelTranslationAutoGlossary') trNovelAutoGlossary = Boolean(value);
    else if (key === 'tr.novelTranslationStrictOfflineMode') trNovelStrictOffline = Boolean(value);
    else if (key === 'tr.forceTranslate') trForceTranslate = Boolean(value);
    else if (key === 'tr.novelTranslationFont') trNovelTranslationFont = Math.max(0, Math.min(4, Number(value) || 0));
    else if (key === 'tr.glossaryJson') trGlossaryJson = String(value ?? '{}');
  }

  $effect(() => {
    invoke<Record<string, string>>('get_all_app_settings')
      .then((m) => {
        if (m['novel.fontFamily']) fontFamily = JSON.parse(m['novel.fontFamily']);
        if (m['novel.fontSize']) fontSize = Number(JSON.parse(m['novel.fontSize']));
        if (m['novel.lineHeight']) lineHeight = Number(JSON.parse(m['novel.lineHeight']));
        if (m['novel.maxWidth']) maxWidth = Number(JSON.parse(m['novel.maxWidth']));
        if (m['novel.marginX']) marginX = Number(JSON.parse(m['novel.marginX']));
        if (m['novel.textAlign']) {
          const ta = String(JSON.parse(m['novel.textAlign']));
          if (ta === 'justify' || ta === 'left' || ta === 'center') textAlign = ta;
        }
        if (m['novel.readMode']) {
          const rm = String(JSON.parse(m['novel.readMode']));
          if (rm === 'scroll' || rm === 'paged') readMode = rm;
        }
        if (m['novel.bookmarks.v1']) {
          const bm = JSON.parse(m['novel.bookmarks.v1']);
          if (bm && typeof bm === 'object' && !Array.isArray(bm)) allBookmarks = bm;
        }
        if (m['novel.annotations.v1']) {
          const an = JSON.parse(m['novel.annotations.v1']);
          if (an && typeof an === 'object' && !Array.isArray(an)) allAnnotations = an;
        }
        if (m['novel.telemetry.v1']) telemetry = parseTelemetry(m['novel.telemetry.v1']);
        if (m['novel.autoScrollSpeed']) autoScrollSpeed = Math.max(12, Math.min(180, Number(JSON.parse(m['novel.autoScrollSpeed'])) || 36));
        if (m['novel.focusMode']) focusMode = Boolean(JSON.parse(m['novel.focusMode']));
        if (m['novel.theme']) readerTheme = JSON.parse(m['novel.theme']);
        if (m['reader.hideThreshold']) {
          const ht = String(JSON.parse(m['reader.hideThreshold']) || 'LOW').toUpperCase();
          if (ht === 'HIGHEST' || ht === 'HIGH' || ht === 'LOW' || ht === 'LOWEST') hideThreshold = ht;
        }
        const trKeys = [
          'tr.autoTranslateNovels',
          'tr.novelTranslateToLanguage',
          'tr.novelTranslateFromLanguage',
          'tr.novelTranslationEngine',
          'tr.novelTranslationPreserveHtml',
          'tr.novelTranslationAutoGlossary',
          'tr.novelTranslationStrictOfflineMode',
          'tr.forceTranslate',
          'tr.novelTranslationFont',
          'tr.glossaryJson',
        ];
        for (const k of trKeys) {
          if (m[k] !== undefined) {
            try { applyTranslationPref(k, JSON.parse(m[k])); } catch {}
          }
        }
      })
      .catch(() => {});
    const onReaderPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (key === 'reader.hideThreshold') {
        const ht = String(value || 'LOW').toUpperCase();
        if (ht === 'HIGHEST' || ht === 'HIGH' || ht === 'LOW' || ht === 'LOWEST') hideThreshold = ht;
      }
    };
    const onTrPref = (e: Event) => {
      const { key, value } = (e as CustomEvent).detail || {};
      if (typeof key === 'string') applyTranslationPref(key, value);
    };
    window.addEventListener('nox-reader-pref-changed', onReaderPref);
    window.addEventListener('nox-translation-pref-changed', onTrPref);
    return () => {
      window.removeEventListener('nox-reader-pref-changed', onReaderPref);
      window.removeEventListener('nox-translation-pref-changed', onTrPref);
      chapterCache.clear();
      chapterOrder = [];
    };
  });

  $effect(() => {
    if (loading || !text) return;
    const key = `${chapterTitle}\u0000${text.length}\u0000${text.slice(0, 64)}`;
    if (key !== lastChapterKey) {
      if (lastChapterKey && chapterOrder.includes(lastChapterKey)) {
        chapterCache.set(lastChapterKey, { translatedParagraphs, showTranslated });
      }
      lastChapterKey = key;
      trimChapterCache(key);
      const cached = chapterCache.get(key);
      translatedParagraphs = cached?.translatedParagraphs ?? null;
      showTranslated = cached?.showTranslated ?? false;
      trBanner = null;
    }
  });

  async function translateChapter(forceOverride = false) {
    if (translating || loading || sourceParagraphs.length === 0) return;
    if (trNovelStrictOffline) {
      trBanner = {
        kind: 'err',
        msg: 'Modo estritamente offline ativo para Light Novels: tradução externa desabilitada nas configurações.',
      };
      return;
    }
    const providerId = mapEngineOrdinalToProvider(trNovelEngine);
    if (providerId === 'offline') {
      trBanner = {
        kind: 'err',
        msg: 'O motor ML Kit offline não está disponível para Light Novels no desktop. Escolha Ultra Tradução ou outro provedor nas configurações.',
      };
      return;
    }

    const targetKey = lastChapterKey;
    const myGen = ++translateGen;
    translating = true;
    trBanner = { kind: 'info', msg: `Preparando tradução para ${trNovelToLang}...` };
    try {
      const useForce = forceOverride || trForceTranslate;
      const sample = sourceParagraphs.slice(0, 6).join(' ').slice(0, 1200);
      const verdict = await invoke<{ decision: string; detectedLang: string }>('ocr_detect_language', {
        sampleText: sample,
        targetLang: trNovelToLang,
        hintLang: trNovelFromLang !== 'auto' ? trNovelFromLang : null,
        forceTranslate: useForce,
      });
      if (verdict.decision === 'SKIPPED_SAME_LANGUAGE' && !useForce) {
        if (lastChapterKey === targetKey) {
          trBanner = {
            kind: 'info',
            msg: `Capítulo já parece estar em ${verdict.detectedLang}. Tradução dispensada.`,
            allowForce: true,
          };
        }
        return;
      }

      const glossary = trNovelAutoGlossary ? parseGlossaryJson(trGlossaryJson) : {};
      const prepared = sourceParagraphs.map((p) => {
        if (trNovelPreserveHtml) return maskHtmlTags(p);
        const stripped = p.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
        return { masked: stripped, tags: [] as Array<[string, string]> };
      });

      const BATCH_SIZE = 20;
      const out: string[] = [];
      let usedProvider = providerId;
      let usedFallback = false;

      for (let i = 0; i < prepared.length; i += BATCH_SIZE) {
        const slice = prepared.slice(i, i + BATCH_SIZE);
        if (lastChapterKey === targetKey) {
          trBanner = {
            kind: 'info',
            msg: `Traduzindo parágrafos ${i + 1}–${Math.min(i + BATCH_SIZE, prepared.length)} de ${prepared.length}...`,
          };
        }
        const res = await invoke<{ providerUsed: string; translations: string[]; fallbackUsed?: boolean }>('ocr_translate_batch', {
          request: {
            texts: slice.map((item) => item.masked),
            sourceLang: trNovelFromLang !== 'auto' ? trNovelFromLang : (verdict.detectedLang || 'auto'),
            targetLang: trNovelToLang,
            providerId,
            glossary,
          },
          prefs: {
            strictOfflineMode: trNovelStrictOffline,
            preserveHtml: trNovelPreserveHtml,
            glossary,
          },
        });
        usedProvider = res.providerUsed || usedProvider;
        if (res.fallbackUsed) usedFallback = true;
        slice.forEach((item, idx) => {
          const translated = res.translations[idx] ?? item.masked;
          out.push(trNovelPreserveHtml ? restoreHtmlTags(translated, item.tags) : translated);
        });
      }

      if (targetKey && chapterOrder.includes(targetKey)) {
        chapterCache.set(targetKey, { translatedParagraphs: out, showTranslated: true });
      }
      if (lastChapterKey !== targetKey) return;
      translatedParagraphs = out;
      showTranslated = true;
      const provLabel = formatProviderLabel(usedProvider);
      const unitLabel = out.length === 1 ? 'parágrafo' : 'parágrafos';
      trBanner = {
        kind: 'ok',
        msg: usedFallback
          ? `Tradução concluída via ${provLabel} · ${out.length} ${unitLabel}.`
          : `Tradução concluída (${provLabel}) · ${out.length} ${unitLabel}.`,
      };
    } catch (e) {
      if (lastChapterKey !== targetKey) return;
      const raw = typeof e === 'string' ? e : 'Falha ao traduzir capítulo.';
      const isAuth = /401|403|api[_ ]?key|auth|unauthoriz/i.test(raw);
      const isOffline = /erro de rede|dns|connect|timed out|offline|network/i.test(raw);
      const msg = isAuth
        ? `Autenticação necessária ou chave inválida para o provedor selecionado (${raw}).`
        : isOffline
          ? `Sem conexão ou provedor indisponível no momento (${raw}).`
          : raw;
      trBanner = { kind: 'err', msg };
    } finally {
      if (myGen === translateGen) translating = false;
    }
  }

  function savePref(key: string, val: any) {
    invoke('set_app_setting', { key, valueJson: JSON.stringify(val) }).catch(() => {});
  }

  $effect(() => {
    if (!scrollEl || loading || !text) return;
    const mode = readMode;
    if (initialScrollRatio > 0.01 && initialScrollRatio < 0.99) {
      requestAnimationFrame(() => {
        if (!scrollEl) return;
        if (mode === 'paged') {
          const maxX = Math.max(0, scrollEl.scrollWidth - scrollEl.clientWidth);
          totalPages = Math.max(1, Math.round(scrollEl.scrollWidth / Math.max(1, scrollEl.clientWidth)));
          if (maxX > 0) scrollEl.scrollLeft = maxX * initialScrollRatio;
          currentPage = Math.min(totalPages - 1, Math.max(0, Math.round(scrollEl.scrollLeft / Math.max(1, scrollEl.clientWidth))));
        } else {
          const maxS = scrollEl.scrollHeight - scrollEl.clientHeight;
          if (maxS > 0) scrollEl.scrollTop = maxS * initialScrollRatio;
        }
      });
    } else {
      scrollEl.scrollTop = 0;
      scrollEl.scrollLeft = 0;
      currentPage = 0;
      if (mode === 'paged') {
        requestAnimationFrame(() => {
          if (!scrollEl) return;
          totalPages = Math.max(1, Math.round(scrollEl.scrollWidth / Math.max(1, scrollEl.clientWidth)));
        });
      }
    }
  });

  function flushScrollFrame() {
    scrollRafId = 0;
    if (!scrollEl) return;
    let ratio = 0;
    if (readMode === 'paged') {
      const cw = Math.max(1, scrollEl.clientWidth);
      const maxX = Math.max(1, scrollEl.scrollWidth - cw);
      totalPages = Math.max(1, Math.round(scrollEl.scrollWidth / cw));
      currentPage = Math.min(totalPages - 1, Math.max(0, Math.round(scrollEl.scrollLeft / cw)));
      ratio = Math.max(0, Math.min(1, scrollEl.scrollLeft / maxX));
    } else {
      const curTop = scrollEl.scrollTop;
      const dy = curTop - lastScrollTop;
      lastScrollTop = curTop;
      if (!controlsOpen && dy !== 0) {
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
      const maxS = Math.max(1, scrollEl.scrollHeight - scrollEl.clientHeight);
      ratio = Math.max(0, Math.min(1, curTop / maxS));
    }
    const nextPct = Math.round(ratio * 100);
    if (nextPct !== progressPct) progressPct = nextPct;
    const now = Date.now();
    if (now - lastSaved > 2000) {
      lastSaved = now;
      onProgress?.(ratio);
      if (ratio >= 0.25 && totalWords >= 100) {
        const mins = (now - chapterOpenedAt) / 60000;
        const nextTel = recordNovelReadingRate(telemetry, totalWords * ratio, mins);
        if (nextTel !== telemetry) {
          telemetry = nextTel;
          savePref('novel.telemetry.v1', nextTel);
        }
      }
    }
  }

  function onScroll() {
    if (!scrollEl) return;
    if (!scrollRafId) {
      scrollRafId = requestAnimationFrame(flushScrollFrame);
    }
  }

  $effect(() => {
    if (!autoScrolling || readMode !== 'scroll' || !scrollEl) {
      if (autoScrollRaf) { cancelAnimationFrame(autoScrollRaf); autoScrollRaf = 0; }
      return;
    }
    let lastTs = performance.now();
    const step = (ts: number) => {
      if (!autoScrolling || !scrollEl) { autoScrollRaf = 0; return; }
      const dt = Math.min(0.1, (ts - lastTs) / 1000);
      lastTs = ts;
      scrollEl.scrollTop += autoScrollSpeed * dt;
      if (scrollEl.scrollTop + scrollEl.clientHeight >= scrollEl.scrollHeight - 2) {
        autoScrolling = false;
        autoScrollRaf = 0;
        return;
      }
      autoScrollRaf = requestAnimationFrame(step);
    };
    autoScrollRaf = requestAnimationFrame(step);
    return () => { if (autoScrollRaf) { cancelAnimationFrame(autoScrollRaf); autoScrollRaf = 0; } };
  });

  function captureSelection() {
    const s = window.getSelection?.()?.toString().trim() || '';
    selectedText = s.length >= 3 ? s.slice(0, 800) : '';
    if (!selectedText) selectionTranslateResult = '';
  }

  function saveAnnotation() {
    if (!selectedText) return;
    const key = ebookPath || workTitle;
    const entry: NoteEntry = {
      id: `n_${Date.now()}`,
      chapterIndex: currentChapterIndex,
      chapterTitle,
      quote: selectedText,
      note: selectionTranslateResult || '',
      createdAt: new Date().toISOString(),
    };
    const next = { ...allAnnotations, [key]: [entry, ...(allAnnotations[key] ?? [])].slice(0, 200) };
    allAnnotations = next;
    savePref('novel.annotations.v1', next);
    selectedText = '';
    selectionTranslateResult = '';
    try { window.getSelection?.()?.removeAllRanges(); } catch {}
  }

  function removeAnnotation(id: string) {
    const key = ebookPath || workTitle;
    const next = { ...allAnnotations, [key]: (allAnnotations[key] ?? []).filter((n) => n.id !== id) };
    allAnnotations = next;
    savePref('novel.annotations.v1', next);
  }

  function exportNotesMarkdown() {
    const lines = [
      `# ${workTitle} — Anotações`,
      '',
      ...bookNotes.map((n) => `## ${n.chapterTitle}\n> ${n.quote.replace(/\n/g, '\n> ')}${n.note ? `\n\n${n.note}` : ''}\n\n_${n.createdAt.slice(0, 10)}_\n`),
    ];
    const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${(workTitle || 'notas').replace(/[^a-z0-9-_]+/gi, '_')}-notas.md`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  async function translateSelection() {
    if (!selectedText || selectionTranslateBusy) return;
    selectionTranslateBusy = true;
    selectionTranslateResult = '';
    try {
      const glossary = trNovelAutoGlossary ? parseGlossaryJson(trGlossaryJson) : {};
      const res = await invoke<{ providerUsed: string; translations: string[] }>('ocr_translate_batch', {
        request: {
          texts: [selectedText],
          sourceLang: trNovelFromLang || 'auto',
          targetLang: trNovelToLang || 'pt-BR',
          providerId: mapEngineOrdinalToProvider(trNovelEngine),
          glossary,
        },
        prefs: {
          strictOfflineMode: trNovelStrictOffline,
          preserveHtml: false,
          glossary,
        },
      });
      selectionTranslateResult = res?.translations?.[0] || '';
    } catch {
      selectionTranslateResult = 'Falha ao traduzir seleção. Verifique provedor ou conexão.';
    } finally {
      selectionTranslateBusy = false;
    }
  }

  function onStagePointerDown(e: PointerEvent) {
    clickStartX = e.clientX;
    clickStartY = e.clientY;
    clickStartTime = Date.now();
  }

  function onStageClick(e: MouseEvent) {
    if (e.button !== 0) return;
    const target = e.target as HTMLElement | null;
    if (target?.closest('button, input, select, textarea, a, .nr-top, .nr-foot, .nr-settings, .nr-tr-banner, .nr-end-nav')) {
      return;
    }
    const sel = window.getSelection?.()?.toString().trim();
    if (sel) return;
    const dx = Math.abs(e.clientX - clickStartX);
    const dy = Math.abs(e.clientY - clickStartY);
    const dt = Date.now() - clickStartTime;
    if (dx > 8 || dy > 8 || dt > 450) return;
    if (controlsOpen) {
      controlsOpen = false;
      hudVisible = true;
    } else {
      hudVisible = !hudVisible;
    }
  }

  function onKey(e: KeyboardEvent) {
    const tag = (e.target as HTMLElement | null)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    if (e.key === 'Escape') {
      if (searchOpen) searchOpen = false;
      else if (tocOpen) tocOpen = false;
      else if (controlsOpen) controlsOpen = false;
      else onBack();
    } else if (e.key === ' ') {
      if (tag === 'BUTTON' || tag === 'A') return;
      e.preventDefault();
      if (controlsOpen) {
        controlsOpen = false;
        hudVisible = true;
      } else {
        hudVisible = !hudVisible;
      }
    } else if (isPdfMode && (e.key === 'ArrowLeft' || e.key === 'PageUp')) {
      e.preventDefault();
      goToPdfPage(pdfPage - 1);
    } else if (isPdfMode && (e.key === 'ArrowRight' || e.key === 'PageDown')) {
      e.preventDefault();
      goToPdfPage(pdfPage + 1);
    } else if (e.key === 'ArrowLeft') {
      if (readMode === 'paged' && scrollEl && scrollEl.scrollLeft > 10) {
        scrollEl.scrollBy({ left: -scrollEl.clientWidth, behavior: 'smooth' });
      } else if (hasPrev) {
        onPrev?.();
      }
    } else if (e.key === 'ArrowRight') {
      if (readMode === 'paged' && scrollEl && scrollEl.scrollLeft + scrollEl.clientWidth < scrollEl.scrollWidth - 10) {
        scrollEl.scrollBy({ left: scrollEl.clientWidth, behavior: 'smooth' });
      } else if (hasNext) {
        onNext?.();
      }
    }
  }
</script>

<svelte:window onkeydown={onKey} />

<div class="nr-root nr-{readerTheme}" class:hud-hidden={(!hudVisible || focusMode) && !controlsOpen} role="region" aria-label="Leitor de Light Novel">
  <div class="nr-chrome-top">
  <header class="nr-top">
    <button type="button" class="icon-btn" onclick={onBack} title="Voltar (Esc)">
      <Icon name="back" size={20} />
    </button>
    <div class="nr-titles">
      <div class="nr-work">{workTitle}</div>
      <div class="nr-ch">
        {#if isPdfMode}
          {chapterTitle}{pdfTotalPages > 0 ? ` · Página ${pdfPage}/${pdfTotalPages}` : ''} · PDF integrado
        {:else}
          {chapterTitle}{totalChapters > 1 ? ` (${currentChapterIndex + 1}/${totalChapters})` : ''} · <span data-testid="novel-eta">~{estMinutes} min</span>{runtimeLabel ? ` · ${runtimeLabel}` : ''}{showTranslated ? ` · ${trNovelToLang}` : ''}{trAutoTranslateNovels && !showTranslated ? ' · Auto' : ''}
        {/if}
      </div>
    </div>
    {#if effectiveToc.length > 0 || bookBookmarks.length > 0}
      <button type="button" class="icon-btn" onclick={() => { tocOpen = !tocOpen; searchOpen = false; controlsOpen = false; }} title="Sumário e marcadores" aria-label="Sumário e marcadores">
        <Icon name="list" size={18} />
      </button>
    {/if}
    <button type="button" class="icon-btn" onclick={() => { searchOpen = !searchOpen; tocOpen = false; controlsOpen = false; }} title="Buscar no livro" aria-label="Buscar no livro">
      <Icon name="search" size={18} />
    </button>
    <button type="button" class="icon-btn" onclick={toggleBookmark} title={bookBookmarks.some((b) => b.chapterIndex === currentChapterIndex) ? 'Remover marcador' : 'Adicionar marcador'} aria-label="Marcador">
      <Icon name={bookBookmarks.some((b) => b.chapterIndex === currentChapterIndex) ? 'check' : 'bookmark'} size={18} />
    </button>
    {#if ttsSupported && paragraphs.length > 0}
      <button type="button" class="icon-btn" onclick={toggleTts} title={!ttsActive ? `Ouvir capítulo (TTS · ${ttsBackendName || 'local'})` : (ttsPaused ? 'Retomar leitura em voz alta' : 'Pausar leitura em voz alta')} aria-label="Leitura em voz alta">
        <Icon name={!ttsActive || ttsPaused ? 'play' : 'pause'} size={18} />
      </button>
      {#if ttsActive}
        <NoxSelect
          value={String(ttsRate)}
          ariaLabel="Velocidade da voz"
          compact={true}
          minWidth="74px"
          options={[
            { value: '0.8', label: '0.8×' },
            { value: '1', label: '1.0×' },
            { value: '1.25', label: '1.25×' },
            { value: '1.5', label: '1.5×' },
            { value: '2', label: '2.0×' },
          ]}
          onchange={(v) => { ttsRate = Number(v); clearTtsPrefetch(); }}
        />
        {#if ttsVoices.length > 1}
          <NoxSelect
            value={ttsVoice}
            ariaLabel="Voz"
            compact={true}
            minWidth="104px"
            options={ttsVoices.map((v) => ({ value: v.id, label: v.name }))}
            onchange={(v) => { ttsVoice = String(v); clearTtsPrefetch(); }}
          />
        {/if}
        <button type="button" class="icon-btn" onclick={stopTts} title="Parar leitura em voz alta" aria-label="Parar TTS">
          <Icon name="close" size={16} />
        </button>
      {/if}
    {/if}
    {#if translatedParagraphs && translatedParagraphs.length > 0}
      <button
        type="button"
        class="btn btn-tonal btn-sm"
        onclick={() => {
          showTranslated = !showTranslated;
          if (lastChapterKey && chapterOrder.includes(lastChapterKey)) {
            chapterCache.set(lastChapterKey, { translatedParagraphs, showTranslated });
          }
        }}
        title={showTranslated ? 'Exibir texto original' : 'Exibir tradução'}
      >
        {showTranslated ? 'Original' : 'Traduzido'}
      </button>
    {/if}
    <button
      type="button"
      class="btn btn-tonal btn-sm"
      disabled={translating || loading || sourceParagraphs.length === 0}
      onclick={() => translateChapter(false)}
      title={`Traduzir capítulo para ${trNovelToLang}`}
    >
      <Icon name="translate" size={16} />
      <span>{translating ? 'Traduzindo...' : 'Traduzir'}</span>
    </button>
    <button type="button" class="icon-btn" onclick={() => (controlsOpen = !controlsOpen)} title="Configurações de leitura">
      <Icon name="palette" size={20} />
    </button>
  </header>

  {#if trBanner}
    <div class="nr-tr-banner nr-tr-{trBanner.kind}" role="status">
      <span class="nr-tr-msg">{trBanner.msg}</span>
      <div class="nr-tr-actions">
        {#if trBanner.allowForce}
          <button type="button" class="btn btn-accent btn-sm" disabled={translating} onclick={() => translateChapter(true)}>
            Forçar tradução
          </button>
        {/if}
        <button type="button" class="icon-btn" onclick={() => (trBanner = null)} aria-label="Fechar aviso">×</button>
      </div>
    </div>
  {/if}

  {#if controlsOpen}
    <div class="nr-settings">
      <label class="nr-ctl">
        <span>Fonte</span>
        <NoxSelect
          value={fontFamily}
          options={[
            { value: 'serif', label: 'Serifa (Livro)' },
            { value: 'sans', label: 'Sans-serif' },
            { value: 'mono', label: 'Monoespaçada' },
          ]}
          onchange={(v) => { fontFamily = v; savePref('novel.fontFamily', v); }}
        />
      </label>
      <label class="nr-ctl">
        <span>Tema</span>
        <NoxSelect
          value={readerTheme}
          options={[
            { value: 'amoled', label: 'Preto AMOLED' },
            { value: 'obsidian', label: 'Roxo Obsidiana' },
            { value: 'sepia', label: 'Sépia' },
            { value: 'light', label: 'Claro' },
          ]}
          onchange={(v) => { readerTheme = v; savePref('novel.theme', v); }}
        />
      </label>
      <label class="nr-ctl">
        <span>Tamanho ({fontSize}px)</span>
        <input type="range" min="14" max="30" step="1" bind:value={fontSize} oninput={() => savePref('novel.fontSize', fontSize)} />
      </label>
      <label class="nr-ctl">
        <span>Entrelinha ({lineHeight.toFixed(2)})</span>
        <input type="range" min="1.3" max="2.3" step="0.05" bind:value={lineHeight} oninput={() => savePref('novel.lineHeight', lineHeight)} />
      </label>
      <label class="nr-ctl">
        <span>Largura ({maxWidth}px)</span>
        <input type="range" min="520" max="1100" step="20" bind:value={maxWidth} oninput={() => savePref('novel.maxWidth', maxWidth)} />
      </label>
      <label class="nr-ctl">
        <span>Margem ({marginX}px)</span>
        <input type="range" min="16" max="120" step="4" bind:value={marginX} oninput={() => savePref('novel.marginX', marginX)} />
      </label>
      <label class="nr-ctl">
        <span>Alinhamento</span>
        <NoxSelect
          value={textAlign}
          options={[
            { value: 'justify', label: 'Justificado' },
            { value: 'left', label: 'Esquerda' },
            { value: 'center', label: 'Centralizado' },
          ]}
          onchange={(v) => { textAlign = v; savePref('novel.textAlign', v); }}
        />
      </label>
      <label class="nr-ctl">
        <span>Modo</span>
        <NoxSelect
          value={readMode}
          options={[
            { value: 'scroll', label: 'Rolagem contínua' },
            { value: 'paged', label: 'Paginado' },
          ]}
          onchange={(v) => { readMode = v; savePref('novel.readMode', v); }}
        />
      </label>
      <label class="nr-ctl">
        <span>Auto-scroll ({autoScrollSpeed} px/s)</span>
        <div style="display:flex;gap:8px;align-items:center">
          <button type="button" class="btn btn-sm {autoScrolling ? 'btn-accent' : 'btn-tonal'}" onclick={() => (autoScrolling = !autoScrolling)}>
            {autoScrolling ? 'Pausar' : 'Iniciar'}
          </button>
          <input type="range" min="12" max="160" step="4" bind:value={autoScrollSpeed} oninput={() => savePref('novel.autoScrollSpeed', autoScrollSpeed)} />
        </div>
      </label>
      <div class="nr-ctl" style="display:flex;align-items:center;justify-content:space-between">
        <span>Modo foco</span>
        <button role="switch" aria-checked={focusMode} type="button" aria-label="Modo foco" class="nox-switch" class:on={focusMode} onclick={() => { focusMode = !focusMode; savePref('novel.focusMode', focusMode); }}></button>
      </div>
      {#if ttsSupported}
        <label class="nr-ctl">
          <span>Voz (TTS) {ttsRate.toFixed(2)}x</span>
          <input type="range" min="0.75" max="2.0" step="0.05" bind:value={ttsRate} />
        </label>
      {/if}
    </div>
  {/if}

  {#if searchOpen}
    <div class="nr-search-bar">
      <input
        type="search"
        class="nr-search-input"
        placeholder="Buscar texto no livro..."
        bind:value={searchQuery}
        onkeydown={(e) => { if (e.key === 'Enter') runBookSearch(); }}
      />
      <button type="button" class="btn btn-primary btn-sm" disabled={searchBusy} onclick={runBookSearch}>
        {searchBusy ? 'Buscando...' : 'Buscar'}
      </button>
      <button type="button" class="icon-btn" onclick={() => (searchOpen = false)} aria-label="Fechar busca">×</button>
    </div>
    {#if searchHits.length > 0}
      <div class="nr-search-results">
        {#each searchHits as hit, hi (hi)}
          <button
            type="button"
            class="nr-drawer-item"
            onclick={() => {
              searchOpen = false;
              if (hit.chapterIndex !== currentChapterIndex) onSelectChapter?.(hit.chapterIndex, 0);
            }}
          >
            <strong>{hit.chapterTitle} ({hit.matchCount}×)</strong>
            <span class="nr-hit-snip">{hit.snippet}</span>
          </button>
        {/each}
      </div>
    {/if}
  {/if}
  </div>

  {#if tocOpen}
    <aside class="nr-drawer" aria-label="Sumário, marcadores e notas">
      <div class="nr-drawer-tabs">
        <button type="button" class="btn btn-sm" class:btn-primary={tocTab === 'toc'} class:btn-tonal={tocTab !== 'toc'} onclick={() => (tocTab = 'toc')}>
          Sumário ({effectiveToc.length})
        </button>
        <button type="button" class="btn btn-sm" class:btn-primary={tocTab === 'bookmarks'} class:btn-tonal={tocTab !== 'bookmarks'} onclick={() => (tocTab = 'bookmarks')}>
          Marcadores ({bookBookmarks.length})
        </button>
        <button type="button" class="btn btn-sm" class:btn-primary={tocTab === 'notes'} class:btn-tonal={tocTab !== 'notes'} onclick={() => (tocTab = 'notes')}>
          Notas ({bookNotes.length})
        </button>
        <button type="button" class="icon-btn" onclick={() => (tocOpen = false)} aria-label="Fechar">×</button>
      </div>
      <div class="nr-drawer-list">
        {#if tocTab === 'toc'}
          {#each effectiveToc as entry, ti (ti)}
            <button
              type="button"
              class="nr-drawer-item"
              class:active={isPdfMode ? entry.chapterIndex === pdfPage - 1 : entry.chapterIndex === currentChapterIndex}
              style={`padding-left:${12 + Math.min(3, entry.level || 0) * 14}px`}
              onclick={() => {
                tocOpen = false;
                if (isPdfMode) goToPdfPage(entry.chapterIndex + 1);
                else onSelectChapter?.(entry.chapterIndex, 0);
              }}
            >
              <span>{entry.title}</span>
            </button>
          {/each}
        {:else if tocTab === 'notes'}
          {#if bookNotes.length > 0}
            <button type="button" class="btn btn-tonal btn-sm" data-testid="novel-export-notes-btn" style="margin:6px 10px" onclick={exportNotesMarkdown}>
              Exportar Markdown
            </button>
          {/if}
          {#if bookNotes.length === 0}
            <div class="nr-drawer-empty">Selecione qualquer trecho do capítulo para anotar ou traduzir.</div>
          {:else}
            {#each bookNotes as nt (nt.id)}
              <div class="nr-bm-row" style="align-items:flex-start;padding:8px 10px;border-bottom:1px solid rgba(255,255,255,0.08)">
                <div style="flex:1;min-width:0;font-size:0.8rem">
                  <strong style="display:block;color:var(--accent)">{nt.chapterTitle}</strong>
                  <div style="opacity:0.9;margin-top:2px">"{nt.quote}"</div>
                  {#if nt.note}<div style="opacity:0.75;margin-top:4px;font-style:italic">{nt.note}</div>{/if}
                </div>
                <button type="button" class="icon-btn" onclick={() => removeAnnotation(nt.id)} aria-label="Remover nota">×</button>
              </div>
            {/each}
          {/if}
        {:else if bookBookmarks.length === 0}
          <div class="nr-drawer-empty">Nenhum marcador salvo neste livro.</div>
        {:else}
          {#each bookBookmarks as bm (bm.id)}
            <div class="nr-bm-row">
              <button type="button" class="nr-drawer-item" onclick={() => { tocOpen = false; onSelectChapter?.(bm.chapterIndex, bm.ratio); }}>
                <strong>{bm.chapterTitle}</strong>
                <span>{Math.round((bm.ratio || 0) * 100)}%</span>
              </button>
              <button type="button" class="icon-btn" onclick={() => removeBookmark(bm.id)} aria-label="Remover marcador">×</button>
            </div>
          {/each}
        {/if}
      </div>
    </aside>
  {/if}

  {#if selectedText}
    <div style="position:fixed;left:50%;bottom:54px;transform:translateX(-50%);z-index:2020;display:flex;align-items:center;gap:8px;padding:8px 12px;border-radius:999px;background:rgba(16,9,28,0.95);border:1px solid rgba(var(--accent-rgb,251,191,36),0.5);box-shadow:0 12px 28px rgba(0,0,0,0.6)">
      <button type="button" class="btn btn-accent btn-sm" onclick={saveAnnotation}>Anotar</button>
      <button type="button" class="btn btn-tonal btn-sm" disabled={selectionTranslateBusy} onclick={translateSelection}>
        {selectionTranslateBusy ? 'Traduzindo...' : 'Traduzir seleção'}
      </button>
      <button type="button" class="icon-btn" onclick={() => { selectedText = ''; selectionTranslateResult = ''; }} aria-label="Fechar">×</button>
    </div>
    {#if selectionTranslateResult}
      <div style="position:fixed;left:50%;bottom:104px;transform:translateX(-50%);max-width:min(520px,90vw);z-index:2020;padding:10px 14px;border-radius:12px;background:rgba(16,9,28,0.96);border:1px solid rgba(var(--primary-rgb,147,51,234),0.5);color:#f1ecff;font-size:0.84rem">
        {selectionTranslateResult}
      </div>
    {/if}
  {/if}

  <main
    class="nr-scroll"
    class:nr-paged={readMode === 'paged'}
    style={`padding-left:${marginX}px;padding-right:${marginX}px`}
    bind:this={scrollEl}
    onscroll={onScroll}
    onpointerdown={onStagePointerDown}
    onmouseup={captureSelection}
    onclick={onStageClick}
    role="presentation"
  >
    <article
      class="nr-article font-{showTranslated ? (trNovelTranslationFont === 1 ? 'sans' : trNovelTranslationFont === 2 ? 'mono' : 'serif') : fontFamily}"
      style={`max-width:${maxWidth}px;font-size:${fontSize}px;line-height:${lineHeight};--nr-align:${textAlign}`}
    >
      {#if loading || (isPdfMode && pdfLoading)}
        <p class="nr-loading">{isPdfMode ? 'Carregando PDF...' : 'Carregando capítulo...'}</p>
      {:else if isPdfMode}
        <div class="nr-pdf-toolbar">
          <div class="nr-pdf-group">
            <button type="button" class="btn btn-tonal btn-sm" disabled={pdfPage <= 1} onclick={() => goToPdfPage(pdfPage - 1)}>
              Anterior
            </button>
            <span class="nr-pdf-page">Página {pdfPage} / {Math.max(1, pdfTotalPages)}</span>
            <button type="button" class="btn btn-tonal btn-sm" disabled={pdfPage >= pdfTotalPages} onclick={() => goToPdfPage(pdfPage + 1)}>
              Próxima
            </button>
          </div>
          <div class="nr-pdf-group">
            <button type="button" class="btn btn-tonal btn-sm" onclick={() => { pdfFitWidth = false; pdfScale = Math.max(0.5, Number((pdfScale - 0.15).toFixed(2))); }} aria-label="Reduzir zoom">
              -
            </button>
            <span class="nr-pdf-zoom">{Math.round(pdfScale * 100)}%</span>
            <button type="button" class="btn btn-tonal btn-sm" onclick={() => { pdfFitWidth = false; pdfScale = Math.min(3.0, Number((pdfScale + 0.15).toFixed(2))); }} aria-label="Aumentar zoom">
              +
            </button>
            <button type="button" class="btn btn-tonal btn-sm" class:btn-primary={pdfFitWidth} onclick={() => (pdfFitWidth = true)}>
              Ajustar
            </button>
            {#if effectiveToc.length > 0}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => { tocOpen = !tocOpen; tocTab = 'toc'; }}>
                Sumário
              </button>
            {/if}
            <button
              type="button"
              class="btn btn-tonal btn-sm"
              onclick={() => invoke('storage_open_folder', { customPath: documentPath }).catch(() => {})}
            >
              Abrir pasta
            </button>
          </div>
        </div>
        {#if pdfError}
          <div class="nr-loading">
            <p>{pdfError}</p>
            <button type="button" class="btn btn-tonal btn-sm" onclick={onBack}>Voltar à obra</button>
          </div>
        {:else}
          <div class="nr-pdf-stage">
            <canvas bind:this={pdfCanvasEl} class="nr-pdf-canvas"></canvas>
          </div>
        {/if}
      {:else if paragraphs.length === 0}
        <div class="nr-loading">
          <p>Nenhum texto legível encontrado para este capítulo (a fonte pode exigir WebView, JS ou estar com HTML vazio — compatibilidade LNReader #2443).</p>
          <button type="button" class="btn btn-tonal btn-sm" onclick={onBack}>Voltar à obra</button>
        </div>
      {:else}
        <h1 class="nr-h1">{chapterTitle}</h1>
        {#if documentPath && documentKind === 'epub' && ebookPath}
          <div style="display:flex;justify-content:flex-end;margin:-6px 0 14px">
            <button
              type="button"
              class="btn btn-tonal btn-sm"
              style="opacity:0.8"
              onclick={() => invoke('storage_open_folder', { customPath: documentPath }).catch(() => {})}
            >
              Abrir pasta
            </button>
          </div>
        {:else if documentPath}
          <div class="nr-doc-banner" style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 16px;margin:0 0 18px;border-radius:14px;background:rgba(var(--primary-rgb, 147, 51, 234),0.16);border:1px solid rgba(var(--primary-rgb, 168, 85, 247),0.45)">
            <div style="min-width:0">
              <strong style="color:var(--accent);display:block;font-size:13px">{(documentKind || 'doc').toUpperCase()} salvo localmente</strong>
              <span style="font-size:12px;opacity:0.85;word-break:break-all">{documentFilename || documentPath}</span>
            </div>
            <button
              type="button"
              class="btn btn-primary btn-sm"
              style="flex-shrink:0;white-space:nowrap"
              onclick={() => invoke('storage_open_folder', { customPath: documentPath }).catch(() => {})}
            >
              Abrir pasta
            </button>
          </div>
        {/if}
        {#each paragraphs as p, i (i)}
          {@const imgPath = isImageToken(p)}
          {#if imgPath}
            {@const imgSrc = imgDataUrls.get(imgPath)}
            {#if imgSrc}
              <figure class="nr-figure"><img src={imgSrc} alt="Ilustração do livro" class="nr-img" loading="lazy" decoding="async" /></figure>
            {/if}
          {:else if hasInlineNovelHtml(p)}
            <p class="nr-p" class:nr-tts-active={ttsActive && ttsParaIdx === i}>{@html sanitizeNovelParagraphHtml(p)}</p>
          {:else}
            <p class="nr-p" class:nr-tts-active={ttsActive && ttsParaIdx === i}>{p}</p>
          {/if}
        {/each}
        <div class="nr-end-nav">
          <button type="button" class="btn btn-tonal" disabled={!hasPrev} onclick={onPrev}>
            <Icon name="back" size={16} /> Anterior
          </button>
          <button type="button" class="btn btn-primary" disabled={!hasNext} onclick={onNext}>
            Próximo <Icon name="forward" size={16} />
          </button>
        </div>
      {/if}
    </article>
  </main>

  <footer class="nr-foot">
    <div class="nr-bar"><div class="nr-bar-fill" style={`transform:scaleX(${progressPct / 100})`}></div></div>
    <span>{isPdfMode ? `Pág ${pdfPage}/${Math.max(1, pdfTotalPages)} · ` : readMode === 'paged' ? `Pág ${currentPage + 1}/${totalPages} · ` : ''}{progressPct}%</span>
  </footer>
</div>

<style>
  .nr-root {
    position: fixed;
    inset: 0;
    z-index: 1950;
    display: flex;
    flex-direction: column;
  }
  .nr-amoled { background: #000000; color: #eceaf5; }
  .nr-obsidian { background: #0c0716; color: #f1ecff; }
  .nr-sepia { background: #f4ecd8; color: #3a2d1d; }
  .nr-light { background: #ffffff; color: #1b1625; }

  .nr-chrome-top {
    position: absolute;
    left: 0;
    right: 0;
    top: 0;
    z-index: 30;
    display: flex;
    flex-direction: column;
    background: inherit;
    transition: transform 200ms ease, opacity 200ms ease;
    will-change: transform, opacity;
  }
  .nr-top {
    position: relative;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 18px;
    border-bottom: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25);
    background: inherit;
    flex-shrink: 0;
  }
  .nr-titles { flex: 1; min-width: 0; }
  .nr-work { font-size: 0.85rem; opacity: 0.72; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .nr-ch { font-size: 0.98rem; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

  .nr-settings {
    position: relative;
    z-index: 25;
    display: flex;
    flex-wrap: wrap;
    gap: 14px;
    padding: 12px 20px;
    border-bottom: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25);
    background: rgba(var(--surface-rgb, 18, 11, 32), 0.98);
    color: #fff;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .nr-ctl {
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: 0.78rem;
    color: #cfc4e8;
    min-width: 140px;
  }

  .nr-scroll {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    overscroll-behavior-y: contain;
    padding: 80px 28px 72px;
    -webkit-overflow-scrolling: touch;
  }
  .nr-article { margin: 0 auto; }
  .font-serif { font-family: "Georgia", "Liberation Serif", "Noto Serif", serif; }
  .font-sans { font-family: var(--font-sans); }
  .font-mono { font-family: var(--font-mono); }

  .nr-h1 { font-size: 1.5em; margin: 0 0 1.2em; line-height: 1.25; }
  .nr-p {
    margin: 0 0 1.05em;
    text-align: var(--nr-align, justify);
    hyphens: auto;
    content-visibility: auto;
    contain-intrinsic-size: auto 84px;
  }
  .nr-figure { margin: 1.2em auto; text-align: center; }
  .nr-img { max-width: 100%; max-height: 75vh; border-radius: 8px; object-fit: contain; }
  :global(.nr-anchor) { color: var(--accent, #a855f7); text-decoration: underline; }
  .nr-paged { overflow-x: auto; overflow-y: hidden; scroll-snap-type: x mandatory; }
  .nr-paged .nr-article { column-width: 560px; column-gap: 48px; height: 100%; max-width: none !important; }
  .nr-drawer {
    position: absolute; top: 56px; right: 16px; bottom: 44px; width: min(360px, 92vw);
    z-index: 40; display: flex; flex-direction: column; border-radius: 14px;
    background: rgba(var(--surface-rgb, 18, 11, 32), 0.98); border: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.4);
    color: #f1ecff; overflow: hidden; box-shadow: 0 16px 48px rgba(0, 0, 0, 0.55);
  }
  .nr-drawer-tabs { display: flex; gap: 6px; padding: 10px 12px; border-bottom: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.25); align-items: center; }
  .nr-drawer-list { flex: 1; overflow-y: auto; padding: 6px 0; }
  .nr-drawer-item {
    width: 100%; text-align: left; display: flex; flex-direction: column; gap: 2px;
    padding: 9px 14px; border: 0; background: transparent; color: inherit; cursor: pointer; font-size: 0.86rem;
  }
  .nr-drawer-item:hover { background: rgba(var(--primary-rgb, 168, 85, 247), 0.16); }
  .nr-drawer-item.active { background: rgba(var(--primary-rgb, 168, 85, 247), 0.28); color: var(--accent); font-weight: 600; }
  .nr-drawer-empty { padding: 24px 16px; font-size: 0.85rem; opacity: 0.7; text-align: center; }
  .nr-bm-row { display: flex; align-items: center; padding-right: 6px; }
  .nr-search-bar {
    display: flex; align-items: center; gap: 8px; padding: 8px 18px;
    background: rgba(var(--surface-rgb, 18, 11, 32), 0.98); border-bottom: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.25); flex-shrink: 0;
  }
  .nr-search-input {
    flex: 1; padding: 6px 12px; border-radius: 8px; border: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.35);
    background: rgba(0, 0, 0, 0.35); color: #fff; font-size: 0.88rem;
  }
  .nr-search-results {
    max-height: 220px; overflow-y: auto; background: rgba(var(--surface-rgb, 18, 11, 32), 0.98);
    border-bottom: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.35); flex-shrink: 0;
  }
  .nr-hit-snip { font-size: 0.78rem; opacity: 0.78; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .nr-loading { opacity: 0.7; text-align: center; padding: 64px 0; }
  .nr-end-nav {
    display: flex;
    justify-content: space-between;
    gap: 12px;
    margin-top: 40px;
    padding-top: 20px;
    border-top: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25);
  }
  .nr-foot {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: 30;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 18px;
    font-size: 0.76rem;
    opacity: 0.85;
    background: inherit;
    border-top: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.2);
    flex-shrink: 0;
    transition: transform 200ms ease, opacity 200ms ease;
    will-change: transform, opacity;
  }
  .nr-root.hud-hidden .nr-chrome-top { transform: translateY(-100%); opacity: 0; pointer-events: none; }
  .nr-root.hud-hidden .nr-foot { transform: translateY(100%); opacity: 0; pointer-events: none; }
  .nr-bar { flex: 1; height: 4px; border-radius: 99px; background: rgba(var(--primary-rgb, 147, 51, 234), 0.22); overflow: hidden; }
  .nr-bar-fill { width: 100%; height: 100%; background: var(--accent); transform-origin: left center; will-change: transform; }

  .nr-tr-banner {
    position: relative;
    z-index: 22;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 8px 18px;
    font-size: 0.82rem;
    border-bottom: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.28);
    flex-shrink: 0;
  }
  .nr-tr-info { background: #1e1333; color: #f1ecff; }
  .nr-tr-ok { background: #0f291c; color: #4ade80; }
  .nr-tr-err { background: #301219; color: #fca5a5; }
  .nr-sepia .nr-tr-info, .nr-light .nr-tr-info { background: #ede3ff; color: #2b1847; }
  .nr-sepia .nr-tr-ok, .nr-light .nr-tr-ok { background: #e3f7eb; color: #166534; }
  .nr-sepia .nr-tr-err, .nr-light .nr-tr-err { background: #fee2e2; color: #991b1b; }
  .nr-tr-msg { flex: 1; min-width: 0; }
  .nr-tr-actions { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }
  .nr-tts-active { background: rgba(var(--primary-rgb, 147, 51, 234), 0.16); border-radius: 8px; padding: 2px 6px; }
  .nr-pdf-toolbar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 10px 14px;
    margin: 0 auto 14px;
    max-width: 960px;
    border-radius: 12px;
    background: rgba(var(--surface-rgb, 18, 11, 32), 0.92);
    border: 1px solid rgba(var(--primary-rgb, 168, 85, 247), 0.35);
    color: #f1ecff;
  }
  .nr-pdf-group { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  .nr-pdf-page, .nr-pdf-zoom { font-size: 0.85rem; font-weight: 600; min-width: 58px; text-align: center; }
  .nr-pdf-stage { display: flex; justify-content: center; width: 100%; overflow-x: auto; padding-bottom: 24px; }
  .nr-pdf-canvas { background: #fff; border-radius: 6px; box-shadow: 0 10px 32px rgba(0, 0, 0, 0.45); max-width: 100%; height: auto; }
</style>
