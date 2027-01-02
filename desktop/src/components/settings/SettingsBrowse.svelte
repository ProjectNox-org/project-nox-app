<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { formatCount } from '../../lib/pluralize';
  import type { InstalledExt } from '../../lib/types';
  import Icon from '../Icon.svelte';
  import NoxSelect from '../ui/NoxSelect.svelte';

  interface Props {
    t?: Record<string, string>;
    showNsfw?: boolean;
    onShowNsfwChange?: (v: boolean) => void;
    autoCheckExtUpdates?: boolean;
    onAutoCheckExtUpdatesChange?: (v: boolean) => void;
    onCheckExtUpdatesNow?: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  }

  let {
    t = {},
    showNsfw = false,
    onShowNsfwChange,
    autoCheckExtUpdates = true,
    onAutoCheckExtUpdatesChange,
    onCheckExtUpdatesNow,
    onNotify,
  }: Props = $props();

  const MIGRATION_FLAG_OPTIONS = [
    { id: 'CHAPTER', label: 'Capítulos lidos' },
    { id: 'CATEGORY', label: 'Categorias' },
    { id: 'CUSTOM_COVER', label: 'Capa personalizada' },
    { id: 'REMOVE_DOWNLOAD', label: 'Remover downloads antigos' },
    { id: 'NOTES', label: 'Notas' },
  ];

  let prefs = $state<Record<string, any>>({
    'browse.searchPinnedOnly': false,
    'browse.hideInLibrary': false,
    'browse.globalSearchConcurrency': 3,
    'browse.showRepoBadges': true,
    'browse.localSourceShowHidden': false,
    'browse.autoCheckExtInterval': 24,
    'browse.sourceDisplayMode': 'compact_grid',
    'browse.solverrDisabledSources': [],
    'browse.disabledSources': [],
    'browse.incognitoExtensions': [],
    'browse.pinnedSources': [],
    'browse.lastUsedSource': '-1',
    'browse.extensionUpdatesCount': 0,
    'browse.trustedExtensions': [],
    'browse.globalSearchFilterState': false,
    'browse.migrationSortingMode': 'ALPHABETICAL',
    'browse.migrationSortingDirection': 'ASCENDING',
    'browse.migrationSources': [],
    'browse.migrationFlags': ['CHAPTER', 'CATEGORY', 'CUSTOM_COVER', 'REMOVE_DOWNLOAD', 'NOTES'],
    'browse.migrationDeepSearchMode': false,
    'browse.migrationPrioritizeByChapters': false,
    'browse.migrationHideUnmatched': false,
    'browse.migrationHideWithoutUpdates': false,
  });

  let installedExts = $state<Array<{ pkgName: string; name: string; mediaType: string }>>([]);
  let installedSources = $state<Array<{ id: string; name: string; lang: string; pkgName: string; mediaType: string }>>([]);

  const lastSourceLabel = $derived.by(() => {
    const id = String(prefs['browse.lastUsedSource'] ?? '-1');
    if (!id || id === '-1' || id === '0') return 'Nenhuma registrada';
    const found = installedSources.find((s) => s.id === id);
    return found ? `${found.name}${found.lang ? ` (${found.lang.toUpperCase()})` : ''}` : `ID ${id}`;
  });

  async function save(key: string, val: any) {
    const prev = prefs[key];
    prefs = { ...prefs, [key]: val };
    try {
      await invoke('set_app_setting', { key, valueJson: JSON.stringify(val) });
      // Sync split-brain keys with App.svelte per-media pinned/hidden source maps
      if (key === 'browse.pinnedSources' || key === 'browse.disabledSources') {
        const list = Array.isArray(val) ? val.map(String) : [];
        const prefix = key === 'browse.pinnedSources' ? 'src.pinned.' : 'src.filter.hidden.';
        for (const media of ['manga', 'anime', 'novel', 'streaming']) {
          const mediaIds = installedSources
            .filter((s) => (s as any).mediaType === media || !(s as any).mediaType)
            .map((s) => s.id);
          const scoped = list.filter((id) => mediaIds.includes(id));
          if (scoped.length > 0 || list.length === 0) {
            await invoke('set_app_setting', { key: `${prefix}${media}`, valueJson: JSON.stringify(scoped) }).catch(() => {});
          }
        }
      }
      window.dispatchEvent(new CustomEvent('nox-browse-pref-changed', { detail: { key, value: val } }));
    } catch (e) {
      prefs = { ...prefs, [key]: prev };
      onNotify(typeof e === 'string' ? e : 'Erro salvando preferência de navegação.', 'err');
    }
  }

  function toggleSetItem(key: string, item: string) {
    const cur: string[] = Array.isArray(prefs[key]) ? prefs[key].map(String) : [];
    const next = cur.includes(item) ? cur.filter((x) => x !== item) : [...cur, item];
    save(key, next);
  }

  function orphanIds(key: string, valid: string[]): string[] {
    const cur: string[] = Array.isArray(prefs[key]) ? prefs[key].map(String) : [];
    return cur.filter((x) => !valid.includes(x));
  }

  $effect(() => {
    invoke<Record<string, string>>('get_all_app_settings')
      .then((all) => {
        const next = { ...prefs };
        for (const k of Object.keys(next)) {
          if (all[k] !== undefined) {
            try { next[k] = JSON.parse(all[k]); } catch {}
          }
        }
        for (const listKey of [
          'browse.solverrDisabledSources',
          'browse.disabledSources',
          'browse.incognitoExtensions',
          'browse.pinnedSources',
          'browse.trustedExtensions',
          'browse.migrationSources',
          'browse.migrationFlags',
        ]) {
          if (Array.isArray(next[listKey])) {
            next[listKey] = next[listKey].map(String);
          }
        }
        prefs = next;
      })
      .catch(() => {});

    invoke<InstalledExt[]>('list_installed_extensions', { mediaType: null })
      .then((exts) => {
        const extList: Array<{ pkgName: string; name: string; mediaType: string }> = [];
        const srcList: Array<{ id: string; name: string; lang: string; pkgName: string; mediaType: string }> = [];
        for (const ext of exts || []) {
          const mt = ext.mediaType || 'manga';
          if (!extList.some((x) => x.pkgName === ext.pkgName)) {
            extList.push({ pkgName: ext.pkgName, name: ext.name, mediaType: mt });
          }
          for (const src of ext.sources || []) {
            if (!srcList.some((x) => x.id === String(src.id) && x.mediaType === mt)) {
              srcList.push({
                id: String(src.id),
                name: src.name || ext.name,
                lang: src.lang || '',
                pkgName: ext.pkgName,
                mediaType: mt,
              });
            }
          }
        }
        extList.sort((a, b) => a.name.localeCompare(b.name));
        srcList.sort((a, b) => a.name.localeCompare(b.name));
        installedExts = extList;
        installedSources = srcList;
      })
      .catch(() => {});
  });
