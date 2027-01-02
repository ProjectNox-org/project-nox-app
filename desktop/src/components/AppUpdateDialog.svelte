<script lang="ts">
  import Icon from './Icon.svelte';

  interface Props {
    open: boolean;
    t: Record<string, string>;
    currentVersion: string;
    latestVersion?: string;
    changelog?: string;
    releaseUrl?: string;
    hasUpdate?: boolean;
    checking?: boolean;
    error?: string;
    onClose: () => void;
    onCheckAgain: () => Promise<void> | void;
    onOpenRelease: (url: string) => Promise<void> | void;
  }

  let {
    open = false,
    t,
    currentVersion,
    latestVersion = '',
    changelog = '',
    releaseUrl = 'https://github.com/ProjectNox-org/project-nox-app/releases',
    hasUpdate = false,
    checking = false,
    error = '',
    onClose,
    onCheckAgain,
    onOpenRelease,
  }: Props = $props();
</script>

<svelte:window onkeydown={(e) => { if (open && e.key === 'Escape') onClose(); }} />

{#if open}
  <!-- svelte-ignore a11y_click_events_have_key_events a11y_no_noninteractive_element_interactions -->
  <div class="modal-backdrop" role="dialog" aria-modal="true" tabindex="-1" data-testid="app-update-dialog" onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
    <div class="modal-card r25-upd-dlg">
      <div class="modal-head">
        <h3 style="margin:0">{t.checkUpdates || 'Check for updates'}</h3>
        <button type="button" class="icon-btn" aria-label={t.close || 'Close'} onclick={onClose}>
          <Icon name="close" size={16} />
        </button>
      </div>
      <div class="r25-upd-dlg-meta">
        <span>{t.aboutVersion || 'Current'}: <strong>v{currentVersion}</strong></span>
        {#if latestVersion}
          <span>{t.r25LatestVersion || 'Latest'}: <strong>{latestVersion}</strong></span>
        {/if}
      </div>
      {#if checking}
        <p style="margin:0;color:var(--text-dim)">{t.loading || 'Checking...'}</p>
      {:else if error}
        <p style="margin:0;color:var(--danger,#f87171);font-size:0.88rem">{error}</p>
      {:else if hasUpdate}
        <div class="r25-upd-changelog" dir="auto">{changelog || (t.r25UpdateAvailable || 'A new version is available.')}</div>
      {:else}
        <p style="margin:0;color:var(--ok,#4ade80);font-size:0.9rem">{t.r25UpToDate || 'You are on the latest available version.'}</p>
      {/if}
      <div class="r25-upd-dlg-actions">
        <button type="button" class="btn btn-ghost btn-sm" onclick={onClose}>{t.close || 'Close'}</button>
        <button type="button" class="btn btn-tonal btn-sm" disabled={checking} onclick={() => void onCheckAgain()}>
          <Icon name="refresh" size={15} /> <span>{t.refresh || 'Check again'}</span>
        </button>
        {#if hasUpdate}
          <button type="button" class="btn btn-primary btn-sm" onclick={() => void onOpenRelease(releaseUrl)}>
            <Icon name="external" size={15} /> <span>{t.r25OpenRelease || 'Open release'}</span>
          </button>
        {/if}
      </div>
    </div>
  </div>
{/if}

<style>
  .r25-upd-dlg { max-width: 520px; display: flex; flex-direction: column; gap: 12px; }
  .r25-upd-dlg-meta { display: flex; gap: 14px; flex-wrap: wrap; font-size: 0.85rem; color: var(--text-dim); }
  .r25-upd-changelog { max-height: 220px; overflow-y: auto; white-space: pre-wrap; padding: 10px 12px; border-radius: 10px; background: var(--surface-high); font-size: 0.83rem; line-height: 1.5; }
  .r25-upd-dlg-actions { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; }
</style>
