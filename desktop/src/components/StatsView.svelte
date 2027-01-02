<script lang="ts">
  import { formatLocalizedDuration, formatLocalizedNumber } from '../lib/dateFormat';
  import { computeSafePercent, safeStatNumber } from '../lib/r25InternalHelpers';

  interface Props {
    t: Record<string, string>;
    locale: string;
    hideMangas?: boolean;
    hideAnimes?: boolean;
    hideNovels?: boolean;
    hideStreaming?: boolean;
    statsData: any;
    advancedStats: { streakDays: number; inProgressCount: number; completedCount: number; estimatedHours: number; abandonedCount: number };
    libraryCounts: { manga: number; anime: number; novel: number; streaming: number };
    extensionsCount: number;
    reposCount: number;
    mangaSecPerPage: number;
  }

  let {
    t,
    locale = 'pt-BR',
    hideMangas = false,
    hideAnimes = false,
    hideNovels = false,
    hideStreaming = false,
    statsData,
    advancedStats,
    libraryCounts,
    extensionsCount,
    reposCount,
    mangaSecPerPage,
  }: Props = $props();

  const mangaTotal = $derived(safeStatNumber(statsData?.db?.library?.manga ?? libraryCounts.manga));
  const animeTotal = $derived(safeStatNumber(statsData?.db?.library?.anime ?? libraryCounts.anime));
  const novelTotal = $derived(safeStatNumber(statsData?.db?.library?.novel ?? libraryCounts.novel));
  const streamingTotal = $derived(safeStatNumber(statsData?.db?.library?.streaming ?? libraryCounts.streaming));
  const visibleSum = $derived(
    (hideMangas ? 0 : mangaTotal) +
    (hideAnimes ? 0 : animeTotal) +
    (hideNovels ? 0 : novelTotal) +
    (hideStreaming ? 0 : streamingTotal)
  );
  const completedCh = $derived(safeStatNumber(statsData?.db?.chaptersCompleted ?? 0));
  const progressTotal = $derived(safeStatNumber(statsData?.db?.chaptersProgressTotal ?? 0));
  const watchSec = $derived(safeStatNumber(statsData?.db?.animeWatchSeconds ?? 0));
  const estSec = $derived(safeStatNumber(advancedStats?.estimatedHours ?? 0) * 3600);
  const pace = $derived(Number.isFinite(mangaSecPerPage) && mangaSecPerPage > 0 ? mangaSecPerPage.toFixed(1) : '0.0');
  const breakdown = $derived([
    !hideMangas ? { label: t.manga || 'Manga', value: mangaTotal, color: 'var(--accent)' } : null,
    !hideAnimes ? { label: t.anime || 'Anime', value: animeTotal, color: 'var(--primary)' } : null,
    !hideNovels ? { label: t.novel || 'Light Novel', value: novelTotal, color: 'var(--secondary)' } : null,
    !hideStreaming ? { label: t.streaming || 'Streaming', value: streamingTotal, color: '#38bdf8' } : null,
  ].filter(Boolean) as Array<{ label: string; value: number; color: string }>);
</script>

<section class="r25-stats-root" data-testid="stats-view" aria-label={t.stats || 'Statistics'}>
  <div class="r25-stats-grid">
    {#each breakdown as row (row.label)}
      <div class="surface-card r25-stat-card">
        <div class="r25-stat-lbl">{row.label}</div>
        <div class="r25-stat-val" style="color:{row.color}">{formatLocalizedNumber(row.value, locale)}</div>
      </div>
    {/each}
    <div class="surface-card r25-stat-card">
      <div class="r25-stat-lbl">{t.r25StatsCompletedUnits || 'Completed chapters / episodes'}</div>
      <div class="r25-stat-val" style="color:var(--ok)">{formatLocalizedNumber(completedCh, locale)}</div>
      <div class="r25-stat-sub">/ {formatLocalizedNumber(progressTotal, locale)} ({computeSafePercent(completedCh, progressTotal)}%)</div>
    </div>
    <div class="surface-card r25-stat-card">
      <div class="r25-stat-lbl">{t.r25StatsWatchTime || 'Watch time'}</div>
      <div class="r25-stat-val">{formatLocalizedDuration(watchSec, locale)}</div>
    </div>
    <div class="surface-card r25-stat-card">
      <div class="r25-stat-lbl">{t.r25StatsExtensions || 'Installed extensions'}</div>
      <div class="r25-stat-val">{formatLocalizedNumber(safeStatNumber(statsData?.db?.extensions?.total ?? extensionsCount), locale)}</div>
      <div class="r25-stat-sub">{formatLocalizedNumber(safeStatNumber(statsData?.db?.reposCount ?? reposCount), locale)} repos · {formatLocalizedNumber(safeStatNumber(statsData?.db?.trackedWorks ?? 0), locale)}</div>
    </div>
    <div class="surface-card r25-stat-card" data-testid="stats-streak-card">
      <div class="r25-stat-lbl">{t.r25StatsStreak || 'Reading streak'}</div>
      <div class="r25-stat-val" style="color:var(--accent)">{formatLocalizedNumber(safeStatNumber(advancedStats?.streakDays ?? 0), locale)}</div>
      <div class="r25-stat-sub">{formatLocalizedNumber(safeStatNumber(advancedStats?.inProgressCount ?? 0), locale)} · {formatLocalizedNumber(safeStatNumber(advancedStats?.completedCount ?? 0), locale)}</div>
    </div>
    <div class="surface-card r25-stat-card">
      <div class="r25-stat-lbl">{t.r25StatsEstTime || 'Estimated reading time'}</div>
      <div class="r25-stat-val">{formatLocalizedDuration(estSec, locale)}</div>
      <div class="r25-stat-sub">{pace}s/p</div>
    </div>
  </div>

  {#if visibleSum > 0}
    <div class="surface-card r25-breakdown-card">
      <h3 style="margin:0 0 10px;font-size:0.95rem">{t.r25StatsBreakdown || 'Library breakdown'}</h3>
      <div class="r25-bars">
        {#each breakdown as row (row.label)}
          {@const pct = computeSafePercent(row.value, visibleSum)}
          <div class="r25-bar-item">
            <div class="r25-bar-meta">
              <span>{row.label}</span>
              <span>{formatLocalizedNumber(row.value, locale)} ({pct}%)</span>
            </div>
            <div class="r25-bar-track"><div style="width:{pct}%;background:{row.color}"></div></div>
          </div>
        {/each}
      </div>
    </div>
  {/if}
</section>

<style>
  .r25-stats-root { display: flex; flex-direction: column; gap: 14px; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-stats-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 12px; }
  .r25-stat-card { padding: 16px; display: flex; flex-direction: column; gap: 4px; }
  .r25-stat-lbl { font-size: 0.78rem; color: var(--text-dim); }
  .r25-stat-val { font-size: 1.7rem; font-weight: 800; font-variant-numeric: tabular-nums; }
  .r25-stat-sub { font-size: 0.74rem; color: var(--text-dim); font-variant-numeric: tabular-nums; }
  .r25-breakdown-card { padding: 16px; }
  .r25-bars { display: flex; flex-direction: column; gap: 10px; }
  .r25-bar-meta { display: flex; justify-content: space-between; font-size: 0.82rem; margin-bottom: 4px; }
  .r25-bar-track { width: 100%; height: 8px; border-radius: 999px; background: rgba(255,255,255,0.08); overflow: hidden; }
  .r25-bar-track > div { height: 100%; border-radius: 999px; transition: width 260ms ease; }
</style>
