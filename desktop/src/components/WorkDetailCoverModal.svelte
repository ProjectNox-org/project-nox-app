<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { rewriteThumbToCoverUrl } from '../lib/coverPipeline';
  import Icon from './Icon.svelte';

  interface Props {
    open: boolean;
    title: string;
    coverSrc: string;
    inLibrary: boolean;
    stableId?: string;
    isCustomCover?: boolean;
    onClose: () => void;
    onCoverChanged?: (payload: any) => void;
    onNotify: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
  }

  let {
    open,
    title,
    coverSrc,
    inLibrary,
    stableId = '',
    isCustomCover = false,
    onClose,
    onCoverChanged,
    onNotify,
  }: Props = $props();

  const fullCoverSrc = $derived(rewriteThumbToCoverUrl(coverSrc));

  let zoom = $state(1); // 1 = fit to stage
  let busy = $state(false);
  let loading = $state(true);
  let loadFailed = $state(false);
  let naturalW = $state(0);
  let naturalH = $state(0);
  let stageW = $state(0);
  let stageH = $state(0);
  let dialogEl = $state<HTMLDivElement | null>(null);
  let stageEl = $state<HTMLDivElement | null>(null);
  let fileInputEl = $state<HTMLInputElement | null>(null);
  let prevFocused: HTMLElement | null = null;
  let prevScrollY = 0;

  let dragging = $state(false);
  let dragStartX = 0;
  let dragStartY = 0;
  let scrollStartX = 0;
  let scrollStartY = 0;

  function portalToApp(node: HTMLElement) {
    const target = document.querySelector('.app') || document.body;
    target.appendChild(node);
    return {
      destroy() {
        node.remove();
      },
    };
  }

  function measureStage() {
    if (!stageEl) return;
    stageW = Math.max(120, stageEl.clientWidth - 24);
    stageH = Math.max(120, stageEl.clientHeight - 24);
  }

  const fitDims = $derived.by(() => {
    if (!naturalW || !naturalH || !stageW || !stageH) {
      return { w: 0, h: 0 };
    }
    const maxW = stageW * 0.94;
    const maxH = stageH * 0.96;
    const scale = Math.min(maxW / naturalW, maxH / naturalH);
    return {
      w: Math.max(1, Math.round(naturalW * scale)),
      h: Math.max(1, Math.round(naturalH * scale)),
    };
  });

  const renderDims = $derived.by(() => {
    if (!fitDims.w || !fitDims.h) return null;
    return {
      w: Math.max(1, Math.round(fitDims.w * zoom)),
      h: Math.max(1, Math.round(fitDims.h * zoom)),
    };
  });

  const naturalScaleFactor = $derived.by(() => {
    if (!fitDims.w || !naturalW) return 1;
    const dpr = typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1;
    return Math.max(0.25, naturalW / (fitDims.w * dpr));
  });

  const effectivePct = $derived.by(() => {
    if (!fitDims.w || !naturalW) return Math.round(zoom * 100);
    const dpr = typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1;
    return Math.round(((fitDims.w * zoom * dpr) / naturalW) * 100);
  });

  $effect(() => {
    void fullCoverSrc;
    if (open) {
      zoom = 1;
      loading = true;
      loadFailed = false;
      naturalW = 0;
      naturalH = 0;
    }
  });

  $effect(() => {
    if (open) {
      prevFocused = document.activeElement as HTMLElement | null;
      prevScrollY = window.scrollY;
      requestAnimationFrame(() => {
        measureStage();
        dialogEl?.focus();
      });
      const onResize = () => measureStage();
      window.addEventListener('resize', onResize);
      return () => window.removeEventListener('resize', onResize);
    } else if (prevFocused) {
      const target = prevFocused;
      prevFocused = null;
      requestAnimationFrame(() => {
        if (document.contains(target)) target.focus({ preventScroll: true });
        if (Math.abs(window.scrollY - prevScrollY) > 2) {
          window.scrollTo({ top: prevScrollY });
        }
      });
    }
  });

  function setZoomClamped(next: number) {
    const maxZoom = Math.max(4, naturalScaleFactor * 2.5);
    zoom = Number(Math.min(maxZoom, Math.max(0.25, next)).toFixed(3));
  }

  function fitToWindow() {
    zoom = 1;
    if (stageEl) {
      stageEl.scrollLeft = 0;
      stageEl.scrollTop = 0;
    }
  }

  function zoomToNatural() {
    if (!naturalW || !fitDims.w) return;
    setZoomClamped(naturalScaleFactor);
  }

  function toggleFitNatural() {
    if (Math.abs(zoom - 1) < 0.08 && naturalScaleFactor > 1.08) {
      zoomToNatural();
    } else {
      fitToWindow();
    }
  }

  function handleWheel(e: WheelEvent) {
    if (!open || loading || loadFailed) return;
    e.preventDefault();
    const factor = e.deltaY < 0 ? 1.18 : 1 / 1.18;
    setZoomClamped(zoom * factor);
  }

  function handlePointerDown(e: PointerEvent) {
    if (!stageEl || zoom <= 1.01) return;
    if (e.button !== 0) return;
    dragging = true;
    dragStartX = e.clientX;
    dragStartY = e.clientY;
    scrollStartX = stageEl.scrollLeft;
    scrollStartY = stageEl.scrollTop;
    (e.currentTarget as HTMLElement)?.setPointerCapture?.(e.pointerId);
  }

  function handlePointerMove(e: PointerEvent) {
    if (!dragging || !stageEl) return;
    stageEl.scrollLeft = scrollStartX - (e.clientX - dragStartX);
    stageEl.scrollTop = scrollStartY - (e.clientY - dragStartY);
  }

  function handlePointerUp(e: PointerEvent) {
    dragging = false;
    (e.currentTarget as HTMLElement)?.releasePointerCapture?.(e.pointerId);
  }

  async function saveCover() {
    if (!fullCoverSrc || busy) return;
    busy = true;
    try {
      const savedPath = await invoke<string>('save_work_cover_to_file', {
        coverUrl: fullCoverSrc,
        suggestedName: title || 'nox_cover',
      });
      onNotify(`Capa salva em: ${savedPath}`, 'ok');
    } catch (e) {
      onNotify(typeof e === 'string' ? e : 'Erro ao salvar capa.', 'err');
    } finally {
      busy = false;
    }
  }

  async function copyCoverUrl() {
    if (!fullCoverSrc) return;
    try {
      await navigator.clipboard.writeText(fullCoverSrc);
      onNotify('Link da capa copiado.', 'ok');
    } catch {
      onNotify('Não foi possível copiar o link da capa.', 'err');
    }
  }

  async function handleCustomCoverFile(e: Event) {
    const input = e.currentTarget as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file || !stableId || busy) return;
    if (!file.type.startsWith('image/')) {
      onNotify('Selecione um arquivo de imagem válido.', 'err');
      return;
    }
    busy = true;
    try {
      const dataUrl = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader();
        reader.onload = () => resolve(String(reader.result || ''));
        reader.onerror = () => reject(new Error('Falha ao ler arquivo'));
        reader.readAsDataURL(file);
      });
      const res = await invoke<any>('set_library_custom_cover_data_url', {
        stableId,
        dataUrl,
      });
      onCoverChanged?.(res);
      onNotify('Capa personalizada aplicada!', 'ok');
    } catch (err) {
      const msg = typeof err === 'string' ? err : String(err || '');
      onNotify(msg || 'Erro ao aplicar capa personalizada.', 'err');
    } finally {
      busy = false;
    }
  }

  async function resetCustomCover() {
    if (!stableId || busy) return;
    busy = true;
    try {
      const res = await invoke<any>('reset_library_custom_cover', { stableId });
      onCoverChanged?.(res);
      onNotify('Capa original restaurada.', 'ok');
    } catch (err) {
      const msg = typeof err === 'string' ? err : String(err || '');
      onNotify(msg || 'Erro ao restaurar capa original.', 'err');
    } finally {
      busy = false;
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      onClose();
    } else if (e.key === '+' || e.key === '=') {
      e.preventDefault();
      setZoomClamped(zoom * 1.25);
    } else if (e.key === '-') {
      e.preventDefault();
      setZoomClamped(zoom / 1.25);
    } else if (e.key === '0') {
      e.preventDefault();
      fitToWindow();
    } else if (e.key === '1') {
      e.preventDefault();
      zoomToNatural();
    } else if (e.key === 'Tab' && dialogEl) {
      const focusables = Array.from(
        dialogEl.querySelectorAll<HTMLElement>('button:not(:disabled), [tabindex="0"]')
      );
      if (focusables.length === 0) return;
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      if (e.shiftKey && document.activeElement === first) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
      }
    }
  }