</script>

<div class="set-col">
  <div class="group-label">Fontes e catálogo</div>
  <div class="more-group-card">
    {#if onShowNsfwChange}
      <div class="pref-row">
        <div class="pref-copy">
          <span class="pref-title">{t.showNsfw || 'Exibir fontes +18 (NSFW)'}</span>
          <span class="pref-sub">Exibe extensões marcadas como +18 em Explorar e na instalação em massa</span>
        </div>
        <button role="switch" aria-checked={showNsfw} type="button" aria-label={t.showNsfw || 'Exibir fontes +18'} class="nox-switch" class:on={showNsfw} onclick={() => onShowNsfwChange?.(!showNsfw)}></button>
      </div>
    {/if}
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Exibição do catálogo das fontes</span></div>
      <NoxSelect
        value={prefs['browse.sourceDisplayMode']}
        options={[
          { value: 'compact_grid', label: 'Grade compacta' },
          { value: 'comfortable_grid', label: 'Grade confortável' },
          { value: 'cover_only', label: 'Somente capas' },
          { value: 'list', label: 'Lista' },
        ]}
        onchange={(v) => save('browse.sourceDisplayMode', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Pesquisar apenas fontes fixadas</span><span class="pref-sub">Limita a pesquisa global às fontes marcadas como favoritas</span></div>
      <button role="switch" aria-checked={prefs['browse.searchPinnedOnly']} type="button" aria-label="Pesquisar apenas fixadas" class="nox-switch" class:on={prefs['browse.searchPinnedOnly']} onclick={() => save('browse.searchPinnedOnly', !prefs['browse.searchPinnedOnly'])}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Manter painel de filtros ativo na busca global</span></div>
      <button role="switch" aria-checked={prefs['browse.globalSearchFilterState']} type="button" aria-label="Manter filtros ativos na busca global" class="nox-switch" class:on={prefs['browse.globalSearchFilterState']} onclick={() => save('browse.globalSearchFilterState', !prefs['browse.globalSearchFilterState'])}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ocultar obras já na biblioteca</span><span class="pref-sub">Esconde nos catálogos títulos que você já salvou</span></div>
      <button role="switch" aria-checked={prefs['browse.hideInLibrary']} type="button" aria-label="Ocultar já na biblioteca" class="nox-switch" class:on={prefs['browse.hideInLibrary']} onclick={() => save('browse.hideInLibrary', !prefs['browse.hideInLibrary'])}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Exibir selos de repositório nas extensões</span><span class="pref-sub">Identifica rapidamente a origem de cada extensão</span></div>
      <button role="switch" aria-checked={prefs['browse.showRepoBadges']} type="button" aria-label="Exibir selos de repositório" class="nox-switch" class:on={prefs['browse.showRepoBadges']} onclick={() => save('browse.showRepoBadges', !prefs['browse.showRepoBadges'])}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Mostrar pastas ocultas na fonte local</span></div>
      <button role="switch" aria-checked={prefs['browse.localSourceShowHidden']} type="button" aria-label="Mostrar pastas ocultas" class="nox-switch" class:on={prefs['browse.localSourceShowHidden']} onclick={() => save('browse.localSourceShowHidden', !prefs['browse.localSourceShowHidden'])}></button>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Concorrência da pesquisa global ({prefs['browse.globalSearchConcurrency']})</span></div>
      <input type="range" min="1" max="6" step="1" value={prefs['browse.globalSearchConcurrency']} oninput={(e) => save('browse.globalSearchConcurrency', Number((e.currentTarget as HTMLInputElement).value))} />
    </div>
    <div class="pref-row" style="flex-wrap:wrap;gap:8px">
      <div class="pref-copy"><span class="pref-title">Última fonte utilizada</span><span class="pref-sub">{lastSourceLabel}</span></div>
      <button type="button" class="btn btn-ghost btn-sm" disabled={String(prefs['browse.lastUsedSource']) === '-1'} onclick={() => save('browse.lastUsedSource', '-1')}>Limpar</button>
    </div>
  </div>

  <div class="group-label">Fixadas, ocultas, anônimas e confiáveis</div>
  <div class="more-group-card">
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Fontes fixadas ({(prefs['browse.pinnedSources'] || []).length})</span><span class="pref-sub">Fixadas no topo de Explorar</span></div>
      {#if installedSources.length > 0 || orphanIds('browse.pinnedSources', installedSources.map((s) => s.id)).length > 0}
        <div class="chip-wrap">
          {#each installedSources as src (src.id)}
            <button type="button" class="chip" class:active={(prefs['browse.pinnedSources'] || []).includes(src.id)} onclick={() => toggleSetItem('browse.pinnedSources', src.id)}>{src.name}{src.lang ? ` (${src.lang.toUpperCase()})` : ''}</button>
          {/each}
          {#each orphanIds('browse.pinnedSources', installedSources.map((s) => s.id)) as oid}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.pinnedSources', oid)}>#{oid} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma fonte instalada.</span>
      {/if}
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Fontes ocultas ({(prefs['browse.disabledSources'] || []).length})</span><span class="pref-sub">Escondidas da aba Fontes</span></div>
      {#if installedSources.length > 0 || orphanIds('browse.disabledSources', installedSources.map((s) => s.id)).length > 0}
        <div class="chip-wrap">
          {#each installedSources as src (src.id)}
            <button type="button" class="chip" class:active={(prefs['browse.disabledSources'] || []).includes(src.id)} onclick={() => toggleSetItem('browse.disabledSources', src.id)}>{src.name}{src.lang ? ` (${src.lang.toUpperCase()})` : ''}</button>
          {/each}
          {#each orphanIds('browse.disabledSources', installedSources.map((s) => s.id)) as oid}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.disabledSources', oid)}>#{oid} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma fonte instalada.</span>
      {/if}
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Desativar resolvedor Cloudflare (Solverr) por fonte ({(prefs['browse.solverrDisabledSources'] || []).length})</span></div>
      {#if installedSources.length > 0 || orphanIds('browse.solverrDisabledSources', installedSources.map((s) => s.id)).length > 0}
        <div class="chip-wrap">
          {#each installedSources as src (src.id)}
            <button type="button" class="chip" class:active={(prefs['browse.solverrDisabledSources'] || []).includes(src.id)} onclick={() => toggleSetItem('browse.solverrDisabledSources', src.id)}>{src.name}{src.lang ? ` (${src.lang.toUpperCase()})` : ''}</button>
          {/each}
          {#each orphanIds('browse.solverrDisabledSources', installedSources.map((s) => s.id)) as oid}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.solverrDisabledSources', oid)}>#{oid} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma fonte instalada.</span>
      {/if}
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Extensões em modo anônimo ({(prefs['browse.incognitoExtensions'] || []).length})</span><span class="pref-sub">Não salva histórico ao ler/assistir por estas extensões</span></div>
      {#if installedExts.length > 0 || orphanIds('browse.incognitoExtensions', installedExts.map((e) => e.pkgName)).length > 0}
        <div class="chip-wrap">
          {#each installedExts as ext (ext.pkgName)}
            <button type="button" class="chip" class:active={(prefs['browse.incognitoExtensions'] || []).includes(ext.pkgName)} onclick={() => toggleSetItem('browse.incognitoExtensions', ext.pkgName)}>{ext.name}</button>
          {/each}
          {#each orphanIds('browse.incognitoExtensions', installedExts.map((e) => e.pkgName)) as opkg}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.incognitoExtensions', opkg)}>{opkg} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma extensão instalada.</span>
      {/if}
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy" style="width:100%;display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
        <div>
          <span class="pref-title">Extensões confiáveis ({(prefs['browse.trustedExtensions'] || []).length})</span>
          <div class="pref-sub">Pacotes liberados sem aviso de origem não verificada</div>
        </div>
        {#if (prefs['browse.trustedExtensions'] || []).length > 0}
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => save('browse.trustedExtensions', [])}>Revogar todas</button>
        {/if}
      </div>
      {#if installedExts.length > 0 || orphanIds('browse.trustedExtensions', installedExts.map((e) => e.pkgName)).length > 0}
        <div class="chip-wrap">
          {#each installedExts as ext (ext.pkgName)}
            <button type="button" class="chip" class:active={(prefs['browse.trustedExtensions'] || []).includes(ext.pkgName)} onclick={() => toggleSetItem('browse.trustedExtensions', ext.pkgName)}>{ext.name}</button>
          {/each}
          {#each orphanIds('browse.trustedExtensions', installedExts.map((e) => e.pkgName)) as opkg}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.trustedExtensions', opkg)}>{opkg} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma extensão instalada.</span>
      {/if}
    </div>
  </div>

  <div class="group-label">Atualizações de extensões</div>
  <div class="more-group-card">
    {#if onAutoCheckExtUpdatesChange}
      <div class="pref-row">
        <div class="pref-copy">
          <span class="pref-title">Verificar atualizações de extensões automaticamente</span>
          <span class="pref-sub">Compara versões instaladas com os repositórios ativos</span>
        </div>
        <button role="switch" aria-checked={autoCheckExtUpdates} type="button" aria-label="Auto-verificar atualizações de extensões" class="nox-switch" class:on={autoCheckExtUpdates} onclick={() => onAutoCheckExtUpdatesChange?.(!autoCheckExtUpdates)}></button>
      </div>
    {/if}
    <div class="pref-row" style="flex-wrap:wrap;gap:8px">
      <div class="pref-copy">
        <span class="pref-title">Atualizações pendentes registradas</span>
        <span class="pref-sub">{formatCount(Number(prefs['browse.extensionUpdatesCount'] || 0), 'extensão', 'extensões')}</span>
      </div>
      <div style="display:flex;gap:8px;flex-wrap:wrap">
        {#if Number(prefs['browse.extensionUpdatesCount'] || 0) > 0}
          <button type="button" class="btn btn-ghost btn-sm" onclick={() => save('browse.extensionUpdatesCount', 0)}>Zerar</button>
        {/if}
        {#if onCheckExtUpdatesNow}
          <button type="button" class="btn btn-tonal btn-sm" onclick={onCheckExtUpdatesNow}>
            <Icon name="refresh" size={15} /> <span>Verificar agora</span>
          </button>
        {/if}
      </div>
    </div>
  </div>

  <div class="group-label">Migração entre fontes</div>
  <div class="more-group-card">
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ordenação das fontes na migração</span></div>
      <NoxSelect
        value={prefs['browse.migrationSortingMode']}
        options={[
          { value: 'ALPHABETICAL', label: 'Alfabética' },
          { value: 'TOTAL', label: 'Total de obras' },
        ]}
        onchange={(v) => save('browse.migrationSortingMode', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Direção da ordenação</span></div>
      <NoxSelect
        value={prefs['browse.migrationSortingDirection']}
        options={[
          { value: 'ASCENDING', label: 'Crescente' },
          { value: 'DESCENDING', label: 'Decrescente' },
        ]}
        onchange={(v) => save('browse.migrationSortingDirection', String(v))}
      />
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Dados transferidos na migração</span></div>
      <div class="chip-wrap">
        {#each MIGRATION_FLAG_OPTIONS as flag}
          <button type="button" class="chip" class:active={(prefs['browse.migrationFlags'] || []).includes(flag.id)} onclick={() => toggleSetItem('browse.migrationFlags', flag.id)}>{flag.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Fontes alvo padrão na migração ({(prefs['browse.migrationSources'] || []).length})</span></div>
      {#if installedSources.length > 0 || orphanIds('browse.migrationSources', installedSources.map((s) => s.id)).length > 0}
        <div class="chip-wrap">
          {#each installedSources as src (src.id)}
            <button type="button" class="chip" class:active={(prefs['browse.migrationSources'] || []).includes(src.id)} onclick={() => toggleSetItem('browse.migrationSources', src.id)}>{src.name}{src.lang ? ` (${src.lang.toUpperCase()})` : ''}</button>
          {/each}
          {#each orphanIds('browse.migrationSources', installedSources.map((s) => s.id)) as oid}
            <button type="button" class="chip active" onclick={() => toggleSetItem('browse.migrationSources', oid)}>#{oid} ×</button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma fonte instalada.</span>
      {/if}
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Busca profunda na migração</span><span class="pref-sub">Tenta variações alternativas do título quando não houver correspondência exata</span></div><button role="switch" aria-checked={prefs['browse.migrationDeepSearchMode']} type="button" aria-label="Busca profunda na migração" class="nox-switch" class:on={prefs['browse.migrationDeepSearchMode']} onclick={() => save('browse.migrationDeepSearchMode', !prefs['browse.migrationDeepSearchMode'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Priorizar fontes com mais capítulos</span></div><button role="switch" aria-checked={prefs['browse.migrationPrioritizeByChapters']} type="button" aria-label="Priorizar fontes com mais capítulos" class="nox-switch" class:on={prefs['browse.migrationPrioritizeByChapters']} onclick={() => save('browse.migrationPrioritizeByChapters', !prefs['browse.migrationPrioritizeByChapters'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Ocultar obras sem correspondência</span></div><button role="switch" aria-checked={prefs['browse.migrationHideUnmatched']} type="button" aria-label="Ocultar obras sem correspondência" class="nox-switch" class:on={prefs['browse.migrationHideUnmatched']} onclick={() => save('browse.migrationHideUnmatched', !prefs['browse.migrationHideUnmatched'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Ocultar fontes sem capítulos mais novos</span></div><button role="switch" aria-checked={prefs['browse.migrationHideWithoutUpdates']} type="button" aria-label="Ocultar fontes sem atualizações" class="nox-switch" class:on={prefs['browse.migrationHideWithoutUpdates']} onclick={() => save('browse.migrationHideWithoutUpdates', !prefs['browse.migrationHideWithoutUpdates'])}></button></div>
  </div>
</div>

<style>
  .set-col { display: flex; flex-direction: column; gap: 14px; }
  .group-label { font-size: 0.82rem; font-weight: 750; letter-spacing: 0.04em; text-transform: uppercase; color: var(--accent-text, var(--accent)); margin-top: 6px; padding-left: 4px; }
  .chip-wrap { display: flex; gap: 6px; flex-wrap: wrap; }
</style>
