<script lang="ts">
  import { downloadStore } from '../lib/downloadStore.svelte';

  interface Props {
    hidden?: boolean;
    t?: Record<string, string>;
    onOpenQueue: () => void;
  }

  let { hidden = false, t = {}, onOpenQueue }: Props = $props();

  const summary = $derived(downloadStore.summary);
  const visible = $derived(!hidden && (summary.active > 0 || summary.queued > 0));

  function fmtBytes(b: number): string {
    if (!b || b <= 0) return '';
    if (b < 1024 * 1024) return `${(b / 1024).toFixed(0)} KB`;
    if (b < 1024 * 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
    return `${(b / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  }

  const tooltip = $derived.by(() => {
    const parts: string[] = [];
    parts.push(`${summary.active} ${t.r25DlActive || 'active'}`);
    if (summary.queued > 0) parts.push(`${summary.queued} ${t.r25DlQueued || 'queued'}`);
    if (summary.overallPct !== null) parts.push(`${Math.round(summary.overallPct)}%`);
    if (summary.speedBps > 0) parts.push(`${fmtBytes(summary.speedBps)}/s`);
    if (summary.remainingBytes > 0) parts.push(`${fmtBytes(summary.remainingBytes)}`);
    return `${parts.join(' • ')}`;
  });
</script>

{#if visible}
  <button
    type="button"
    class="global-dl-bar"
    title={tooltip}
    aria-label={tooltip}
    data-testid="global-download-bar"
    onclick={onOpenQueue}
  >
    {#if summary.overallPct !== null}
      <span class="fill" style="width:{Math.max(4, Math.min(100, summary.overallPct))}%"></span>
    {:else}
      <span class="fill indeterminate"></span>
    {/if}
  </button>
{/if}

<style>
  .global-dl-bar {
    position: fixed;
    top: 0;
    left: 0;
    right: 0;
    height: 3px;
    padding: 0;
    margin: 0;
    border: none;
    background: color-mix(in srgb, var(--accent-secondary, var(--accent, #fbbf24)) 18%, transparent);
    cursor: pointer;
    z-index: 90;
    overflow: hidden;
  }
  .global-dl-bar:focus:not(:focus-visible) {
    outline: none;
  }
  .fill {
    display: block;
    height: 100%;
    background: var(--accent-secondary, var(--accent, #fbbf24));
    transition: width 240ms ease;
    box-shadow: 0 0 8px color-mix(in srgb, var(--accent-secondary, var(--accent, #fbbf24)) 55%, transparent);
  }
  .fill.indeterminate {
    width: 32%;
    animation: nox-dl-indet 1.3s ease-in-out infinite;
  }
  @keyframes nox-dl-indet {
    0% { transform: translateX(-110%); }
    100% { transform: translateX(340%); }
  }
</style>
