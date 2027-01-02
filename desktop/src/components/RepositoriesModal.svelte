<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';
  import { parseRepoImportInput, redactRepoUrl, validateRepoUrlClient } from '../lib/repoUrl';
  import { toFriendlyError } from '../lib/errors';
  import type { ExtensionRepoMeta, MediaTab } from '../lib/types';

  interface Props {
    open: boolean;
    mediaTab: MediaTab;
    repos: ExtensionRepoMeta[];
    externalUrl?: string;
    t: Record<string, string>;
    onClose: () => void;
    onChanged: () => Promise<void>;
    onAddExternalRepo?: (url: string) => Promise<void>;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  }

  let {
    open,
    mediaTab,
    repos,
    t,
    onClose,
    onChanged,
    onAddExternalRepo,
    onNotify,
  }: Props = $props();

  let newUrl = $state('');
  let addError = $state('');
  let adding = $state(false);
  let externalInput = $state('');
  let refreshingUrl = $state('');
  let refreshingAll = $state(false);

  // Edit mode
  let editingUrl = $state('');
  let editName = $state('');
  let editUrlInput = $state('');
  let editErr = $state('');
  let savingEdit = $state(false);

  // Delete confirmation
  let deleteTarget = $state<ExtensionRepoMeta | null>(null);

  // Batch import
  let showImport = $state(false);
  let importText = $state('');
  let importing = $state(false);
  let importSummary = $state<{ added: string[]; skipped: string[]; failed: Array<{ url: string; error: string }> } | null>(null);

  const allUrls = $derived(repos.map((r) => r.url));
  const categoryRepos = $derived(repos.filter((r) => (r.mediaType || 'manga') === mediaTab));
  const otherRepos = $derived(repos.filter((r) => (r.mediaType || 'manga') !== mediaTab));
  const liveValidation = $derived(newUrl.trim() ? validateRepoUrlClient(newUrl, allUrls) : null);

  function categoryLabel(mt: string): string {
    if (mt === 'anime') return t.anime || 'Animes';
    if (mt === 'novel') return t.novel || 'Light Novels';
    if (mt === 'streaming') return t.streaming || 'Streaming';
    return t.manga || 'Mangás';
  }

  async function handleAdd() {
    const v = validateRepoUrlClient(newUrl, allUrls);
    if (!v.ok) {
      addError = v.error || t.r22RepoInvalidUrl || 'URL inválida.';
      return;
    }
    addError = '';
    adding = true;
    try {
      const cat = await invoke<any>('add_or_fetch_repo', { url: v.normalized, mediaType: mediaTab });
      newUrl = '';
      await onChanged();
      onNotify(`${cat.name} (${cat.extensionCount} ${t.extensionsCount || 'extensões'})`, 'ok');
    } catch (e) {
      addError = toFriendlyError(e).message;
    } finally {
      adding = false;
    }
  }

  async function handleToggle(repo: ExtensionRepoMeta) {
    try {
      await invoke('toggle_extension_repo', { url: repo.url, enabled: !(repo.enabled !== false) });
      await onChanged();
      onNotify(
        repo.enabled !== false
          ? (t.r22RepoDisabledMsg || 'Repositório "{name}" desativado.').replace('{name}', repo.name)
          : (t.r22RepoEnabledMsg || 'Repositório "{name}" ativado.').replace('{name}', repo.name),
      );
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    }
  }

  async function handleRefreshOne(repo: ExtensionRepoMeta) {
    refreshingUrl = repo.url;
    try {
      await invoke('refresh_extension_repo', { url: repo.url, mediaType: repo.mediaType || mediaTab });
      await onChanged();
      onNotify((t.r22RepoRefreshedMsg || '"{name}" atualizado.').replace('{name}', repo.name));
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    } finally {
      refreshingUrl = '';
    }
  }

  async function handleRefreshAll() {
    if (refreshingAll || categoryRepos.length === 0) return;
    refreshingAll = true;
    let ok = 0;
    let fail = 0;
    for (const r of categoryRepos) {
      if (r.enabled === false) continue;
      try {
        await invoke('refresh_extension_repo', { url: r.url, mediaType: r.mediaType || mediaTab });
        ok++;
      } catch {
        fail++;
      }
    }
    await onChanged();
    refreshingAll = false;
    onNotify(
      fail > 0
        ? (t.r22RepoSyncSummaryFail || 'Sincronização concluída: {ok} ok, {fail} falha(s).').replace('{ok}', String(ok)).replace('{fail}', String(fail))
        : (t.r22RepoSyncSummaryOk || 'Repositórios sincronizados ({ok}).').replace('{ok}', String(ok)),
      fail > 0 ? 'err' : 'ok',
    );
  }

  function startEdit(repo: ExtensionRepoMeta) {
    editingUrl = repo.url;
    editName = repo.name;
    editUrlInput = repo.url;
    editErr = '';
  }

  async function saveEdit(repo: ExtensionRepoMeta) {
    const v = validateRepoUrlClient(editUrlInput, allUrls, repo.url);
    if (!v.ok) {
      editErr = v.error || t.r22RepoInvalidUrl || 'URL inválida.';
      return;
    }
    savingEdit = true;
    editErr = '';
    try {
      await invoke('edit_extension_repo', {
        oldUrl: repo.url,
        newUrl: v.normalized,
        customName: editName.trim() || repo.name,
        mediaType: repo.mediaType || mediaTab,
      });
      editingUrl = '';
      await onChanged();
      onNotify(t.r22RepoUpdatedMsg || 'Repositório atualizado.');
    } catch (e) {
      editErr = toFriendlyError(e).message;
    } finally {
      savingEdit = false;
    }
  }

  async function confirmDelete() {
    if (!deleteTarget) return;
    const tgt = deleteTarget;
    deleteTarget = null;
    try {
      await invoke('remove_extension_repo', { url: tgt.url });
      await onChanged();
      onNotify((t.r22RepoRemovedMsg || 'Repositório "{name}" removido.').replace('{name}', tgt.name));
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    }
  }

  async function handleImport() {
    const urls = parseRepoImportInput(importText);
    if (urls.length === 0) {
      onNotify(t.r22RepoImportEmpty || 'Cole ao menos uma URL HTTPS ou JSON de repositórios.', 'err');
      return;
    }
    importing = true;
    importSummary = null;
    try {
      const res = await invoke<{ added: string[]; skipped: string[]; failed: Array<{ url: string; error: string }> }>(
        'import_extension_repos',
        { urls, mediaType: mediaTab },
      );
      importSummary = {
        added: res.added || [],
        skipped: res.skipped || [],
        failed: (res.failed || []).map((f) => ({ url: redactRepoUrl(f.url), error: toFriendlyError(f.error).message })),
      };
      await onChanged();
      if (importSummary.added.length > 0) importText = '';
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    } finally {
      importing = false;
    }
  }
