<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { onMount } from 'svelte';
  import Icon from './Icon.svelte';
  import { ensureStreamingImg, getStreamingImg, markStreamingImgFailed } from '../lib/streamingImages.svelte';
  import type { ExternalRepo } from '../lib/types';

  interface FeedMetaItem {
    id: string;
    type: string;
    name: string;
    poster?: string;
    description?: string;
  }

  interface FeedSection {
    id: string;
    repoId: string;
    repoName: string;
    format: string;
    title: string;
    items: FeedMetaItem[];
    error: string | null;
  }

  let {
    externalRepos,
    feedTimeoutSeconds = 45,
    onOpenSource,
    onOpenAddonsStore,
    onOpenWork,
  }: {
    externalRepos: ExternalRepo[];
    feedTimeoutSeconds?: number;
    onOpenSource: (repoId: string) => void;
    onOpenAddonsStore: () => void;
    onOpenWork?: (repo: ExternalRepo, item: FeedMetaItem) => void;
  } = $props();

  let sections = $state<FeedSection[]>([]);
  let loading = $state(false);
  let customOrder = $state<string[]>([]);
  let feedGen = 0;

  const activeRepos = $derived(externalRepos.filter((r) => r.enabled));

  function persistOrder(ids: string[]) {
    customOrder = ids;
    try {
      localStorage.setItem('streaming.feed.order.v1', JSON.stringify(ids));
    } catch {}
  }

  function moveSection(idx: number, delta: number) {
    const nextIdx = idx + delta;
    if (nextIdx < 0 || nextIdx >= sections.length) return;
    const copy = [...sections];
    const [moved] = copy.splice(idx, 1);
    copy.splice(nextIdx, 0, moved);
    sections = copy;
    persistOrder(copy.map((s) => s.id));
  }

  async function withTimeout<T>(promise: Promise<T>, ms: number): Promise<T> {
    let timer: number | undefined;
    try {
      return await Promise.race([
        promise,
        new Promise<T>((_, reject) => {
          timer = window.setTimeout(() => reject(new Error('Tempo esgotado')), ms);
        }),
      ]);
    } finally {
      if (timer !== undefined) window.clearTimeout(timer);
    }
  }

  async function loadFeed() {
    const gen = ++feedGen;
    const plugins = await invoke<any[]>('list_installed_external_plugins').catch(() => []);
    const activePlugins = (Array.isArray(plugins) ? plugins : []).filter((p) => p.enabled && !p.isResolverOnly);
    if (activeRepos.length === 0 && activePlugins.length === 0) {
      if (gen === feedGen) sections = [];
      return;
    }
    loading = true;
    const timeoutMs = Math.max(5, Math.min(60, Number(feedTimeoutSeconds) || 20)) * 1000;
    const loaded: FeedSection[] = [];
    for (const repo of activeRepos) {
      if (gen !== feedGen) return;
      if (repo.format === 'Stremio') {
        try {
          const manifest = await withTimeout(
            invoke<any>('stremio_manifest', { manifestUrl: repo.url }),
            Math.min(timeoutMs, 15000),
          );
          const cats = (Array.isArray(manifest?.catalogs) ? manifest.catalogs : [])
            .filter((c: any) => !(Array.isArray(c?.extra_required) && c.extra_required.includes('search')))
            .slice(0, 2);
          for (const cat of cats) {
            if (gen !== feedGen) return;
            const secId = `${repo.id}:${cat.type}:${cat.id}`;
            try {
              const items = await withTimeout(
                invoke<FeedMetaItem[]>('stremio_catalog', {
                  manifestUrl: repo.url,
                  contentType: cat.type,
                  catalogId: cat.id,
                  searchQuery: null,
                  skip: null,
                  genre: null,
                }),
                timeoutMs,
              );
              const slice = (Array.isArray(items) ? items : []).slice(0, 14);
              for (const it of slice) {
                if (it.poster) ensureStreamingImg(it.poster, '', true);
              }
              loaded.push({
                id: secId,
                repoId: repo.id,
                repoName: repo.name,
                format: repo.format,
                title: `${repo.name} • ${cat.name || cat.id}`,
                items: slice,
                error: null,
              });
            } catch (e: any) {
              loaded.push({
                id: secId,
                repoId: repo.id,
                repoName: repo.name,
                format: repo.format,
                title: `${repo.name} • ${cat.name || cat.id}`,
                items: [],
                error: String(e?.message || e || 'Falha ao carregar catálogo'),
              });
            }
          }
        } catch (e: any) {
          loaded.push({
            id: `${repo.id}:error`,
            repoId: repo.id,
            repoName: repo.name,
            format: repo.format,
            title: repo.name,
            items: [],
            error: String(e?.message || e || 'Fonte indisponível'),
          });
        }
      }
    }
    for (const pl of activePlugins.slice(0, 6)) {
      if (gen !== feedGen) return;
      if (pl.format === 'CloudStream' && pl.pluginClass) {
        try {
          const origin = `cs3:${pl.pluginClass}`;
          const providerName = pl.providerNames?.[0] || pl.name;
          const res = await withTimeout(
            invoke<any>('cs3_home', { origin, provider: providerName, page: 1, name: null, data: null }),
            Math.min(timeoutMs, 15000),
          );
          const slice = (Array.isArray(res?.items) ? res.items : []).slice(0, 14).map((x: any) => ({
            id: String(x.url || x.id || ''),
            type: String(x.type || 'series'),
            name: String(x.name || ''),
            poster: String(x.posterUrl || x.poster || ''),
          }));
          for (const it of slice) {
            if (it.poster) ensureStreamingImg(it.poster, '', true);
          }
          loaded.push({
            id: `cs3:${pl.id}`,
            repoId: pl.id,
            repoName: pl.name,
            format: 'CloudStream',
            title: `${pl.name} • CloudStream`,
            items: slice,
            error: null,
          });
        } catch (e: any) {
          loaded.push({
            id: `cs3:${pl.id}`,
            repoId: pl.id,
            repoName: pl.name,
            format: 'CloudStream',
            title: `${pl.name} • CloudStream`,
            items: [],
            error: String(e?.message || e || 'Fonte indisponível'),
          });
        }
      } else if (pl.format === 'Nuvio JS') {
        try {
          const res = await withTimeout(
            invoke<any>('nuvio_catalog', { pluginId: pl.id, page: 1 }),
            Math.min(timeoutMs, 15000),
          );
          const rawList = Array.isArray(res) ? res : (Array.isArray(res?.items) ? res.items : (Array.isArray(res?.metas) ? res.metas : []));
          const slice = rawList.slice(0, 14).map((x: any) => ({
            id: String(x.id || x.url || ''),
            type: String(x.type || 'movie'),
            name: String(x.name || x.title || ''),
            poster: String(x.poster || x.posterUrl || x.cover || ''),
          }));
          loaded.push({
            id: `nuvio:${pl.id}`,
            repoId: pl.id,
            repoName: pl.name,
            format: 'Nuvio JS',
            title: `${pl.name} • Nuvio JS`,
            items: slice,
            error: null,
          });
        } catch (e: any) {
          loaded.push({
            id: `nuvio:${pl.id}`,
            repoId: pl.id,
            repoName: pl.name,
            format: 'Nuvio JS',
            title: `${pl.name} • Nuvio JS`,
            items: [],
            error: String(e?.message || e || 'Fonte indisponível'),
          });
        }
      }
    }
    if (gen !== feedGen) return;
    if (customOrder.length > 0) {
      loaded.sort((a, b) => {
        const ia = customOrder.indexOf(a.id);
        const ib = customOrder.indexOf(b.id);
        return (ia === -1 ? 999 : ia) - (ib === -1 ? 999 : ib);
      });
    }
    sections = loaded;
    loading = false;
  }

  onMount(() => {
    try {
      const raw = localStorage.getItem('streaming.feed.order.v1');
      if (raw) customOrder = JSON.parse(raw);
    } catch {}
    void loadFeed();
  });
