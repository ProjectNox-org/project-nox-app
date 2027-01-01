<script lang="ts">
  import type { FriendlyError } from '../lib/errors';
  import Icon from './Icon.svelte';

  interface Props {
    mode: 'loading' | 'empty' | 'error';
    title?: string;
    message?: string;
    icon?: string;
    error?: FriendlyError | null;
    retryLabel?: string;
    cancelLabel?: string;
    onRetry?: () => void;
    onCancel?: () => void;
    onOpenWebView?: () => void;
    onOpenSettings?: () => void;
  }

  let {
    mode,
    title = '',
    message = '',
    icon = 'inbox',
    error = null,
    retryLabel = 'Tentar novamente',
    cancelLabel = 'Cancelar',
    onRetry,
    onCancel,
    onOpenWebView,
    onOpenSettings,
  }: Props = $props();

  let showDetails = $state(false);
  let copied = $state(false);

  const ERROR_FACES = [
    '(･o･;)',
    'Σ(ಠ_ಠ)',
    'ಥ_ಥ',
    '(˘･_･˘)',
    '(；￣Д￣)',
    '(･Д･。)',
    '(╬ಠ益ಠ)',
    '(╥﹏╥)',
    '(⋟﹏⋞)',
    'Ò︵Ó',
    ' ˙ᯅ˙)',
    '(¬_¬)',
  ];
  const face = $derived(
    ERROR_FACES[
      Math.abs(
        Array.from((title || '') + (message || '') + (error?.title || '') + mode).reduce(
          (acc, ch) => acc * 31 + ch.charCodeAt(0),
          7
        )
      ) % ERROR_FACES.length
    ]
  );

  function copyTech() {
    if (!error?.technical) return;
    navigator.clipboard?.writeText(error.technical).then(() => {
      copied = true;
      setTimeout(() => (copied = false), 1800);
    }).catch(() => {});
  }
</script>

<div class="status-box mode-{mode}" role={mode === 'error' ? 'alert' : 'status'}>
  {#if mode === 'loading'}
    <div class="nox-spinner" aria-hidden="true"></div>
    <h3 class="status-title">{title || 'Carregando...'}</h3>
    {#if message}<p class="status-msg">{message}</p>{/if}
    {#if onCancel}
      <button type="button" class="btn btn-tonal" onclick={onCancel}>{cancelLabel}</button>
    {/if}
  {:else if mode === 'error' && error}
    <div class="status-face error" dir="ltr" aria-hidden="true">{face}</div>
    <h3 class="status-title">{error.title}</h3>
    <p class="status-msg">{error.message}</p>
    <div class="status-actions">
      {#if (error.kind === 'auth' || error.kind === 'challenge') && onOpenWebView}
        <button type="button" class="btn btn-primary" onclick={onOpenWebView}>
          <Icon name="globe" size={16} /> Abrir WebView
        </button>
      {/if}
      {#if error.kind === 'auth' && onOpenSettings}
        <button type="button" class="btn btn-tonal" onclick={onOpenSettings}>
          <Icon name="settings" size={16} /> Configurações da fonte
        </button>
      {/if}
      {#if onRetry}
        <button type="button" class="btn btn-tonal" onclick={onRetry}>
          <Icon name="refresh" size={16} /> {retryLabel}
        </button>
      {/if}
    </div>
    {#if error.technical}
      <div class="tech-wrap">
        <button type="button" class="tech-toggle" onclick={() => (showDetails = !showDetails)}>
          {showDetails ? 'Ocultar detalhes técnicos' : 'Ver detalhes técnicos'}
        </button>
        {#if showDetails}
          <div class="tech-panel">
            <code>{error.technical}</code>
            <button type="button" class="btn btn-ghost btn-sm" onclick={copyTech}>
              {copied ? 'Copiado!' : 'Copiar'}
            </button>
          </div>
        {/if}
      </div>
    {/if}
  {:else}
    <div class="status-face" dir="ltr" aria-hidden="true">{face}</div>
    <h3 class="status-title">{title}</h3>
    {#if message}<p class="status-msg">{message}</p>{/if}
    {#if onRetry}
      <button type="button" class="btn btn-primary" onclick={onRetry}>{retryLabel}</button>
    {/if}
  {/if}
</div>

<style>
  .status-box {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: 12px;
    padding: 36px 24px;
    max-width: 520px;
    margin: 24px auto;
    border-radius: 22px;
    background: var(--surface-glass);
    border: 1px solid var(--outline-variant);
  }
  .nox-spinner {
    width: 44px;
    height: 44px;
    border-radius: 50%;
    border: 3.5px solid rgba(var(--primary-rgb, 147, 51, 234), 0.22);
    border-top-color: var(--active-color, var(--accent));
    animation: nox-spin 0.8s linear infinite;
  }
  @keyframes nox-spin {
    to { transform: rotate(360deg); }
  }
  .status-face {
    font-size: var(--type-display-md, 2.5rem);
    line-height: 1.15;
    font-weight: 500;
    color: var(--text-muted);
    letter-spacing: -0.01em;
    user-select: none;
    opacity: 0.82;
  }
  .status-face.error {
    color: var(--error);
  }
  .status-icon {
    width: 60px;
    height: 60px;
    border-radius: 50%;
    background: rgba(var(--primary-rgb, 147, 51, 234), 0.16);
    color: var(--secondary);
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .status-icon.error {
    background: var(--error-container);
    color: var(--error);
  }
  .status-title {
    margin: 0;
    font-size: 1.15rem;
    font-weight: 700;
    color: var(--text);
  }
  .status-msg {
    margin: 0;
    font-size: 0.94rem;
    line-height: 1.45;
    color: var(--text-muted);
    max-width: 420px;
  }
  .status-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    justify-content: center;
    margin-top: 4px;
  }
  .tech-wrap {
    width: 100%;
    margin-top: 6px;
  }
  .tech-toggle {
    background: none;
    border: none;
    color: var(--text-dim);
    font-size: 0.82rem;
    text-decoration: underline;
    padding: 4px 8px;
  }
  .tech-panel {
    margin-top: 8px;
    padding: 10px 12px;
    border-radius: 12px;
    background: rgba(0, 0, 0, 0.45);
    border: 1px solid var(--outline-variant);
    text-align: left;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .tech-panel code {
    font-family: var(--font-mono);
    font-size: 0.78rem;
    color: var(--text-muted);
    white-space: pre-wrap;
    word-break: break-word;
  }
</style>
