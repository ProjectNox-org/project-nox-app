<script lang="ts">
  import { onDestroy } from 'svelte';
  import { listen, type UnlistenFn } from '@tauri-apps/api/event';
  import Icon from './Icon.svelte';

  interface Props {
    listenEvent?: boolean;
  }

  interface UnlockedAchievement {
    id: string;
    category: string;
    rarity: string;
    title: string;
    description: string;
    xpReward: number;
    isSecret: boolean;
    isHidden: boolean;
  }

  type BannerEvent =
    | {
        kind: 'single';
        key: number;
        achievement: UnlockedAchievement;
        totalXp: number;
        rarity: string;
      }
    | {
        kind: 'group';
        key: number;
        achievements: UnlockedAchievement[];
        totalXp: number;
        rarity: string;
      };

  const DISPLAY_DURATION_MS = 3800;
  const BURST_WINDOW_MS = 180;
  const EXIT_DURATION_MS = 220;
  const GROUP_THRESHOLD = 3;

  const TROPHY_PATH =
    'M19 5h-2V3H7v2H5c-1.1 0-2 .9-2 2v1c0 2.55 1.92 4.63 4.39 4.94.63 1.5 1.98 2.63 3.61 2.96V19H7v2h10v-2h-4v-3.1c1.63-.33 2.98-1.46 3.61-2.96C19.08 12.63 21 10.55 21 8V7c0-1.1-.9-2-2-2zM5 8V7h2v3.82C5.84 10.4 5 9.3 5 8zm14 0c0 1.3-.84 2.4-2 2.82V7h2v1z';

  const RARITY_ORDER: Record<string, number> = {
    COMMON: 0,
    UNCOMMON: 1,
    RARE: 2,
    EPIC: 3,
    LEGENDARY: 4,
    MYTHIC: 5,
    CELESTIAL: 6,
    DIVINE: 7,
    IMPOSSIBLE: 8,
  };

  const RARITY_LABEL: Record<string, string> = {
    COMMON: 'COMUM',
    UNCOMMON: 'INCOMUM',
    RARE: 'RARO',
    EPIC: 'ÉPICO',
    LEGENDARY: 'LENDÁRIO',
    MYTHIC: 'MÍTICO',
    CELESTIAL: 'CELESTIAL',
    DIVINE: 'DIVINO',
    IMPOSSIBLE: 'IMPOSSÍVEL',
  };

  const RARITY_STYLE: Record<string, string> = {
    COMMON:
      '--banner-rarity:#94a3b8;--banner-bg-tint:rgba(148,163,184,0.22);--banner-border:rgba(148,163,184,0.58);--banner-pill:rgba(148,163,184,0.2);',
    UNCOMMON:
      '--banner-rarity:#22c55e;--banner-bg-tint:rgba(34,197,94,0.22);--banner-border:rgba(34,197,94,0.62);--banner-pill:rgba(34,197,94,0.2);',
    RARE:
      '--banner-rarity:#3b82f6;--banner-bg-tint:rgba(59,130,246,0.24);--banner-border:rgba(59,130,246,0.68);--banner-pill:rgba(59,130,246,0.22);',
    EPIC:
      '--banner-rarity:#a855f7;--banner-bg-tint:rgba(147,51,234,0.28);--banner-border:rgba(168,85,247,0.72);--banner-pill:rgba(147,51,234,0.26);',
    LEGENDARY:
      '--banner-rarity:var(--accent);--banner-bg-tint:rgba(var(--accent-rgb, 251, 191, 36), 0.24);--banner-border:rgba(var(--accent-rgb, 251, 191, 36), 0.72);--banner-pill:var(--accent-soft);',
    MYTHIC:
      '--banner-rarity:#ef4444;--banner-bg-tint:rgba(239,68,68,0.26);--banner-border:rgba(239,68,68,0.72);--banner-pill:rgba(239,68,68,0.22);',
    CELESTIAL:
      '--banner-rarity:#38bdf8;--banner-bg-tint:rgba(56,189,248,0.24);--banner-border:rgba(56,189,248,0.7);--banner-pill:rgba(56,189,248,0.22);',
    DIVINE:
      '--banner-rarity:#e879f9;--banner-bg-tint:rgba(232,121,249,0.24);--banner-border:rgba(232,121,249,0.7);--banner-pill:rgba(232,121,249,0.22);',
    IMPOSSIBLE:
      '--banner-rarity:#14b8a6;--banner-bg-tint:rgba(20,184,166,0.26);--banner-border:rgba(20,184,166,0.78);--banner-pill:rgba(20,184,166,0.24);',
  };

  let { listenEvent = true }: Props = $props();

  let active = $state<BannerEvent | null>(null);
  let phase = $state<'enter' | 'visible' | 'exit'>('enter');
  let scrollLight = $state(false);

  $effect(() => {
    const onScrollState = (e: Event) => {
      const next = Boolean((e as CustomEvent<boolean>).detail);
      if (next !== scrollLight) scrollLight = next;
    };
    window.addEventListener('nox-scroll-active', onScrollState);
    return () => window.removeEventListener('nox-scroll-active', onScrollState);
  });

  let queue: BannerEvent[] = [];
  let pendingBurst: UnlockedAchievement[] = [];
  let burstTimer: ReturnType<typeof setTimeout> | null = null;
  let displayTimer: ReturnType<typeof setTimeout> | null = null;
  let exitTimer: ReturnType<typeof setTimeout> | null = null;
  let rafId: number | null = null;
  let rafId2: number | null = null;
  let unlistenFn: UnlistenFn | null = null;
  let seq = 0;
  let destroyed = false;

  const isCelebrated = $derived.by(() => {
    if (!active) return false;
    return (RARITY_ORDER[active.rarity] ?? 0) >= RARITY_ORDER.RARE;
  });

  const eyebrowText = $derived.by(() => {
    if (!active) return '';
    if (active.kind === 'group') return 'CONQUISTAS DESBLOQUEADAS';
    const base = isCelebrated ? 'CONQUISTA RARA DESBLOQUEADA' : 'CONQUISTA DESBLOQUEADA';
    const label = RARITY_LABEL[active.rarity];
    return isCelebrated && label ? `${base} · ${label}` : base;
  });

  const titleText = $derived.by(() => {
    if (!active) return '';
    if (active.kind === 'group') {
      return `${active.achievements.length} conquistas desbloqueadas!`;
    }
    return active.achievement.isHidden ? 'Conquista secreta' : active.achievement.title;
  });

  const subtitleText = $derived.by(() => {
    if (!active) return '';
    if (active.kind === 'group') {
      const names = active.achievements
        .slice(0, 3)
        .map((a) => (a.isHidden ? 'Conquista secreta' : a.title));
      const extra = active.achievements.length - names.length;
      return extra > 0 ? `${names.join(' • ')} +${extra}` : names.join(' • ');
    }
    return active.achievement.isHidden
      ? 'Continue explorando o Project Nox para revelar.'
      : active.achievement.description;
  });

  const cardStyle = $derived.by(() => {
    if (!active) return '';
    const rarityCss =
      RARITY_STYLE[active.rarity] ??
      '--banner-rarity:var(--accent);--banner-bg-tint:rgba(var(--accent-rgb, 251, 191, 36), 0.22);--banner-border:rgba(var(--accent-rgb, 251, 191, 36), 0.65);--banner-pill:var(--accent-soft);';
    return `${rarityCss}--banner-duration:${DISPLAY_DURATION_MS}ms;`;
  });

  function prefersReducedMotion(): boolean {
    if (typeof window === 'undefined') return false;
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return true;
    return Boolean(
      document.querySelector('[data-reduce-motion="true"], .app.reduce-motion'),
    );
  }

  function normalizeItem(raw: unknown): UnlockedAchievement | null {
    if (!raw || typeof raw !== 'object') return null;
    const obj = raw as Record<string, unknown>;
    const id = typeof obj.id === 'string' ? obj.id.trim() : '';
    const title = typeof obj.title === 'string' ? obj.title.trim() : '';
    if (!id && !title) return null;
    const description = typeof obj.description === 'string' ? obj.description.trim() : '';
    const category = typeof obj.category === 'string' ? obj.category.trim().toLowerCase() : 'general';
    const rarity = typeof obj.rarity === 'string' ? obj.rarity.trim().toUpperCase() : 'COMMON';
    const rawXp =
      typeof obj.xpReward === 'number'
        ? obj.xpReward
        : typeof obj.xp_reward === 'number'
          ? obj.xp_reward
          : 0;
    const xpReward = Number.isFinite(rawXp) ? Math.max(0, Math.round(rawXp)) : 0;
    const isSecret = Boolean(obj.isSecret ?? obj.is_secret ?? false);
    const isHidden = Boolean(obj.isHidden ?? obj.is_hidden ?? false);
    return {
      id,
      category,
      rarity: rarity in RARITY_ORDER ? rarity : 'COMMON',
      title: title || 'Conquista desbloqueada',
      description,
      xpReward,
      isSecret,
      isHidden,
    };
  }

  function normalizePayload(payload: unknown): UnlockedAchievement[] {
    const rawList = Array.isArray(payload) ? payload : payload ? [payload] : [];
    const seen = new Set<string>();
    const out: UnlockedAchievement[] = [];
    for (const entry of rawList) {
      const item = normalizeItem(entry);
      if (!item) continue;
      if (item.id) {
        if (seen.has(item.id)) continue;
        seen.add(item.id);
      }
      out.push(item);
    }
    return out;
  }

  function highestRarity(items: UnlockedAchievement[]): string {
    let best = 'RARE';
    let bestScore = -1;
    for (const item of items) {
      const score = RARITY_ORDER[item.rarity] ?? -1;
      if (score > bestScore) {
        bestScore = score;
        best = item.rarity;
      }
    }
    return best;
  }

  function clearAnimationFrames() {
    if (rafId !== null) {
      cancelAnimationFrame(rafId);
      rafId = null;
    }
    if (rafId2 !== null) {
      cancelAnimationFrame(rafId2);
      rafId2 = null;
    }
  }

  function clearDisplayTimers() {
    if (displayTimer !== null) {
      clearTimeout(displayTimer);
      displayTimer = null;
    }
    if (exitTimer !== null) {
      clearTimeout(exitTimer);
      exitTimer = null;
    }
    clearAnimationFrames();
  }

  function clearAllTimers() {
    if (burstTimer !== null) {
      clearTimeout(burstTimer);
      burstTimer = null;
    }
    clearDisplayTimers();
  }

  function enqueuePayload(payload: unknown) {
    if (destroyed) return;
    const incoming = normalizePayload(payload);
    if (incoming.length === 0) return;

    const existingIds = new Set(pendingBurst.map((item) => item.id).filter(Boolean));
    for (const item of incoming) {
      if (item.id && existingIds.has(item.id)) continue;
      if (item.id) existingIds.add(item.id);
      pendingBurst.push(item);
    }

    if (burstTimer === null) {
      burstTimer = setTimeout(flushBurst, BURST_WINDOW_MS);
    }
  }

  function flushBurst() {
    burstTimer = null;
    if (destroyed || pendingBurst.length === 0) return;

    const batch = pendingBurst;
    pendingBurst = [];

    if (batch.length >= GROUP_THRESHOLD) {
      const totalXp = batch.reduce((sum, item) => sum + item.xpReward, 0);
      queue.push({
        kind: 'group',
        key: ++seq,
        achievements: batch,
        totalXp,
        rarity: highestRarity(batch),
      });
    } else {
      for (const item of batch) {
        queue.push({
          kind: 'single',
          key: ++seq,
          achievement: item,
          totalXp: item.xpReward,
          rarity: item.rarity,
        });
      }
    }

    if (!active) {
      showNext();
    }
  }

  function showNext() {
    clearDisplayTimers();
    const next = queue.shift() ?? null;
    if (!next || destroyed) {
      active = null;
      phase = 'enter';
      return;
    }

    active = next;
    phase = 'enter';

    if (prefersReducedMotion()) {
      phase = 'visible';
    } else {
      const targetKey = next.key;
      rafId = requestAnimationFrame(() => {
        rafId = null;
        if (destroyed || active?.key !== targetKey) return;
        rafId2 = requestAnimationFrame(() => {
          rafId2 = null;
          if (destroyed || active?.key !== targetKey) return;
          phase = 'visible';
        });
      });
    }

    const targetKey = next.key;
    displayTimer = setTimeout(() => {
      startExit(targetKey);
    }, DISPLAY_DURATION_MS);
  }

  function startExit(expectedKey?: number) {
    if (destroyed || !active) return;
    if (expectedKey !== undefined && active.key !== expectedKey) return;
    clearDisplayTimers();

    if (prefersReducedMotion()) {
      finishExit();
      return;
    }

    phase = 'exit';
    exitTimer = setTimeout(finishExit, EXIT_DURATION_MS);
  }

  function finishExit() {
    exitTimer = null;
    if (destroyed) return;
    active = null;
    phase = 'enter';
    if (queue.length > 0) {
      showNext();
    }
  }

  function handleDismiss(event: MouseEvent) {
    event.stopPropagation();
    startExit(active?.key);
  }

  function detachListener() {
    if (unlistenFn) {
      unlistenFn();
      unlistenFn = null;
    }
  }

  $effect(() => {
    if (!listenEvent) {
      detachListener();
      return;
    }

    let canceled = false;
    listen<unknown>('nox-achievement-unlocked', (event) => {
      if (canceled || destroyed) return;
      enqueuePayload(event.payload);
    })
      .then((fn) => {
        if (canceled || destroyed) {
          fn();
          return;
        }
        detachListener();
        unlistenFn = fn;
      })
      .catch(() => {
        // Ignore when running outside Tauri runtime.
      });

    return () => {
      canceled = true;
      detachListener();
    };
  });

  onDestroy(() => {
    destroyed = true;
    detachListener();
    clearAllTimers();
    queue = [];
    pendingBurst = [];
  });
