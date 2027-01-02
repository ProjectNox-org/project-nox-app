<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { listen } from '@tauri-apps/api/event';
  import NoxSelect from './ui/NoxSelect.svelte';
  import type { SourcePrefItem } from '../lib/types';
  import { toFriendlyError, type FriendlyError } from '../lib/errors';
  import Icon from './Icon.svelte';
  import StatusState from './StatusState.svelte';

  interface Props {
    pkgName: string;
    sourceId: string;
    sourceName: string;
    baseUrl: string;
    onClose: () => void;
    onNotify: (msg: string, kind?: 'ok' | 'err' | 'info') => void;
    onSessionChanged?: () => void;
  }

  let { pkgName, sourceId, sourceName, baseUrl, onClose, onNotify, onSessionChanged }: Props = $props();

  // Capture immutable snapshots so blur/unmount NEVER hits "null is not an object (evaluating 'e(zt).pkgName')"!
  const targetPkg = (() => pkgName)();
  const targetSrc = (() => sourceId)();
  const targetName = (() => sourceName)();
  const targetBaseUrl = (() => baseUrl)();

  let mounted = true;
  let loading = $state(true);
  let saving = $state(false);
  let err = $state<FriendlyError | null>(null);
  let configurable = $state(false);
  let effectiveUrl = $state('');
  let prefs = $state<SourcePrefItem[]>([]);
  let editDrafts = $state<Record<string, string>>({});
  let editDirty = $state<Record<string, boolean>>({});
  let showPasswords = $state<Record<string, boolean>>({});
  let editTimers: Record<string, number> = {};
  let saveState = $state<'idle' | 'saving' | 'saved' | 'error'>('idle');
  let webviewOpen = $state(false);
  let sessionSynced = $state(false);

  const isSchicksal = (() =>
    targetSrc === '4679942111973328872' ||
    targetPkg.toLowerCase() === 'eu.kanade.tachiyomi.extension.pt.projectnox' ||
    targetBaseUrl.toLowerCase().includes('projectschicksal.org'))();
  type SchicksalUiState = 'disconnected' | 'connecting' | 'awaiting_auth' | 'connected' | 'expired' | 'connection_error';
  let schicksalState = $state<SchicksalUiState>('disconnected');
  let schicksalProfile = $state<{
    username: string;
    displayName: string;
    avatarUrl?: string;
    level: number;
    seasonXp?: number;
    ageStatus: string;
    xpEligible?: boolean;
    xpReason?: string;
    rankPosition: number;
  } | null>(null);
  let schicksalErr = $state('');
  let schicksalInfo = $state('');
  let schicksalBusy = $state(false);
  let schicksalId = $state('');
  let schicksalPw = $state('');
  let schicksalTotp = $state('');
  let schicksalNeeds2fa = $state(false);
  let schicksalShowPw = $state(false);
  let schicksalShowWebRecover = $state(false);
  let deviceUserCode = $state('');
  let deviceVerifyUrl = $state('');
  let devicePolling = $state(false);
  let devicePollTimer: number | null = null;
  let devicePollErrors = 0;

  const schicksalStateLabel = $derived.by(() => {
    switch (schicksalState) {
      case 'connecting': return 'Conectando';
      case 'awaiting_auth': return 'Aguardando autenticação';
      case 'connected': return 'Conectado';
      case 'expired': return 'Sessão expirada';
      case 'connection_error': return 'Falha de conexão';
      default: return 'Desconectado';
    }
  });

  function sanitizeTotp(raw: string): string {
    return raw.replace(/[^a-zA-Z0-9]/g, '').toUpperCase();
  }

  function stopDevicePolling(cancelRemote = false) {
    if (devicePollTimer !== null) {
      clearTimeout(devicePollTimer);
      devicePollTimer = null;
    }
    devicePolling = false;
    devicePollErrors = 0;
    if (cancelRemote) {
      void invoke('schicksal_device_auth_cancel').catch(() => {});
      deviceUserCode = '';
      deviceVerifyUrl = '';
      if (schicksalState === 'awaiting_auth') schicksalState = 'disconnected';
    }
  }

  async function refreshSchicksalStatus() {
    schicksalErr = '';
    schicksalInfo = '';
    if (!sessionSynced) schicksalState = 'connecting';
    try {
      const r = await invoke<{ connected: boolean; state?: SchicksalUiState; profile?: any; error?: string }>('schicksal_auth_status');
      if (!mounted) return;
      sessionSynced = Boolean(r?.connected);
      schicksalProfile = r?.connected && r?.profile ? r.profile : null;
      schicksalState = r?.connected ? 'connected' : (r?.state || 'disconnected');
      if (!r?.connected && r?.error && r.error !== 'Conta não conectada.') {
        schicksalErr = r.error;
      }
    } catch (e) {
      if (mounted) {
        sessionSynced = false;
        schicksalProfile = null;
        schicksalState = 'connection_error';
        schicksalErr = toFriendlyError(e).message;
      }
    }
  }

  async function submitSchicksalLogin() {
    if (!schicksalId.trim() || !schicksalPw) {
      schicksalErr = 'Informe seu e-mail/@usuário e sua senha.';
      return;
    }
    if (schicksalNeeds2fa && !sanitizeTotp(schicksalTotp)) {
      schicksalErr = 'Informe o código 2FA enviado ou gerado no seu aplicativo autenticador.';
      return;
    }
    schicksalBusy = true;
    schicksalErr = '';
    schicksalInfo = '';
    schicksalState = 'connecting';
    try {
      const cleanTotp = sanitizeTotp(schicksalTotp);
      const r = await invoke<{ ok?: boolean; connected?: boolean; requires2fa?: boolean; message?: string; profile?: any }>(
        'schicksal_login_credentials',
        { identifier: schicksalId.trim(), password: schicksalPw, totpCode: cleanTotp || null }
      );
      if (!mounted) return;
      if (r?.requires2fa) {
        schicksalNeeds2fa = true;
        schicksalState = 'awaiting_auth';
        schicksalInfo = r.message || 'Conta com 2FA ativo. Informe o código de verificação.';
        return;
      }
      if (r?.connected) {
        sessionSynced = true;
        schicksalState = 'connected';
        schicksalProfile = r.profile || null;
        schicksalPw = '';
        schicksalTotp = '';
        schicksalNeeds2fa = false;
        schicksalShowWebRecover = false;
        onNotify(`Conectado como @${r.profile?.username || 'conta'}!`, 'ok');
        onSessionChanged?.();
      }
    } catch (e) {
      if (mounted) {
        schicksalState = schicksalNeeds2fa ? 'awaiting_auth' : 'disconnected';
        schicksalErr = toFriendlyError(e).message;
      }
    } finally {
      if (mounted) schicksalBusy = false;
    }
  }

  async function recoverSchicksalPassword() {
    const clean = schicksalId.trim();
    if (!clean) {
      schicksalShowWebRecover = true;
      schicksalInfo = '';
      schicksalErr = 'Informe seu e-mail ou @usuário acima para solicitar a recuperação.';
      return;
    }
    schicksalBusy = true;
    schicksalErr = '';
    schicksalInfo = '';
    try {
      const r = await invoke<{ ok?: boolean; message?: string }>('schicksal_recover_password', { identifier: clean });
      if (!mounted) return;
      schicksalShowWebRecover = true;
      schicksalInfo = r?.message || 'Se a conta existir e estiver ativa, enviamos as instruções para seu e-mail.';
    } catch (e) {
      if (mounted) {
        schicksalShowWebRecover = true;
        schicksalErr = toFriendlyError(e).message;
      }
    } finally {
      if (mounted) schicksalBusy = false;
    }
  }

  function scheduleDevicePoll(stepMs: number) {
    if (!mounted || !devicePolling) return;
    devicePollTimer = window.setTimeout(async () => {
      if (!mounted || !devicePolling) return;
      try {
        const p = await invoke<{ status: string; profile?: any; message?: string; intervalSec?: number }>('schicksal_device_auth_poll');
        if (!mounted || !devicePolling) return;
        devicePollErrors = 0;
        if (p.status === 'idle') {
          stopDevicePolling(false);
          deviceUserCode = '';
          deviceVerifyUrl = '';
          if (schicksalState === 'awaiting_auth') schicksalState = 'disconnected';
          return;
        }
        if (p.status === 'authorized') {
          stopDevicePolling(false);
          deviceUserCode = '';
          deviceVerifyUrl = '';
          sessionSynced = true;
          schicksalState = 'connected';
          schicksalProfile = p.profile || null;
          invoke('source_webview_action', { sourceId: targetSrc, action: 'close', url: null }).catch(() => {});
          webviewOpen = false;
          onNotify(`Conectado como @${p.profile?.username || 'conta'}!`, 'ok');
          onSessionChanged?.();
          return;
        }
        if (p.status === 'denied' || p.status === 'expired' || p.status === 'error') {
          stopDevicePolling(false);
          deviceUserCode = '';
          deviceVerifyUrl = '';
          schicksalState = p.status === 'expired' ? 'expired' : 'disconnected';
          schicksalErr = p.message || 'Autorização cancelada ou expirada.';
          return;
        }
        const nextMs = Math.max(2000, Math.min(30000, (p.intervalSec || stepMs / 1000) * 1000));
        scheduleDevicePoll(nextMs);
      } catch (e) {
        devicePollErrors += 1;
        if (devicePollErrors >= 5) {
          stopDevicePolling(false);
          schicksalState = 'connection_error';
          if (mounted) schicksalErr = toFriendlyError(e).message;
        } else {
          scheduleDevicePoll(Math.min(15000, stepMs + 2000));
        }
      }
    }, stepMs);
  }

  async function startSchicksalDeviceAuth() {
    schicksalBusy = true;
    schicksalErr = '';
    schicksalInfo = '';
    stopDevicePolling(false);
    try {
      const r = await invoke<{ userCode: string; verificationUrl: string; intervalSec: number }>('schicksal_device_auth_start');
      if (!mounted) return;
      deviceUserCode = r.userCode;
      deviceVerifyUrl = r.verificationUrl;
      devicePolling = true;
      devicePollErrors = 0;
      schicksalState = 'awaiting_auth';
      await invoke('open_external_url', { url: r.verificationUrl }).catch(() => {});
      const stepMs = Math.max(2000, Math.min(10000, (r.intervalSec || 3) * 1000));
      scheduleDevicePoll(stepMs);
    } catch (e) {
      if (mounted) {
        schicksalState = 'connection_error';
        schicksalErr = toFriendlyError(e).message;
      }
    } finally {
      if (mounted) schicksalBusy = false;
    }
  }

  async function copyDeviceCode() {
    if (!deviceUserCode) return;
    try {
      await navigator.clipboard.writeText(deviceUserCode);
      onNotify('Código copiado.', 'ok');
    } catch {
      onNotify('Não foi possível copiar automaticamente.', 'info');
    }
  }

  async function logoutSchicksal() {
    schicksalBusy = true;
    stopDevicePolling(true);
    try {
      await invoke('schicksal_logout');
      if (mounted) {
        sessionSynced = false;
        schicksalState = 'disconnected';
        schicksalProfile = null;
        schicksalNeeds2fa = false;
        schicksalTotp = '';
        schicksalErr = '';
        schicksalInfo = '';
        onNotify('Conta Project Schicksal desconectada.', 'ok');
        onSessionChanged?.();
      }
    } catch (e) {
      if (mounted) schicksalErr = toFriendlyError(e).message;
    } finally {
      if (mounted) schicksalBusy = false;
    }
  }

  async function loadPrefs() {
    if (!targetPkg) {
      loading = false;
      configurable = false;
      return;
    }
    loading = true;
    err = null;
    try {
      const res = await invoke<{ configurable: boolean; baseUrl: string; preferences: SourcePrefItem[] }>(
        'get_source_preferences',
        { pkgName: targetPkg, sourceId: targetSrc }
      );
      if (!mounted) return;
      configurable = res.configurable;
      effectiveUrl = res.baseUrl || targetBaseUrl;
      prefs = res.preferences || [];
      const drafts: Record<string, string> = {};
      for (const p of prefs) {
        if (p.type === 'edit_text') {
          drafts[p.key] = p.isPassword ? '' : (typeof p.value === 'string' ? p.value : '');
        }
      }
      editDrafts = drafts;
      const sessionUrl = effectiveUrl || targetBaseUrl;
      if (isSchicksal) {
        void refreshSchicksalStatus();
      } else if (sessionUrl) {
        invoke<{ hasSession: boolean; count: number }>('check_source_session', {
          pkgName: targetPkg,
          url: sessionUrl,
        })
          .then((r) => {
            if (mounted && r?.hasSession) sessionSynced = true;
          })
          .catch(() => {});
      }
    } catch (e) {
      if (mounted) err = toFriendlyError(e);
    } finally {
      if (mounted) loading = false;
    }
  }

  $effect(() => {
    mounted = true;
    loadPrefs();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        handleSafeClose();
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    let unlistenSession: (() => void) | null = null;
    listen<{ sourceId: string; url: string; cookies?: any[]; userAgent?: string; trigger?: string }>('nox-source-session-ready', (ev) => {
      const p = ev.payload;
      if (!p || p.sourceId !== targetSrc) return;
      if (Array.isArray(p.cookies) && p.cookies.length > 0) {
        invoke<{ ok: boolean; stored: number }>('sync_webview_cookies', {
          pkgName: targetPkg,
          sourceId: targetSrc,
          url: p.url || effectiveUrl || targetBaseUrl,
        })
          .then((r) => {
            if (mounted && r.stored > 0) {
              sessionSynced = true;
              if (p.trigger === 'window_close') {
                onNotify('Sessão conectada automaticamente.', 'ok');
                onSessionChanged?.();
              }
            }
          })
          .catch(() => {});
      }
      if (p.trigger === 'window_close' && mounted) webviewOpen = false;
    })
      .then((u) => {
        unlistenSession = u;
      })
      .catch(() => {});
    return () => {
      mounted = false;
      stopDevicePolling(true);
      window.removeEventListener('keydown', onKeyDown, true);
      if (unlistenSession) unlistenSession();
      for (const k of Object.keys(editTimers)) {
        clearTimeout(editTimers[k]);
        delete editTimers[k];
      }
    };
  });

  async function savePref(p: SourcePrefItem, value: any, silent = false) {
    if (!targetPkg) return;
    if (mounted) {
      saving = true;
      saveState = 'saving';
    }
    try {
      await invoke('set_source_preference', {
        pkgName: targetPkg,
        sourceId: targetSrc,
        key: p.key,
        prefType: p.type,
        value,
      });
      if (p.type === 'edit_text' && p.isPassword) {
        p.hasValue = Boolean(value);
        p.summary = value ? '••••••••' : p.summary;
      } else {
        p.value = value;
      }
      if (mounted) {
        editDirty = { ...editDirty, [p.key]: false };
        saveState = 'saved';
      }
      if (!silent) onNotify(`Preferência "${p.title}" salva automaticamente.`, 'ok');
    } catch (e) {
      if (mounted) saveState = 'error';
      const fe = toFriendlyError(e);
      onNotify(fe.message, 'err');
    } finally {
      if (mounted) saving = false;
    }
  }

  async function flushAllPending(): Promise<void> {
    const tasks: Promise<void>[] = [];
    for (const p of prefs) {
      if (p.type !== 'edit_text') continue;
      if (editTimers[p.key]) {
        clearTimeout(editTimers[p.key]);
        delete editTimers[p.key];
      }
      if (!editDirty[p.key]) continue;
      const val = editDrafts[p.key] ?? '';
      // Preserve existing password if user left field blank!
      if (p.isPassword && !val) continue;
      if (!p.isPassword && p.value === val) continue;
      tasks.push(savePref(p, val, true));
    }
    if (tasks.length > 0) {
      await Promise.allSettled(tasks);
    }
  }

  async function handleResetPrefs() {
    if (!targetPkg || saving) return;
    saving = true;
    saveState = 'saving';
    for (const k of Object.keys(editTimers)) {
      clearTimeout(editTimers[k]);
      delete editTimers[k];
    }
    editDirty = {};
    try {
      await invoke('reset_source_preferences', { pkgName: targetPkg, sourceId: targetSrc });
      await loadPrefs();
      if (mounted) {
        saveState = 'saved';
        onNotify('Preferências da fonte redefinidas para o padrão.', 'ok');
      }
    } catch (e) {
      if (mounted) saveState = 'error';
      onNotify(toFriendlyError(e).message, 'err');
    } finally {
      if (mounted) saving = false;
    }
  }

  async function handleSafeClose() {
    await flushAllPending();
    onClose();
  }

  function scheduleTextAutoSave(p: SourcePrefItem, immediate = false) {
    editDirty = { ...editDirty, [p.key]: true };
    if (editTimers[p.key]) {
      clearTimeout(editTimers[p.key]);
      delete editTimers[p.key];
    }
    const run = () => {
      const val = editDrafts[p.key] ?? '';
      if (p.isPassword && !val) {
        if (mounted) editDirty = { ...editDirty, [p.key]: false };
        return;
      }
      if (p.value === val && !p.isPassword) {
        if (mounted) editDirty = { ...editDirty, [p.key]: false };
        return;
      }
      void savePref(p, val, true);
    };
    if (immediate) {
      run();
    } else {
      editTimers[p.key] = window.setTimeout(run, 750);
    }
  }

  async function openWebView() {
    const target = effectiveUrl || targetBaseUrl;
    if (!target) {
      onNotify('URL base indisponível para esta fonte.', 'err');
      return;
    }
    try {
      await invoke('open_source_webview', {
        sourceId: targetSrc,
        url: target,
        title: targetName,
        userAgent: null,
      });
      if (mounted) webviewOpen = true;
      onNotify('Conclua o acesso na janela aberta — sua sessão será conectada automaticamente.', 'info');
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    }
  }

  async function syncCookies() {
    const target = effectiveUrl || targetBaseUrl;
    try {
      const r = await invoke<{ ok: boolean; collected: number; stored: number }>('sync_webview_cookies', {
        pkgName: targetPkg,
        sourceId: targetSrc,
        url: target,
      });
      if (mounted) sessionSynced = r.stored > 0;
      onNotify(`Sessão sincronizada (${r.stored} cookie(s) atualizados).`, 'ok');
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    }
  }

  async function clearCookies() {
    const target = effectiveUrl || targetBaseUrl;
    try {
      await invoke('clear_source_cookies', { pkgName: targetPkg, sourceId: targetSrc, url: target });
      if (mounted) {
        webviewOpen = false;
        if (!isSchicksal) sessionSynced = false;
      }
      onNotify(isSchicksal ? 'Cookies da WebView limpos (a sessão Bearer oficial permanece intacta).' : 'Cookies e sessão da fonte limpos.', 'ok');
    } catch (e) {
      onNotify(toFriendlyError(e).message, 'err');
    }
  }
