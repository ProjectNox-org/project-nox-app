<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import { getAchievementText, getCategoryLabel, getRarityLabel } from '../lib/achievementsI18n';
  import { firstGraphemeInitial, takeCodePoints } from '../lib/r25InternalHelpers';
  interface Props {
    t?: Record<string, string>;
    locale?: string;
    hideMangas?: boolean;
    hideAnimes?: boolean;
    hideNovels?: boolean;
    hideStreaming?: boolean;
    onBack: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let {
    t = {},
    locale = 'pt-BR',
    hideMangas = false,
    hideAnimes = false,
    hideNovels = false,
    hideStreaming = false,
    onBack,
    onNotify,
  }: Props = $props();

  const activeLocale = $derived(locale || 'pt-BR');
  const visibleAchTabs = $derived(
    ['all', 'manga', 'anime', 'novel', 'streaming', 'translation', 'downloads', 'exploration', 'sync', 'general', 'secret'].filter((id) => {
      if (id === 'manga' && hideMangas) return false;
      if (id === 'anime' && hideAnimes) return false;
      if (id === 'novel' && hideNovels) return false;
      if (id === 'streaming' && hideStreaming) return false;
      return true;
    })
  );

  let snap = $state<any | null>(null);
  let loading = $state(true);
  let avatarData = $state('');
  let bannerData = $state('');
  let achTab = $state<'all' | 'manga' | 'anime' | 'novel' | 'streaming' | 'translation' | 'downloads' | 'exploration' | 'sync' | 'general' | 'secret'>('all');
  let showEdit = $state(false);
  let showPrivacy = $state(false);
  let showResetConfirm = $state(false);
  let xpClicks = $state(0);
  let draftName = $state('');
  let draftBio = $state('');
  let draftAvatar = $state('');
  let draftBanner = $state('');
  let draftAvatarData = $state('');
  let draftBannerData = $state('');

  const RARITY_COLOR: Record<string, string> = {
    COMMON: '#94a3b8',
    UNCOMMON: '#4ade80',
    RARE: '#60a5fa',
    EPIC: '#c084fc',
    LEGENDARY: '#fbbf24',
    MYTHIC: '#f43f5e',
    CELESTIAL: '#38bdf8',
    DIVINE: '#e879f9',
    IMPOSSIBLE: '#14b8a6',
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

  async function loadSnapshot() {
    loading = true;
    try {
      const s = await invoke<any>('showcase_get_snapshot');
      snap = s;
      if (s?.profile?.avatarPath) {
        avatarData = await invoke<string>('load_local_image_data_url', { path: s.profile.avatarPath }).catch(() => '');
      } else {
        avatarData = '';
      }
      if (s?.profile?.bannerPath) {
        bannerData = await invoke<string>('load_local_image_data_url', { path: s.profile.bannerPath }).catch(() => '');
      } else {
        bannerData = '';
      }
    } catch (e) {
      onNotify(String(e), 'err');
    } finally {
      loading = false;
    }
  }

  $effect(() => {
    loadSnapshot();
  });

  function openEdit() {
    if (!snap) return;
    draftName = snap.profile.displayName || 'Leitor Nox';
    draftBio = snap.profile.bio || '';
    draftAvatar = snap.profile.avatarPath || '';
    draftBanner = snap.profile.bannerPath || '';
    draftAvatarData = avatarData;
    draftBannerData = bannerData;
    showEdit = true;
  }

  async function pickImg(kind: 'avatar' | 'banner') {
    try {
      const res = await invoke<any>('pick_image_as_data_url', { kind });
      if (!res) return;
      if (kind === 'avatar') {
        draftAvatar = res.path;
        draftAvatarData = res.dataUrl;
      } else {
        draftBanner = res.path;
        draftBannerData = res.dataUrl;
      }
    } catch (e) {
      onNotify(String(e), 'err');
    }
  }

  async function saveEdit() {
    if (!snap) return;
    try {
      await invoke('showcase_save_profile', {
        profileData: {
          ...snap.profile,
          displayName: takeCodePoints(draftName.trim(), 40) || 'Leitor Nox',
          bio: takeCodePoints(draftBio, 120),
          avatarPath: draftAvatar,
          bannerPath: draftBanner,
        },
      });
      showEdit = false;
      onNotify('Perfil atualizado com sucesso.', 'ok');
      await loadSnapshot();
      window.dispatchEvent(new CustomEvent('nox-profile-updated'));
    } catch (e) {
      onNotify(String(e), 'err');
    }
  }

  async function togglePrivacy(key: string, val: boolean) {
    if (!snap) return;
    const next = { ...snap.profile, [key]: val };
    await invoke('showcase_save_profile', { profileData: next }).catch(() => {});
    snap = { ...snap, profile: next };
  }

  async function onXpCardClick() {
    xpClicks += 1;
    if (xpClicks >= 10) {
      await invoke('showcase_record_event', { eventId: 'persistent_clicker' }).catch(() => {});
      xpClicks = 0;
      await loadSnapshot();
      onNotify('Conquista secreta desbloqueada: Curiosidade Persistente!', 'ok');
    }
  }

  async function selectAchTab(tab: typeof achTab) {
    achTab = tab;
    if (tab === 'secret') {
      await invoke('showcase_record_event', { eventId: 'secret_hall_unlocked' }).catch(() => {});
      await loadSnapshot();
    }
  }

  const visibleAchievements = $derived.by(() => {
    const list: any[] = snap?.achievements ?? [];
    if (achTab === 'all') {
      return list.filter((a) => a.category !== 'secret' || a.unlocked);
    }
    return list.filter((a) => a.category === achTab);
  });

  async function resetProfileConfirmed() {
    try {
      await invoke('showcase_reset_profile');
      showResetConfirm = false;
      showEdit = false;
      await loadSnapshot();
      window.dispatchEvent(new CustomEvent('nox-profile-updated'));
      onNotify(t.r25ProfResetDone || 'Profile restored to defaults.', 'info');
    } catch (e) {
      onNotify(String(e), 'err');
    }
  }

  const isMaxLevel = $derived(Boolean(snap && snap.level >= 200));
  const xpPct = $derived(
    snap
      ? isMaxLevel
        ? 100
        : snap.nextLevelXp > 0
          ? Math.min(100, Math.max(0, Math.round((snap.currentLevelXp / snap.nextLevelXp) * 100)))
          : 0
      : 0
  );
</script>

<svelte:window onkeydown={(e) => { if (e.key === 'Escape') { if (showResetConfirm) showResetConfirm = false; else if (showEdit) showEdit = false; else if (showPrivacy) showPrivacy = false; } }} />

<div class="showcase-wrap" data-testid="profile-showcase-view">
  <div class="showcase-topbar">
    <button class="btn btn-ghost btn-sm" onclick={onBack}>
      <Icon name="back" size={18} /> <span>{t.close || 'Back'}</span>
    </button>
    <h2 style="margin:0;font-size:1.25rem;flex:1">{t.setCatProfile || 'Profile'}</h2>
    <button class="btn btn-ghost btn-sm" onclick={() => (showPrivacy = true)}>
      <Icon name="lock" size={16} /> <span>{t.r25ProfPrivacy || 'Privacy'}</span>
    </button>
    <button class="btn btn-tonal btn-sm" onclick={openEdit}>
      <Icon name="edit" size={16} /> <span>{t.r25ProfEdit || 'Edit profile'}</span>
    </button>
  </div>

  {#if loading || !snap}
    <div class="surface-card" style="text-align:center;padding:42px">Carregando perfil e conquistas...</div>
  {:else}
    <!-- Hero Banner + Avatar -->
    <div class="hero-card">
      <div class="hero-banner">
        {#if bannerData}
          <img class="banner-img" src={bannerData} alt="" aria-hidden="true" />
        {/if}
        <button class="banner-edit-btn" onclick={openEdit} title={t.r25ProfChangeBanner || 'Change banner'}>
          <Icon name="edit" size={15} /> {t.r25ProfChangeBanner || 'Change banner'}
        </button>
      </div>
      <div class="hero-body">
        {#if snap.profile.showAvatar}
          <div class="avatar-circle">
            {#if avatarData}
              <img src={avatarData} alt="Avatar" />
            {:else}
              <span>{firstGraphemeInitial(snap.profile.displayName || 'N')}</span>
            {/if}
          </div>
        {/if}
        <div class="hero-id">
          {#if snap.profile.showName}
            <div class="hero-name" dir="auto">{snap.profile.displayName}</div>
          {/if}
          {#if snap.profile.showBio && snap.profile.bio}
            <div class="hero-bio" dir="auto">{snap.profile.bio}</div>
          {:else if snap.profile.showBio}
            <div class="hero-bio dim">{t.r25ProfBioEmpty || 'Add a bio in Edit profile.'}</div>
          {/if}
        </div>
        {#if snap.profile.showLevelXp}
          <button class="rank-pill" onclick={onXpCardClick} title="Level">
            <span class="rank-lv">Nv. {snap.level}</span>
            <span class="rank-title">{snap.rank}</span>
          </button>
        {/if}
      </div>

      {#if snap.profile.showLevelXp}
        <div class="xp-row">
          <div class="xp-meta">
            <span><strong>{snap.totalXp.toLocaleString(locale || undefined)} XP</strong></span>
            <span>{isMaxLevel ? 'MAX' : `${snap.currentLevelXp} / ${snap.nextLevelXp} XP (${xpPct}%)`}</span>
          </div>
          <div class="xp-track">
            <div class="xp-fill" style={`width:${xpPct}%`}></div>
          </div>
        </div>
      {/if}
    </div>

    <!-- Streak Card -->
    <div class="surface-card streak-card">
      <div class="streak-info">
        <div class="streak-num">{snap.currentStreak}</div>
        <div>
          <div style="font-weight:700;font-size:1rem">Sequência diária</div>
          <div style="font-size:0.84rem;color:var(--text-dim)">Melhor sequência: <strong>{snap.longestStreak} {snap.longestStreak === 1 ? 'dia' : 'dias'}</strong></div>
        </div>
      </div>
      <div class="streak-days">
        {#each snap.last5Days as d}
          <div class="day-chip" class:active={d.active}>
            <span>{d.label}</span>
          </div>
        {/each}
      </div>
    </div>

    <!-- 6 Real Stats Tiles -->
    {#if snap.profile.showStats}
      <div class="stats-grid">
        <div class="stat-tile"><div class="stat-val">{snap.stats.libraryTotal}</div><div class="stat-lbl">Na biblioteca</div></div>
        <div class="stat-tile"><div class="stat-val">{snap.stats.completedTotal}</div><div class="stat-lbl">Concluídas</div></div>
        {#if !hideMangas}<div class="stat-tile"><div class="stat-val">{snap.stats.chaptersRead}</div><div class="stat-lbl">{t.manga || 'Manga'}</div></div>{/if}
        {#if !hideAnimes}<div class="stat-tile"><div class="stat-val">{snap.stats.episodesWatched}</div><div class="stat-lbl">{t.episodes || 'Episodes'}</div></div>{/if}
        {#if !hideNovels}<div class="stat-tile"><div class="stat-val">{snap.stats.novelChaptersRead}</div><div class="stat-lbl">{t.novel || 'Light Novel'}</div></div>{/if}
        {#if !hideStreaming}<div class="stat-tile"><div class="stat-val">{snap.stats.streamingWatched ?? 0}</div><div class="stat-lbl">{t.streaming || 'Streaming'}</div></div>{/if}
        <div class="stat-tile"><div class="stat-val">{snap.stats.unlockedCount}/{snap.stats.totalAchievements}</div><div class="stat-lbl">Conquistas</div></div>
      </div>
    {/if}

    <!-- Achievements with 5 filter tabs -->
    {#if snap.profile.showAchievements}
      <div class="ach-tabs">
        {#each visibleAchTabs.map((id) => ({ id, label: getCategoryLabel(id, activeLocale) })) as tab (tab.id)}
          <button class="chip" class:active={achTab === tab.id} onclick={() => selectAchTab(tab.id as any)}>
            {tab.label}
          </button>
        {/each}
      </div>

      <div class="ach-grid">
        {#each visibleAchievements as a (a.id)}
          {@const pct = a.target > 0 ? Math.min(100, Math.round((a.progress / a.target) * 100)) : 0}
          {@const tr = getAchievementText(a.id, activeLocale, a.title, a.description)}
          <div class="ach-card" class:unlocked={a.unlocked} style={a.unlocked ? `--rarity-tint:${RARITY_COLOR[a.rarity] || '#fbbf24'}` : ''}>
            <div class="ach-head">
              <span class="ach-title">{a.isHidden ? 'Conquista secreta' : tr.title}</span>
              <span class="ach-rarity" style={`color:${RARITY_COLOR[a.rarity] || '#cbd5e1'}`}>{getRarityLabel(a.rarity, activeLocale)}</span>
            </div>
            <div class="ach-desc">{a.isHidden ? 'Continue explorando o Project Nox para revelar.' : tr.description}</div>
            <div class="ach-bar-row">
              <div class="xp-track" style="height:6px;flex:1">
                <div class="xp-fill" style={`width:${pct}%;background:${RARITY_COLOR[a.rarity] || 'var(--accent)'}`}></div>
              </div>
              <span class="ach-xp">+{a.xpReward} XP</span>
            </div>
            <div class="ach-prog">{a.progress} / {a.target} {a.unlocked ? '• Desbloqueada' : ''}</div>
          </div>
        {/each}
      </div>
    {/if}
  {/if}
</div>

{#if showEdit}
  <div class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="width:min(540px,94vw);display:flex;flex-direction:column;gap:14px">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <h3 style="margin:0">Editar perfil</h3>
        <button class="icon-btn" onclick={() => (showEdit = false)}><Icon name="close" size={18} /></button>
      </div>
      <div style="display:flex;gap:10px;flex-wrap:wrap">
        <button class="btn btn-tonal btn-sm" onclick={() => pickImg('avatar')}>Escolher avatar</button>
        {#if draftAvatar}<button class="btn btn-ghost btn-sm" onclick={() => { draftAvatar = ''; draftAvatarData = ''; }}>Remover avatar</button>{/if}
        <button class="btn btn-tonal btn-sm" onclick={() => pickImg('banner')}>Escolher banner</button>
        {#if draftBanner}<button class="btn btn-ghost btn-sm" onclick={() => { draftBanner = ''; draftBannerData = ''; }}>Remover banner</button>{/if}
      </div>
      <label style="display:flex;flex-direction:column;gap:6px;font-size:0.9rem">
        <span>Nome de exibição (máx. 40 caracteres)</span>
        <input class="nox-input" maxlength="40" bind:value={draftName} />
      </label>
      <label style="display:flex;flex-direction:column;gap:6px;font-size:0.9rem">
        <span>Biografia (máx. 120 caracteres)</span>
        <textarea class="nox-input" rows="3" maxlength="120" bind:value={draftBio}></textarea>
      </label>
      <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
        <button class="btn btn-danger btn-sm" onclick={() => (showResetConfirm = true)}>{t.r25ProfReset || 'Reset profile'}</button>
        <div style="display:flex;gap:8px">
          <button class="btn btn-ghost" onclick={() => (showEdit = false)}>{t.cancel || 'Cancel'}</button>
          <button class="btn btn-primary" onclick={saveEdit}>{t.save || 'Save'}</button>
        </div>
      </div>
    </div>
  </div>
{/if}

{#if showResetConfirm}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" onclick={(e) => { if (e.target === e.currentTarget) showResetConfirm = false; }}>
    <div class="modal-card" style="width:min(420px,94vw);display:flex;flex-direction:column;gap:12px">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <h3 style="margin:0">{t.r25ProfReset || 'Reset profile'}</h3>
        <button class="icon-btn" aria-label={t.close || 'Close'} onclick={() => (showResetConfirm = false)}><Icon name="close" size={18} /></button>
      </div>
      <p style="margin:0;color:var(--text-dim);font-size:0.9rem">{t.r25ProfResetConfirm || 'Restore display name, bio, avatar, and banner to defaults? Achievements and XP are kept.'}</p>
      <div style="display:flex;justify-content:flex-end;gap:8px">
        <button class="btn btn-ghost btn-sm" onclick={() => (showResetConfirm = false)}>{t.cancel || 'Cancel'}</button>
        <button class="btn btn-danger btn-sm" onclick={() => void resetProfileConfirmed()}>{t.r25ProfReset || 'Reset profile'}</button>
      </div>
    </div>
  </div>
{/if}

{#if showPrivacy && snap}
  <div class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card" style="width:min(460px,94vw);display:flex;flex-direction:column;gap:12px">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <h3 style="margin:0">Privacidade da vitrine</h3>
        <button class="icon-btn" onclick={() => (showPrivacy = false)}><Icon name="close" size={18} /></button>
      </div>
      {#each [
        ['gamificationEnabled', 'Ativar XP e conquistas'],
        ['showName', 'Exibir nome'],
        ['showBio', 'Exibir biografia'],
        ['showAvatar', 'Exibir avatar'],
        ['showLevelXp', 'Exibir nível e XP'],
        ['showStats', 'Exibir estatísticas'],
        ['showAchievements', 'Exibir conquistas'],
      ] as [key, label]}
        <div class="pref-row" style="padding:8px 0">
          <span>{label}</span>
          <button type="button" role="switch" aria-checked={Boolean(snap.profile[key])} class="nox-switch" class:on={Boolean(snap.profile[key])} onclick={() => togglePrivacy(key, !snap.profile[key])}></button>
        </div>
      {/each}
      <button class="btn btn-primary" onclick={() => (showPrivacy = false)}>Concluir</button>
    </div>
  </div>
{/if}

<style>
  .showcase-wrap { max-width: var(--page-reading-max-w); width: 100%; margin: 0 auto; display: flex; flex-direction: column; gap: 18px; padding-bottom: 110px; }
  .showcase-topbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
  /* Adapted selectively from Yōmotsu v0.24.0 (Apache-2.0): profile effects & rarity glass cards */
  .hero-card { border-radius: 22px; overflow: visible; border: 1px solid var(--glass-border, var(--outline-variant)); background: var(--glass-bg, var(--surface-glass)); background-image: var(--glass-sheen, none); backdrop-filter: blur(var(--glass-blur, 16px)); -webkit-backdrop-filter: blur(var(--glass-blur, 16px)); }
  .hero-banner { height: 180px; border-radius: 21px 21px 0 0; background: linear-gradient(135deg, #2e1065 0%, #4c1d95 55%, #1e1038 100%); position: relative; overflow: hidden; z-index: 1; transition: background-position 260ms ease; }
  .banner-img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; }
  .hero-card:hover .hero-banner { background-position: center 44%; }
  .banner-edit-btn { position: absolute; right: 14px; bottom: 12px; display: inline-flex; align-items: center; gap: 6px; padding: 7px 14px; border-radius: 999px; border: 1px solid rgba(255,255,255,0.22); background: rgba(0,0,0,0.62); color: #fff; font-size: 0.82rem; font-weight: 600; cursor: pointer; backdrop-filter: blur(8px); }
  .hero-body { display: flex; align-items: center; gap: 18px; padding: 18px 22px 10px; flex-wrap: wrap; position: relative; z-index: 2; }
  .avatar-circle { position: relative; z-index: 3; width: 84px; height: 84px; border-radius: 50%; overflow: visible; border: 3px solid var(--accent); background: var(--primary-container); display: flex; align-items: center; justify-content: center; font-size: 2rem; font-weight: 800; color: var(--accent); margin-top: -48px; flex-shrink: 0; box-shadow: 0 8px 22px rgba(0,0,0,0.55), 0 0 26px rgba(var(--primary-rgb, 147, 51, 234),0.42); }
  .avatar-circle::after { content: ''; position: absolute; inset: -6px; border-radius: 50%; border: 2px solid transparent; border-top-color: rgba(var(--accent-rgb, 251, 191, 36), 0.75); border-right-color: rgba(var(--primary-rgb, 168, 85, 247),0.75); pointer-events: none; animation: ps-ring-spin 9s linear infinite; }
  .avatar-circle img { width: 100%; height: 100%; object-fit: cover; border-radius: 50%; }
  .hero-id { flex: 1; min-width: 200px; }
  .hero-name { font-size: 1.5rem; font-weight: 800; display: inline-block; background: linear-gradient(90deg, var(--secondary), var(--accent)); -webkit-background-clip: text; background-clip: text; color: transparent; }
  :global(.app.theme-light) .hero-name { background: linear-gradient(90deg, var(--primary), var(--accent-text, var(--accent))); -webkit-background-clip: text; background-clip: text; color: transparent; }
  .hero-bio { font-size: 0.94rem; color: var(--text); margin-top: 2px; }
  .hero-bio.dim { color: var(--text-dim); font-style: italic; }
  .rank-pill { all: unset; cursor: pointer; display: flex; flex-direction: column; align-items: center; padding: 10px 18px; border-radius: 16px; background: rgba(var(--primary-rgb, 147, 51, 234),0.24); border: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.5); transition: transform 140ms ease; }
  .rank-pill:active { transform: scale(0.96); }
  .rank-lv { font-size: 1.15rem; font-weight: 800; color: var(--accent); }
  .rank-title { font-size: 0.78rem; color: var(--text); font-weight: 600; }
  .xp-row { padding: 8px 22px 18px; display: flex; flex-direction: column; gap: 6px; }
  .xp-meta { display: flex; justify-content: space-between; font-size: 0.84rem; color: var(--text-dim); }
  .xp-track { width: 100%; height: 10px; border-radius: 999px; background: rgba(255,255,255,0.1); overflow: hidden; }
  .xp-fill { position: relative; height: 100%; border-radius: 999px; background: linear-gradient(90deg, var(--primary), var(--accent)); transition: width 420ms cubic-bezier(0.2, 0, 0, 1); overflow: hidden; }
  .xp-fill::after { content: ''; position: absolute; inset: 0; background: linear-gradient(90deg, transparent, rgba(255,255,255,0.34), transparent); animation: ps-sheen 4.8s ease-in-out infinite; }
  @keyframes ps-ring-spin { to { transform: rotate(360deg); } }
  @keyframes ps-sheen { 0%, 60% { transform: translateX(-120%); } 100% { transform: translateX(160%); } }
  :global(.app[data-profile-effects="false"]) .avatar-circle::after,
  :global(.app.reduce-motion) .avatar-circle::after,
  :global(.app[data-profile-effects="false"]) .xp-fill::after,
  :global(.app.reduce-motion) .xp-fill::after,
  :global(.app[data-profile-effects="false"]) .ach-card.unlocked::after,
  :global(.app.reduce-motion) .ach-card.unlocked::after { display: none; animation: none; }
  :global(.app[data-profile-effects="false"]) .avatar-circle { box-shadow: 0 8px 22px rgba(0,0,0,0.55); }
  .streak-card { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
  .streak-info { display: flex; align-items: center; gap: 14px; }
  .streak-num { font-size: 2.2rem; font-weight: 900; color: var(--accent); min-width: 48px; text-align: center; }
  .streak-days { display: flex; gap: 8px; }
  .day-chip { padding: 6px 12px; border-radius: 10px; border: 1px solid var(--outline-variant); font-size: 0.8rem; color: var(--text-dim); }
  .day-chip.active { border-color: var(--accent); background: rgba(var(--accent-rgb, 251, 191, 36), 0.18); color: var(--accent); font-weight: 700; }
  .stats-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 12px; }
  .stat-tile { background: var(--glass-bg, var(--surface-glass)); background-image: var(--glass-sheen, none); backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px); border: 1px solid var(--glass-border, var(--outline-variant)); border-radius: 16px; padding: 16px; text-align: center; }
  .stat-val { font-size: 1.55rem; font-weight: 800; color: var(--accent); font-variant-numeric: tabular-nums; }
  .stat-lbl { font-size: 0.82rem; color: var(--text-dim); margin-top: 4px; }
  .ach-tabs { display: flex; justify-content: center; gap: 8px; flex-wrap: wrap; }
  .ach-tabs :global(.chip) { transition: transform 140ms ease, background-color 180ms ease, border-color 180ms ease; }
  .ach-tabs :global(.chip.active) { transform: scale(1.04); }
  .ach-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(290px, 1fr)); gap: 12px; }
  .ach-card { position: relative; overflow: hidden; background: var(--glass-bg, var(--surface-glass)); border: 1px solid var(--glass-border, var(--outline-variant)); border-radius: 14px; padding: 14px; display: flex; flex-direction: column; gap: 6px; opacity: 0.72; backdrop-filter: blur(10px); -webkit-backdrop-filter: blur(10px); transition: transform 150ms ease, border-color 180ms ease; }
  .ach-card:active { transform: scale(0.98); }
  .ach-card.unlocked { opacity: 1; border-color: color-mix(in srgb, var(--rarity-tint, #fbbf24) 55%, transparent); background: linear-gradient(135deg, color-mix(in srgb, var(--rarity-tint, #fbbf24) 16%, transparent), rgba(var(--surface-rgb, 18, 10, 31), 0.72)); }
  .ach-card.unlocked::after { content: ''; position: absolute; inset: 0; pointer-events: none; background: linear-gradient(115deg, transparent 35%, rgba(255,255,255,0.12) 50%, transparent 65%); animation: ps-sheen 6s ease-in-out infinite; }
  :global(.app[data-glass-enabled="false"]) .hero-card,
  :global(.app[data-glass-enabled="false"]) .stat-tile,
  :global(.app[data-glass-enabled="false"]) .ach-card { backdrop-filter: none; -webkit-backdrop-filter: none; background: var(--surface-high); }
  .ach-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; }
  .ach-title { font-weight: 700; font-size: 0.96rem; }
  .ach-rarity { font-size: 0.72rem; font-weight: 800; letter-spacing: 0.04em; }
  .ach-desc { font-size: 0.83rem; color: var(--text-dim); }
  .ach-bar-row { display: flex; align-items: center; gap: 10px; }
  .ach-xp { font-size: 0.78rem; font-weight: 700; color: var(--accent); white-space: nowrap; }
  .ach-prog { font-size: 0.76rem; color: var(--text-dim); }
</style>