</script>

<div style="display:flex;flex-direction:column;gap:14px" data-testid="streaming-feed-panel">
  <div class="surface-card" style="padding:12px 16px;display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap">
    <div>
      <h3 style="margin:0;font-size:1rem">Feed de Streaming</h3>
      <div style="font-size:0.82rem;color:var(--text-dim);margin-top:2px">
        Catálogos e lançamentos isolados dos seus addons Stremio, CloudStream e Nuvio JS. Timeout: {feedTimeoutSeconds}s.
      </div>
    </div>
    <div style="display:flex;gap:8px;align-items:center">
      <button type="button" class="btn btn-tonal btn-sm" disabled={loading} onclick={() => void loadFeed()}>
        <Icon name="refresh" size={14} /> <span>{loading ? 'Atualizando...' : 'Atualizar'}</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" onclick={onOpenAddonsStore}>
        Gerenciar extensões
      </button>
    </div>
  </div>

  {#if activeRepos.length === 0}
    <div class="empty-state">
      <div class="empty-icon-ring"><Icon name="rss" size={32} /></div>
      <h3>Nenhuma fonte de Streaming configurada</h3>
      <p>Adicione um addon Stremio ou repositório CloudStream/Nuvio na aba Extensões para acompanhar lançamentos aqui.</p>
      <button type="button" class="btn btn-primary" onclick={onOpenAddonsStore}>Abrir Extensões</button>
    </div>
  {:else if loading && sections.length === 0}
    <div style="padding:36px;text-align:center;color:var(--text-dim)">Carregando catálogos de Streaming...</div>
  {:else}
    {#each sections as sec, idx (sec.id)}
      <div class="surface-card" style="padding:12px 14px;display:flex;flex-direction:column;gap:10px" data-testid="streaming-feed-section">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:10px">
          <div style="display:flex;align-items:center;gap:8px;min-width:0">
            <strong style="font-size:0.94rem;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">{sec.title}</strong>
            {#if sec.error}
              <span class="chip" style="color:#fca5a5;border-color:rgba(239,68,68,0.4);font-size:0.72rem">Indisponível</span>
            {/if}
          </div>
          <div style="display:flex;align-items:center;gap:4px">
            <button type="button" class="icon-btn" style="width:28px;height:28px" title="Mover para cima" disabled={idx === 0} onclick={() => moveSection(idx, -1)}>
              <Icon name="arrowUp" size={16} />
            </button>
            <button type="button" class="icon-btn" style="width:28px;height:28px" title="Mover para baixo" disabled={idx === sections.length - 1} onclick={() => moveSection(idx, 1)}>
              <Icon name="arrowDown" size={16} />
            </button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => onOpenSource(sec.repoId)}>Abrir fonte</button>
          </div>
        </div>
        {#if sec.error}
          <div style="font-size:0.8rem;color:var(--text-dim)">
            Seção indisponível ({sec.error.slice(0, 90)}) — demais fontes seguem funcionando normalmente.
          </div>
        {:else if sec.items.length > 0}
          <div style="display:flex;gap:10px;overflow-x:auto;padding-bottom:6px;align-items:flex-start">
            {#each sec.items as it, idx (`${sec.id}_${it.type}_${it.id}_${idx}`)}
              <button
                type="button"
                onclick={() => {
                  if (onOpenWork) {
                    const repoObj = activeRepos.find((r) => r.id === sec.repoId) || {
                      id: sec.repoId,
                      name: sec.repoName,
                      format: sec.format,
                      url: '',
                      enabled: true,
                      itemCount: 0,
                      addedAt: '',
                    };
                    onOpenWork(repoObj, it);
                  } else {
                    onOpenSource(sec.repoId);
                  }
                }}
                style="flex:0 0 120px;display:flex;flex-direction:column;align-items:stretch;border:none;background:none;padding:0;text-align:start;cursor:pointer;color:inherit"
              >
                <div style="width:120px;aspect-ratio:2/3;border-radius:10px;overflow:hidden;background:var(--surface-high);position:relative;flex-shrink:0">
                  {#if it.poster && getStreamingImg(it.poster, '', true)}
                    <img
                      src={getStreamingImg(it.poster, '', true)}
                      alt={it.name}
                      loading="lazy"
                      style="width:100%;height:100%;object-fit:cover;display:block"
                      onerror={() => it.poster && markStreamingImgFailed(it.poster, '', true)}
                    />
                  {:else}
                    <div style="width:100%;height:100%;display:flex;align-items:center;justify-content:center;color:var(--text-dim)">
                      <Icon name="streaming" size={24} />
                    </div>
                  {/if}
                </div>
                <div style="font-size:0.78rem;font-weight:600;line-height:1.3;min-height:2.6em;margin-top:6px;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden">
                  {it.name}
                </div>
              </button>
            {/each}
          </div>
        {/if}
      </div>
    {/each}
  {/if}
</div>
