<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import Icon from './Icon.svelte';

  let {
    t = {},
    appInfo,
    supportLabel = 'Apoiar o projeto',
    onOpenSupport,
    onCheckUpdates,
    onNotify,
  }: {
    t?: Record<string, string>;
    appInfo: any;
    supportLabel?: string;
    onOpenSupport: () => void;
    onCheckUpdates?: () => Promise<void> | void;
    onNotify?: (msg: string, kind?: 'ok' | 'err') => void;
  } = $props();

  let checkingUpdates = $state(false);
  let showLicenses = $state(false);
  let showChangelog = $state(false);
  let showPrivacy = $state(false);

  const versionText = $derived(`v${appInfo?.version ?? '0.4.1'}-Preview (${appInfo?.platform ?? 'Desktop'})`);

  async function copyDebugInfo() {
    const info = [
      `App: Project Nox Desktop`,
      `Versão: ${appInfo?.version ?? '0.4.1'}-Preview`,
      `Plataforma: ${appInfo?.platform ?? navigator.platform}`,
      `User-Agent: ${navigator.userAgent}`,
      `Idioma: ${navigator.language}`,
      `Resolução: ${window.innerWidth}x${window.innerHeight} @${window.devicePixelRatio}x`,
    ].join('\n');
    try {
      await navigator.clipboard.writeText(info);
      onNotify?.('Informações de diagnóstico copiadas.', 'ok');
    } catch {
      onNotify?.(versionText, 'ok');
    }
  }

  async function openExternal(url: string) {
    try {
      await invoke('open_external_url', { url });
    } catch {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  }

  async function runCheckUpdates() {
    if (checkingUpdates) return;
    checkingUpdates = true;
    try {
      if (onCheckUpdates) {
        await onCheckUpdates();
      } else {
        onNotify?.('Verificando atualizações...', 'ok');
      }
    } finally {
      checkingUpdates = false;
    }
  }
</script>

<div class="about-shell">
  <div class="about-hero">
    <img src="/nox-logo.png" alt="Project Nox" class="more-logo" />
    <div class="about-name">Project Nox</div>
    <span class="about-badge">Desktop</span>
  </div>

  <div class="more-group-card">
    <button type="button" class="pref-row" onclick={copyDebugInfo}>
      <span class="pref-icon"><Icon name="info" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutVersion || 'Versão'}</span>
        <span class="pref-sub">{versionText} · {t.aboutCopyDiag || 'Clique para copiar diagnóstico'}</span>
      </span>
    </button>

    <button type="button" class="pref-row" onclick={runCheckUpdates} disabled={checkingUpdates}>
      <span class="pref-icon"><Icon name="sync" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.checkUpdates || 'Verificar atualizações'}</span>
        <span class="pref-sub">{checkingUpdates ? (t.loading || 'Verificando...') : (t.aboutCheckUpdatesSub || 'Buscar nova versão do Project Nox')}</span>
      </span>
    </button>

    <button type="button" class="pref-row" onclick={() => { showChangelog = !showChangelog; }}>
      <span class="pref-icon"><Icon name="history" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutWhatsNew || 'O que há de novo'}</span>
        <span class="pref-sub">{t.aboutWhatsNewSub || 'Registro de alterações desta versão'}</span>
      </span>
      <Icon name="forward" size={18} />
    </button>
    {#if showChangelog}
      <div class="about-drawer">
        <ul class="about-list">
          <li>{t.r25Changelog1 || 'Visual and interaction parity across Migration, History, Updates, Profile, Downloads, Categories, and Stats.'}</li>
          <li>{t.r25Changelog2 || 'Atomic SQLite category updates, paged history (0..10k), and persistent library_updates table.'}</li>
          <li>{t.r25Changelog3 || 'Localized relative dates (PR #113), Streaming classification preservation (R20.6), and duplicate reading-time fix (PR #115).'}</li>
          <li>{t.r25Changelog4 || 'Complete Unicode/emoji/RTL handling and 18-language i18n coverage.'}</li>
        </ul>
      </div>
    {/if}

    <button type="button" class="pref-row" onclick={() => { showLicenses = !showLicenses; }}>
      <span class="pref-icon"><Icon name="label" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutLicenses || 'Licenças de código aberto'}</span>
        <span class="pref-sub">Apache-2.0, MIT, LGPLv2.1+</span>
      </span>
      <Icon name="forward" size={18} />
    </button>
    {#if showLicenses}
      <div class="about-drawer">
        <p class="about-p">
          Project Nox Desktop utiliza Tauri v2 (MIT/Apache-2.0), Svelte 5 (MIT), Rust (MIT/Apache-2.0),
          libmpv (LGPLv2.1+/GPLv2+), OkHttp (Apache-2.0), Jsoup (MIT), Mozilla Rhino (MPL-2.0),
          e Keiyoushi Runtime (Apache-2.0).
        </p>
      </div>
    {/if}

    <button
      type="button"
      class="pref-row"
      onclick={() => openExternal('https://github.com/ProjectNox-org/project-nox-app/issues/new?template=01_bug_report.yml')}
    >
      <span class="pref-icon"><Icon name="shield" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutReportIssue || 'Relatar um problema'}</span>
        <span class="pref-sub">{t.aboutReportIssueSub || 'Abrir formulário de bug no GitHub'}</span>
      </span>
      <Icon name="external" size={16} />
    </button>

    <button
      type="button"
      class="pref-row"
      onclick={() => openExternal('https://github.com/ProjectNox-org/project-nox-app/issues/new?template=02_improvement.yml')}
    >
      <span class="pref-icon"><Icon name="stats" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutSuggest || 'Sugerir uma melhoria'}</span>
        <span class="pref-sub">{t.aboutSuggestSub || 'Enviar ideia ou pedido de recurso'}</span>
      </span>
      <Icon name="external" size={16} />
    </button>

    <button type="button" class="pref-row" onclick={() => { showPrivacy = !showPrivacy; }}>
      <span class="pref-icon"><Icon name="lock" size={22} /></span>
      <span class="pref-copy">
        <span class="pref-title">{t.aboutPrivacy || 'Política de privacidade'}</span>
        <span class="pref-sub">{t.aboutPrivacySub || 'Armazenamento local e zero telemetria oculta'}</span>
      </span>
      <Icon name="forward" size={18} />
    </button>
    {#if showPrivacy}
      <div class="about-drawer">
        <p class="about-p">
          Sua biblioteca, histórico, preferências e credenciais ficam armazenados localmente com
          criptografia no seu dispositivo. Nenhuma conta ou dado pessoal é enviado a servidores
          terceiros sem sua ação explícita.
        </p>
      </div>
    {/if}
  </div>

  <div class="about-footer">
    <button type="button" class="btn btn-accent" onclick={onOpenSupport}>
      <Icon name="support" size={16} /> <span>{supportLabel}</span>
    </button>
  </div>
</div>

<style>
  .about-shell {
    width: 100%;
    max-width: var(--page-reading-max-w);
    margin: 0 auto;
    padding-bottom: 24px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .about-hero {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 6px;
    padding: 14px 0 6px;
  }
  @media (max-height: 780px) {
    .about-shell {
      gap: 10px;
    }
    .about-hero {
      padding: 6px 0 2px;
    }
    .about-shell :global(.more-logo) {
      width: 44px;
      height: 44px;
    }
    .about-shell :global(.pref-row) {
      padding: 7px 14px;
    }
    .about-shell :global(.pref-copy) {
      gap: 1px;
    }
    .about-footer {
      padding: 2px 0 8px;
    }
  }
  .about-name {
    font-size: 22px;
    font-weight: 800;
    color: var(--text);
  }
  .about-badge {
    font-size: 12px;
    font-weight: 600;
    padding: 3px 10px;
    border-radius: 999px;
    background: var(--surface-high);
    color: var(--accent);
    border: 1px solid var(--outline-variant);
  }
  .about-drawer {
    padding: 12px 18px 14px;
    border-top: 1px solid var(--outline-variant);
    background: rgba(255, 255, 255, 0.02);
  }
  .about-list {
    margin: 0;
    padding-left: 18px;
    color: var(--text-dim);
    font-size: 13px;
    line-height: 1.6;
  }
  .about-p {
    margin: 0;
    color: var(--text-dim);
    font-size: 13px;
    line-height: 1.55;
  }
  .about-footer {
    display: flex;
    justify-content: center;
    padding: 6px 0 12px;
  }
</style>