</script>

{#if open && fullCoverSrc}
  <div
    class="wd-cover-lightbox"
    use:portalToApp
    data-testid="wd-cover-modal"
    role="dialog"
    aria-modal="true"
    aria-label="Capa ampliada"
    tabindex="-1"
    bind:this={dialogEl}
    onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}
    onkeydown={handleKeydown}
  >
    <div
      class="wd-lb-stage"
      class:is-zoomed={zoom > 1.01}
      class:is-dragging={dragging}
      bind:this={stageEl}
      role="presentation"
      onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}
      onwheel={handleWheel}
      onpointerdown={handlePointerDown}
      onpointermove={handlePointerMove}
      onpointerup={handlePointerUp}
      onpointercancel={handlePointerUp}
    >
      <div class="wd-lb-img-wrap" data-testid="wd-cover-modal-wrap">
        {#if loading && !loadFailed}
          <div class="wd-lb-status">Carregando imagem em alta resolução…</div>
        {/if}
        {#if loadFailed}
          <div class="wd-lb-status err">Não foi possível carregar a imagem em alta resolução.</div>
        {:else}
          <img
            src={fullCoverSrc}
            alt={title}
            data-testid="wd-cover-modal-img"
            class="wd-lightbox-img"
            draggable="false"
            style={renderDims ? `width:${renderDims.w}px;height:${renderDims.h}px;` : ''}
            onload={(e) => {
              const img = e.currentTarget as HTMLImageElement;
              naturalW = img.naturalWidth;
              naturalH = img.naturalHeight;
              loading = false;
              loadFailed = false;
              measureStage();
              if (stageW <= 120) requestAnimationFrame(measureStage);
            }}
            onerror={() => {
              loading = false;
              loadFailed = true;
            }}
            ondblclick={toggleFitNatural}
          />
        {/if}
      </div>
    </div>

    <div class="wd-lb-bar" role="toolbar" aria-label="Ações da capa">
      <button type="button" class="btn btn-ghost btn-sm" data-testid="wd-cover-close-btn" onclick={onClose} aria-label="Fechar capa ampliada">
        <Icon name="close" size={16} /> <span>Fechar</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" data-testid="wd-cover-fit-btn" onclick={fitToWindow} title="Ajustar à janela (0)">
        <span>Ajustar</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" data-testid="wd-cover-1to1-btn" onclick={zoomToNatural} disabled={!naturalW} title="Escala natural 1:1 (1)">
        <span>1:1</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" onclick={() => setZoomClamped(zoom / 1.25)} aria-label="Reduzir zoom">
        <span>−</span>
      </button>
      <span class="wd-lb-pct" data-testid="wd-cover-zoom-pct">{effectivePct}%</span>
      <button type="button" class="btn btn-ghost btn-sm" onclick={() => setZoomClamped(zoom * 1.25)} aria-label="Aumentar zoom">
        <span>+</span>
      </button>
      {#if naturalW && naturalH}
        <span class="wd-lb-res" data-testid="wd-cover-natural-res">{naturalW}×{naturalH}</span>
      {/if}
      <button type="button" class="btn btn-ghost btn-sm" onclick={copyCoverUrl}>
        <Icon name="external" size={15} /> <span>Copiar link</span>
      </button>
      <button type="button" class="btn btn-tonal btn-sm" data-testid="wd-cover-save-btn" disabled={busy || loadFailed} onclick={saveCover}>
        <Icon name="download" size={15} /> <span>Salvar capa</span>
      </button>
      {#if inLibrary && stableId}
        <input
          type="file"
          accept="image/*"
          bind:this={fileInputEl}
          style="display:none"
          onchange={handleCustomCoverFile}
        />
        <button type="button" class="btn btn-primary btn-sm" data-testid="wd-cover-change-btn" disabled={busy} onclick={() => fileInputEl?.click()}>
          <Icon name="edit" size={15} /> <span>Trocar capa</span>
        </button>
        {#if isCustomCover}
          <button type="button" class="btn btn-ghost btn-sm" data-testid="wd-cover-reset-btn" disabled={busy} onclick={resetCustomCover}>
            <Icon name="refresh" size={15} /> <span>Restaurar original</span>
          </button>
        {/if}
      {/if}
    </div>
  </div>
{/if}

<style>
  .wd-cover-lightbox {
    position: fixed;
    inset: 0;
    z-index: 950;
    background: rgba(4, 2, 10, 0.94);
    backdrop-filter: blur(12px);
    -webkit-backdrop-filter: blur(12px);
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 14px 16px;
    outline: none;
  }
  /* Non-clipping scrollable stage: margin:auto centers small images and keeps top/left reachable when zoomed! */
  .wd-lb-stage {
    flex: 1;
    width: 100%;
    min-height: 0;
    display: flex;
    overflow: auto;
    cursor: default;
    user-select: none;
  }
  .wd-lb-stage.is-zoomed { cursor: grab; }
  .wd-lb-stage.is-dragging { cursor: grabbing; }
  .wd-lb-img-wrap {
    margin: auto;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 8px;
  }
  .wd-lightbox-img {
    display: block;
    max-width: none;
    max-height: none;
    width: auto;
    height: auto;
    border-radius: 10px;
    box-shadow: 0 24px 64px rgba(0, 0, 0, 0.8);
    cursor: zoom-in;
  }
  .wd-lb-stage.is-zoomed .wd-lightbox-img { cursor: grab; }
  .wd-lb-stage.is-dragging .wd-lightbox-img { cursor: grabbing; }
  .wd-lb-status {
    padding: 14px 20px;
    border-radius: 12px;
    background: rgba(255, 255, 255, 0.08);
    color: rgba(255, 255, 255, 0.9);
    font-size: 0.9rem;
  }
  .wd-lb-status.err { color: #fca5a5; background: rgba(239, 68, 68, 0.16); }
  .wd-lb-bar {
    position: relative;
    flex-shrink: 0;
    align-self: center;
    display: flex;
    align-items: center;
    gap: 5px;
    flex-wrap: wrap;
    justify-content: center;
    max-width: calc(100vw - 24px);
    padding: 6px 10px;
    border-radius: 999px;
    background: rgba(20, 12, 34, 0.94);
    border: 1px solid rgba(255, 255, 255, 0.16);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
  }
  .wd-lb-pct, .wd-lb-res {
    font-size: 0.78rem;
    font-variant-numeric: tabular-nums;
    color: rgba(255, 255, 255, 0.82);
    padding: 0 4px;
    white-space: nowrap;
  }
  .wd-lb-res {
    border-inline-start: 1px solid rgba(255, 255, 255, 0.18);
    padding-inline-start: 8px;
    color: rgba(251, 191, 36, 0.92);
  }
</style>