</script>

{#if active}
  <div
    class="ach-banner-host"
    role="status"
    aria-live="polite"
    aria-atomic="true"
  >
    {#key active.key}
      <div
        class="ach-banner-card {phase === 'visible' ? 'is-visible' : ''} {phase === 'exit' ? 'is-exit' : ''} {active.kind === 'group' ? 'is-group' : ''} {isCelebrated ? 'is-celebrated' : ''}"
        class:scroll-light={scrollLight}
        style={cardStyle}
      >
        <div class="ach-banner-emblem" aria-hidden="true">
          <svg
            xmlns="http://www.w3.org/2000/svg"
            width="24"
            height="24"
            viewBox="0 0 24 24"
            fill="currentColor"
          >
            <path d={TROPHY_PATH} />
          </svg>
        </div>

        <div class="ach-banner-body">
          <div class="ach-banner-eyebrow">
            <svg
              xmlns="http://www.w3.org/2000/svg"
              width="12"
              height="12"
              viewBox="0 0 24 24"
              fill="currentColor"
              aria-hidden="true"
            >
              <path d={TROPHY_PATH} />
            </svg>
            <span>{eyebrowText}</span>
          </div>

          <div class="ach-banner-title">{titleText}</div>

          {#if subtitleText}
            <div class="ach-banner-subtitle">{subtitleText}</div>
          {/if}
        </div>

        {#if active.totalXp > 0}
          <span class="ach-banner-xp">+{active.totalXp} XP</span>
        {/if}

        <button
          type="button"
          class="ach-banner-close"
          tabindex="-1"
          aria-label="Fechar notificação de conquista"
          title="Fechar"
          onclick={handleDismiss}
        >
          <Icon name="close" size={14} />
        </button>

        <div class="ach-banner-progress" aria-hidden="true">
          <div
            class="ach-banner-progress-fill {phase === 'visible' ? 'running' : ''}"
          ></div>
        </div>
      </div>
    {/key}
  </div>
{/if}

<style>
  .ach-banner-host {
    position: fixed;
    top: auto;
    bottom: calc(var(--bottom-nav-h, 76px) + 22px);
    right: 16px;
    left: auto;
    max-width: min(440px, calc(100vw - 32px));
    z-index: 99999;
    display: flex;
    justify-content: flex-end;
    padding: 0;
    pointer-events: none;
  }

  .ach-banner-card {
    position: relative;
    overflow: hidden;
    display: flex;
    align-items: center;
    gap: 12px;
    width: min(440px, 100%);
    padding: 12px 12px 13px 14px;
    border-radius: 18px;
    border: 1.5px solid var(--banner-border, rgba(var(--accent-rgb, 251, 191, 36), 0.68));
    background:
      linear-gradient(
        95deg,
        var(--banner-bg-tint, rgba(var(--accent-rgb, 251, 191, 36), 0.22)) 0%,
        rgba(var(--primary-rgb, 147, 51, 234), 0.16) 46%,
        var(--surface-high, #1b122c) 100%
      ),
      var(--surface-container, #120a1f);
    color: var(--text, #f5f2ff);
    box-shadow: var(--shadow-pop, 0 18px 44px rgba(0, 0, 0, 0.58));
    backdrop-filter: blur(14px);
    -webkit-backdrop-filter: blur(14px);
    pointer-events: none;
    opacity: 0;
    transform: translate3d(0, 18px, 0) scale(0.97);
    will-change: transform, opacity;
    transition:
      transform 320ms cubic-bezier(0.22, 1, 0.36, 1),
      opacity 220ms ease-out;
  }

  .ach-banner-card.scroll-light {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }

  .ach-banner-card.is-visible {
    opacity: 1;
    transform: translate3d(0, 0, 0) scale(1);
  }

  .ach-banner-card.is-celebrated {
    background:
      linear-gradient(
        105deg,
        var(--banner-bg-tint, rgba(var(--accent-rgb, 251, 191, 36), 0.28)) 0%,
        rgba(var(--primary-rgb, 147, 51, 234), 0.22) 48%,
        var(--surface-high, #1b122c) 100%
      ),
      var(--surface-container, #120a1f);
  }

  .ach-banner-card.is-exit {
    opacity: 0;
    transform: translate3d(0, -14px, 0) scale(0.98);
    transition:
      transform 220ms cubic-bezier(0.4, 0, 1, 1),
      opacity 180ms ease-in;
  }

  .ach-banner-emblem {
    flex-shrink: 0;
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: 11px;
    color: var(--banner-rarity, var(--accent));
    background: linear-gradient(
      145deg,
      var(--banner-pill, var(--accent-soft)),
      rgba(var(--primary-rgb, 147, 51, 234), 0.24)
    );
    border: 1px solid var(--banner-border, rgba(var(--accent-rgb, 251, 191, 36), 0.45));
  }

  .ach-banner-body {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .ach-banner-eyebrow {
    display: flex;
    align-items: center;
    gap: 5px;
    font-size: 0.625rem;
    line-height: 1.2;
    font-weight: 800;
    letter-spacing: 0.08em;
    color: var(--banner-rarity, var(--accent));
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .ach-banner-eyebrow span {
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .ach-banner-title {
    font-size: 0.92rem;
    line-height: 1.25;
    font-weight: 700;
    color: var(--text, #f5f2ff);
    white-space: normal;
    word-break: break-word;
  }

  .ach-banner-subtitle {
    font-size: 0.78rem;
    line-height: 1.3;
    color: var(--text-muted, #d4c6f7);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .ach-banner-card.is-group .ach-banner-subtitle {
    white-space: normal;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }

  .ach-banner-xp {
    flex-shrink: 0;
    padding: 4px 9px;
    border-radius: 999px;
    background: var(--banner-pill, var(--accent-soft));
    border: 1px solid var(--banner-border, rgba(var(--accent-rgb, 251, 191, 36), 0.45));
    color: var(--banner-rarity, var(--accent));
    font-size: 0.74rem;
    font-weight: 800;
    letter-spacing: 0.02em;
    white-space: nowrap;
  }

  .ach-banner-close {
    flex-shrink: 0;
    pointer-events: auto;
    display: grid;
    place-items: center;
    width: 26px;
    height: 26px;
    padding: 0;
    border: 1px solid transparent;
    border-radius: 999px;
    background: transparent;
    color: var(--text-muted, #d4c6f7);
    transition: opacity 140ms ease, transform 140ms ease;
    opacity: 0.78;
  }

  .ach-banner-close:hover {
    opacity: 1;
    background: rgba(255, 255, 255, 0.1);
    color: var(--text, #f5f2ff);
  }

  .ach-banner-close:active {
    transform: scale(0.92);
  }

  .ach-banner-progress {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 2.5px;
    background: rgba(255, 255, 255, 0.08);
    pointer-events: none;
  }

  .ach-banner-progress-fill {
    width: 100%;
    height: 100%;
    background: linear-gradient(
      90deg,
      var(--primary, #9333ea),
      var(--banner-rarity, var(--accent))
    );
    transform-origin: left center;
    transform: scaleX(1);
    will-change: transform;
  }

  .ach-banner-progress-fill.running {
    animation: ach-banner-countdown var(--banner-duration, 3800ms) linear forwards;
  }

  @keyframes ach-banner-countdown {
    from {
      transform: scaleX(1);
    }
    to {
      transform: scaleX(0);
    }
  }

  :global(.app[data-glass-enabled="false"]) .ach-banner-card {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
    background: var(--surface-high, #1b122c);
  }

  :global([data-reduce-motion="true"]) .ach-banner-card,
  :global(.app.reduce-motion) .ach-banner-card {
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
    transition: none !important;
    transform: none !important;
    opacity: 1;
  }

  :global([data-reduce-motion="true"]) .ach-banner-card.is-exit,
  :global(.app.reduce-motion) .ach-banner-card.is-exit {
    opacity: 0;
  }

  :global([data-reduce-motion="true"]) .ach-banner-progress,
  :global(.app.reduce-motion) .ach-banner-progress {
    opacity: 0;
  }

  :global([data-reduce-motion="true"]) .ach-banner-progress-fill,
  :global(.app.reduce-motion) .ach-banner-progress-fill {
    animation: none !important;
    transform: scaleX(0);
  }

  :global([data-reduce-motion="true"]) .ach-banner-close,
  :global(.app.reduce-motion) .ach-banner-close {
    transition: none !important;
  }

  @media (prefers-reduced-motion: reduce) {
    .ach-banner-card {
      transition: none !important;
      transform: none !important;
      opacity: 1;
    }

    .ach-banner-card.is-exit {
      opacity: 0;
    }

    .ach-banner-progress {
      opacity: 0;
    }

    .ach-banner-progress-fill {
      animation: none !important;
      transform: scaleX(0);
    }

    .ach-banner-close {
      transition: none !important;
    }
  }

  @media (max-width: 640px) {
    .ach-banner-host {
      top: calc(var(--topbar-h, 64px) + 8px);
      left: 10px;
      right: 10px;
      max-width: none;
      justify-content: center;
      padding: 0;
    }

    .ach-banner-card {
      gap: 10px;
      padding: 10px 10px 11px 12px;
      border-radius: 15px;
    }

    .ach-banner-emblem {
      width: 38px;
      height: 38px;
    }

    .ach-banner-title {
      font-size: 0.86rem;
    }
  }
</style>
