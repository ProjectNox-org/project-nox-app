<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';

  interface Props {
    open: boolean;
    title: string;
    coverSrc: string;
    inLibrary: boolean;
    stableId?: string;
    isCustomCover?: boolean;
    onClose: () => void;
    onCoverChanged?: (newCoverUrl: string | null) => void;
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

  let zoom = $state(1);
  let busy = $state(false);
  let dialogEl = $state<HTMLDivElement | null>(null);
  let fileInputEl = $state<HTMLInputElement | null>(null);
  let prevFocused: HTMLElement | null = null;

  $effect(() => {
    if (open) {
      zoom = 1;
      prevFocused = document.activeElement as HTMLElement | null;
      requestAnimationFrame(() => dialogEl?.focus());
    } else if (prevFocused && document.contains(prevFocused)) {
      prevFocused.focus();
      prevFocused = null;
    }
  });

  function cycleZoom() {
    zoom = zoom === 1 ? 1.5 : zoom === 1.5 ? 2 : 1;
  }

  async function saveCover() {
    if (!coverSrc || busy) return;
    busy = true;
    try {
      const savedPath = await invoke<string>('save_work_cover_to_file', {
        coverUrl: coverSrc,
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
    if (!coverSrc) return;
    try {
      await navigator.clipboard.writeText(coverSrc);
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
      // Integrates with R21's cover pipeline via data URL wrapper without altering R21's file_path contract.
      const res = await invoke<any>('set_library_custom_cover_data_url', {
        stableId,
        dataUrl,
      });
      onCoverChanged?.(res?.coverUrl || dataUrl);
      onNotify('Capa personalizada aplicada!', 'ok');
    } catch (err) {
      const msg = typeof err === 'string' ? err : String(err || '');
      if (/unknown command|not found/i.test(msg)) {
        onNotify('Capa personalizada aguarda integração do pipeline de capas (R21).', 'info');
      } else {
        onNotify(msg || 'Erro ao aplicar capa personalizada.', 'err');
      }
    } finally {
      busy = false;
    }
  }

  async function resetCustomCover() {
    if (!stableId || busy) return;
    busy = true;
    try {
      const res = await invoke<any>('reset_library_custom_cover', { stableId });
      onCoverChanged?.(res?.coverUrl || null);
      onNotify('Capa original restaurada.', 'ok');
    } catch (err) {
      const msg = typeof err === 'string' ? err : String(err || '');
      if (/unknown command|not found/i.test(msg)) {
        onNotify('Restauração de capa aguarda integração do pipeline de capas (R21).', 'info');
      } else {
        onNotify(msg || 'Erro ao restaurar capa original.', 'err');
      }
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
      zoom = Math.min(2.5, Number((zoom + 0.25).toFixed(2)));
    } else if (e.key === '-') {
      zoom = Math.max(1, Number((zoom - 0.25).toFixed(2)));
    }
  }
</script>

{#if open && coverSrc}
  <div
    class="wd-cover-lightbox"
    role="dialog"
    aria-modal="true"
    aria-label="Capa ampliada"
    tabindex="-1"
    bind:this={dialogEl}
    onclick={(e) => { if (e.target === e.currentTarget) onClose(); }}
    onkeydown={handleKeydown}
  >
    <div class="wd-lb-stage">
      <button type="button" class="wd-lb-img-btn" onclick={cycleZoom} aria-label={`Zoom atual ${Math.round(zoom * 100)}%, clique para alternar`}>
        <img
          src={coverSrc}
          alt={title}
          class="wd-lightbox-img"
          style={`transform: scale(${zoom})`}
        />
      </button>
    </div>

    <div class="wd-lb-bar" role="toolbar" aria-label="Ações da capa">
      <button type="button" class="btn btn-ghost btn-sm" onclick={onClose} aria-label="Fechar capa ampliada">
        <Icon name="close" size={16} /> <span>Fechar</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" onclick={cycleZoom}>
        <span>{Math.round(zoom * 100)}%</span>
      </button>
      <button type="button" class="btn btn-ghost btn-sm" onclick={copyCoverUrl}>
        <Icon name="external" size={15} /> <span>Copiar link</span>
      </button>
      <button type="button" class="btn btn-tonal btn-sm" disabled={busy} onclick={saveCover}>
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
        <button type="button" class="btn btn-primary btn-sm" disabled={busy} onclick={() => fileInputEl?.click()}>
          <Icon name="edit" size={15} /> <span>Trocar capa</span>
        </button>
        {#if isCustomCover}
          <button type="button" class="btn btn-ghost btn-sm" disabled={busy} onclick={resetCustomCover}>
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
    background: rgba(4, 2, 10, 0.92);
    backdrop-filter: blur(12px);
    -webkit-backdrop-filter: blur(12px);
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    padding: 24px 24px 86px;
    outline: none;
  }
  .wd-lb-stage {
    flex: 1;
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    overflow: auto;
  }
  .wd-lb-img-btn {
    border: none;
    background: transparent;
    padding: 0;
    cursor: zoom-in;
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: 14px;
  }
  .wd-lb-img-btn:focus-visible {
    outline: 2px solid var(--accent, #fbbf24);
    outline-offset: 6px;
  }
  .wd-lightbox-img {
    max-width: 86vw;
    max-height: calc(100vh - 140px);
    width: auto;
    height: auto;
    object-fit: contain;
    border-radius: 14px;
    box-shadow: 0 24px 64px rgba(0, 0, 0, 0.8);
    transition: transform 180ms cubic-bezier(0.2, 0, 0, 1);
  }
  .wd-lb-bar {
    position: fixed;
    bottom: 20px;
    left: 50%;
    transform: translateX(-50%);
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
    justify-content: center;
    max-width: calc(100vw - 32px);
    padding: 6px 10px;
    border-radius: 999px;
    background: rgba(20, 12, 34, 0.92);
    border: 1px solid rgba(255, 255, 255, 0.16);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
  }
</style>
