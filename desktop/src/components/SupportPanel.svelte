<script lang="ts">
  import Icon from './Icon.svelte';

  interface Props {
    t: Record<string, string>;
    onOpenLivePix: () => Promise<void> | void;
    onBack?: () => void;
  }

  let { t, onOpenLivePix, onBack }: Props = $props();
</script>

<section class="r25-sup-root" data-testid="support-panel" aria-label={t.support || 'Support us'}>
  <div class="surface-card r25-sup-card">
    <div class="r25-sup-icon">
      <Icon name="support" size={34} />
    </div>
    <h2 style="margin:0">{t.support || 'Support us'}</h2>
    <p class="r25-sup-intro">
      {t.r25SupportIntro || 'Project Nox is open source and ad-free. Your voluntary support keeps development, servers, and multiplatform updates alive.'}
    </p>
    <button type="button" class="btn btn-accent r25-sup-cta" onclick={() => void onOpenLivePix()}>
      <Icon name="heart" size={18} />
      <span>{t.r25SupportLivePix || 'Support via LivePix'}</span>
      <Icon name="external" size={16} />
    </button>
    <div class="r25-sup-note">
      {t.r25SupportNote || 'Opens livepix.gg/projectnox safely in your default browser. No payments happen inside the app.'}
    </div>
    {#if onBack}
      <button type="button" class="btn btn-ghost btn-sm" onclick={onBack}>
        <Icon name="back" size={15} /> <span>{t.close || 'Back'}</span>
      </button>
    {/if}
  </div>
</section>

<style>
  .r25-sup-root { width: 100%; max-width: 640px; margin: 0 auto; padding-bottom: var(--nox-nav-clearance, 96px); }
  .r25-sup-card { padding: 32px 24px; display: flex; flex-direction: column; align-items: center; text-align: center; gap: 14px; }
  .r25-sup-icon { width: 68px; height: 68px; border-radius: 50%; display: flex; align-items: center; justify-content: center; background: rgba(var(--primary-rgb, 147, 51, 234), 0.22); color: var(--accent); border: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.45); }
  .r25-sup-intro { margin: 0; color: var(--text-dim); font-size: 0.94rem; line-height: 1.55; max-width: 52ch; }
  .r25-sup-cta { padding: 12px 22px; font-weight: 700; display: inline-flex; align-items: center; gap: 8px; }
  .r25-sup-note { font-size: 0.78rem; color: var(--text-dim); }
</style>
