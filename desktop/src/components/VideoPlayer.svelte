<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { tick } from 'svelte';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';
  import type { PlayerStatus } from '../lib/types';

  interface VideoSourceOption {
    url: string;
    quality?: string;
    headers?: Record<string, string>;
  }

  interface EpisodeOption {
    url: string;
    name: string;
    episodeNumber?: number;
  }

  interface Props {
    sourceUrl?: string;
    title?: string;
    episodeName?: string;
    initialPositionSec?: number;
    headers?: Record<string, string>;
    subtitlePaths?: string[];
    videoOptions?: VideoSourceOption[];
    episodes?: EpisodeOption[];
    currentEpisodeUrl?: string;
    immersive?: boolean;
    minimized?: boolean;
    resolving?: boolean;
    onCancelLoad?: () => void;
    onClose?: () => void;
    onToggleMinimize?: () => void;
    onSelectEpisode?: (ep: EpisodeOption) => void;
    onPlaybackStarted?: (durSec: number) => void;
    onPauseChange?: (paused: boolean, posSec: number, durSec: number) => void;
    onProgress?: (posSec: number, durSec: number) => void;
    onSeek?: (posSec: number, durSec: number, paused: boolean) => void;
    onPreResolveNext?: () => void;
  }

  type ExtendedPlayerStatus = PlayerStatus & {
    cacheDurationSec?: number;
    bufferedSec?: number;
  };

  let {
    sourceUrl = '',
    title = '',
    episodeName = '',
    initialPositionSec = 0,
    headers = {},
    subtitlePaths = [],
    videoOptions = [],
    episodes = [],
    currentEpisodeUrl = '',
    immersive = true,
    minimized = false,
    resolving = false,
    onCancelLoad,
    onClose,
    onToggleMinimize,
    onSelectEpisode,
    onPlaybackStarted,
    onPauseChange,
    onProgress,
    onSeek,
    onPreResolveNext,
  }: Props = $props();

  let activeUrl = $state('');
  let activeHeaders = $state<Record<string, string>>({});
  let status = $state<ExtendedPlayerStatus>({
    embeddedAvailable: false,
    backendName: 'libmpv',
    playing: false,
    paused: true,
    title: '',
    positionSec: 0,
    durationSec: 0,
    cacheDurationSec: 0,
    volume: 100,
    muted: false,
    speed: 1,
    hwdecCurrent: 'auto',
    width: 0,
    height: 0,
    frameSeq: 0,
    audioTracks: [],
    subtitleTracks: [],
    activeAudio: -1,
    activeSub: -1,
  });

  let canvas: HTMLCanvasElement | undefined = $state();
  let videoEl: HTMLVideoElement | undefined = $state();
  let playerRoot: HTMLDivElement | undefined = $state();
  let useHtml5Fallback = $state(false);
  let errorMsg = $state('');
  let loading = $state(false);
  let showHud = $state(true);
  let showEpisodes = $state(false);
  let pollTimer: number | undefined;
  let frameTimer: number | undefined;
  let frameActive = false;
  let forceFrameOnce = false;
  let openGen = 0;
  let renderLoopGen = 0;
  let mounted = true;
  let lastFrameSeq = 0;
  let startedNotified = false;
  let lastNotifiedPaused: boolean | null = null;
  let lastProgressSave = 0;
  let hwdecMode = $state('auto-copy');
  let prefSkipLength = $state(10);
  let prefSkipIntro = $state(true);
  let prefIntroLen = $state(85);
  let prefPanelOpacity = $state(60);
  let prefRememberVolume = $state(true);
  let prefAutoPlayNext = $state(true);
  let prefAutoplayEnabled = $state(false);
  let prefProgressThreshold = $state(0.85);
  let prefTimeToDisappear = $state(4000);
  let prefSmoothSeek = $state(false);
  let prefDebanding = $state('NONE');
  let prefGpuNext = $state(false);
  let prefAnime4k = $state('OFF');
  let prefYuv420p = $state(true);
  let prefCacheSec = $state(120);
  let prefAudioLang = $state('jpn,ja,pt-BR,por,eng');
  let prefAudioPitch = $state(true);
  let prefAudioChannels = $state('auto-safe');
  let prefVolumeBoostCap = $state(130);
  let prefSubLang = $state('pt-BR,pt,por,eng');
  let prefSubFontSize = $state(55);
  let prefSubScale = $state(1.0);
  let prefSubBold = $state(false);
  let prefSubItalic = $state(false);
  let prefSubPos = $state(100);
  let prefSubBlackBars = $state(false);
  let prefMpvConf = $state('');
  let prefMpvScripts = $state(false);
  let prefInvertDuration = $state(false);
  let prefRememberBrightness = $state(false);
  let prefDisplayVolPer = $state(true);
  let prefShowLoading = $state(true);
  let prefShowCurrentChapter = $state(true);
  let prefShowSeekBar = $state(false);
  let prefAllowGesturesInPanels = $state(false);
  let prefGestureHorizontalSeek = $state(true);
  let prefSwapVolumeBrightness = $state(false);
  let prefLeftDoubleClick = $state('seek');
  let prefCenterDoubleClick = $state('play_pause');
  let prefRightDoubleClick = $state('seek');
  let prefMediaPrevious = $state('switch');
  let prefMediaPlayPause = $state('play_pause');
  let prefMediaNext = $state('switch');
  let prefAutoSkipIntro = $state(false);
  let prefNetflixIntroSkip = $state(false);
  let prefWaitingTimeIntroSkip = $state(5);
  let prefAniSkipEnabled = $state(false);
  let prefDisableAniSkipOnChapters = $state(true);
  let prefStatsPage = $state(0);
  let prefSpeedPresets = $state<number[]>([0.5, 0.75, 1.0, 1.25, 1.5, 2.0]);
  let prefSubWhitelist = $state('');
  let prefSubBlacklist = $state('');
  let prefScreenshotSubtitles = $state(false);
  let prefShowFailedHosters = $state(false);
  let prefShowEmptyHosters = $state(false);
  let prefAlwaysExternal = $state(false);
  let prefExternalPlayer = $state('');
  let prefMpvInput = $state('');
  let prefSkipSeen = $state(false);
  let prefPreservePosition = $state(true);
  let prefSwitchOnFailure = $state(true);
  let prefHideControls = $state(true);
  // AD04-01: Unified default 'bottom_centered' (Alternative B) with configurable 'center_overlay' (Alternative A)
  let prefControlsLayout = $state<'bottom_centered' | 'center_overlay'>('bottom_centered');
  let prefEnablePip = $state(true);
  let prefPipOnExit = $state(false);
  let prefPipEpisodeToasts = $state(true);
  let prefPipReplaceWithPrevious = $state(false);
  let prefSkipDupe = $state(true);
  let prefSkipFiltered = $state(true);
  let prefGestureVolBright = $state(false);
  let autoAdvancedForUrl = $state('');
  let autoIntroSkippedForUrl = $state('');
  let thresholdMarkedForUrl = $state('');
  let preResolvedForUrl = $state('');
  let seekTrackEl: HTMLDivElement | undefined = $state();
  let isSeeking = $state(false);
  let dragSeekSec = $state(0);
  let hoverSeekSec = $state<number | null>(null);
  let hoverSeekPct = $state(0);
  let aspectMode = $state('auto');
  // R13 Adendo 01: MPV quality profile, secondary subtitle, audio delay
  let prefQualityProfile = $state<'auto' | 'eco' | 'balanced' | 'high'>('auto');
  let secondarySubId = $state<number | null>(null);
  let audioDelaySec = $state(0);
  let triedServerUrls = $state<string[]>([]);
  let debandOn = $state(false);
  let subDelaySec = $state(0);
  let showExtraControls = $state(false);
  let extSubPath = $state('');
  let prefsReady = $state(false);
  // ADENDO 01 §05: Marathon countdown, PiP/always-on-top, time markers, per-work prefs, auto-quality, stall recovery
  let prefMarathonMode = $state(true);
  let prefAutoQuality = $state(true);
  let marathonCountdown = $state<number | null>(null);
  let marathonTimer: number | undefined;
  let marathonCancelledForUrl = $state('');
  let pipAlwaysOnTop = $state(false);
  let allTimeMarkers = $state<Record<string, Array<{ id: string; sec: number; label: string; epName: string }>>>({});
  let allWorkPrefs = $state<Record<string, { speed?: number; aid?: number; sid?: number }>>({});
  let lastProgressPos = -1;
  let lastProgressChangeMs = 0;
  let stallRecoverCount = 0;
  const workPrefKey = $derived((title || activeUrl || 'work').trim().toLowerCase().slice(0, 120));
  const currentMarkers = $derived(allTimeMarkers[workPrefKey] ?? []);
  const hoveredChapterLabel = $derived.by(() => {
    if (hoverSeekSec === null) return '';
    const chaps = status.chapters ?? [];
    for (let i = chaps.length - 1; i >= 0; i--) {
      if (hoverSeekSec >= chaps[i].timeSec) return chaps[i].title || '';
    }
    return '';
  });
  const hoveredMarkerLabel = $derived.by(() => {
    if (hoverSeekSec === null || currentMarkers.length === 0) return '';
    const hit = currentMarkers.find((m) => Math.abs(m.sec - hoverSeekSec!) <= Math.max(4, safeDurationSec * 0.015));
    return hit ? hit.label : '';
  });

  const hudBgAlpha = $derived(Math.max(0.28, Math.min(0.96, prefPanelOpacity / 100 + 0.25)));
  const safeDurationSec = $derived(Math.max(0, Number.isFinite(status.durationSec) ? status.durationSec : 0));
  const safePositionSec = $derived(
    safeDurationSec > 0 && Number.isFinite(status.positionSec)
      ? Math.min(safeDurationSec, Math.max(0, status.positionSec))
      : 0
  );
  const bufferedAheadSec = $derived(Math.max(0, Number(status.cacheDurationSec ?? status.bufferedSec ?? 0) || 0));
  const displayPositionSec = $derived(isSeeking ? dragSeekSec : safePositionSec);
  const playedPct = $derived(
    safeDurationSec > 0 ? Math.min(100, Math.max(0, (displayPositionSec / safeDurationSec) * 100)) : 0
  );
  const bufferedPct = $derived(
    safeDurationSec > 0
      ? Math.min(100, Math.max(playedPct, ((safePositionSec + bufferedAheadSec) / safeDurationSec) * 100))
      : 0
  );

  $effect(() => {
    invoke<Record<string, string>>('get_all_app_settings')
      .then((all) => {
        const g = (k: string) => {
          try {
            return all[k] !== undefined ? JSON.parse(all[k]) : undefined;
          } catch {
            return undefined;
          }
        };
        if (g('player.skipLength') !== undefined) prefSkipLength = Math.max(2, Number(g('player.skipLength')) || 10);
        if (g('player.skipIntro') !== undefined) prefSkipIntro = Boolean(g('player.skipIntro'));
        if (g('player.defaultIntroLen') !== undefined) prefIntroLen = Math.max(15, Number(g('player.defaultIntroLen')) || 85);
        if (g('player.panelOpacity') !== undefined) prefPanelOpacity = Math.max(10, Math.min(100, Number(g('player.panelOpacity')) || 60));
        if (g('player.rememberVolume') !== undefined) prefRememberVolume = Boolean(g('player.rememberVolume'));
        if (g('player.autoPlayNext') !== undefined) prefAutoPlayNext = Boolean(g('player.autoPlayNext'));
        if (g('player.progressThreshold') !== undefined) prefProgressThreshold = Math.max(0.5, Math.min(1, Number(g('player.progressThreshold')) || 0.85));
        if (g('player.timeToDisappear') !== undefined) prefTimeToDisappear = Math.max(1000, Math.min(30000, Number(g('player.timeToDisappear')) || 4000));
        if (g('player.smoothSeek') !== undefined) prefSmoothSeek = Boolean(g('player.smoothSeek'));
        if (g('player.debanding') !== undefined) {
          prefDebanding = String(g('player.debanding') || 'NONE');
          debandOn = prefDebanding !== 'NONE';
        }
        if (g('player.gpuNext') !== undefined) prefGpuNext = Boolean(g('player.gpuNext'));
        if (g('player.anime4k') !== undefined) prefAnime4k = String(g('player.anime4k') || 'OFF');
        if (g('player.yuv420p') !== undefined) prefYuv420p = Boolean(g('player.yuv420p'));
        if (g('player.cacheSec') !== undefined) prefCacheSec = Math.max(10, Math.min(600, Number(g('player.cacheSec')) || 120));
        if (g('player.audioLang') !== undefined) prefAudioLang = String(g('player.audioLang') || '');
        if (g('player.audioPitch') !== undefined) prefAudioPitch = Boolean(g('player.audioPitch'));
        if (g('player.audioChannels') !== undefined) prefAudioChannels = String(g('player.audioChannels') || 'auto-safe');
        if (g('player.volumeBoostCap') !== undefined) prefVolumeBoostCap = Math.max(100, Math.min(300, Number(g('player.volumeBoostCap')) || 130));
        if (g('player.subLang') !== undefined) prefSubLang = String(g('player.subLang') || '');
        if (g('player.subFontSize') !== undefined) prefSubFontSize = Math.max(16, Math.min(120, Number(g('player.subFontSize')) || 55));
        if (g('player.subScale') !== undefined) prefSubScale = Math.max(0.25, Math.min(3, Number(g('player.subScale')) || 1.0));
        if (g('player.subBold') !== undefined) prefSubBold = Boolean(g('player.subBold'));
        if (g('player.subItalic') !== undefined) prefSubItalic = Boolean(g('player.subItalic'));
        if (g('player.subPos') !== undefined) prefSubPos = Math.max(0, Math.min(100, Number(g('player.subPos')) || 100));
        if (g('player.subBlackBars') !== undefined) prefSubBlackBars = Boolean(g('player.subBlackBars'));
        if (g('player.subDelay') !== undefined) subDelaySec = Number(g('player.subDelay')) || 0;
        if (g('player.aspect') !== undefined) aspectMode = String(g('player.aspect') || 'auto');
        if (g('player.qualityProfile') !== undefined) {
          const qp = String(g('player.qualityProfile') || 'auto');
          if (qp === 'auto' || qp === 'eco' || qp === 'balanced' || qp === 'high') prefQualityProfile = qp;
        }
        if (g('player.audioDelay') !== undefined) audioDelaySec = (Number(g('player.audioDelay')) || 0) / 1000;
        if (g('player.mpvConf') !== undefined) prefMpvConf = String(g('player.mpvConf') || '');
        if (g('player.mpvScripts') !== undefined) prefMpvScripts = Boolean(g('player.mpvScripts'));
        if (g('player.hwdec') !== undefined) hwdecMode = g('player.hwdec') ? 'auto-copy' : 'no';
        if (g('player.invertDuration') !== undefined) prefInvertDuration = Boolean(g('player.invertDuration'));
        if (g('player.rememberBrightness') !== undefined) prefRememberBrightness = Boolean(g('player.rememberBrightness'));
        if (g('player.displayVolPer') !== undefined) prefDisplayVolPer = Boolean(g('player.displayVolPer'));
        if (g('player.showLoading') !== undefined) prefShowLoading = Boolean(g('player.showLoading'));
        if (g('player.showCurrentChapter') !== undefined) prefShowCurrentChapter = Boolean(g('player.showCurrentChapter'));
        if (g('player.showSeekBar') !== undefined) prefShowSeekBar = Boolean(g('player.showSeekBar'));
        if (g('player.allowGesturesInPanels') !== undefined) prefAllowGesturesInPanels = Boolean(g('player.allowGesturesInPanels'));
        if (g('player.gestureHorizontalSeek') !== undefined) prefGestureHorizontalSeek = Boolean(g('player.gestureHorizontalSeek'));
        if (g('player.swapVolumeBrightness') !== undefined) prefSwapVolumeBrightness = Boolean(g('player.swapVolumeBrightness'));
        if (g('player.leftDoubleClick') !== undefined) prefLeftDoubleClick = String(g('player.leftDoubleClick'));
        if (g('player.centerDoubleClick') !== undefined) prefCenterDoubleClick = String(g('player.centerDoubleClick'));
        if (g('player.rightDoubleClick') !== undefined) prefRightDoubleClick = String(g('player.rightDoubleClick'));
        if (g('player.mediaPrevious') !== undefined) prefMediaPrevious = String(g('player.mediaPrevious'));
        if (g('player.mediaPlayPause') !== undefined) prefMediaPlayPause = String(g('player.mediaPlayPause'));
        if (g('player.mediaNext') !== undefined) prefMediaNext = String(g('player.mediaNext'));
        if (g('player.autoSkipIntro') !== undefined) prefAutoSkipIntro = Boolean(g('player.autoSkipIntro'));
        if (g('player.netflixIntroSkip') !== undefined) prefNetflixIntroSkip = Boolean(g('player.netflixIntroSkip'));
        if (g('player.waitingTimeIntroSkip') !== undefined) prefWaitingTimeIntroSkip = Math.max(1, Number(g('player.waitingTimeIntroSkip')) || 5);
        if (g('player.aniSkipEnabled') !== undefined) prefAniSkipEnabled = Boolean(g('player.aniSkipEnabled'));
        if (g('player.disableAniSkipOnChapters') !== undefined) prefDisableAniSkipOnChapters = Boolean(g('player.disableAniSkipOnChapters'));
        if (g('player.statsPage') !== undefined) prefStatsPage = Number(g('player.statsPage')) || 0;
        if (Array.isArray(g('player.speedPresets'))) prefSpeedPresets = g('player.speedPresets').map(Number).filter((n: number) => Number.isFinite(n) && n >= 0.25 && n <= 4);
        if (typeof g('player.subWhitelist') === 'string') prefSubWhitelist = g('player.subWhitelist');
        if (typeof g('player.subBlacklist') === 'string') prefSubBlacklist = g('player.subBlacklist');
        if (g('player.screenshotSubtitles') !== undefined) prefScreenshotSubtitles = Boolean(g('player.screenshotSubtitles'));
        if (g('player.showFailedHosters') !== undefined) prefShowFailedHosters = Boolean(g('player.showFailedHosters'));
        if (g('player.showEmptyHosters') !== undefined) prefShowEmptyHosters = Boolean(g('player.showEmptyHosters'));
        if (g('player.alwaysExternal') !== undefined) prefAlwaysExternal = Boolean(g('player.alwaysExternal'));
        if (typeof g('player.externalPlayer') === 'string') prefExternalPlayer = g('player.externalPlayer');
        if (typeof g('player.mpvInput') === 'string') prefMpvInput = g('player.mpvInput');
        if (g('player.skipSeen') !== undefined) prefSkipSeen = Boolean(g('player.skipSeen'));
        if (g('player.preservePosition') !== undefined) prefPreservePosition = Boolean(g('player.preservePosition'));
        if (g('player.switchOnFailure') !== undefined) prefSwitchOnFailure = Boolean(g('player.switchOnFailure'));
        if (g('player.hideControls') !== undefined) prefHideControls = Boolean(g('player.hideControls'));
        if (g('player.controlsLayout') === 'center_overlay' || g('player.controlsLayout') === 'bottom_centered') {
          prefControlsLayout = g('player.controlsLayout');
        }
        if (g('player.enablePip') !== undefined) prefEnablePip = Boolean(g('player.enablePip'));
        if (g('player.pipOnExit') !== undefined) prefPipOnExit = Boolean(g('player.pipOnExit'));
        if (g('player.pipEpisodeToasts') !== undefined) prefPipEpisodeToasts = Boolean(g('player.pipEpisodeToasts'));
        if (g('player.pipReplaceWithPrevious') !== undefined) prefPipReplaceWithPrevious = Boolean(g('player.pipReplaceWithPrevious'));
        if (g('player.skipDupe') !== undefined) prefSkipDupe = Boolean(g('player.skipDupe'));
        if (g('player.skipFiltered') !== undefined) prefSkipFiltered = Boolean(g('player.skipFiltered'));
        if (g('player.gestureVolumeBrightness') !== undefined) prefGestureVolBright = Boolean(g('player.gestureVolumeBrightness'));
        if (g('player.autoplayEnabled') !== undefined) prefAutoplayEnabled = Boolean(g('player.autoplayEnabled'));
        if (g('player.marathonMode') !== undefined) prefMarathonMode = Boolean(g('player.marathonMode'));
        if (g('player.autoQuality') !== undefined) prefAutoQuality = Boolean(g('player.autoQuality'));
        const tm = g('player.timeMarkers.v1');
        if (tm && typeof tm === 'object' && !Array.isArray(tm)) allTimeMarkers = tm;
        const wp = g('player.workPrefs.v1');
        if (wp && typeof wp === 'object' && !Array.isArray(wp)) allWorkPrefs = wp;
        if (prefRememberVolume && g('player.lastVolume') !== undefined) {
          const lv = Number(g('player.lastVolume'));
          if (Number.isFinite(lv)) status = { ...status, volume: Math.max(0, Math.min(prefVolumeBoostCap, lv)) };
        }
        if (g('player.fullscreen') === true) {
          playerRoot?.requestFullscreen?.().catch(() => {});
        }
        prefsReady = true;
      })
      .catch(() => { prefsReady = true; });
    const onPrefChanged = (ev: Event) => {
      const detail = (ev as CustomEvent<{ key?: string; value?: unknown }>).detail;
      if (detail?.key === 'player.controlsLayout' && (detail.value === 'center_overlay' || detail.value === 'bottom_centered')) {
        prefControlsLayout = detail.value;
      }
    };
    window.addEventListener('nox-appearance-pref-changed', onPrefChanged);
    return () => window.removeEventListener('nox-appearance-pref-changed', onPrefChanged);
  });

  const epIdx = $derived(episodes.findIndex((e) => e.url === currentEpisodeUrl));
  const hasPrevEp = $derived(epIdx >= 0 && epIdx < episodes.length - 1);
  const hasNextEp = $derived(epIdx > 0);

  $effect(() => {
    if (!playerRoot) return;
    const ro = new ResizeObserver((entries) => {
      const rect = entries[0]?.contentRect;
      if (!rect) return;
      const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
      const w = Math.max(320, Math.min(1920, Math.round(rect.width * dpr)));
      const h = Math.max(180, Math.min(1080, Math.round(rect.height * dpr)));
      invoke('mpv_set_render_size', { width: w, height: h }).catch(() => {});
    });
    ro.observe(playerRoot);
    return () => ro.disconnect();
  });

  $effect(() => {
    if (resolving && activeUrl) {
      ++openGen;
      ++renderLoopGen;
      frameActive = false;
      activeUrl = '';
      if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; }
      if (frameTimer) { clearTimeout(frameTimer); frameTimer = undefined; }
      invoke('mpv_command_action', { action: 'stop', value: '' }).catch(() => {});
    }
  });

  function compactStreamLabel(raw: string | undefined, idx: number, workTitle: string): string {
    let s = String(raw || '').replace(/[\r\n]+/g, ' · ').trim();
    const wt = String(workTitle || '').trim();
    if (wt) {
      const esc = wt.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      s = s.replace(new RegExp(esc, 'gi'), '');
    }
    s = s
      .replace(/[^\p{L}\p{N}\s·.\-+/()]/gu, '')
      .replace(/\s*·\s*(?:·\s*)+/g, ' · ')
      .replace(/\s{2,}/g, ' ')
      .replace(/^[·\-\s]+|[·\-\s]+$/g, '');
    if (!s) return `Servidor ${idx + 1}`;
    return s.length > 18 ? `${s.slice(0, 17).trimEnd()}…` : s;
  }

  function formatMediaTitle(base: string, ep: string): string {
    let cleanBase = (base || '').trim();
    const baseParts = cleanBase.split(/\s*[—–]\s*/).map((s) => s.trim()).filter(Boolean);
    if (baseParts.length >= 2 && baseParts.every((p) => p.toLowerCase() === baseParts[0].toLowerCase())) {
      cleanBase = baseParts[0];
    }
    const cleanEp = (ep || '').trim();
    if (cleanEp && cleanEp.toLowerCase() !== cleanBase.toLowerCase()) {
      return cleanBase ? `${cleanBase} — ${cleanEp}` : cleanEp;
    }
    return cleanBase || cleanEp || 'Project Nox Video';
  }

  $effect(() => {
    if (sourceUrl && sourceUrl !== activeUrl) {
      activeUrl = sourceUrl;
      activeHeaders = headers || {};
      startedNotified = false;
      lastNotifiedPaused = null;
      lastFrameSeq = 0;
      const displayTitle = formatMediaTitle(title, episodeName);
      openMedia(sourceUrl, displayTitle, activeHeaders, initialPositionSec);
    }
  });

  // Register OS mediaSession controls
  $effect(() => {
    if (typeof navigator === 'undefined' || !('mediaSession' in navigator)) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: episodeName || title || 'Project Nox',
        artist: title || 'Anime',
      });
      navigator.mediaSession.setActionHandler('play', () => togglePlay());
      navigator.mediaSession.setActionHandler('pause', () => togglePlay());
      navigator.mediaSession.setActionHandler('seekbackward', () => seekDelta(-10));
      navigator.mediaSession.setActionHandler('seekforward', () => seekDelta(10));
    } catch {}
  });

  $effect(() => {
    mounted = true;
    return () => {
      mounted = false;
      ++openGen;
      ++renderLoopGen;
      frameActive = false;
      if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; }
      if (frameTimer) { clearTimeout(frameTimer); frameTimer = undefined; }
      if (marathonTimer) { clearInterval(marathonTimer); marathonTimer = undefined; }
      if (pipAlwaysOnTop) {
        invoke('player_set_always_on_top', { enabled: false }).catch(() => {});
      }
      invoke('mpv_command_action', { action: 'stop', value: '' }).catch(() => {});
    };
  });

  function fmtTime(sec: number): string {
    const s = Math.max(0, Math.floor(sec || 0));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const rem = s % 60;
    const mm = String(m).padStart(2, '0');
    const ss = String(rem).padStart(2, '0');
    return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
  }

  function isViewportTarget(target: EventTarget | null): boolean {
    const el = target as HTMLElement | null;
    if (!el) return false;
    if (el.closest('button, input, select, textarea, a, .hud-top, .hud-bottom, .seek-bar, .ep-drawer, .extra-popover, .player-err')) {
      return false;
    }
    return true;
  }

  function getHtml5BufferedAheadSec(el: HTMLVideoElement): number {
    try {
      const t = el.currentTime || 0;
      for (let i = 0; i < el.buffered.length; i++) {
        const start = el.buffered.start(i);
        const end = el.buffered.end(i);
        if (start <= t + 0.5 && end >= t) {
          return Math.max(0, end - t);
        }
      }
    } catch {}
    return 0;
  }

  function maybeTriggerPreResolve(posSec: number, durSec: number) {
    const epKey = currentEpisodeUrl || activeUrl;
    if (!epKey || !onPreResolveNext) return;
    if (preResolvedForUrl === epKey) return;
    if (durSec > 0 && posSec / durSec >= 0.75) {
      preResolvedForUrl = epKey;
      onPreResolveNext();
    }
  }

  function saveWorkPref(patch: { speed?: number; aid?: number; sid?: number }) {
    const next = { ...allWorkPrefs, [workPrefKey]: { ...(allWorkPrefs[workPrefKey] ?? {}), ...patch } };
    allWorkPrefs = next;
    invoke('set_app_setting', { key: 'player.workPrefs.v1', valueJson: JSON.stringify(next) }).catch(() => {});
  }

  function addTimeMarker() {
    if (safeDurationSec <= 0) return;
    const sec = Math.max(0, Math.round(safePositionSec));
    const list = allTimeMarkers[workPrefKey] ?? [];
    const entry = { id: `m_${Date.now()}`, sec, label: `Marcador ${fmtTime(sec)}`, epName: episodeName || '' };
    const next = { ...allTimeMarkers, [workPrefKey]: [...list.filter((m) => Math.abs(m.sec - sec) > 2), entry].sort((a, b) => a.sec - b.sec).slice(-40) };
    allTimeMarkers = next;
    invoke('set_app_setting', { key: 'player.timeMarkers.v1', valueJson: JSON.stringify(next) }).catch(() => {});
  }

  function cancelMarathon() {
    if (marathonTimer) { clearInterval(marathonTimer); marathonTimer = undefined; }
    marathonCountdown = null;
    marathonCancelledForUrl = activeUrl;
  }

  function startMarathonCountdown() {
    if (!hasNextEp || marathonTimer || marathonCancelledForUrl === activeUrl) return;
    marathonCountdown = 5;
    marathonTimer = window.setInterval(() => {
      if (marathonCountdown === null) return;
      if (marathonCountdown <= 1) {
        if (marathonTimer) { clearInterval(marathonTimer); marathonTimer = undefined; }
        marathonCountdown = null;
        autoAdvancedForUrl = activeUrl;
        const curNum = episodes[epIdx]?.episodeNumber;
        let nextIdx = epIdx - 1;
        if (prefSkipDupe && curNum !== undefined) {
          while (nextIdx > 0 && episodes[nextIdx]?.episodeNumber === curNum) nextIdx--;
        }
        const nextEp = episodes[nextIdx];
        if (nextEp) onSelectEpisode?.(nextEp);
      } else {
        marathonCountdown = marathonCountdown - 1;
      }
    }, 1000);
  }

  async function togglePipMode() {
    if (useHtml5Fallback && videoEl && typeof (videoEl as any).requestPictureInPicture === 'function') {
      try {
        if (document.pictureInPictureElement) await document.exitPictureInPicture();
        else await (videoEl as any).requestPictureInPicture();
        return;
      } catch {}
    }
    pipAlwaysOnTop = !pipAlwaysOnTop;
    try {
      await invoke('player_set_always_on_top', { enabled: pipAlwaysOnTop });
      if (pipAlwaysOnTop && !minimized) onToggleMinimize?.();
    } catch {}
  }

  function calcSeekFromClientX(clientX: number): { sec: number; pct: number } | null {
    if (!seekTrackEl || safeDurationSec <= 0) return null;
    const rect = seekTrackEl.getBoundingClientRect();
    if (rect.width <= 0) return null;
    const ratio = Math.min(1, Math.max(0, (clientX - rect.left) / rect.width));
    return { sec: ratio * safeDurationSec, pct: ratio * 100 };
  }

  function onSeekPointerDown(e: PointerEvent) {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.stopPropagation();
    const pos = calcSeekFromClientX(e.clientX);
    if (!pos) return;
    e.preventDefault();
    seekTrackEl?.focus?.({ preventScroll: true });
    isSeeking = true;
    dragSeekSec = pos.sec;
    hoverSeekSec = pos.sec;
    hoverSeekPct = pos.pct;
    try {
      (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
    } catch {}
  }

  function onSeekPointerMove(e: PointerEvent) {
    const pos = calcSeekFromClientX(e.clientX);
    if (!pos) {
      hoverSeekSec = null;
      return;
    }
    hoverSeekSec = pos.sec;
    hoverSeekPct = pos.pct;
    if (isSeeking) {
      dragSeekSec = pos.sec;
    }
  }

  function onSeekPointerUp(e: PointerEvent) {
    if (!isSeeking) return;
    e.stopPropagation();
    const pos = calcSeekFromClientX(e.clientX);
    const targetSec = pos ? pos.sec : dragSeekSec;
    isSeeking = false;
    dragSeekSec = targetSec;
    try {
      const target = e.currentTarget as HTMLElement;
      if (target.hasPointerCapture(e.pointerId)) target.releasePointerCapture(e.pointerId);
    } catch {}
    if (e.pointerType !== 'mouse') hoverSeekSec = null;
    if (safeDurationSec > 0) void seekTo(targetSec);
  }

  function onSeekPointerCancel(e: PointerEvent) {
    if (!isSeeking) return;
    isSeeking = false;
    hoverSeekSec = null;
    try {
      const target = e.currentTarget as HTMLElement;
      if (target.hasPointerCapture(e.pointerId)) target.releasePointerCapture(e.pointerId);
    } catch {}
  }

  function onSeekPointerLeave() {
    if (!isSeeking) hoverSeekSec = null;
  }

  function onSeekKeyDown(e: KeyboardEvent) {
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      e.stopPropagation();
      if (safeDurationSec > 0) void seekTo(Math.max(0, safePositionSec - prefSkipLength));
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      e.stopPropagation();
      if (safeDurationSec > 0) void seekTo(Math.min(safeDurationSec, safePositionSec + prefSkipLength));
    } else if (e.key === 'Home') {
      e.preventDefault();
      e.stopPropagation();
      if (safeDurationSec > 0) void seekTo(0);
    } else if (e.key === 'End') {
      e.preventDefault();
      e.stopPropagation();
      if (safeDurationSec > 0) void seekTo(safeDurationSec);
    }
  }

  function onViewportClick(e: MouseEvent) {
    if (!isViewportTarget(e.target)) return;
    if (showExtraControls) {
      showExtraControls = false;
      return;
    }
    if (showEpisodes) {
      showEpisodes = false;
      return;
    }
    // Issue 6.14: HUD visibility toggles EXCLUSIVELY on click (no hover/move/auto-hide timers!)
    showHud = !showHud;
  }

  function runDblClickAction(action: string, side: 'left' | 'center' | 'right') {
    if (action === 'none') return;
    if (action === 'play_pause') { togglePlay(); return; }
    if (action === 'fullscreen') { toggleFullscreen(); return; }
    if (action === 'seek') {
      if (side === 'left') seekDelta(-prefSkipLength);
      else if (side === 'right') seekDelta(prefSkipLength);
      else togglePlay();
      return;
    }
    toggleFullscreen();
  }

  function onViewportDblClick(e: MouseEvent) {
    if (!isViewportTarget(e.target)) return;
    const rect = playerRoot?.getBoundingClientRect();
    if (!rect || rect.width <= 0) { toggleFullscreen(); return; }
    const xRatio = (e.clientX - rect.left) / rect.width;
    if (xRatio < 0.33) runDblClickAction(prefLeftDoubleClick, 'left');
    else if (xRatio > 0.66) runDblClickAction(prefRightDoubleClick, 'right');
    else runDblClickAction(prefCenterDoubleClick, 'center');
  }

  function toggleInvertDuration() {
    prefInvertDuration = !prefInvertDuration;
    invoke('set_app_setting', { key: 'player.invertDuration', valueJson: JSON.stringify(prefInvertDuration) }).catch(() => {});
  }

  let cachedImgData: ImageData | null = null;
  let cachedImgW = 0;
  let cachedImgH = 0;
  let lastRenderW = 0;
  let lastRenderH = 0;
  let emptyFramePolls = 0;

  async function renderLoop(myLoopGen: number) {
    if (!frameActive || !mounted || myLoopGen !== renderLoopGen) return;
    if (!canvas) {
      requestAnimationFrame(() => renderLoop(myLoopGen));
      return;
    }
    // Skip redundant mpv_get_frame IPC polling while paused and current frame is already drawn
    if (status.paused && lastFrameSeq > 0 && !forceFrameOnce) {
      frameTimer = window.setTimeout(() => {
        frameTimer = undefined;
        renderLoop(myLoopGen);
      }, 150);
      return;
    }
    forceFrameOnce = false;
    const ctx = canvas.getContext('2d', { alpha: false });
    if (!ctx) {
      requestAnimationFrame(() => renderLoop(myLoopGen));
      return;
    }
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const maxW = Math.min(1920, Math.round((canvas.clientWidth || 1280) * dpr));
    const maxH = Math.min(1080, Math.round((canvas.clientHeight || 720) * dpr));
    // Never upscale lower-res video (e.g. 720p anime) into larger CPU/IPC buffers.
    const vidW = status.videoWidth > 0 ? status.videoWidth : maxW;
    const vidH = status.videoHeight > 0 ? status.videoHeight : maxH;
    const targetW = Math.max(320, Math.min(maxW, vidW));
    const targetH = Math.max(180, Math.min(maxH, vidH));
    if (Math.abs(targetW - lastRenderW) > 32 || Math.abs(targetH - lastRenderH) > 32) {
      lastRenderW = targetW;
      lastRenderH = targetH;
      invoke('mpv_set_render_size', { width: targetW, height: targetH }).catch(() => {});
    }
    let gotNewFrame = false;
    try {
      const raw = await invoke<ArrayBuffer | Uint8Array | number[]>('mpv_get_frame', { lastSeq: lastFrameSeq });
      if (!frameActive || !mounted || myLoopGen !== renderLoopGen) return;
      let bytes: Uint8Array | null = null;
      if (raw instanceof ArrayBuffer) bytes = new Uint8Array(raw);
      else if (raw instanceof Uint8Array) bytes = raw;
      else if (Array.isArray(raw)) bytes = new Uint8Array(raw);
      if (bytes && bytes.byteLength > 16) {
        const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
        const seqLow = dv.getUint32(0, true);
        const seqHigh = dv.getUint32(4, true);
        const seq = seqLow + seqHigh * 4294967296;
        const w = dv.getUint32(8, true);
        const h = dv.getUint32(12, true);
        if (seq > lastFrameSeq && w > 0 && h > 0 && bytes.byteLength === 16 + w * h * 4) {
          gotNewFrame = true;
          emptyFramePolls = 0;
          lastFrameSeq = seq;
          if (canvas.width !== w || canvas.height !== h) {
            canvas.width = w;
            canvas.height = h;
          }
          if (!cachedImgData || cachedImgW !== w || cachedImgH !== h) {
            cachedImgData = new ImageData(w, h);
            cachedImgW = w;
            cachedImgH = h;
          }
          cachedImgData.data.set(new Uint8ClampedArray(bytes.buffer, bytes.byteOffset + 16, w * h * 4));
          ctx.putImageData(cachedImgData, 0, 0);
          if (loading) loading = false;
        }
      }
    } catch {}
    if (frameActive && mounted && myLoopGen === renderLoopGen) {
      if (gotNewFrame) {
        requestAnimationFrame(() => renderLoop(myLoopGen));
      } else {
        emptyFramePolls++;
        // Pace IPC polling on 24–30fps content viewed on 120–144Hz monitors to save CPU/IPC.
        if (emptyFramePolls >= 2) {
          frameTimer = window.setTimeout(() => {
            frameTimer = undefined;
            renderLoop(myLoopGen);
          }, Math.min(18, 6 + emptyFramePolls * 2));
        } else {
          requestAnimationFrame(() => renderLoop(myLoopGen));
        }
      }
    }
  }

  async function openMedia(url: string, mediaTitle: string, reqHeaders: Record<string, string>, startSec = 0) {
    if (!url.trim()) return;
    const myGen = ++openGen;
    ++renderLoopGen;
    frameActive = false;
    if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; }
    if (frameTimer) { clearTimeout(frameTimer); frameTimer = undefined; }
    loading = true;
    errorMsg = '';
    useHtml5Fallback = false;
    try {
      const st = await invoke<PlayerStatus>('mpv_load', {
        source: url.trim(),
        title: mediaTitle,
        startSeconds: Math.max(0, startSec || 0),
        subtitlePaths: (subtitlePaths || []).filter((p) => typeof p === 'string' && p.trim().length > 0),
        headers: reqHeaders || {},
      });
      if (!mounted || myGen !== openGen) return;
      status = st;
      if (st.embeddedAvailable) {
        // Re-apply persisted player.* settings once libmpv runtime exists.
        void invoke('mpv_apply_prefs').catch(() => {});
        void invoke('mpv_command_action', { action: 'set_quality_profile', value: prefQualityProfile }).catch(() => {});
        const savedWp = allWorkPrefs[workPrefKey];
        if (savedWp?.speed) void invoke('mpv_command_action', { action: 'set_speed', value: String(savedWp.speed) }).catch(() => {});
        if (savedWp?.aid && savedWp.aid > 0) void invoke('mpv_command_action', { action: 'set_aid', value: String(savedWp.aid) }).catch(() => {});
        if (savedWp?.sid !== undefined) void invoke('mpv_command_action', { action: 'set_sid', value: String(savedWp.sid) }).catch(() => {});
        void prefsReady;
        frameActive = true;
        forceFrameOnce = true;
        const myLoopGen = ++renderLoopGen;
        await tick();
        if (!mounted || myGen !== openGen) return;
        renderLoop(myLoopGen);
        if (pollTimer) clearInterval(pollTimer);
        pollTimer = window.setInterval(async () => {
          if (!mounted || myGen !== openGen) {
            if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; }
            return;
          }
          try {
            const next = await invoke<PlayerStatus>('mpv_get_status');
            if (!mounted || myGen !== openGen) return;
            status = next;
            if (next.playing && (next.durationSec > 0 || next.positionSec > 0)) {
              loading = false;
              if (!startedNotified) {
                startedNotified = true;
                lastNotifiedPaused = next.paused;
                onPlaybackStarted?.(next.durationSec);
              } else if (lastNotifiedPaused !== next.paused) {
                lastNotifiedPaused = next.paused;
                onPauseChange?.(next.paused, next.positionSec, next.durationSec);
              }
              const now = Date.now();
              if (now - lastProgressSave > 3000) {
                lastProgressSave = now;
                onProgress?.(next.positionSec, next.durationSec);
              }
              if (
                prefAutoSkipIntro &&
                autoIntroSkippedForUrl !== activeUrl &&
                next.durationSec > prefIntroLen + 30 &&
                next.positionSec >= 1.0 &&
                next.positionSec < Math.min(20, prefIntroLen)
              ) {
                autoIntroSkippedForUrl = activeUrl;
                seekTo(prefIntroLen);
              }
              if (
                next.durationSec > 10 &&
                next.positionSec / next.durationSec >= prefProgressThreshold &&
                thresholdMarkedForUrl !== activeUrl
              ) {
                thresholdMarkedForUrl = activeUrl;
                onProgress?.(next.durationSec, next.durationSec);
              }
              maybeTriggerPreResolve(next.positionSec, next.durationSec);
              // Stall recovery (up to 2 retries before falling back to next server/lower quality)
              if (!next.paused && next.durationSec > 10) {
                if (Math.abs(next.positionSec - lastProgressPos) > 0.15) {
                  lastProgressPos = next.positionSec;
                  lastProgressChangeMs = now;
                  stallRecoverCount = 0;
                } else if (lastProgressChangeMs > 0 && now - lastProgressChangeMs > 7000) {
                  lastProgressChangeMs = now;
                  if (stallRecoverCount < 2) {
                    stallRecoverCount++;
                    void openMedia(activeUrl, formatMediaTitle(title, episodeName), activeHeaders, next.positionSec);
                    return;
                  } else if (prefAutoQuality && videoOptions.length > 1) {
                    const alt = videoOptions.find((v) => v.url !== activeUrl && /360|480|720/i.test(v.quality || ''))
                      || videoOptions.find((v) => v.url !== activeUrl);
                    if (alt) {
                      stallRecoverCount = 0;
                      switchQuality(alt.url);
                      return;
                    }
                  }
                }
              }
              if (
                prefAutoPlayNext &&
                hasNextEp &&
                next.durationSec > 30 &&
                next.positionSec >= next.durationSec - 1.2 &&
                autoAdvancedForUrl !== activeUrl
              ) {
                if (prefMarathonMode) {
                  startMarathonCountdown();
                } else {
                  autoAdvancedForUrl = activeUrl;
                  const curNum = episodes[epIdx]?.episodeNumber;
                  let nextIdx = epIdx - 1;
                  if (prefSkipDupe && curNum !== undefined) {
                    while (nextIdx > 0 && episodes[nextIdx]?.episodeNumber === curNum) nextIdx--;
                  }
                  const nextEp = episodes[nextIdx];
                  if (nextEp) onSelectEpisode?.(nextEp);
                }
              }
            }
          } catch {}
        }, 450);
      } else {
        loading = false;
        useHtml5Fallback = true;
      }
    } catch (e) {
      if (!mounted || myGen !== openGen) return;
      loading = false;
      errorMsg = typeof e === 'string' ? e : 'Não foi possível iniciar o vídeo.';
      // Adendo 01 §10: automatic fallback across available servers when switchOnFailure is enabled.
      if (prefSwitchOnFailure && videoOptions.length > 1) {
        const nextTried = triedServerUrls.includes(url) ? triedServerUrls : [...triedServerUrls, url];
        triedServerUrls = nextTried;
        const alt = videoOptions.find((v) => !nextTried.includes(v.url));
        if (alt) {
          errorMsg = '';
          activeUrl = alt.url;
          activeHeaders = alt.headers || headers || {};
          lastFrameSeq = 0;
          void openMedia(alt.url, formatMediaTitle(title, episodeName), activeHeaders, status.positionSec || 0);
          return;
        }
      }
      // Never record fake history when mpv fails!
      useHtml5Fallback = true;
    }
  }

  function switchQuality(url: string) {
    const opt = videoOptions.find((v) => v.url === url);
    if (!opt) return;
    const pos = status.positionSec || 0;
    activeUrl = opt.url;
    activeHeaders = opt.headers || headers || {};
    lastFrameSeq = 0;
    openMedia(opt.url, formatMediaTitle(title, episodeName), activeHeaders, pos);
  }

  async function togglePlay() {
    forceFrameOnce = true;
    if (useHtml5Fallback && videoEl) {
      if (videoEl.paused) await videoEl.play();
      else videoEl.pause();
      return;
    }
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'toggle_pause', value: '' });
  }

  async function seekDelta(delta: number) {
    forceFrameOnce = true;
    if (useHtml5Fallback && videoEl) {
      const target = Math.max(0, videoEl.currentTime + delta);
      videoEl.currentTime = target;
      onSeek?.(target, videoEl.duration || safeDurationSec, Boolean(videoEl.paused));
      return;
    }
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'seek_relative', value: String(delta) });
    onSeek?.(status.positionSec, status.durationSec || safeDurationSec, Boolean(status.paused));
  }

  async function seekTo(sec: number) {
    const clamped = safeDurationSec > 0 ? Math.min(safeDurationSec, Math.max(0, sec)) : Math.max(0, sec);
    forceFrameOnce = true;
    if (useHtml5Fallback && videoEl) {
      videoEl.currentTime = clamped;
      status = { ...status, positionSec: clamped, cacheDurationSec: getHtml5BufferedAheadSec(videoEl) };
      onSeek?.(clamped, videoEl.duration || safeDurationSec, Boolean(videoEl.paused));
      return;
    }
    status = { ...status, positionSec: clamped };
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'seek_absolute', value: String(clamped) });
    onSeek?.(status.positionSec, status.durationSec || safeDurationSec, Boolean(status.paused));
  }

  async function setSpeed(spd: number) {
    if (useHtml5Fallback && videoEl) videoEl.playbackRate = spd;
    else status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_speed', value: String(spd) });
    saveWorkPref({ speed: spd });
  }

  async function setVolume(vol: number) {
    const clamped = Math.max(0, Math.min(prefVolumeBoostCap, Math.round(vol)));
    if (useHtml5Fallback && videoEl) videoEl.volume = Math.max(0, Math.min(1, clamped / 100));
    else status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_volume', value: String(clamped) });
    if (prefRememberVolume) {
      invoke('set_app_setting', { key: 'player.lastVolume', valueJson: JSON.stringify(clamped) }).catch(() => {});
    }
  }

  async function toggleMute() {
    if (useHtml5Fallback && videoEl) videoEl.muted = !videoEl.muted;
    else status = await invoke<PlayerStatus>('mpv_command_action', { action: 'toggle_mute', value: '' });
  }

  async function setAudioTrack(id: number) {
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_aid', value: String(id) });
    saveWorkPref({ aid: id });
  }

  async function setSubTrack(id: number) {
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_sid', value: String(id) });
    saveWorkPref({ sid: id });
  }

  async function setSecondarySubTrack(id: number) {
    secondarySubId = id > 0 ? id : null;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_secondary_sub', value: id > 0 ? String(id) : 'no' });
  }

  async function adjustAudioDelay(delta: number) {
    const next = delta === 0 ? 0 : Math.max(-10, Math.min(10, +(audioDelaySec + delta).toFixed(2)));
    audioDelaySec = next;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_audio_delay', value: String(next) });
  }

  async function setQualityProfile(profile: 'auto' | 'eco' | 'balanced' | 'high') {
    prefQualityProfile = profile;
    invoke('set_app_setting', { key: 'player.qualityProfile', valueJson: JSON.stringify(profile) }).catch(() => {});
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_quality_profile', value: profile });
  }

  const activeSkipSegment = $derived.by(() => {
    const pos = status.positionSec || 0;
    const chaps = status.chapters ?? [];
    if (chaps.length > 0 && !(prefAniSkipEnabled && prefDisableAniSkipOnChapters === false)) {
      const idx = chaps.findIndex((c, i) => {
        const end = chaps[i + 1]?.timeSec ?? (status.durationSec || pos + 90);
        return pos >= c.timeSec && pos < end - 1;
      });
      if (idx >= 0) {
        const label = (chaps[idx].title || '').toLowerCase();
        const isIntro = /\b(op|opening|intro|abertura)\b/.test(label);
        const isOutro = /\b(ed|ending|outro|credits|encerramento|créditos)\b/.test(label);
        const isRecap = /\b(recap|previously|resumo)\b/.test(label);
        if (isIntro || isOutro || isRecap) {
          const endSec = chaps[idx + 1]?.timeSec ?? (pos + prefIntroLen);
          return {
            kind: isIntro ? 'Pular abertura' : isOutro ? 'Pular encerramento' : 'Pular resumo',
            targetSec: endSec,
          };
        }
      }
    }
    if (prefSkipIntro && status.playing && pos >= 0 && pos < prefIntroLen + 30 && (status.durationSec || 0) > prefIntroLen + 30) {
      return { kind: `Pular abertura (+${prefIntroLen}s)`, targetSec: pos + prefIntroLen };
    }
    return null;
  });

  async function setHwdec(mode: string) {
    hwdecMode = mode;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_hwdec', value: mode });
  }

  async function setAspect(mode: string) {
    aspectMode = mode;
    const val = mode === 'auto' ? '-1' : mode;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_aspect', value: val });
  }

  async function toggleDeband() {
    debandOn = !debandOn;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_deband', value: debandOn ? 'yes' : 'no' });
  }

  async function adjustSubDelay(delta: number) {
    subDelaySec = delta === 0 ? 0 : +(subDelaySec + delta).toFixed(2);
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'set_sub_delay', value: String(subDelaySec) });
  }

  async function addExternalSub() {
    if (!extSubPath.trim()) return;
    status = await invoke<PlayerStatus>('mpv_command_action', { action: 'add_sub', value: extSubPath.trim() });
    extSubPath = '';
  }

  function toggleFullscreen() {
    if (!document.fullscreenElement) playerRoot?.requestFullscreen?.().catch(() => {});
    else document.exitFullscreen?.().catch(() => {});
  }

  function handleClose() {
    ++openGen;
    ++renderLoopGen;
    frameActive = false;
    if (pollTimer) { clearInterval(pollTimer); pollTimer = undefined; }
    if (frameTimer) { clearTimeout(frameTimer); frameTimer = undefined; }
    if (startedNotified && status.positionSec > 0) {
      onProgress?.(status.positionSec, status.durationSec);
    }
    if (resolving && onCancelLoad) {
      onCancelLoad();
      return;
    }
    onClose?.();
  }

  function onKey(e: KeyboardEvent) {
    if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
    if (e.key === 'Escape') {
      if (showExtraControls) { showExtraControls = false; return; }
      if (showEpisodes) { showEpisodes = false; return; }
      if (document.fullscreenElement) { document.exitFullscreen?.().catch(() => {}); return; }
      handleClose();
    } else if (e.key === ' ') { e.preventDefault(); togglePlay(); }
    else if (e.key === 'ArrowRight') seekDelta(prefSkipLength);
    else if (e.key === 'ArrowLeft') seekDelta(-prefSkipLength);
    else if (e.key === 'ArrowUp') { e.preventDefault(); setVolume(Math.min(prefVolumeBoostCap, (status.volume || 100) + 5)); }
    else if (e.key === 'ArrowDown') { e.preventDefault(); setVolume(Math.max(0, (status.volume || 100) - 5)); }
    else if (e.key === '[') setSpeed(Math.max(0.5, +(status.speed - 0.25).toFixed(2)));
    else if (e.key === ']') setSpeed(Math.min(3.0, +(status.speed + 0.25).toFixed(2)));
    else if (e.key === 'm' || e.key === 'M') toggleMute();
    else if (e.key === 'f' || e.key === 'F') toggleFullscreen();
    else if (e.key === 'b' || e.key === 'B') addTimeMarker();
  }
