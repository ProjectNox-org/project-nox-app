<script lang="ts">
  interface Props {
    title: string;
    coverSrc: string;
    downloadedBadge?: boolean;
    onClick: () => void;
    onCoverError?: () => void;
  }

  let {
    title,
    coverSrc,
    downloadedBadge = false,
    onClick,
    onCoverError,
  }: Props = $props();
</script>

<button type="button" class="media-card" title={title} onclick={onClick}>
  <div class="cover-wrap">
    {#if coverSrc}
      <img src={coverSrc} alt={title} loading="lazy" decoding="async" onerror={() => onCoverError?.()} />
    {:else}
      <div class="cover-fallback">{(title || '?').slice(0, 1).toUpperCase()}</div>
    {/if}
    {#if downloadedBadge}
      <span class="mc-dl-badge" title="Disponível offline" aria-label="Disponível offline">✓</span>
    {/if}
    <div class="cover-scrim">
      <span class="cover-title" dir="auto">{title}</span>
    </div>
  </div>
</button>

<style>
  .mc-dl-badge {
    position: absolute;
    top: 6px;
    right: 6px;
    width: 20px;
    height: 20px;
    border-radius: 999px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 0.72rem;
    font-weight: 800;
    background: rgba(12, 8, 22, 0.82);
    color: var(--accent-secondary, var(--accent, #fbbf24));
    border: 1px solid color-mix(in srgb, var(--accent-secondary, var(--accent, #fbbf24)) 55%, transparent);
    z-index: 2;
  }
  .cover-title {
    overflow-wrap: anywhere;
  }
</style>
