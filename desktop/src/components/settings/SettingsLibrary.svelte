<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import type { InstalledExt } from '../../lib/types';
  import NoxSelect from '../ui/NoxSelect.svelte';

  interface Props {
    skipDuplicates: boolean;
    onSkipDuplicatesChange: (v: boolean) => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  }
  let { skipDuplicates, onSkipDuplicatesChange, onNotify }: Props = $props();

  const LEGACY_PRESETS = ['Default', 'Padrão', 'Lendo', 'Planejados', 'Concluídos'];

  const DEVICE_RESTRICTION_OPTIONS = [
    { id: 'wifi', label: 'Somente com Wi-Fi', sub: 'No desktop cabeado atua como restrição lógica / sync' },
    { id: 'network_not_metered', label: 'Apenas rede não medida', sub: 'Evita atualizar em conexões móveis/limitadas' },
    { id: 'ac', label: 'Somente conectado à energia', sub: 'Útil em notebooks fora da tomada' },
  ];

  const MANGA_RESTRICTION_OPTIONS = [
    { id: 'manga_fully_read', label: 'Apenas sem capítulos não lidos' },
    { id: 'manga_ongoing', label: 'Ignorar obras concluídas' },
    { id: 'manga_started', label: 'Ignorar obras não iniciadas' },
    { id: 'manga_outside_release_period', label: 'Ignorar fora do intervalo de lançamento' },
  ];

  const SWIPE_ACTION_OPTIONS = [
    { value: 'toggle_read', label: 'Alternar lido / não lido' },
    { value: 'toggle_bookmark', label: 'Alternar favorito' },
    { value: 'download', label: 'Baixar offline' },
    { value: 'disabled', label: 'Desativada' },
  ];

  const TRISTATE_OPTIONS = [
    { value: 'DISABLED', label: 'Desativado' },
    { value: 'INCLUDE', label: 'Incluir' },
    { value: 'EXCLUDE', label: 'Excluir' },
  ];

  let prefs = $state<Record<string, any>>({
    'library.defaultCategory': 'Default',
    'library.categorizedDisplay': false,
    'library.categorizedDisplaySettings': false,
    'library.autoUpdateInterval': 0,
    'library.autoUpdateWifiOnly': true,
    'library.skipUnavailableSources': false,
    'library.autoUpdateDeviceRestrictions': ['wifi'],
    'library.autoUpdateMangaRestrictions': ['manga_fully_read', 'manga_ongoing', 'manga_started'],
    'library.autoUpdateMetadata': false,
    'library.updateMangaTitles': false,
    'library.showUpdatesCount': true,
    'library.newUpdatesCount': 0,
    'library.lastUpdatedTimestamp': 0,
    'library.randomSortSeed': 0,
    'library.lastUsedCategory': 0,
    'library.lastUsedCategoryAnime': 0,
    'library.lastUsedCategoryNovel': 0,
    'library.lastUsedCategoryStreaming': 0,
    'library.filterCompleted': 'DISABLED',
    'library.filterIntervalCustom': 'DISABLED',
    'library.preferredMangaSources': [],
    'library.seriesMerging': true,
    'library.autoMergeSameTitle': false,
    'library.mergeSourceIcons': true,
    'library.tasteProfile': true,
    'library.suggestionsFromSources': true,
    'library.singleList': false,
    'library.grouping': 'NONE',
    'library.displayMode': 'compact_grid',
    'library.gridColumns': 0,
    'library.gridColumns.compact': 0,
    'library.gridColumns.wide': 0,
    'library.sortMode': 'alpha',
    'library.showUnreadBadge': true,
    'library.showDownloadBadge': true,
    'library.showLocalBadge': true,
    'library.showLanguageBadge': false,
    'library.showSourceIconBadge': true,
    'library.showContinueReadingButton': false,
    'library.showCategoryTabs': true,
    'library.showItemCount': true,
    'library.hideMissingChapters': false,
    'library.markDuplicateRead': true,
    'library.autoClearChapterCache': false,
    'library.disallowNonAsciiFilenames': false,
    'library.enableChapterNameHash': false,
    'library.defaultChapterFilterRead': 'all',
    'library.defaultChapterFilterDownloaded': 'all',
    'library.defaultChapterFilterBookmarked': 'all',
    'library.defaultChapterSortMode': 'source',
    'library.defaultChapterDisplayMode': 'name',
    'library.defaultChapterSortAsc': false,
    'library.swipeStartAction': 'toggle_read',
    'library.swipeEndAction': 'toggle_bookmark',
    'library.categories': [],
    'library.hiddenCategories': [],
    'library.updateCategories': [],
    'library.updateCategoriesExclude': [],
    'upcoming.filterIncludedCategories': [],
    'upcoming.filterExcludedCategories': [],
    'updates.filterIncludedCategories': [],
    'updates.filterExcludedCategories': [],
  });
  let newCat = $state('');
  let categoriesCustomized = $state(false);
  let mangaSources = $state<Array<{ id: string; name: string; lang: string }>>([]);

  const customCategories = $derived(
    (Array.isArray(prefs['library.categories']) ? prefs['library.categories'] : []).filter(
      (c: string) => c && c !== 'Default' && c !== 'Padrão'
    )
  );
  // Default ('Padrão') appears only in functional filter selectors, never in redundant category management chips (Issue 6.1).
  const filterCategories = $derived([
    { id: 'Default', label: 'Padrão' },
    ...customCategories.map((c: string) => ({ id: c, label: c })),
  ]);
  const lastUpdatedLabel = $derived.by(() => {
    const ts = Number(prefs['library.lastUpdatedTimestamp'] || 0);
    if (!Number.isFinite(ts) || ts <= 0) return 'Nunca';
    return new Date(ts).toLocaleString();
  });
  const orphanPreferredIds = $derived(
    (Array.isArray(prefs['library.preferredMangaSources']) ? prefs['library.preferredMangaSources'] : []).filter(
      (id: string) => !mangaSources.some((s) => s.id === String(id))
    )
  );

  async function save(k: string, v: any) {
    const prev = prefs[k];
    prefs = { ...prefs, [k]: v };
    try {
      await invoke('set_app_setting', { key: k, valueJson: JSON.stringify(v) });
      if (k === 'library.categorizedDisplaySettings') {
        prefs = { ...prefs, 'library.categorizedDisplay': Boolean(v) };
        await invoke('set_app_setting', { key: 'library.categorizedDisplay', valueJson: JSON.stringify(Boolean(v)) });
      }
      if (k === 'library.autoUpdateDeviceRestrictions' && Array.isArray(v)) {
        const wifiOnly = v.includes('wifi');
        prefs = { ...prefs, 'library.autoUpdateWifiOnly': wifiOnly };
        await invoke('set_app_setting', { key: 'library.autoUpdateWifiOnly', valueJson: JSON.stringify(wifiOnly) });
      }
      if (k === 'library.autoUpdateWifiOnly') {
        const cur: string[] = Array.isArray(prefs['library.autoUpdateDeviceRestrictions'])
          ? prefs['library.autoUpdateDeviceRestrictions']
          : [];
        const next = v ? Array.from(new Set([...cur, 'wifi'])) : cur.filter((x) => x !== 'wifi');
        prefs = { ...prefs, 'library.autoUpdateDeviceRestrictions': next };
        await invoke('set_app_setting', { key: 'library.autoUpdateDeviceRestrictions', valueJson: JSON.stringify(next) });
      }
      if (
        k === 'library.showUnreadBadge' ||
        k === 'library.showDownloadBadge' ||
        k === 'library.showLocalBadge' ||
        k === 'library.showLanguageBadge' ||
        k === 'library.showSourceIconBadge' ||
        k === 'library.showContinueReadingButton'
      ) {
        const overlays = {
          unreadBadge: Boolean(prefs['library.showUnreadBadge']),
          downloadBadge: Boolean(prefs['library.showDownloadBadge']),
          localBadge: Boolean(prefs['library.showLocalBadge']),
          languageBadge: Boolean(prefs['library.showLanguageBadge']),
          sourceIconBadge: Boolean(prefs['library.showSourceIconBadge']),
          continueButton: Boolean(prefs['library.showContinueReadingButton']),
        };
        await invoke('set_app_setting', { key: 'library.overlays', valueJson: JSON.stringify(overlays) });
        window.dispatchEvent(new CustomEvent('nox-library-pref-changed', { detail: { key: 'library.overlays', value: overlays } }));
      }
      window.dispatchEvent(new CustomEvent('nox-library-pref-changed', { detail: { key: k, value: v } }));
    } catch (e) {
      prefs = { ...prefs, [k]: prev };
      onNotify(typeof e === 'string' ? e : 'Erro ao salvar preferência da biblioteca.', 'err');
    }
  }

  function toggleStringItem(key: string, item: string) {
    const cur: string[] = Array.isArray(prefs[key]) ? prefs[key].map(String) : [];
    const next = cur.includes(item) ? cur.filter((x) => x !== item) : [...cur, item];
    save(key, next);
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
        if (all['library.categorizedDisplaySettings'] === undefined && all['library.categorizedDisplay'] !== undefined) {
          try { next['library.categorizedDisplaySettings'] = Boolean(JSON.parse(all['library.categorizedDisplay'])); } catch {}
        }
        if (all['library.categoriesCustomized'] !== undefined) {
          try { categoriesCustomized = Boolean(JSON.parse(all['library.categoriesCustomized'])); } catch {}
        }
        const loadedCats: string[] = Array.isArray(next['library.categories']) ? next['library.categories'] : [];
        if (!categoriesCustomized && loadedCats.length > 0 && loadedCats.every((c) => LEGACY_PRESETS.includes(c))) {
          next['library.categories'] = [];
        } else {
          next['library.categories'] = loadedCats.filter((c) => c && c !== 'Default' && c !== 'Padrão');
        }
        if (!Array.isArray(next['library.autoUpdateDeviceRestrictions'])) {
          next['library.autoUpdateDeviceRestrictions'] = next['library.autoUpdateWifiOnly'] ? ['wifi'] : [];
        }
        if (!Array.isArray(next['library.autoUpdateMangaRestrictions'])) {
          next['library.autoUpdateMangaRestrictions'] = ['manga_fully_read', 'manga_ongoing', 'manga_started'];
        }
        if (Array.isArray(next['library.preferredMangaSources'])) {
          next['library.preferredMangaSources'] = next['library.preferredMangaSources'].map(String);
        }
        prefs = next;
      })
      .catch(() => {});

    invoke<InstalledExt[]>('list_installed_extensions', { mediaType: 'manga' })
      .then((exts) => {
        const flat: Array<{ id: string; name: string; lang: string }> = [];
        for (const ext of exts || []) {
          for (const src of ext.sources || []) {
            if (!flat.some((x) => x.id === String(src.id))) {
              flat.push({ id: String(src.id), name: src.name || ext.name, lang: src.lang || '' });
            }
          }
        }
        flat.sort((a, b) => a.name.localeCompare(b.name));
        mangaSources = flat;
      })
      .catch(() => {});
  });

  function addCategory() {
    const clean = newCat.trim();
    if (!clean || clean.toLowerCase() === 'default' || clean.toLowerCase() === 'padrão') return;
    if (customCategories.some((c: string) => c.toLowerCase() === clean.toLowerCase())) return;
    categoriesCustomized = true;
    invoke('set_app_setting', { key: 'library.categoriesCustomized', valueJson: JSON.stringify(true) }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-library-pref-changed', { detail: { key: 'library.categoriesCustomized', value: true } }));
    save('library.categories', [...customCategories, clean]);
    newCat = '';
    onNotify(`Categoria "${clean}" criada.`, 'ok');
  }

  function removeCategory(name: string) {
    if (name === 'Default' || name === 'Padrão') return;
    categoriesCustomized = true;
    invoke('set_app_setting', { key: 'library.categoriesCustomized', valueJson: JSON.stringify(true) }).catch(() => {});
    window.dispatchEvent(new CustomEvent('nox-library-pref-changed', { detail: { key: 'library.categoriesCustomized', value: true } }));
    save('library.categories', customCategories.filter((c: string) => c !== name));
  }

  function rerollRandomSeed() {
    const seed = Math.floor(1 + Math.random() * 2_000_000_000);
    save('library.randomSortSeed', seed);
    onNotify('Nova semente aleatória definida.', 'ok');
  }
</script>

<div class="set-col">
  <div class="group-label">Categorias</div>
  <div class="more-group-card">
    <div class="pref-row" style="flex-wrap:wrap;gap:10px">
      <div class="pref-copy"><span class="pref-title">Gerenciar categorias ({customCategories.length})</span><span class="pref-sub">Crie categorias personalizadas para organizar sua biblioteca</span></div>
      <div style="display:flex;gap:8px">
        <input class="nox-input" style="height:34px;max-width:190px" placeholder="Nova categoria..." bind:value={newCat} onkeydown={(e) => e.key === 'Enter' && addCategory()} />
        <button class="btn btn-primary btn-sm" onclick={addCategory}>Adicionar</button>
      </div>
    </div>
    {#if customCategories.length > 0}
      <div style="display:flex;flex-wrap:wrap;gap:8px;padding:0 16px 14px">
        {#each customCategories as c}
          <span class="chip" style="display:inline-flex;align-items:center;gap:6px">
            {c}
            <button style="all:unset;cursor:pointer;opacity:0.75" aria-label={`Remover ${c}`} onclick={() => removeCategory(c)}>×</button>
          </span>
        {/each}
      </div>
    {:else}
      <div style="padding:0 16px 14px;font-size:0.82rem;color:var(--text-dim)">Nenhuma categoria personalizada criada.</div>
    {/if}
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Categoria padrão ao adicionar</span></div>
      <NoxSelect
        value={prefs['library.defaultCategory']}
        options={[
          { value: 'Default', label: 'Padrão' },
          { value: '__ask__', label: 'Sempre perguntar' },
          ...customCategories.map((c: string) => ({ value: c, label: c })),
        ]}
        onchange={(v) => save('library.defaultCategory', String(v))}
      />
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Exibição categorizada</span><span class="pref-sub">Mantém ordenação e visualização independentes por categoria</span></div><button role="switch" aria-checked={prefs['library.categorizedDisplaySettings']} type="button" aria-label="Exibição categorizada" class="nox-switch" class:on={prefs['library.categorizedDisplaySettings']} onclick={() => save('library.categorizedDisplaySettings', !prefs['library.categorizedDisplaySettings'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Lista única na biblioteca</span><span class="pref-sub">Exibe todas as obras em uma única lista sem separar por abas de categoria</span></div><button role="switch" aria-checked={prefs['library.singleList']} type="button" aria-label="Lista única na biblioteca" class="nox-switch" class:on={prefs['library.singleList']} onclick={() => save('library.singleList', !prefs['library.singleList'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Pular fontes indisponíveis na atualização</span><span class="pref-sub">Ignora automaticamente fontes em erro repetido durante atualizações da biblioteca</span></div><button role="switch" aria-checked={prefs['library.skipUnavailableSources']} type="button" aria-label="Pular fontes indisponíveis na atualização" class="nox-switch" class:on={prefs['library.skipUnavailableSources']} onclick={() => save('library.skipUnavailableSources', !prefs['library.skipUnavailableSources'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Mostrar abas de categorias</span></div><button role="switch" aria-checked={prefs['library.showCategoryTabs']} type="button" aria-label="Mostrar abas de categorias" class="nox-switch" class:on={prefs['library.showCategoryTabs']} onclick={() => save('library.showCategoryTabs', !prefs['library.showCategoryTabs'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Mostrar contador de obras</span></div><button role="switch" aria-checked={prefs['library.showItemCount']} type="button" aria-label="Mostrar contador de obras" class="nox-switch" class:on={prefs['library.showItemCount']} onclick={() => save('library.showItemCount', !prefs['library.showItemCount'])}></button></div>
    {#if customCategories.length > 0}
      <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
        <div class="pref-copy"><span class="pref-title">Categorias ocultas na biblioteca</span><span class="pref-sub">Oculta abas específicas sem remover as obras</span></div>
        <div class="chip-wrap">
          {#each customCategories as c}
            <button type="button" class="chip" class:active={(prefs['library.hiddenCategories'] || []).includes(c)} onclick={() => toggleStringItem('library.hiddenCategories', c)}>{c}</button>
          {/each}
        </div>
      </div>
    {/if}
  </div>

  <div class="group-label">Visualização, grade e indicadores</div>
  <div class="more-group-card">
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Modo de visualização</span></div>
      <NoxSelect
        value={prefs['library.displayMode'] === 'cover_only' ? 'cover_only_grid' : prefs['library.displayMode']}
        options={[
          { value: 'compact_grid', label: 'Grade compacta' },
          { value: 'comfortable_grid', label: 'Grade confortável' },
          { value: 'cover_only_grid', label: 'Somente capas' },
          { value: 'yokai_grid', label: 'Grade Yokai' },
          { value: 'list', label: 'Lista' },
        ]}
        onchange={(v) => save('library.displayMode', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Colunas (janela compacta &lt; 900 px)</span><span class="pref-sub">{prefs['library.gridColumns.compact'] === 0 ? 'Automático pelo tamanho da janela' : `${prefs['library.gridColumns.compact']} colunas`}</span></div>
      <input type="range" min="0" max="8" value={prefs['library.gridColumns.compact']} oninput={(e) => save('library.gridColumns.compact', Number((e.currentTarget as HTMLInputElement).value))} />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Colunas (janela ampla &gt;= 900 px)</span><span class="pref-sub">{prefs['library.gridColumns.wide'] === 0 ? 'Automático pelo tamanho da janela' : `${prefs['library.gridColumns.wide']} colunas`}</span></div>
      <input type="range" min="0" max="12" value={prefs['library.gridColumns.wide']} oninput={(e) => { const v = Number((e.currentTarget as HTMLInputElement).value); save('library.gridColumns.wide', v); save('library.gridColumns', v); }} />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ordenação padrão</span></div>
      <NoxSelect
        value={prefs['library.sortMode']}
        options={[
          { value: 'alpha', label: 'Alfabética' },
          { value: 'last_read', label: 'Última leitura' },
          { value: 'last_update', label: 'Última atualização' },
          { value: 'unread', label: 'Não lidos' },
          { value: 'total', label: 'Total de capítulos' },
          { value: 'date_added', label: 'Data de adição' },
          { value: 'random', label: 'Aleatória' },
        ]}
        onchange={(v) => save('library.sortMode', String(v))}
      />
    </div>
    <div class="pref-row" style="flex-wrap:wrap;gap:8px">
      <div class="pref-copy"><span class="pref-title">Semente de ordenação aleatória</span><span class="pref-sub">Atual: {prefs['library.randomSortSeed'] || 0}</span></div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-tonal btn-sm" onclick={rerollRandomSeed}>Sortear</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={() => save('library.randomSortSeed', 0)}>Resetar</button>
      </div>
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Filtro padrão: obras concluídas</span></div>
      <NoxSelect value={prefs['library.filterCompleted']} options={TRISTATE_OPTIONS} onchange={(v) => save('library.filterCompleted', String(v))} />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Filtro padrão: intervalo personalizado</span></div>
      <NoxSelect value={prefs['library.filterIntervalCustom']} options={TRISTATE_OPTIONS} onchange={(v) => save('library.filterIntervalCustom', String(v))} />
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Botão "Continuar leitura" nas capas</span></div><button role="switch" aria-checked={prefs['library.showContinueReadingButton']} type="button" aria-label="Botão continuar leitura" class="nox-switch" class:on={prefs['library.showContinueReadingButton']} onclick={() => save('library.showContinueReadingButton', !prefs['library.showContinueReadingButton'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Indicador de não lidos</span></div><button role="switch" aria-checked={prefs['library.showUnreadBadge']} type="button" aria-label="Indicador de não lidos" class="nox-switch" class:on={prefs['library.showUnreadBadge']} onclick={() => save('library.showUnreadBadge', !prefs['library.showUnreadBadge'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Indicador de baixados</span></div><button role="switch" aria-checked={prefs['library.showDownloadBadge']} type="button" aria-label="Indicador de baixados" class="nox-switch" class:on={prefs['library.showDownloadBadge']} onclick={() => save('library.showDownloadBadge', !prefs['library.showDownloadBadge'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Indicador de pasta local</span></div><button role="switch" aria-checked={prefs['library.showLocalBadge']} type="button" aria-label="Indicador de pasta local" class="nox-switch" class:on={prefs['library.showLocalBadge']} onclick={() => save('library.showLocalBadge', !prefs['library.showLocalBadge'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Indicador de idioma</span></div><button role="switch" aria-checked={prefs['library.showLanguageBadge']} type="button" aria-label="Indicador de idioma" class="nox-switch" class:on={prefs['library.showLanguageBadge']} onclick={() => save('library.showLanguageBadge', !prefs['library.showLanguageBadge'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Ícone da fonte</span></div><button role="switch" aria-checked={prefs['library.showSourceIconBadge']} type="button" aria-label="Ícone da fonte" class="nox-switch" class:on={prefs['library.showSourceIconBadge']} onclick={() => save('library.showSourceIconBadge', !prefs['library.showSourceIconBadge'])}></button></div>
  </div>

  <div class="group-label">Padrões de capítulos na obra</div>
  <div class="more-group-card">
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Filtro padrão: leitura</span><span class="pref-sub">Aplicado imediatamente ao abrir detalhes de uma obra</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterFilterRead']}
        options={[
          { value: 'all', label: 'Todos' },
          { value: 'unread', label: 'Não lidos' },
          { value: 'read', label: 'Lidos' },
        ]}
        onchange={(v) => save('library.defaultChapterFilterRead', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Filtro padrão: baixados</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterFilterDownloaded']}
        options={[
          { value: 'all', label: 'Todos' },
          { value: 'downloaded', label: 'Baixados' },
          { value: 'not_downloaded', label: 'Não baixados' },
        ]}
        onchange={(v) => save('library.defaultChapterFilterDownloaded', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Filtro padrão: favoritos</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterFilterBookmarked']}
        options={[
          { value: 'all', label: 'Todos' },
          { value: 'bookmarked', label: 'Favoritos' },
          { value: 'not_bookmarked', label: 'Não favoritos' },
        ]}
        onchange={(v) => save('library.defaultChapterFilterBookmarked', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ordenação padrão dos capítulos</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterSortMode']}
        options={[
          { value: 'source', label: 'Ordem da fonte' },
          { value: 'number', label: 'Por número' },
          { value: 'upload_date', label: 'Por data de envio' },
        ]}
        onchange={(v) => save('library.defaultChapterSortMode', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Direção da ordenação</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterSortAsc'] ? 'asc' : 'desc'}
        options={[
          { value: 'desc', label: 'Decrescente (recentes)' },
          { value: 'asc', label: 'Crescente' },
        ]}
        onchange={(v) => save('library.defaultChapterSortAsc', v === 'asc')}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Exibição do título do capítulo</span></div>
      <NoxSelect
        value={prefs['library.defaultChapterDisplayMode']}
        options={[
          { value: 'name', label: 'Nome da fonte' },
          { value: 'number', label: 'Número do capítulo' },
        ]}
        onchange={(v) => save('library.defaultChapterDisplayMode', String(v))}
      />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ação rápida primária do capítulo</span><span class="pref-sub">Equivalente desktop ao deslizar para o fim (start action)</span></div>
      <NoxSelect value={prefs['library.swipeStartAction']} options={SWIPE_ACTION_OPTIONS} onchange={(v) => save('library.swipeStartAction', String(v))} />
    </div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Ação rápida secundária do capítulo</span><span class="pref-sub">Equivalente desktop ao deslizar para o início (end action)</span></div>
      <NoxSelect value={prefs['library.swipeEndAction']} options={SWIPE_ACTION_OPTIONS} onchange={(v) => save('library.swipeEndAction', String(v))} />
    </div>
  </div>

  <div class="group-label">Atualização global automática</div>
  <div class="more-group-card">
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Frequência de atualização</span></div>
      <NoxSelect
        value={prefs['library.autoUpdateInterval']}
        options={[
          { value: 0, label: 'Manual (nunca)' },
          { value: 12, label: 'A cada 12 horas' },
          { value: 24, label: 'Diariamente (24h)' },
          { value: 48, label: 'A cada 2 dias' },
          { value: 72, label: 'A cada 3 dias' },
          { value: 168, label: 'Semanalmente' },
        ]}
        onchange={(v) => save('library.autoUpdateInterval', Number(v))}
      />
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Pausar atualização automática se estiver offline</span></div><button role="switch" aria-checked={prefs['library.autoUpdateWifiOnly']} type="button" aria-label="Pausar atualização offline" class="nox-switch" class:on={prefs['library.autoUpdateWifiOnly']} onclick={() => save('library.autoUpdateWifiOnly', !prefs['library.autoUpdateWifiOnly'])}></button></div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Restrições do dispositivo</span><span class="pref-sub">Sincronizado com o Android; em desktops cabeados/AC funciona como política lógica</span></div>
      <div class="chip-wrap">
        {#each DEVICE_RESTRICTION_OPTIONS as opt}
          <button type="button" class="chip" title={opt.sub} class:active={(prefs['library.autoUpdateDeviceRestrictions'] || []).includes(opt.id)} onclick={() => toggleStringItem('library.autoUpdateDeviceRestrictions', opt.id)}>{opt.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Restrições de obras na atualização</span></div>
      <div class="chip-wrap">
        {#each MANGA_RESTRICTION_OPTIONS as opt}
          <button type="button" class="chip" class:active={(prefs['library.autoUpdateMangaRestrictions'] || []).includes(opt.id)} onclick={() => toggleStringItem('library.autoUpdateMangaRestrictions', opt.id)}>{opt.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Categorias incluídas na atualização</span><span class="pref-sub">Nenhuma selecionada = todas as categorias</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['library.updateCategories'] || []).includes(cat.id)} onclick={() => toggleStringItem('library.updateCategories', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Categorias excluídas da atualização</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['library.updateCategoriesExclude'] || []).includes(cat.id)} onclick={() => toggleStringItem('library.updateCategoriesExclude', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Atualizar metadados automaticamente</span></div><button role="switch" aria-checked={prefs['library.autoUpdateMetadata']} type="button" aria-label="Atualizar metadados automaticamente" class="nox-switch" class:on={prefs['library.autoUpdateMetadata']} onclick={() => save('library.autoUpdateMetadata', !prefs['library.autoUpdateMetadata'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Atualizar títulos das obras na biblioteca</span><span class="pref-sub">Sobrescreve títulos locais com o título mais recente da fonte</span></div><button role="switch" aria-checked={prefs['library.updateMangaTitles']} type="button" aria-label="Atualizar títulos das obras" class="nox-switch" class:on={prefs['library.updateMangaTitles']} onclick={() => save('library.updateMangaTitles', !prefs['library.updateMangaTitles'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Mostrar contador de atualizações</span><span class="pref-sub">Exibe a contagem de capítulos novos nas atualizações</span></div><button role="switch" aria-checked={prefs['library.showUpdatesCount']} type="button" aria-label="Mostrar contador de atualizações" class="nox-switch" class:on={prefs['library.showUpdatesCount']} onclick={() => save('library.showUpdatesCount', !prefs['library.showUpdatesCount'])}></button></div>
    <div class="pref-row" style="flex-wrap:wrap;gap:8px">
      <div class="pref-copy"><span class="pref-title">Atualizações não vistas</span><span class="pref-sub">{prefs['library.newUpdatesCount'] || 0} item(ns) · Última atualização global: {lastUpdatedLabel}</span></div>
      <button type="button" class="btn btn-ghost btn-sm" disabled={!prefs['library.newUpdatesCount']} onclick={() => save('library.newUpdatesCount', 0)}>Zerar contador</button>
    </div>
  </div>

  <div class="group-label">Filtros de Atualizações e Em Breve</div>
  <div class="more-group-card">
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Atualizações: categorias incluídas</span><span class="pref-sub">Vazio = todas</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['updates.filterIncludedCategories'] || []).includes(cat.id)} onclick={() => toggleStringItem('updates.filterIncludedCategories', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Atualizações: categorias excluídas</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['updates.filterExcludedCategories'] || []).includes(cat.id)} onclick={() => toggleStringItem('updates.filterExcludedCategories', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Em Breve (Upcoming): categorias incluídas</span><span class="pref-sub">Vazio = todas</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['upcoming.filterIncludedCategories'] || []).includes(cat.id)} onclick={() => toggleStringItem('upcoming.filterIncludedCategories', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Em Breve (Upcoming): categorias excluídas</span></div>
      <div class="chip-wrap">
        {#each filterCategories as cat}
          <button type="button" class="chip" class:active={(prefs['upcoming.filterExcludedCategories'] || []).includes(cat.id)} onclick={() => toggleStringItem('upcoming.filterExcludedCategories', cat.id)}>{cat.label}</button>
        {/each}
      </div>
    </div>
  </div>

  <div class="group-label">Cache, nomes de arquivo e fontes preferidas</div>
  <div class="more-group-card">
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Limpar cache de capítulos automaticamente</span><span class="pref-sub">Libera páginas temporárias antigas ao fechar ou iniciar o app</span></div><button role="switch" aria-checked={prefs['library.autoClearChapterCache']} type="button" aria-label="Limpar cache de capítulos automaticamente" class="nox-switch" class:on={prefs['library.autoClearChapterCache']} onclick={() => save('library.autoClearChapterCache', !prefs['library.autoClearChapterCache'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Evitar caracteres não-ASCII em nomes de arquivo</span><span class="pref-sub">Melhora compatibilidade com sistemas de arquivos externos e sync</span></div><button role="switch" aria-checked={prefs['library.disallowNonAsciiFilenames']} type="button" aria-label="Evitar nomes não-ASCII" class="nox-switch" class:on={prefs['library.disallowNonAsciiFilenames']} onclick={() => save('library.disallowNonAsciiFilenames', !prefs['library.disallowNonAsciiFilenames'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Usar hash no nome da pasta do capítulo</span><span class="pref-sub">Evita colisões e caminhos muito longos em capítulos com nomes repetidos</span></div><button role="switch" aria-checked={prefs['library.enableChapterNameHash']} type="button" aria-label="Usar hash no nome do capítulo" class="nox-switch" class:on={prefs['library.enableChapterNameHash']} onclick={() => save('library.enableChapterNameHash', !prefs['library.enableChapterNameHash'])}></button></div>
    <div class="pref-row" style="flex-direction:column;align-items:flex-start;gap:8px">
      <div class="pref-copy"><span class="pref-title">Fontes preferidas de mangá</span><span class="pref-sub">Priorizadas ao adicionar, mesclar ou sugerir obras</span></div>
      {#if mangaSources.length > 0 || orphanPreferredIds.length > 0}
        <div class="chip-wrap">
          {#each mangaSources as src (src.id)}
            <button type="button" class="chip" class:active={(prefs['library.preferredMangaSources'] || []).includes(src.id)} onclick={() => toggleStringItem('library.preferredMangaSources', src.id)}>
              {src.name}{src.lang ? ` (${src.lang.toUpperCase()})` : ''}
            </button>
          {/each}
          {#each orphanPreferredIds as oid (oid)}
            <button type="button" class="chip active" onclick={() => toggleStringItem('library.preferredMangaSources', oid)}>
              Fonte #{oid} ×
            </button>
          {/each}
        </div>
      {:else}
        <span class="pref-sub">Nenhuma fonte de mangá instalada ainda.</span>
      {/if}
    </div>
  </div>

  <div class="group-label">Duplicatas, mesclagem e descoberta</div>
  <div class="more-group-card">
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Ignorar obras duplicadas</span><span class="pref-sub">Normaliza títulos por tipo de mídia na biblioteca</span></div><button role="switch" aria-checked={skipDuplicates} type="button" aria-label="Ignorar obras duplicadas" class="nox-switch" class:on={skipDuplicates} onclick={() => onSkipDuplicatesChange(!skipDuplicates)}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Buscar duplicados na biblioteca</span><span class="pref-sub">Lista obras com título equivalente em fontes diferentes</span></div><button type="button" class="btn btn-tonal btn-sm" onclick={() => window.dispatchEvent(new CustomEvent('nox-open-duplicates'))}>Buscar duplicados</button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Marcar capítulos duplicados como lidos</span></div><button role="switch" aria-checked={prefs['library.markDuplicateRead']} type="button" aria-label="Marcar capítulos duplicados como lidos" class="nox-switch" class:on={prefs['library.markDuplicateRead']} onclick={() => save('library.markDuplicateRead', !prefs['library.markDuplicateRead'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Ocultar avisos de capítulos ausentes</span></div><button role="switch" aria-checked={prefs['library.hideMissingChapters']} type="button" aria-label="Ocultar avisos de capítulos ausentes" class="nox-switch" class:on={prefs['library.hideMissingChapters']} onclick={() => save('library.hideMissingChapters', !prefs['library.hideMissingChapters'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Mesclagem de séries</span><span class="pref-sub">Combina capítulos de múltiplas fontes na mesma obra</span></div><button role="switch" aria-checked={prefs['library.seriesMerging']} type="button" aria-label="Mesclagem de séries" class="nox-switch" class:on={prefs['library.seriesMerging']} onclick={() => save('library.seriesMerging', !prefs['library.seriesMerging'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Mesclar automaticamente títulos idênticos</span></div><button role="switch" aria-checked={prefs['library.autoMergeSameTitle']} type="button" aria-label="Mesclar títulos idênticos" class="nox-switch" class:on={prefs['library.autoMergeSameTitle']} onclick={() => save('library.autoMergeSameTitle', !prefs['library.autoMergeSameTitle'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Exibir ícones das fontes mescladas</span></div><button role="switch" aria-checked={prefs['library.mergeSourceIcons']} type="button" aria-label="Exibir ícones das fontes mescladas" class="nox-switch" class:on={prefs['library.mergeSourceIcons']} onclick={() => save('library.mergeSourceIcons', !prefs['library.mergeSourceIcons'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Perfil de gosto e recomendações locais</span></div><button role="switch" aria-checked={prefs['library.tasteProfile']} type="button" aria-label="Perfil de gosto local" class="nox-switch" class:on={prefs['library.tasteProfile']} onclick={() => save('library.tasteProfile', !prefs['library.tasteProfile'])}></button></div>
    <div class="pref-row"><div class="pref-copy"><span class="pref-title">Sugestões vindas das fontes</span></div><button role="switch" aria-checked={prefs['library.suggestionsFromSources']} type="button" aria-label="Sugestões das fontes" class="nox-switch" class:on={prefs['library.suggestionsFromSources']} onclick={() => save('library.suggestionsFromSources', !prefs['library.suggestionsFromSources'])}></button></div>
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">Agrupamento da biblioteca</span></div>
      <NoxSelect
        value={prefs['library.grouping']}
        options={[
          { value: 'NONE', label: 'Nenhum' },
          { value: 'SOURCE', label: 'Por fonte' },
          { value: 'AUTHOR', label: 'Por autor' },
          { value: 'STATUS', label: 'Por status' },
          { value: 'TAG', label: 'Por gênero' },
        ]}
        onchange={(v) => save('library.grouping', String(v))}
      />
    </div>
  </div>

  <details class="diag-details more-group-card" style="padding:12px 16px">
    <summary style="cursor:pointer;font-weight:650;color:var(--text-muted)">Estado salvo (última categoria por mídia)</summary>
    <div style="display:flex;flex-direction:column;gap:8px;margin-top:10px">
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Última categoria — Mangá</span></div>
        <NoxSelect
          value={Number(prefs['library.lastUsedCategory'] || 0)}
          options={filterCategories.map((c, idx) => ({ value: idx, label: c.label }))}
          onchange={(v) => save('library.lastUsedCategory', Number(v))}
        />
      </div>
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Última categoria — Anime</span></div>
        <NoxSelect
          value={Number(prefs['library.lastUsedCategoryAnime'] || 0)}
          options={filterCategories.map((c, idx) => ({ value: idx, label: c.label }))}
          onchange={(v) => save('library.lastUsedCategoryAnime', Number(v))}
        />
      </div>
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Última categoria — Light Novel</span></div>
        <NoxSelect
          value={Number(prefs['library.lastUsedCategoryNovel'] || 0)}
          options={filterCategories.map((c, idx) => ({ value: idx, label: c.label }))}
          onchange={(v) => save('library.lastUsedCategoryNovel', Number(v))}
        />
      </div>
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Última categoria — Streaming</span></div>
        <NoxSelect
          value={Number(prefs['library.lastUsedCategoryStreaming'] || 0)}
          options={filterCategories.map((c, idx) => ({ value: idx, label: c.label }))}
          onchange={(v) => save('library.lastUsedCategoryStreaming', Number(v))}
        />
      </div>
    </div>
  </details>
</div>

<style>
  .set-col { display: flex; flex-direction: column; gap: 14px; }
  .group-label { font-size: 0.82rem; font-weight: 750; letter-spacing: 0.04em; text-transform: uppercase; color: var(--accent-text, var(--accent)); margin-top: 6px; padding-left: 4px; }
  .chip-wrap { display: flex; gap: 6px; flex-wrap: wrap; }
</style>