</script>

<svelte:window onkeydown={onKey} />

<div
  class="player-root"
  class:immersive
  class:minimized
  bind:this={playerRoot}
  onclick={onViewportClick}
  ondblclick={onViewportDblClick}
  role="region"
  aria-label="Player de vídeo Project Nox"
>
  <div class="player-viewport">
    {#if useHtml5Fallback && activeUrl}
      <video
        bind:this={videoEl}
        src={activeUrl}
        autoplay
        playsinline
        class="player-media"
        onloadedmetadata={() => {
          loading = false;
          if (videoEl && initialPositionSec > 1) videoEl.currentTime = initialPositionSec;
        }}
        onprogress={() => {
          if (!videoEl) return;
          status = { ...status, cacheDurationSec: getHtml5BufferedAheadSec(videoEl) };
        }}
        ontimeupdate={() => {
          if (!videoEl) return;
          const dur = videoEl.duration || 0;
          status = {
            ...status,
            positionSec: videoEl.currentTime,
            durationSec: dur,
            cacheDurationSec: getHtml5BufferedAheadSec(videoEl),
            paused: videoEl.paused,
            playing: !videoEl.paused,
          };
          if (!startedNotified && dur > 0) {
            startedNotified = true;
            lastNotifiedPaused = videoEl.paused;
            onPlaybackStarted?.(dur);
          } else if (startedNotified && lastNotifiedPaused !== videoEl.paused) {
            lastNotifiedPaused = videoEl.paused;
            onPauseChange?.(videoEl.paused, videoEl.currentTime, dur);
          }
          onProgress?.(videoEl.currentTime, dur);
          maybeTriggerPreResolve(videoEl.currentTime, dur);
        }}
        onerror={() => {
          loading = false;
          errorMsg = errorMsg || 'Não foi possível reproduzir este servidor. Tente outro servidor abaixo.';
        }}
      >
        <track kind="captions" />
      </video>
    {:else}
      <canvas bind:this={canvas} class="player-media"></canvas>
    {/if}

    {#if (resolving || (loading && prefShowLoading)) && !errorMsg}
      <div class="player-loading" class:interactive={resolving}>
        <div class="spinner"></div>
        <span>{resolving ? 'Extraindo servidor de vídeo...' : 'Carregando vídeo...'}</span>
        {#if resolving}
          <button type="button" class="btn btn-tonal btn-sm" onclick={(e) => { e.stopPropagation(); handleClose(); }}>
            Cancelar
          </button>
        {/if}
      </div>
    {/if}

    {#if prefStatsPage > 0}
      <div class="player-stats-overlay" data-testid="player-stats-overlay" onclick={(e) => e.stopPropagation()}>
        <div><strong>Backend:</strong> {status.backendName} ({status.hwdecCurrent || hwdecMode})</div>
        <div><strong>Vídeo:</strong> {status.width}×{status.height} • Frame #{status.frameSeq}</div>
        <div><strong>Anime4K:</strong> {prefAnime4k} • <strong>Cache:</strong> {prefCacheSec}s</div>
        <div><strong>Limiar assistido:</strong> {Math.round(prefProgressThreshold * 100)}% • <strong>HideHUD:</strong> {prefHideControls ? 'clique' : 'fixo'}</div>
      </div>
    {/if}

    {#if errorMsg}
      <div class="player-err" onclick={(e) => e.stopPropagation()} ondblclick={(e) => e.stopPropagation()}>
        <span>{errorMsg}</span>
        {#if videoOptions.length > 1}
          <button type="button" class="btn btn-tonal btn-sm" onclick={() => {
            const nxt = videoOptions.find((v) => v.url !== activeUrl);
            if (nxt) switchQuality(nxt.url);
          }}>Tentar outro servidor</button>
        {/if}
      </div>
    {/if}

    <!-- AD04-01 Alternative A: Center viewport overlay transport (configurable in Player Settings) -->
    {#if prefControlsLayout === 'center_overlay' && !errorMsg && !minimized}
      <div
        class={['hud-center-overlay', !showHud && 'hidden']}
        data-testid="player-center-overlay-controls"
      >
        <div class="hud-center-cluster" onclick={(e) => e.stopPropagation()} ondblclick={(e) => e.stopPropagation()}>
          {#if hasPrevEp}
            <button type="button" class="btn-transport-sm" onclick={() => onSelectEpisode?.(episodes[epIdx + 1])} title="Episódio anterior" aria-label="Episódio anterior">
              <Icon name="skipPrev" size={24} />
            </button>
          {/if}
          <button type="button" class="btn-transport-md" onclick={() => seekDelta(-prefSkipLength)} title="Voltar {prefSkipLength}s" aria-label="Voltar {prefSkipLength} segundos">
            <Icon name="rewind10" size={26} />
            <span class="skip-badge">{prefSkipLength}</span>
          </button>
          <button type="button" class="btn-play-hero xl" onclick={togglePlay} title={status.paused ? 'Reproduzir (Espaço)' : 'Pausar (Espaço)'} aria-label={status.paused ? 'Reproduzir' : 'Pausar'}>
            <Icon name={status.paused ? 'play' : 'pause'} size={32} />
          </button>
          <button type="button" class="btn-transport-md" onclick={() => seekDelta(prefSkipLength)} title="Avançar {prefSkipLength}s" aria-label="Avançar {prefSkipLength} segundos">
            <Icon name="forward10" size={26} />
            <span class="skip-badge">{prefSkipLength}</span>
          </button>
          {#if hasNextEp}
            <button type="button" class="btn-transport-sm" onclick={() => onSelectEpisode?.(episodes[epIdx - 1])} title="Próximo episódio" aria-label="Próximo episódio">
              <Icon name="skipNext" size={24} />
            </button>
          {/if}
        </div>
      </div>
    {/if}

    <!-- Top Overlay HUD -->
    <div
      class={['hud-top', !showHud && 'hidden']}
      style:background="linear-gradient(to bottom, rgba(0, 0, 0, {hudBgAlpha}), transparent)"
      onclick={(e) => e.stopPropagation()}
      ondblclick={(e) => e.stopPropagation()}
    >
      {#if onClose}
        <button type="button" class="icon-btn" onclick={handleClose} title="Voltar (Esc)">
          <Icon name="back" size={22} />
        </button>
      {/if}
      <div class="hud-title-col">
        <span class="hud-title">{status.title || title || 'Reproduzindo'}</span>
        {#if prefShowCurrentChapter && episodeName && episodeName.trim().toLowerCase() !== (title || '').trim().toLowerCase() && episodeName.trim().toLowerCase() !== (status.title || '').trim().toLowerCase()}
          <span class="hud-sub">{episodeName}</span>
        {/if}
      </div>
      {#if episodes.length > 0 && !minimized}
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          onclick={(e) => { e.stopPropagation(); showEpisodes = !showEpisodes; }}
        >
          <Icon name="list" size={16} /> Episódios ({episodes.length})
        </button>
      {/if}
      {#if !minimized}
        <button
          type="button"
          class="icon-btn"
          data-testid="player-marker-btn"
          onclick={(e) => { e.stopPropagation(); addTimeMarker(); }}
          title="Adicionar marcador de tempo (B)"
          aria-label="Adicionar marcador de tempo"
        >
          <Icon name="bookmark" size={17} />
        </button>
      {/if}
      {#if prefEnablePip}
        <button
          type="button"
          class="icon-btn"
          class:active={pipAlwaysOnTop}
          data-testid="player-pip-btn"
          onclick={(e) => { e.stopPropagation(); void togglePipMode(); }}
          title="Picture-in-Picture / Sempre no topo"
          aria-label="Picture-in-Picture"
        >
          <Icon name="layers" size={17} />
        </button>
      {/if}
      {#if onToggleMinimize}
        <button
          type="button"
          class="icon-btn"
          data-testid="player-mini-btn"
          onclick={(e) => { e.stopPropagation(); onToggleMinimize(); }}
          title={minimized ? 'Expandir player' : 'Minimizar para mini-player'}
          aria-label={minimized ? 'Expandir player' : 'Minimizar para mini-player'}
        >
          <Icon name={minimized ? 'fullscreen' : 'arrowDown'} size={17} />
        </button>
      {/if}
      {#if activeSkipSegment && !minimized}
        <button
          type="button"
          class="btn btn-tonal btn-sm"
          onclick={(e) => { e.stopPropagation(); seekTo(activeSkipSegment.targetSec); }}
        >
          {activeSkipSegment.kind}
        </button>
      {/if}
    </div>

    {#if marathonCountdown !== null && hasNextEp}
      <div class="marathon-banner" data-testid="player-next-countdown" onclick={(e) => e.stopPropagation()} role="status">
        <span>Próximo episódio em <strong>{marathonCountdown}s</strong></span>
        <button type="button" class="btn btn-primary btn-sm" onclick={() => {
          cancelMarathon();
          autoAdvancedForUrl = activeUrl;
          const nextEp = episodes[epIdx - 1];
          if (nextEp) onSelectEpisode?.(nextEp);
        }}>Reproduzir agora</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={cancelMarathon}>Cancelar</button>
      </div>
    {/if}

    <!-- Episode Drawer -->
    {#if showEpisodes && episodes.length > 0}
      <aside class="ep-drawer" onclick={(e) => e.stopPropagation()} ondblclick={(e) => e.stopPropagation()}>
        <div class="ep-drawer-head">
          <strong>Episódios</strong>
          <button type="button" class="icon-btn" onclick={() => (showEpisodes = false)}>
            <Icon name="close" size={18} />
          </button>
        </div>
        <div class="ep-drawer-list">
          {#each episodes as ep (ep.url)}
            <button
              type="button"
              class="ep-drawer-item"
              class:active={ep.url === currentEpisodeUrl}
              onclick={() => { showEpisodes = false; onSelectEpisode?.(ep); }}
            >
              {ep.name}
            </button>
          {/each}
        </div>
      </aside>
    {/if}

    <!-- Bottom Overlay HUD -->
    <div
      class={['hud-bottom', !showHud && 'hidden']}
      style:background="linear-gradient(to top, rgba(0, 0, 0, {Math.min(0.96, hudBgAlpha + 0.08)}), transparent)"
      onclick={(e) => e.stopPropagation()}
      ondblclick={(e) => e.stopPropagation()}
    >
      <div class="hud-bottom-inner">
        {#if showExtraControls}
          <div
            class="extra-popover"
            role="dialog"
            aria-label="Mais ajustes de vídeo e legenda"
            style:background="rgba(12, 8, 20, {Math.max(0.84, hudBgAlpha)})"
            onclick={(e) => e.stopPropagation()}
            ondblclick={(e) => e.stopPropagation()}
          >
            <div class="extra-field">
              <span class="extra-label">Proporção:</span>
              <NoxSelect
                compact
                minWidth="92px"
                ariaLabel="Proporção"
                value={aspectMode}
                options={[
                  { value: 'auto', label: 'Auto' },
                  { value: 'fit', label: 'Ajustar' },
                  { value: 'crop', label: 'Cortar' },
                  { value: 'zoom', label: 'Zoom' },
                  { value: 'stretch', label: 'Esticar' },
                  { value: '16:9', label: '16:9' },
                  { value: '4:3', label: '4:3' },
                  { value: '21:9', label: '21:9' },
                ]}
                onchange={(v) => setAspect(String(v))}
              />
            </div>
            <button type="button" class="btn btn-sm {debandOn ? 'btn-primary' : 'btn-tonal'}" onclick={toggleDeband}>
              Debanding: {debandOn ? 'Ligado' : 'Off'}
            </button>
            <div class="extra-field">
              <span class="extra-label">Perfil:</span>
              <NoxSelect
                compact
                minWidth="128px"
                ariaLabel="Perfil de desempenho do player"
                value={prefQualityProfile}
                options={[
                  { value: 'auto', label: 'Automático' },
                  { value: 'eco', label: 'Economia' },
                  { value: 'balanced', label: 'Equilibrado' },
                  { value: 'high', label: 'Alta qualidade' },
                ]}
                onchange={(v) => setQualityProfile(String(v) as any)}
              />
            </div>
            {#if status.subtitleTracks.length > 1}
              <div class="extra-field">
                <span class="extra-label">2ª Legenda:</span>
                <NoxSelect
                  compact
                  minWidth="104px"
                  ariaLabel="Legenda secundária"
                  value={secondarySubId ?? 0}
                  options={[
                    { value: 0, label: 'Desativada' },
                    ...status.subtitleTracks.map((tr) => ({ value: tr.id, label: (tr.lang || tr.title || `Leg. ${tr.id}`).toUpperCase() })),
                  ]}
                  onchange={(v) => setSecondarySubTrack(Number(v))}
                />
              </div>
            {/if}
            <div class="extra-delay">
              <span class="extra-label">Áudio atraso: {audioDelaySec.toFixed(2)}s</span>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustAudioDelay(-0.05)}>-50ms</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustAudioDelay(0)}>0</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustAudioDelay(0.05)}>+50ms</button>
            </div>
            <div class="extra-delay">
              <span class="extra-label">Leg. atraso: {subDelaySec.toFixed(1)}s</span>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustSubDelay(-0.5)}>-0.5s</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustSubDelay(0)}>0</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => adjustSubDelay(0.5)}>+0.5s</button>
            </div>
            <div class="extra-sub-row">
              <input
                class="nox-input extra-sub-input"
                placeholder="Caminho de legenda externa (.srt/.ass/.vtt)"
                bind:value={extSubPath}
                onkeydown={(e) => e.key === 'Enter' && addExternalSub()}
              />
              <button type="button" class="btn btn-tonal btn-sm" onclick={addExternalSub}>Carregar</button>
            </div>
          </div>
        {/if}
        <div
          bind:this={seekTrackEl}
          class="seek-bar"
          class:dragging={isSeeking}
          data-testid="player-seekbar"
          role="slider"
          tabindex="0"
          aria-label="Posição da reprodução"
          aria-valuemin={0}
          aria-valuemax={Math.max(0, Math.round(safeDurationSec))}
          aria-valuenow={Math.round(displayPositionSec)}
          aria-valuetext="{fmtTime(displayPositionSec)} de {fmtTime(safeDurationSec)}"
          aria-disabled={safeDurationSec <= 0}
          onpointerdown={onSeekPointerDown}
          onpointermove={onSeekPointerMove}
          onpointerup={onSeekPointerUp}
          onpointercancel={onSeekPointerCancel}
          onpointerleave={onSeekPointerLeave}
          onkeydown={onSeekKeyDown}
        >
          {#if hoverSeekSec !== null && safeDurationSec > 0}
            <div class="seek-tooltip" style:left="clamp(44px, {hoverSeekPct}%, calc(100% - 44px))">
              {fmtTime(hoverSeekSec)}{hoveredChapterLabel ? ` · ${hoveredChapterLabel}` : ''}{hoveredMarkerLabel ? ` · ★ ${hoveredMarkerLabel}` : ''}
            </div>
          {/if}
          <div class="seek-rail">
            <div class="seek-seg-unplayed"></div>
            <div class="seek-seg-buffer" style:width="{bufferedPct}%"></div>
            <div class="seek-seg-played" style:width="{playedPct}%"></div>
            {#each currentMarkers as mk (mk.id)}
              {#if safeDurationSec > 0}
                <div class="seek-marker-tick" style:left="{Math.min(100, Math.max(0, (mk.sec / safeDurationSec) * 100))}%" title={mk.label}></div>
              {/if}
            {/each}
          </div>
          <div class="seek-thumb" style:left="{playedPct}%"></div>
        </div>
        <div class="hud-controls" class:bottom-centered={prefControlsLayout === 'bottom_centered'} data-controls-layout={prefControlsLayout}>
          <div class="hud-left">
            <button type="button" class="time-label time-label-btn" title="Alternar tempo restante" onclick={toggleInvertDuration}>
              {fmtTime(status.positionSec)} / {prefInvertDuration ? `-${fmtTime(Math.max(0, status.durationSec - status.positionSec))}` : fmtTime(status.durationSec)}
            </button>
            <button type="button" class="icon-btn" onclick={toggleMute} title="Mudo (M)">
              <Icon name={status.muted || status.volume === 0 ? 'mute' : 'volume'} />
            </button>
            <input
              type="range"
              min="0"
              max={prefVolumeBoostCap}
              value={status.volume}
              class="vol-slider"
              oninput={(e) => setVolume(Number((e.target as HTMLInputElement).value))}
            />
            <span class="vol-readout" data-testid="player-vol-readout">
              {prefDisplayVolPer ? `${Math.round(status.volume)}%` : Math.round(status.volume)}
            </span>
          </div>

          {#if prefControlsLayout === 'bottom_centered'}
            <div class="hud-center-transport" data-testid="player-bottom-centered-controls">
              {#if hasPrevEp}
                <button type="button" class="btn-transport-sm" onclick={() => onSelectEpisode?.(episodes[epIdx + 1])} title="Episódio anterior" aria-label="Episódio anterior">
                  <Icon name="skipPrev" size={20} />
                </button>
              {/if}
              <button type="button" class="btn-transport-md" onclick={() => seekDelta(-prefSkipLength)} title="Voltar {prefSkipLength}s" aria-label="Voltar {prefSkipLength} segundos">
                <Icon name="rewind10" size={26} />
                <span class="skip-badge">{prefSkipLength}</span>
              </button>
              <button type="button" class="btn-play-hero" onclick={togglePlay} title={status.paused ? 'Reproduzir (Espaço)' : 'Pausar (Espaço)'} aria-label={status.paused ? 'Reproduzir' : 'Pausar'}>
                <Icon name={status.paused ? 'play' : 'pause'} size={26} />
              </button>
              <button type="button" class="btn-transport-md" onclick={() => seekDelta(prefSkipLength)} title="Avançar {prefSkipLength}s" aria-label="Avançar {prefSkipLength} segundos">
                <Icon name="forward10" size={26} />
                <span class="skip-badge">{prefSkipLength}</span>
              </button>
              {#if hasNextEp}
                <button type="button" class="btn-transport-sm" onclick={() => onSelectEpisode?.(episodes[epIdx - 1])} title="Próximo episódio" aria-label="Próximo episódio">
                  <Icon name="skipNext" size={20} />
                </button>
              {/if}
            </div>
          {:else}
            <div class="hud-spacer"></div>
          {/if}

          <div class="hud-right">
            {#if prefSkipIntro && !(status.playing && status.positionSec < prefIntroLen + 30)}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => seekDelta(prefIntroLen)} title="Pular abertura">
                +{prefIntroLen}s
              </button>
            {/if}

          {#if videoOptions.length > 1}
            <NoxSelect
              compact
              minWidth="92px"
              ariaLabel="Servidor / qualidade"
              value={activeUrl}
              options={videoOptions.map((v, i) => ({ value: v.url, label: compactStreamLabel(v.quality, i, title) }))}
              onchange={(v) => switchQuality(String(v))}
            />
          {/if}

          <NoxSelect
            compact
            minWidth="98px"
            ariaLabel="Decodificação"
            value={hwdecMode}
            options={[
              { value: 'auto-copy', label: 'HW Auto' },
              { value: 'vaapi-copy', label: 'VA-API' },
              { value: 'vulkan-copy', label: 'Vulkan' },
              { value: 'd3d11va-copy', label: 'D3D11VA' },
              { value: 'no', label: 'Software' },
            ]}
            onchange={(v) => setHwdec(String(v))}
          />

          <NoxSelect
            compact
            minWidth="60px"
            ariaLabel="Velocidade"
            value={status.speed}
            options={(prefSpeedPresets.length > 0 ? prefSpeedPresets : [0.5, 0.75, 1, 1.25, 1.5, 2]).map((spd) => ({ value: spd, label: `${spd}x` }))}
            onchange={(v) => setSpeed(Number(v))}
          />

          {#if status.audioTracks.length > 0}
            <NoxSelect
              compact
              minWidth="88px"
              ariaLabel="Áudio"
              value={status.activeAudio > 0 ? status.activeAudio : (status.audioTracks[0]?.id ?? 0)}
              options={status.audioTracks.map((tr) => ({ value: tr.id, label: (tr.lang || tr.title || `Áudio ${tr.id}`).toUpperCase() }))}
              onchange={(v) => setAudioTrack(Number(v))}
            />
          {/if}

          {#if status.subtitleTracks.length > 0}
            <NoxSelect
              compact
              minWidth="92px"
              ariaLabel="Legendas"
              value={status.activeSub > 0 ? status.activeSub : 0}
              options={[
                { value: 0, label: 'Sem leg.' },
                ...status.subtitleTracks.map((tr) => ({ value: tr.id, label: (tr.lang || tr.title || `Leg. ${tr.id}`).toUpperCase() })),
              ]}
              onchange={(v) => setSubTrack(Number(v))}
            />
          {/if}

          <button
            type="button"
            class="icon-btn"
            class:active={showExtraControls}
            onclick={() => { showExtraControls = !showExtraControls; }}
            title="Mais ajustes de vídeo e legenda"
            aria-label="Mais ajustes de vídeo e legenda"
            aria-expanded={showExtraControls}
          >
            <Icon name="settings" size={18} />
          </button>

          <button type="button" class="icon-btn" onclick={toggleFullscreen} title="Tela cheia (F)">
            <Icon name="fullscreen" />
          </button>
          </div>
        </div>
      </div>
    </div>

    {#if !showHud && prefShowSeekBar && safeDurationSec > 0}
      <div class="mini-seekbar" data-testid="player-mini-seekbar" aria-hidden="true">
        <div class="mini-seekbar-buffer" style:width="{bufferedPct}%"></div>
        <div class="mini-seekbar-fill" style:width="{playedPct}%"></div>
      </div>
    {/if}
  </div>
</div>

<style>
  .player-root {
    display: flex;
    flex-direction: column;
    width: 100%;
    height: 100%;
    background: #000;
    overflow: hidden;
  }
  .player-root.immersive {
    position: fixed;
    inset: 0;
    z-index: 2000;
  }
  .player-root.minimized {
    inset: auto 20px 20px auto;
    width: 344px;
    height: 194px;
    border-radius: 14px;
    border: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.45);
    box-shadow: 0 18px 42px rgba(0, 0, 0, 0.72);
    z-index: 2100;
  }
  .seek-marker-tick {
    position: absolute;
    top: -1px;
    bottom: -1px;
    width: 3px;
    border-radius: 2px;
    background: var(--accent, #fbbf24);
    transform: translateX(-50%);
    pointer-events: none;
  }
  .marathon-banner {
    position: absolute;
    right: 20px;
    bottom: 92px;
    z-index: 25;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    border-radius: 999px;
    background: rgba(16, 9, 28, 0.94);
    border: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.55);
    color: #fff;
    font-size: 0.84rem;
    box-shadow: 0 12px 28px rgba(0, 0, 0, 0.6);
  }
  .player-viewport {
    position: relative;
    flex: 1;
    display: flex;
    align-items: center;
    justify-content: center;
    background: #000;
    overflow: hidden;
  }
  .player-media {
    width: 100%;
    height: 100%;
    object-fit: contain;
    display: block;
    background: #000;
  }
  .player-loading {
    position: absolute;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 10px;
    color: #fff;
    font-size: 0.9rem;
    pointer-events: none;
  }
  .player-loading.interactive {
    pointer-events: auto;
  }
  .spinner {
    width: 34px;
    height: 34px;
    border-radius: 50%;
    border: 3px solid rgba(var(--primary-rgb, 147, 51, 234), 0.3);
    border-top-color: var(--accent);
    animation: spin 0.8s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }
  .player-err {
    position: absolute;
    top: 72px;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 8px 16px;
    border-radius: 999px;
    background: rgba(159, 18, 57, 0.92);
    color: #ffe4e6;
    font-size: 13px;
    max-width: 85vw;
  }
  .hud-top, .hud-bottom {
    position: absolute;
    inset-inline: 0;
    padding: 14px 20px;
    transition: opacity 200ms ease;
    display: flex;
    z-index: 10;
  }
  .hud-top {
    top: 0;
    align-items: center;
    gap: 12px;
    background: linear-gradient(to bottom, rgba(0, 0, 0, 0.86), transparent);
  }
  .hud-top .icon-btn,
  .hud-top .btn-ghost {
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.62);
    border: 1px solid rgba(255, 255, 255, 0.16);
    backdrop-filter: blur(8px);
    color: #fff;
  }
  .hud-top .icon-btn:hover,
  .hud-top .btn-ghost:hover {
    background: rgba(24, 16, 40, 0.82);
  }
  .hud-title-col {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  .hud-title {
    font-size: 15px;
    font-weight: 700;
    color: #fff;
    text-shadow: 0 1px 4px rgba(0, 0, 0, 0.88);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .hud-sub {
    font-size: 12.5px;
    color: rgba(255, 255, 255, 0.82);
    text-shadow: 0 1px 4px rgba(0, 0, 0, 0.88);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .hud-bottom {
    bottom: 0;
    flex-direction: column;
    gap: 8px;
    background: linear-gradient(to top, rgba(0, 0, 0, 0.92), transparent);
  }
  .hud-bottom-inner {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: 8px;
    width: 100%;
  }
  .extra-popover {
    position: absolute;
    bottom: calc(100% + 8px);
    right: 0;
    z-index: 25;
    width: min(640px, calc(100vw - 40px));
    display: flex;
    gap: 10px;
    align-items: center;
    flex-wrap: wrap;
    padding: 10px 12px;
    border-radius: 12px;
    background: rgba(12, 8, 20, 0.94);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.42);
    box-shadow: 0 14px 36px rgba(0, 0, 0, 0.72);
  }
  .extra-field {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }
  .extra-label {
    font-size: 12px;
    color: rgba(255, 255, 255, 0.85);
    white-space: nowrap;
    font-weight: 600;
  }
  .extra-delay {
    display: inline-flex;
    gap: 4px;
    align-items: center;
    font-size: 12px;
  }
  .extra-sub-row {
    display: flex;
    gap: 6px;
    align-items: center;
    flex: 1 1 220px;
    min-width: 200px;
  }
  .extra-sub-input {
    height: 30px;
    font-size: 12px;
    flex: 1;
    min-width: 0;
  }
  .hidden {
    opacity: 0;
    pointer-events: none;
  }
  .hud-controls {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    width: 100%;
  }
  .hud-controls.bottom-centered {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
    align-items: center;
    gap: 10px;
    min-height: 54px;
  }
  .hud-left {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
  }
  .hud-center-transport {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 12px;
    z-index: 2;
  }
  .hud-right {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 6px;
    flex-wrap: nowrap;
    white-space: nowrap;
    min-width: 0;
    max-width: 100%;
  }
  .hud-center-overlay {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    pointer-events: none;
    z-index: 4;
    transition: opacity 180ms ease;
  }
  .hud-center-cluster {
    display: flex;
    align-items: center;
    gap: 18px;
    padding: 12px 22px;
    border-radius: 999px;
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.48);
    backdrop-filter: blur(8px);
    pointer-events: auto;
  }
  .btn-play-hero {
    width: 54px;
    height: 54px;
    border-radius: 50%;
    border: 1px solid rgba(255, 255, 255, 0.18);
    background: linear-gradient(135deg, var(--accent), color-mix(in srgb, var(--accent) 72%, #581c87));
    color: var(--on-accent, #fff);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    box-shadow: 0 6px 20px rgba(var(--primary-rgb, 147, 51, 234), 0.45);
    transition: transform 140ms ease, box-shadow 140ms ease;
  }
  .btn-play-hero.xl {
    width: 66px;
    height: 66px;
  }
  .btn-play-hero:hover {
    transform: scale(1.06);
    box-shadow: 0 8px 26px rgba(var(--primary-rgb, 147, 51, 234), 0.62);
  }
  .btn-transport-md,
  .btn-transport-sm {
    position: relative;
    border-radius: 50%;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: rgba(18, 12, 32, 0.56);
    color: #fff;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    transition: transform 120ms ease, background 120ms ease;
  }
  .btn-transport-md {
    width: 44px;
    height: 44px;
  }
  .btn-transport-sm {
    width: 40px;
    height: 40px;
  }
  .btn-transport-md:hover,
  .btn-transport-sm:hover {
    transform: scale(1.06);
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.36);
  }
  .skip-badge {
    position: absolute;
    font-size: 8.5px;
    font-weight: 800;
    line-height: 1;
    top: 56%;
    left: 50%;
    transform: translate(-50%, -50%);
    pointer-events: none;
    letter-spacing: -0.04em;
  }
  @media (max-width: 1080px) {
    .hud-controls.bottom-centered {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 8px;
    }
    .hud-center-transport {
      position: static;
      transform: none;
    }
    .hud-left,
    .hud-right {
      justify-content: center;
      flex-wrap: wrap;
    }
  }
  .seek-bar {
    position: relative;
    width: 100%;
    height: 22px;
    display: flex;
    align-items: center;
    cursor: pointer;
    touch-action: none;
    user-select: none;
    outline: none;
  }
  .seek-bar[aria-disabled="true"] {
    cursor: default;
    opacity: 0.55;
  }
  .seek-rail {
    position: relative;
    width: 100%;
    height: 4px;
    border-radius: 999px;
    overflow: hidden;
    box-shadow: 0 0 0 1px rgba(0, 0, 0, 0.45), 0 1px 4px rgba(0, 0, 0, 0.65);
    transition: height 120ms ease, box-shadow 120ms ease;
  }
  .seek-bar:hover .seek-rail,
  .seek-bar.dragging .seek-rail,
  .seek-bar:focus-visible .seek-rail {
    height: 6px;
  }
  .seek-bar:focus-visible .seek-rail {
    box-shadow: 0 0 0 2px color-mix(in srgb, var(--accent) 70%, transparent);
  }
  .seek-seg-unplayed {
    position: absolute;
    inset: 0;
    background: rgba(255, 255, 255, 0.22);
  }
  .seek-seg-buffer {
    position: absolute;
    inset-block: 0;
    left: 0;
    background: rgba(255, 255, 255, 0.42);
    transition: width 180ms linear;
  }
  .seek-seg-played {
    position: absolute;
    inset-block: 0;
    left: 0;
    background: color-mix(in srgb, var(--accent) 88%, transparent);
  }
  .seek-thumb {
    position: absolute;
    top: 50%;
    width: 13px;
    height: 13px;
    border-radius: 50%;
    background: var(--accent);
    border: 2px solid rgba(var(--surface-rgb, 10, 6, 18), 0.85);
    box-shadow: 0 1px 4px rgba(0, 0, 0, 0.55);
    transform: translate(-50%, -50%) scale(0.92);
    pointer-events: none;
    transition: transform 120ms ease, box-shadow 120ms ease;
  }
  .seek-bar:hover .seek-thumb,
  .seek-bar.dragging .seek-thumb,
  .seek-bar:focus-visible .seek-thumb {
    transform: translate(-50%, -50%) scale(1.22);
    box-shadow:
      0 0 0 5px color-mix(in srgb, var(--accent) 28%, transparent),
      0 2px 6px rgba(0, 0, 0, 0.65);
  }
  .seek-bar[aria-disabled="true"] .seek-thumb {
    opacity: 0;
  }
  .seek-tooltip {
    position: absolute;
    bottom: calc(100% + 4px);
    transform: translateX(-50%);
    padding: 3px 8px;
    border-radius: 6px;
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.94);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.45);
    color: #fff;
    font-size: 11.5px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    line-height: 1.2;
    white-space: nowrap;
    pointer-events: none;
    box-shadow: 0 6px 16px rgba(0, 0, 0, 0.55);
    z-index: 5;
  }
  .vol-slider {
    -webkit-appearance: none;
    appearance: none;
    height: 4px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.3);
    accent-color: var(--accent);
    cursor: pointer;
    width: 80px;
  }
  .vol-slider::-webkit-slider-thumb {
    -webkit-appearance: none;
    appearance: none;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: var(--accent);
    border: 2px solid rgba(var(--surface-rgb, 10, 6, 18), 0.85);
    cursor: pointer;
  }
  .time-label {
    font-size: 12.5px;
    font-variant-numeric: tabular-nums;
    color: #fff;
    margin-inline-start: 4px;
  }
  .time-label-btn {
    background: transparent;
    border: none;
    padding: 2px 4px;
    cursor: pointer;
  }
  .vol-readout {
    font-size: 11.5px;
    font-variant-numeric: tabular-nums;
    color: rgba(255, 255, 255, 0.85);
    min-width: 30px;
  }
  .player-stats-overlay {
    position: absolute;
    top: 66px;
    left: 16px;
    z-index: 15;
    padding: 8px 12px;
    border-radius: 10px;
    background: rgba(8, 5, 16, 0.82);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.45);
    color: #e9e4f5;
    font-size: 11.5px;
    line-height: 1.45;
    font-family: ui-monospace, SFMono-Regular, monospace;
    pointer-events: none;
  }
  .mini-seekbar {
    position: absolute;
    inset-inline: 0;
    bottom: 0;
    height: 3px;
    background: rgba(255, 255, 255, 0.22);
    z-index: 8;
    pointer-events: none;
  }
  .mini-seekbar-buffer {
    position: absolute;
    inset-block: 0;
    left: 0;
    background: rgba(255, 255, 255, 0.42);
    transition: width 180ms linear;
  }
  .mini-seekbar-fill {
    position: absolute;
    inset-block: 0;
    left: 0;
    background: color-mix(in srgb, var(--accent) 88%, transparent);
  }
  .hud-spacer { flex: 1; }

  .ep-drawer {
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    width: min(320px, 85vw);
    background: rgba(var(--surface-rgb, 10, 6, 18), 0.97);
    border-left: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.35);
    display: flex;
    flex-direction: column;
    z-index: 20;
  }
  .ep-drawer-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 12px 16px;
    border-bottom: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.25);
  }
  .ep-drawer-list {
    flex: 1;
    overflow-y: auto;
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .ep-drawer-item {
    border: none;
    background: transparent;
    color: #e9e4f5;
    text-align: left;
    padding: 9px 12px;
    border-radius: 10px;
    font-size: 0.88rem;
  }
  .ep-drawer-item:hover { background: rgba(var(--primary-rgb, 147, 51, 234), 0.2); }
  .ep-drawer-item.active { background: rgba(var(--primary-rgb, 147, 51, 234), 0.35); color: var(--accent); font-weight: 700; }
</style>