</script>

<!-- svelte-ignore a11y_click_events_have_key_events -->
<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="modal-backdrop" role="dialog" aria-modal="true" aria-label={`Configurações de ${targetName}`} onclick={(e) => { if (e.target === e.currentTarget) handleSafeClose(); }}>
  <div class="modal-card source-prefs-modal">
    <div class="modal-header">
      <div>
        <h3>{targetName}</h3>
        <div class="modal-sub">
          {effectiveUrl || targetBaseUrl || targetPkg}
          {#if saveState === 'saving'}
            <span class="save-badge saving">• Salvando...</span>
          {:else if saveState === 'saved'}
            <span class="save-badge saved">• Configurações salvas</span>
          {:else if saveState === 'error'}
            <span class="save-badge err">• Erro ao salvar</span>
          {/if}
        </div>
      </div>
      <button type="button" class="icon-btn" onclick={handleSafeClose} aria-label="Fechar">
        <Icon name="close" size={20} />
      </button>
    </div>

    <div class="wv-panel">
      {#if isSchicksal}
        <div class="wv-info">
          {#if sessionSynced && schicksalProfile?.avatarUrl}
            <img src={schicksalProfile.avatarUrl} alt="" class="schicksal-avatar" referrerpolicy="no-referrer" />
          {:else}
            <Icon name={sessionSynced ? 'check' : 'user'} size={20} />
          {/if}
          <div style="flex:1;min-width:0">
            <div class="schicksal-head-row">
              <strong>{sessionSynced && schicksalProfile ? `${schicksalProfile.displayName} (@${schicksalProfile.username})` : 'Conta Project Schicksal'}</strong>
              <span class="schicksal-state-badge state-{schicksalState}">{schicksalStateLabel}</span>
            </div>
            <div class="wv-sub">
              {#if sessionSynced && schicksalProfile}
                Nível {schicksalProfile.level}
                {#if typeof schicksalProfile.seasonXp === 'number'} · {schicksalProfile.seasonXp.toLocaleString('pt-BR')} XP{/if}
                {#if schicksalProfile.rankPosition > 0} · #{schicksalProfile.rankPosition}{/if}
                · XP: {schicksalProfile.xpEligible ? 'Ativo' : 'Indisponível'}
                · +18: {schicksalProfile.ageStatus === 'ADULT' ? 'Elegível' : schicksalProfile.ageStatus === 'MINOR' ? 'Bloqueado (menor)' : 'Indefinido'}
              {:else}
                Entre pelo navegador oficial (PKCE) ou com e-mail/@usuário e senha. Tokens ficam no cofre criptografado local, fora de backups e Nox Sync.
              {/if}
            </div>
          </div>
        </div>
        {#if schicksalErr}
          <div class="schicksal-err" role="alert">{schicksalErr}</div>
        {/if}
        {#if schicksalInfo}
          <div class="schicksal-info" role="status">{schicksalInfo}</div>
        {/if}
        {#if sessionSynced}
          <div class="wv-actions">
            <button type="button" class="btn btn-tonal btn-sm" disabled={schicksalBusy} onclick={() => void refreshSchicksalStatus()}>
              <Icon name="refresh" size={15} /> Verificar sessão
            </button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('open_external_url', { url: 'https://projectschicksal.org/perfil' }).catch(() => {})}>
              <Icon name="external" size={15} /> Abrir perfil no site
            </button>
            <button type="button" class="btn btn-ghost btn-sm" disabled={schicksalBusy} onclick={() => void logoutSchicksal()}>
              Desconectar
            </button>
          </div>
        {:else}
          <div class="wv-actions">
            <button type="button" class="btn btn-primary btn-sm" disabled={schicksalBusy} onclick={() => void startSchicksalDeviceAuth()}>
              <Icon name="globe" size={15} /> {devicePolling ? 'Aguardando aprovação no site...' : 'Entrar pelo navegador (PKCE)'}
            </button>
            {#if deviceUserCode}
              <button type="button" class="device-code-pill" onclick={() => void copyDeviceCode()} title="Copiar código">
                Código: <strong>{deviceUserCode}</strong>
              </button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('open_external_url', { url: deviceVerifyUrl }).catch(() => {})}>Reabrir navegador</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => {
                invoke('open_source_webview', { sourceId: targetSrc, url: deviceVerifyUrl, title: 'Project Schicksal — Aprovação', userAgent: null })
                  .then(() => { if (mounted) webviewOpen = true; })
                  .catch((e) => onNotify(toFriendlyError(e).message, 'err'));
              }}>Aprovar na WebView integrada</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => stopDevicePolling(true)}>Cancelar</button>
            {/if}
          </div>
          {#if schicksalNeeds2fa}
            <div class="schicksal-2fa-step">
              <div class="wv-sub">Verificação em dois fatores para <strong>{schicksalId.trim()}</strong></div>
              <div class="schicksal-login-grid">
                <input
                  class="nox-input"
                  type="text"
                  inputmode="text"
                  autocomplete="one-time-code"
                  placeholder="Código 2FA (ex.: 123456)"
                  bind:value={schicksalTotp}
                  oninput={(e) => { schicksalTotp = (e.currentTarget as HTMLInputElement).value.replace(/[^a-zA-Z0-9\-\s]/g, '').slice(0, 12); schicksalErr = ''; }}
                  onkeydown={(e) => { if (e.key === 'Enter') void submitSchicksalLogin(); }}
                />
                <button type="button" class="btn btn-primary btn-sm" disabled={schicksalBusy} onclick={() => void submitSchicksalLogin()}>
                  {schicksalBusy ? 'Verificando...' : 'Confirmar código'}
                </button>
                <button type="button" class="btn btn-ghost btn-sm" disabled={schicksalBusy} onclick={() => { schicksalNeeds2fa = false; schicksalTotp = ''; schicksalErr = ''; schicksalInfo = ''; schicksalState = 'disconnected'; }}>
                  <Icon name="back" size={14} /> Voltar
                </button>
              </div>
            </div>
          {:else}
            <div class="schicksal-login-grid">
              <input class="nox-input" type="text" placeholder="E-mail ou @usuário" bind:value={schicksalId} autocomplete="username" onkeydown={(e) => { if (e.key === 'Enter') void submitSchicksalLogin(); }} />
              <div class="pref-inline-input">
                <input class="nox-input" type={schicksalShowPw ? 'text' : 'password'} placeholder="Senha" bind:value={schicksalPw} autocomplete="current-password" onkeydown={(e) => { if (e.key === 'Enter') void submitSchicksalLogin(); }} />
                <button type="button" class="icon-btn" aria-label={schicksalShowPw ? 'Ocultar senha' : 'Mostrar senha'} onclick={() => (schicksalShowPw = !schicksalShowPw)}>
                  <Icon name={schicksalShowPw ? 'eyeOff' : 'eye'} size={16} />
                </button>
              </div>
              <button type="button" class="btn btn-tonal btn-sm" disabled={schicksalBusy} onclick={() => void submitSchicksalLogin()}>
                {schicksalBusy ? 'Entrando...' : 'Entrar com senha'}
              </button>
            </div>
            <div class="wv-actions">
              <button type="button" class="btn btn-ghost btn-sm" disabled={schicksalBusy} onclick={() => void recoverSchicksalPassword()}>
                Esqueci minha senha
              </button>
              {#if schicksalShowWebRecover}
                <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('open_external_url', { url: 'https://projectschicksal.org/recuperar' }).catch(() => {})}>
                  <Icon name="external" size={14} /> Abrir recuperação no site
                </button>
              {/if}
            </div>
          {/if}
        {/if}
        <details class="wv-advanced">
          <summary>Avançado</summary>
          <div class="wv-actions" style="margin-top:8px">
            <button type="button" class="btn btn-ghost btn-sm" onclick={openWebView}>
              <Icon name="globe" size={15} /> Abrir WebView do site
            </button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={clearCookies}>
              Limpar cookies WebView
            </button>
          </div>
        </details>
      {:else}
        <div class="wv-info">
          <Icon name={sessionSynced ? 'check' : 'globe'} size={20} />
          <div style="flex:1;min-width:0">
            <strong>{sessionSynced ? 'Sessão do site ativa' : 'WebView e sessão do site'}</strong>
            <div class="wv-sub">
              {#if sessionSynced}
                Cookies de sessão/segurança sincronizados automaticamente com esta fonte.
              {:else}
                Use a WebView integrada para concluir verificações de segurança (Cloudflare/Turnstile) ou, se a fonte exigir, fazer login opcional.
              {/if}
            </div>
          </div>
        </div>
        <div class="wv-actions">
          <button type="button" class="btn btn-primary btn-sm" onclick={openWebView}>
            <Icon name="globe" size={15} /> Abrir WebView do site
          </button>
          {#if sessionSynced}
            <button type="button" class="btn btn-ghost btn-sm" onclick={clearCookies}>
              Limpar sessão
            </button>
          {/if}
        </div>
        <details class="wv-advanced">
          <summary>Avançado</summary>
          <div class="wv-actions" style="margin-top:8px">
            <button type="button" class="btn btn-tonal btn-sm" onclick={syncCookies}>
              <Icon name="refresh" size={15} /> Sincronizar sessão
            </button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={clearCookies}>
              Limpar cookies
            </button>
            {#if webviewOpen}
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('source_webview_action', { sourceId: targetSrc, action: 'back', url: null }).catch(() => {})}>← Voltar</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('source_webview_action', { sourceId: targetSrc, action: 'forward', url: null }).catch(() => {})}>Avançar →</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => invoke('source_webview_action', { sourceId: targetSrc, action: 'reload', url: null }).catch(() => {})}>Recarregar</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={() => { invoke('source_webview_action', { sourceId: targetSrc, action: 'close', url: null }).catch(() => {}); webviewOpen = false; }}>Fechar janela</button>
            {/if}
          </div>
        </details>
      {/if}
    </div>

    <div class="prefs-body">
      {#if loading}
        <StatusState mode="loading" title="Carregando configurações da fonte..." />
      {:else if err}
        <StatusState mode="error" error={err} onRetry={loadPrefs} onOpenWebView={openWebView} />
      {:else if !configurable || prefs.length === 0}
        <StatusState mode="empty" icon="settings" title="Sem preferências adicionais" message="Esta fonte não expõe opções extras de configuração além da sessão WebView." />
      {:else}
        <div class="prefs-list">
          {#each prefs as p, pIdx (p.key)}
            {@const prevGroup = pIdx > 0 ? (prefs[pIdx - 1] as any)?.group || '' : ''}
            {@const curGroup = (p as any)?.group || ''}
            {@const isVisible = (p as any)?.visible !== false}
            {@const isEnabled = (p as any)?.enabled !== false}
            {#if isVisible}
              {#if curGroup && curGroup !== prevGroup}
                <div class="pref-group-header" style="font-size:0.78rem;font-weight:700;letter-spacing:0.04em;text-transform:uppercase;color:var(--accent);padding:6px 4px 0">{curGroup}</div>
              {/if}
              <div class="pref-card" style:opacity={isEnabled ? 1 : 0.55}>
                <div class="pref-meta">
                  <span class="pref-label">{p.title}</span>
                  {#if p.summary}
                    <span class="pref-desc">{p.summary}</span>
                  {/if}
                </div>

                {#if p.type === 'switch' || p.type === 'checkbox'}
                  <label class="nox-switch">
                    <input
                      type="checkbox"
                      checked={Boolean(p.value)}
                      disabled={saving || !isEnabled}
                      onchange={(e) => savePref(p, (e.currentTarget as HTMLInputElement).checked)}
                    />
                    <span class="slider"></span>
                  </label>
                {:else if p.type === 'edit_text'}
                  <div class="pref-inline-input">
                    <input
                      type={p.isPassword && !showPasswords[p.key] ? 'password' : 'text'}
                      class="nox-input"
                      style="width:100%"
                      disabled={saving || !isEnabled}
                      placeholder={p.isPassword && p.hasValue ? 'Senha salva (deixe vazio para manter)' : p.title}
                      bind:value={editDrafts[p.key]}
                      oninput={() => scheduleTextAutoSave(p, false)}
                      onblur={() => scheduleTextAutoSave(p, true)}
                      onkeydown={(e) => { if (e.key === 'Enter') { e.preventDefault(); scheduleTextAutoSave(p, true); } }}
                      autocomplete={p.isPassword ? 'current-password' : 'off'}
                    />
                    {#if p.isPassword}
                      <button
                        type="button"
                        class="icon-btn"
                        aria-label={showPasswords[p.key] ? 'Ocultar senha' : 'Mostrar senha'}
                        onclick={() => (showPasswords = { ...showPasswords, [p.key]: !showPasswords[p.key] })}
                      >
                        <Icon name={showPasswords[p.key] ? 'eyeOff' : 'eye'} size={16} />
                      </button>
                    {/if}
                  </div>
                {:else if p.type === 'multi_select'}
                  <div style="display:flex;flex-wrap:wrap;gap:6px;width:100%">
                    {#each p.entryValues ?? [] as val, i}
                      {@const arr = Array.isArray(p.value) ? p.value : []}
                      {@const checked = arr.includes(val)}
                      <button
                        type="button"
                        disabled={saving || !isEnabled}
                        class="btn btn-sm {checked ? 'btn-primary' : 'btn-ghost'}"
                        onclick={() => {
                          const next = checked ? arr.filter((x: string) => x !== val) : [...arr, val];
                          savePref(p, next);
                        }}
                      >{(p.entries ?? [])[i] ?? val}</button>
                    {/each}
                  </div>
                {:else if p.type === 'list'}
                  <NoxSelect
                    ariaLabel={p.title}
                    disabled={saving || !isEnabled}
                    value={p.value ?? p.defaultValue ?? ''}
                    options={(p.entryValues ?? []).map((val: string, i: number) => ({ value: val, label: (p.entries ?? [])[i] ?? val }))}
                    onchange={(v) => savePref(p, String(v))}
                  />
                {/if}
              </div>
            {/if}
          {/each}
        </div>
      {/if}
    </div>
    <div style="display:flex;justify-content:flex-end;gap:8px;padding-top:4px;border-top:1px solid var(--outline-variant)">
      <span style="font-size:0.78rem;color:var(--text-dim);margin-inline-end:auto;align-self:center">Alterações são salvas automaticamente ao digitar, sair do campo (Tab/clique) ou fechar.</span>
      {#if configurable && prefs.length > 0}
        <button type="button" class="btn btn-ghost btn-sm" disabled={saving} onclick={() => void handleResetPrefs()}>Redefinir</button>
      {/if}
      <button type="button" class="btn btn-primary btn-sm" onclick={handleSafeClose}>Concluir</button>
    </div>
  </div>
</div>

<style>
  .source-prefs-modal {
    width: min(680px, 94vw);
    max-height: 86vh;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .modal-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
  .modal-header h3 { margin: 0; font-size: 1.25rem; }
  .modal-sub { font-size: 0.84rem; color: var(--text-dim); margin-top: 2px; display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  .save-badge { font-weight: 700; font-size: 0.78rem; }
  .save-badge.saving { color: var(--accent); }
  .save-badge.saved { color: #4ade80; }
  .save-badge.err { color: #f87171; }
  .wv-panel { background: var(--surface-high); border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.3); border-radius: 16px; padding: 14px 16px; display: flex; flex-direction: column; gap: 12px; }
  .wv-info { display: flex; align-items: center; gap: 12px; color: var(--text); }
  .wv-sub { font-size: 0.84rem; color: var(--text-dim); margin-top: 2px; }
  .wv-actions, .wv-controls-row { display: flex; flex-wrap: wrap; gap: 8px; }
  .prefs-body { overflow-y: auto; padding-inline-end: 4px; }
  .prefs-list { display: flex; flex-direction: column; gap: 10px; }
  .pref-card { background: var(--surface-container); border: 1px solid var(--outline-variant); border-radius: 14px; padding: 14px 16px; display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
  .pref-meta { display: flex; flex-direction: column; gap: 3px; min-width: 180px; flex: 1; }
  .pref-label { font-size: 0.96rem; font-weight: 600; color: var(--text); }
  .pref-desc { font-size: 0.82rem; color: var(--text-dim); }
  .pref-inline-input { display: flex; gap: 8px; align-items: center; flex: 1 1 260px; min-width: 0; width: 100%; }
  .pref-inline-input .nox-input { flex: 1; min-width: 0; width: 100%; }
  .wv-advanced summary { cursor: pointer; font-size: 0.8rem; color: var(--text-dim); user-select: none; }
  .wv-advanced summary:hover { color: var(--text); }
  .schicksal-err { font-size: 0.82rem; color: #f87171; background: rgba(248, 113, 113, 0.12); border: 1px solid rgba(248, 113, 113, 0.3); border-radius: 10px; padding: 8px 10px; }
  .schicksal-info { font-size: 0.82rem; color: #fde68a; background: rgba(251, 191, 36, 0.12); border: 1px solid rgba(251, 191, 36, 0.35); border-radius: 10px; padding: 8px 10px; }
  .schicksal-head-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  .schicksal-avatar { width: 34px; height: 34px; border-radius: 50%; object-fit: cover; border: 1px solid var(--accent); flex-shrink: 0; }
  .schicksal-state-badge { font-size: 0.72rem; font-weight: 700; padding: 2px 8px; border-radius: 999px; border: 1px solid var(--outline-variant); color: var(--text-dim); background: var(--surface-container); }
  .schicksal-state-badge.state-connected { color: #4ade80; border-color: rgba(74, 222, 128, 0.4); background: rgba(74, 222, 128, 0.12); }
  .schicksal-state-badge.state-connecting, .schicksal-state-badge.state-awaiting_auth { color: #fbbf24; border-color: rgba(251, 191, 36, 0.4); background: rgba(251, 191, 36, 0.12); }
  .schicksal-state-badge.state-expired, .schicksal-state-badge.state-connection_error { color: #f87171; border-color: rgba(248, 113, 113, 0.4); background: rgba(248, 113, 113, 0.12); }
  .schicksal-2fa-step { display: flex; flex-direction: column; gap: 8px; }
  .device-code-pill { display: inline-flex; align-items: center; gap: 6px; font-size: 0.84rem; padding: 4px 10px; border-radius: 8px; background: var(--surface-container); border: 1px solid var(--outline-variant); color: var(--text); cursor: pointer; }
  .schicksal-login-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 8px; align-items: center; }
</style>