</script>

{#if open}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div
    class="modal-backdrop"
    role="dialog"
    aria-modal="true"
    tabindex="-1"
    data-testid="repositories-modal"
    onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}
  >
    <div class="modal-card repo-modal-card">
      <div class="modal-head repo-modal-head">
        <h2 class="repo-modal-title" dir="auto">{t.manageRepos || 'Gerenciar repositórios'} <span class="repo-modal-cat">— {categoryLabel(mediaTab)}</span></h2>
        <div class="repo-modal-head-actions">
          <button
            type="button"
            class="btn btn-tonal btn-sm"
            data-testid="repo-sync-all-btn"
            disabled={refreshingAll || categoryRepos.length === 0}
            onclick={handleRefreshAll}
          >
            <Icon name="refresh" size={14} /> <span>{refreshingAll ? (t.r22RepoSyncing || 'Sincronizando...') : (t.r22RepoSync || 'Sincronizar')}</span>
          </button>
          <button
            type="button"
            class="btn btn-ghost btn-sm"
            data-testid="repo-import-toggle-btn"
            onclick={() => { showImport = !showImport; importSummary = null; }}
          >
            <Icon name="upload" size={14} /> <span>{t.r22RepoImport || 'Importar'}</span>
          </button>
          <button class="icon-btn" aria-label={t.close || 'Fechar'} onclick={onClose}><Icon name="close" /></button>
        </div>
      </div>

      <div class="repo-add-box">
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          <input
            class="nox-input"
            style="flex:1 1 240px;min-width:0"
            data-testid="repo-url-input"
            placeholder={t.r22RepoUrlPlaceholder || 'https://.../index.pb ou index.min.json'}
            bind:value={newUrl}
            oninput={() => (addError = '')}
            onkeydown={(e) => e.key === 'Enter' && handleAdd()}
          />
          <button
            class="btn btn-primary"
            data-testid="repo-add-btn"
            onclick={handleAdd}
            disabled={adding || !newUrl.trim() || (liveValidation !== null && !liveValidation.ok)}
          >
            <Icon name="plus" size={16} /> <span>{adding ? (t.r22RepoValidating || 'Validando...') : (t.addRepo || 'Adicionar')}</span>
          </button>
        </div>
        {#if addError || (liveValidation && !liveValidation.ok)}
          <div class="repo-err" role="alert" data-testid="repo-add-error">
            {addError || liveValidation?.error}
          </div>
        {/if}
      </div>

      {#if showImport}
        <div class="surface-card repo-import-box" data-testid="repo-import-box">
          <div style="font-size:0.84rem;font-weight:650">{t.r22RepoImportTitle || 'Importar lista de repositórios (1 URL por linha ou JSON)'}</div>
          <textarea
            class="nox-input repo-import-textarea"
            rows="4"
            placeholder="https://exemplo.org/repo%20pt/index.min.json"
            bind:value={importText}
          ></textarea>
          <div style="display:flex;justify-content:flex-end;gap:8px">
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (showImport = false)}>{t.close || 'Fechar'}</button>
            <button type="button" class="btn btn-primary btn-sm" disabled={importing || !importText.trim()} onclick={handleImport}>
              {importing ? (t.r22RepoImporting || 'Importando...') : (t.r22RepoImportNow || 'Importar agora')}
            </button>
          </div>
          {#if importSummary}
            <div class="repo-import-summary">
              <span><strong>{importSummary.added.length}</strong> {t.r22RepoAddedCount || 'adicionado(s)'} · <strong>{importSummary.skipped.length}</strong> {t.r22RepoSkippedCount || 'duplicado(s)/ignorado(s)'} · <strong>{importSummary.failed.length}</strong> {t.r22RepoFailedCount || 'falha(s)'}</span>
              {#each importSummary.failed as f}
                <div class="repo-err">• {f.url}: {f.error}</div>
              {/each}
            </div>
          {/if}
        </div>
      {/if}

      {#if mediaTab === 'anime' && onAddExternalRepo}
        <div class="repo-ext-box">
          <div style="font-size:0.82rem;font-weight:650;color:var(--accent)">{t.externalReposTitle || 'Repositórios externos de streaming/anime'}</div>
          <div style="display:flex;gap:8px;flex-wrap:wrap">
            <input class="nox-input" style="flex:1 1 240px;min-width:0" placeholder={t.externalReposHint || 'URL Stremio / CloudStream / Nuvio'} bind:value={externalInput} />
            <button
              class="btn btn-tonal"
              disabled={!externalInput.trim()}
              onclick={async () => {
                const u = externalInput.trim();
                await onAddExternalRepo?.(u);
                externalInput = '';
              }}
            ><Icon name="plus" size={16} /> <span>{t.addRepo || 'Adicionar'}</span></button>
          </div>
        </div>
      {/if}

      <div class="repo-list">
        {#if categoryRepos.length === 0}
          <p style="margin:8px 0;color:var(--text-dim);font-size:0.88rem">{t.noReposTitle || 'Nenhum repositório adicionado nesta categoria.'}</p>
        {:else}
          {#each categoryRepos as repo (repo.url)}
            <div class="surface-card repo-item" class:disabled={repo.enabled === false} data-testid="repo-item">
              {#if editingUrl === repo.url}
                <div style="display:flex;flex-direction:column;gap:8px;width:100%">
                  <input class="nox-input" placeholder={t.r22RepoDisplayName || 'Nome de exibição'} bind:value={editName} />
                  <input class="nox-input" placeholder="https://..." bind:value={editUrlInput} />
                  {#if editErr}<div class="repo-err">{editErr}</div>{/if}
                  <div style="display:flex;justify-content:flex-end;gap:6px">
                    <button type="button" class="btn btn-ghost btn-sm" onclick={() => (editingUrl = '')}>{t.cancel || 'Cancelar'}</button>
                    <button type="button" class="btn btn-primary btn-sm" disabled={savingEdit} onclick={() => saveEdit(repo)}>
                      {savingEdit ? (t.r22RepoSaving || 'Salvando...') : (t.save || 'Salvar')}
                    </button>
                  </div>
                </div>
              {:else}
                <div class="repo-item-main">
                  <div class="repo-item-info">
                    <div class="repo-item-name">
                      <strong dir="auto">{repo.name}</strong>
                      <span class="repo-badge">{repo.format}</span>
                      {#if repo.enabled === false}
                        <span class="repo-badge off">{t.r22RepoDisabledBadge || 'Desativado'}</span>
                      {/if}
                    </div>
                    <div class="repo-item-meta">
                      <span class="repo-item-count">{repo.extensionCount} {t.extensionsCount || 'extensões'}</span>
                      <span class="repo-item-sep" aria-hidden="true">·</span>
                      <span class="repo-item-url" dir="ltr" title={redactRepoUrl(repo.url)}>{redactRepoUrl(repo.url)}</span>
                    </div>
                  </div>
                  <div class="repo-item-actions">
                    <button
                      type="button"
                      role="switch"
                      aria-checked={repo.enabled !== false}
                      aria-label={`${t.r22RepoToggleAria || 'Ativar ou desativar'} ${repo.name}`}
                      class="nox-switch"
                      class:on={repo.enabled !== false}
                      onclick={() => handleToggle(repo)}
                    ></button>
                    <button
                      type="button"
                      class="icon-btn"
                      title={t.refresh || 'Atualizar repositório'}
                      aria-label={t.refresh || 'Atualizar repositório'}
                      disabled={refreshingUrl === repo.url}
                      onclick={() => handleRefreshOne(repo)}
                    >
                      <Icon name="refresh" size={16} />
                    </button>
                    <button
                      type="button"
                      class="icon-btn"
                      title={t.r22RepoEditAria || 'Editar repositório'}
                      aria-label={t.r22RepoEditAria || 'Editar repositório'}
                      onclick={() => startEdit(repo)}
                    >
                      <Icon name="edit" size={16} />
                    </button>
                    <button
                      type="button"
                      class="btn btn-danger btn-sm"
                      onclick={() => (deleteTarget = repo)}
                    >
                      {t.remove || 'Remover'}
                    </button>
                  </div>
                </div>
              {/if}
            </div>
          {/each}
        {/if}

        {#if otherRepos.length > 0}
          <details class="repo-other">
            <summary>{t.r22RepoOtherCats || 'Repositórios em outras categorias'} ({otherRepos.length})</summary>
            <div style="display:flex;flex-direction:column;gap:6px;margin-top:8px">
              {#each otherRepos as r (r.url)}
                <div class="chapter-row">
                  <div style="min-width:0;flex:1">
                    <strong dir="auto">{r.name}</strong>
                    <span class="repo-badge" style="margin-inline-start:6px">{categoryLabel(r.mediaType || 'manga')}</span>
                    <div class="repo-item-meta">
                      <span class="repo-item-count">{r.extensionCount}</span>
                      <span class="repo-item-sep" aria-hidden="true">·</span>
                      <span class="repo-item-url" dir="ltr" title={redactRepoUrl(r.url)}>{redactRepoUrl(r.url)}</span>
                    </div>
                  </div>
                </div>
              {/each}
            </div>
          </details>
        {/if}
      </div>

      {#if deleteTarget}
        <div class="surface-card repo-confirm" role="alertdialog" aria-label={t.r22RepoConfirmRemoveTitle || 'Confirmar remoção'}>
          <div style="font-size:0.88rem">{(t.r22RepoConfirmRemoveDesc || 'Remover o repositório "{name}"? As extensões já instaladas continuarão funcionando.').replace('{name}', deleteTarget.name)}</div>
          <div style="display:flex;justify-content:flex-end;gap:8px">
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (deleteTarget = null)}>{t.cancel || 'Cancelar'}</button>
            <button type="button" class="btn btn-danger btn-sm" onclick={confirmDelete}>{t.r22RepoConfirmRemoveBtn || 'Confirmar remoção'}</button>
          </div>
        </div>
      {/if}
    </div>
  </div>
{/if}

<style>
  .repo-modal-card {
    width: min(760px, 94vw);
    max-width: min(760px, 94vw);
    max-height: 86vh;
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .repo-modal-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px 14px;
    flex-wrap: wrap;
  }
  .repo-modal-title {
    margin: 0;
    font-size: 1.08rem;
    font-weight: 700;
    line-height: 1.3;
    flex: 1 1 auto;
    min-width: 0;
  }
  .repo-modal-cat {
    white-space: nowrap;
  }
  .repo-modal-head-actions {
    display: flex;
    gap: 6px;
    align-items: center;
    flex-shrink: 0;
    flex-wrap: wrap;
  }
  @media (min-width: 720px) {
    .repo-modal-head {
      flex-wrap: nowrap;
    }
    .repo-modal-title {
      white-space: nowrap;
    }
  }
  .repo-add-box {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .repo-err {
    font-size: 0.8rem;
    color: var(--danger, #f87171);
  }
  .repo-import-box {
    padding: 12px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .repo-import-textarea {
    width: 100%;
    height: auto;
    min-height: 84px;
    resize: vertical;
    font-family: monospace;
    font-size: 0.8rem;
  }
  .repo-import-summary {
    font-size: 0.8rem;
    color: var(--text-dim);
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .repo-ext-box {
    border-top: 1px solid var(--outline-variant);
    padding-top: 10px;
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .repo-list {
    display: flex;
    flex-direction: column;
    gap: 8px;
    overflow-y: auto;
    padding-inline-end: 4px;
  }
  .repo-item {
    padding: 12px 14px;
  }
  .repo-item.disabled {
    opacity: 0.62;
  }
  .repo-item-main {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
  }
  .repo-item-info {
    flex: 1 1 220px;
    min-width: 0;
  }
  .repo-item-name {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    font-size: 0.94rem;
  }
  .repo-item-meta {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 0.76rem;
    color: var(--text-dim);
    min-width: 0;
  }
  .repo-item-count,
  .repo-item-sep {
    flex-shrink: 0;
    white-space: nowrap;
  }
  .repo-item-url {
    direction: ltr;
    text-align: left;
    unicode-bidi: isolate;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    flex: 1 1 auto;
    min-width: 0;
  }
  .repo-badge {
    font-size: 0.68rem;
    font-weight: 700;
    padding: 2px 6px;
    border-radius: 6px;
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.22);
    color: var(--secondary);
  }
  .repo-badge.off {
    background: rgba(248, 113, 113, 0.2);
    color: #fca5a5;
  }
  .repo-item-actions {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-shrink: 0;
  }
  .repo-other summary {
    cursor: pointer;
    font-size: 0.82rem;
    color: var(--text-dim);
  }
  .repo-confirm {
    border: 1px solid rgba(248, 113, 113, 0.5);
    padding: 12px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
</style>
