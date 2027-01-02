<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { listen } from '@tauri-apps/api/event';
  import { onMount } from 'svelte';
  import NoxSelect from '../ui/NoxSelect.svelte';

  let {
    t,
    discordShieldNsfw,
    onDiscordShieldChange,
    onNotify,
  }: {
    t: Record<string, string>;
    discordShieldNsfw: boolean;
    onDiscordShieldChange: (v: boolean) => void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  } = $props();

  type LibraryPickItem = {
    stableId: string;
    sourceId: string;
    sourceIdStr?: string;
    url: string;
    title: string;
    contentType?: string;
  };

  let prefs = $state<Record<string, any>>({
    'discord.enabled': false,
    'discord.presenceStyle': 'NOX_SIGNATURE',
    'discord.coverBackdropStyle': 'AMBIENT_BLUR',
    'discord.showManga': true,
    'discord.showAnime': true,
    'discord.showNovel': true,
    'discord.showStreaming': true,
    'discord.showAppNavigation': true,
    'discord.showCover': true,
    'discord.showProgress': true,
    'discord.hideNsfw': true,
    'discord.hideInIncognito': true,
    'discord.freezeTimerOnPause': true,
    'discord.nsfwProtectionMode': 'HIDE_COMPLETELY',
    'discord.customMessage': '',
    'discord.applicationId': '',
    'discord.companionEndpointUrl': '',
    'discord.avatarUrl': '',
    'discord.nsfwWorkOverridesJson': '{}',
    'discord.accountsJson': '[]',
    'discord.showTimestamp': true,
    'discord.showButtons': true,
    'discord.showSource': false,
    'discord.idleText': 'Navegando no Project Nox',
    'discord.useCustomAssets': false,
    'discord.username': '',
    'discord.status': 1,
    'discord.useChapterTitles': false,
    'discord.showTitle': true,
  });

  let ipcStatus = $state<'checking' | 'available' | 'connected' | 'unavailable' | 'error'>('checking');
  let ipcReconnecting = $state(false);
  let ipcUser = $state('');
  let ipcError = $state('');
  let ipcAck = $state(false);
  let ipcTesting = $state(false);
  let oauthConnected = $state(false);
  let oauthAwaiting = $state(false);
  let oauthAuthorizeUrl = $state('');
  let oauthError = $state('');
  let oauthAccount = $state<{ id: string; username: string; globalName: string; avatarUrl: string } | null>(null);
  let customMessageDraft = $state('');
  let idleTextDraft = $state('Navegando no Project Nox');
  let usernameDraft = $state('');
  let appIdDraft = $state('');
  let avatarUrlDraft = $state('');
  let avatarUrlError = $state('');
  let companionUrlDraft = $state('');
  let companionUrlError = $state('');
  let accountsDraft = $state('[]');
  let accountsError = $state('');
  let libraryWorks = $state<LibraryPickItem[]>([]);
  let workFilter = $state('');
  let nsfwOverrides = $state<Record<string, boolean>>({});

  const parsedAccounts = $derived.by(() => {
    try {
      const parsed = JSON.parse(prefs['discord.accountsJson'] || '[]');
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  });

  const validPreviewAvatar = $derived.by(() => {
    const raw = String(prefs['discord.avatarUrl'] || '').trim();
    if (!raw) return '';
    try {
      const u = new URL(raw);
      return u.protocol === 'https:' ? u.toString() : '';
    } catch {
      return '';
    }
  });

  const filteredWorks = $derived.by(() => {
    const q = workFilter.trim().toLowerCase();
    const list = q
      ? libraryWorks.filter((w) => (w.title || '').toLowerCase().includes(q))
      : libraryWorks;
    return list.slice(0, 40);
  });

  const overrideEntries = $derived.by(() =>
    Object.entries(nsfwOverrides).filter(([, v]) => typeof v === 'boolean')
  );

  function workOverrideKey(w: LibraryPickItem): string {
    return `${w.sourceIdStr || w.sourceId || 'local'}:${w.url}`;
  }

  function workOverrideValue(w: LibraryPickItem): string {
    const key = workOverrideKey(w);
    if (nsfwOverrides[key] === true) return 'HIDE';
    if (nsfwOverrides[key] === false) return 'SHOW';
    if (nsfwOverrides[w.title] === true) return 'HIDE';
    if (nsfwOverrides[w.title] === false) return 'SHOW';
    return 'DEFAULT';
  }

  function normalizeNsfwMode(raw: unknown): string {
    const upper = String(raw || '').trim().toUpperCase();
    if (upper === 'MASK_TITLE' || upper === 'BLUR_COVER') return 'MASK_TITLE';
    if (upper === 'SHOW_SAFE_LABEL' || upper === 'GENERIC_STATUS' || upper === 'GENERIC_SAFE') return 'SHOW_SAFE_LABEL';
    return 'HIDE_COMPLETELY';
  }

  function sanitizeCustomMessageInput(raw: string): string {
    return raw.replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 128);
  }

  function validateHttpUrl(raw: string, allowEmpty = true): string | null {
    const trimmed = raw.trim();
    if (!trimmed) return allowEmpty ? '' : 'Informe uma URL válida.';
    try {
      const u = new URL(trimmed);
      if (u.protocol !== 'https:' && u.protocol !== 'http:') {
        return 'Use apenas http:// ou https://.';
      }
      return null;
    } catch {
      return 'URL inválida.';
    }
  }

  async function probeDiscordIpc(sendTestActivity = false) {
    if (sendTestActivity) ipcTesting = true;
    else ipcStatus = 'checking';
    ipcError = '';
    try {
      const appId = String(prefs['discord.applicationId'] || '').trim();
      if (!sendTestActivity) {
        // Read-only handshake/status probe: NEVER clears or overwrites active Discord presence on mount.
        const st = await invoke<{
          ipcAvailable?: boolean;
          ipcConnected?: boolean;
          ipcUser?: string | null;
          ipcError?: string | null;
        }>('discord_ipc_status', { appId: appId || null });
        ipcUser = String(st?.ipcUser || '');
        ipcError = String(st?.ipcError || '');
        if (st?.ipcConnected) ipcStatus = 'connected';
        else if (st?.ipcAvailable) ipcStatus = 'available';
        else if (st?.ipcError) ipcStatus = 'error';
        else ipcStatus = 'unavailable';
        return;
      }
      const res = await invoke<{
        ipcAvailable?: boolean;
        ipcConnected?: boolean;
        ipcAck?: boolean;
        ipcUser?: string | null;
        ipcError?: string | null;
        ipcStatus?: string;
      }>('discord_update_presence', {
        appId,
        payload: {
          state: String(prefs['discord.idleText'] || 'Navegando no Project Nox'),
          details: 'Project Nox Desktop',
          isNsfw: false,
          shieldNsfw: Boolean(prefs['discord.hideNsfw']),
          mediaVerb: 'Navegando',
          showButtons: Boolean(prefs['discord.showButtons']),
          showTimestamp: Boolean(prefs['discord.showTimestamp']),
          startTimestamp: Math.floor(Date.now() / 1000),
        },
      });
      ipcUser = String(res?.ipcUser || '');
      ipcError = String(res?.ipcError || '');
      ipcAck = Boolean(res?.ipcAck);
      if (res?.ipcConnected && res?.ipcAck) {
        ipcStatus = 'connected';
        await save('discord.enabled', true);
        onNotify(ipcUser ? `Presença enviada e confirmada no Discord (@${ipcUser}).` : 'Presença enviada e confirmada pelo Discord.');
      } else if (res?.ipcStatus === 'IPC_ERROR') {
        ipcStatus = 'error';
        onNotify(`Discord recusou a atividade: ${ipcError || 'erro desconhecido'}`, 'err');
      } else if (res?.ipcAvailable) {
        ipcStatus = 'available';
        onNotify('Discord detectado, mas não confirmou o handshake IPC.', 'err');
      } else {
        ipcStatus = 'unavailable';
        onNotify('Abra o aplicativo Discord neste computador e tente novamente.', 'err');
      }
    } catch (e) {
      ipcStatus = 'error';
      ipcError = typeof e === 'string' ? e : 'Falha na comunicação IPC com o Discord.';
      if (sendTestActivity) {
        onNotify(ipcError, 'err');
      }
    } finally {
      ipcTesting = false;
    }
  }

  async function loadOAuthStatus() {
    try {
      const st = await invoke<{ connected: boolean; account?: any }>('discord_oauth_status');
      oauthConnected = Boolean(st?.connected && st?.account);
      oauthAccount = st?.connected && st?.account ? st.account : null;
    } catch {
      oauthConnected = false;
      oauthAccount = null;
    }
  }

  const hasCustomAppId = $derived(/^\d{17,22}$/.test(String(prefs['discord.applicationId'] || '').trim()));

  async function startDiscordOAuth() {
    if (!hasCustomAppId) {
      oauthError = '';
      onNotify('O Rich Presence via IPC local já funciona automaticamente sem OAuth2. Configure um Application ID próprio em Avançado apenas se desejar login OAuth2 pelo navegador.', 'ok');
      return;
    }
    oauthError = '';
    oauthAwaiting = true;
    try {
      const res = await invoke<{ authorizeUrl?: string }>('discord_oauth_start', { appId: String(prefs['discord.applicationId'] || '').trim() });
      oauthAuthorizeUrl = String(res?.authorizeUrl || '');
      onNotify('Autorize o Project Nox no navegador que foi aberto.');
    } catch (e) {
      oauthAwaiting = false;
      oauthAuthorizeUrl = '';
      oauthError = typeof e === 'string' ? e : 'Não foi possível iniciar o login oficial no Discord.';
      onNotify(oauthError, 'err');
    }
  }

  async function reopenDiscordOAuth() {
    if (!oauthAuthorizeUrl) return;
    try {
      await invoke('open_external_url', { url: oauthAuthorizeUrl });
    } catch {
      window.open(oauthAuthorizeUrl, '_blank', 'noopener');
    }
  }

  async function cancelDiscordOAuth() {
    oauthAwaiting = false;
    oauthAuthorizeUrl = '';
    oauthError = '';
    await invoke('discord_oauth_cancel').catch(() => {});
  }

  async function disconnectDiscordOAuth() {
    oauthAwaiting = false;
    oauthError = '';
    await invoke('discord_oauth_disconnect').catch(() => {});
    oauthConnected = false;
    oauthAccount = null;
    onNotify('Conta do Discord desconectada.');
  }

  onMount(() => {
    let unlistenOAuth: (() => void) | null = null;
    const onDiscordStatus = (ev: Event) => {
      const d = (ev as CustomEvent).detail || {};
      ipcReconnecting = Boolean(d.reconnecting);
      if (d.connected) {
        ipcStatus = 'connected';
        ipcAck = Boolean(d.ack);
      } else if (d.reconnecting) {
        ipcAck = false;
      } else if (prefs['discord.enabled'] === false) {
        ipcAck = false;
      }
    };
    window.addEventListener('nox-discord-status', onDiscordStatus);
    listen<{ status: string; connected?: boolean; account?: any; error?: string }>('nox-discord-oauth', (ev) => {
      const p = ev.payload;
      oauthAwaiting = false;
      if (p?.connected && p?.account) {
        oauthConnected = true;
        oauthAccount = p.account;
        oauthError = '';
        if (!prefs['discord.enabled']) {
          void save('discord.enabled', true);
        }
        void probeDiscordIpc(false);
        onNotify(`Conta Discord conectada: @${p.account.username}`);
      } else if (p?.error) {
        oauthError = p.error;
        onNotify(p.error, 'err');
      }
    }).then((u) => { unlistenOAuth = u; }).catch(() => {});
    void (async () => {
    try {
      const [all, lib] = await Promise.all([
        invoke<Record<string, string>>('get_all_app_settings'),
        invoke<LibraryPickItem[]>('list_library').catch(() => [] as LibraryPickItem[]),
      ]);
      libraryWorks = Array.isArray(lib) ? lib : [];
      const next = { ...prefs };
      for (const k of Object.keys(next)) {
        if (all[k] !== undefined) {
          try {
            next[k] = JSON.parse(all[k]);
          } catch {
            if (typeof next[k] === 'string') next[k] = all[k];
          }
        }
      }
      next['discord.nsfwProtectionMode'] = normalizeNsfwMode(next['discord.nsfwProtectionMode']);
      prefs = next;
      customMessageDraft = String(next['discord.customMessage'] || '');
      idleTextDraft = String(next['discord.idleText'] || 'Navegando no Project Nox');
      usernameDraft = String(next['discord.username'] || '');
      appIdDraft = String(next['discord.applicationId'] || '');
      avatarUrlDraft = String(next['discord.avatarUrl'] || '');
      companionUrlDraft = String(next['discord.companionEndpointUrl'] || '');
      accountsDraft =
        typeof next['discord.accountsJson'] === 'string'
          ? next['discord.accountsJson']
          : JSON.stringify(next['discord.accountsJson'] || []);
      try {
        const rawOv = next['discord.nsfwWorkOverridesJson'];
        const parsed = typeof rawOv === 'string' ? JSON.parse(rawOv || '{}') : rawOv;
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
          nsfwOverrides = parsed;
        }
      } catch {
        nsfwOverrides = {};
      }
    } catch {}
    await Promise.all([probeDiscordIpc(false), loadOAuthStatus()]);
    })();
    return () => {
      window.removeEventListener('nox-discord-status', onDiscordStatus);
      if (unlistenOAuth) unlistenOAuth();
    };
  });

  const DEFAULT_DISCORD_PREFS: Record<string, any> = {
    'discord.enabled': false,
    'discord.presenceStyle': 'NOX_SIGNATURE',
    'discord.coverBackdropStyle': 'AMBIENT_BLUR',
    'discord.showManga': true,
    'discord.showAnime': true,
    'discord.showNovel': true,
    'discord.showStreaming': true,
    'discord.showAppNavigation': true,
    'discord.showCover': true,
    'discord.showProgress': true,
    'discord.hideNsfw': true,
    'discord.hideInIncognito': true,
    'discord.freezeTimerOnPause': true,
    'discord.nsfwProtectionMode': 'HIDE_COMPLETELY',
    'discord.customMessage': '',
    'discord.companionEndpointUrl': '',
    'discord.nsfwWorkOverridesJson': '{}',
    'discord.showTimestamp': true,
    'discord.showButtons': true,
    'discord.showSource': false,
    'discord.idleText': 'Navegando no Project Nox',
    'discord.useCustomAssets': false,
    'discord.username': '',
    'discord.status': 1,
    'discord.useChapterTitles': false,
    'discord.showTitle': true,
  };

  let resettingDefaults = $state(false);

  const discordStatusBadge = $derived.by(() => {
    if (oauthAwaiting) return { label: 'Aguardando autorização', tone: 'warn' };
    if (ipcStatus === 'checking') return { label: 'Conectando', tone: 'warn' };
    if (ipcStatus === 'connected' && ipcAck && prefs['discord.enabled']) return { label: 'Atividade publicada', tone: 'ok' };
    if (ipcStatus === 'connected') return { label: 'Conectado', tone: 'ok' };
    if (ipcReconnecting && prefs['discord.enabled']) return { label: 'Reconectando', tone: 'warn' };
    if (oauthError) return { label: 'Erro de autenticação', tone: 'err' };
    if (ipcStatus === 'unavailable' || ipcStatus === 'error') return { label: 'Discord indisponível', tone: 'muted' };
    return { label: 'Desconectado', tone: 'muted' };
  });

  async function restoreDefaults() {
    resettingDefaults = true;
    try {
      // Preserve OAuth account, applicationId, avatarUrl, and accountsJson (Android parity).
      for (const [k, v] of Object.entries(DEFAULT_DISCORD_PREFS)) {
        await save(k, v);
      }
      customMessageDraft = '';
      idleTextDraft = 'Navegando no Project Nox';
      usernameDraft = '';
      companionUrlDraft = '';
      companionUrlError = '';
      nsfwOverrides = {};
      ipcAck = false;
      ipcReconnecting = false;
      onNotify('Preferências do Discord restauradas (conta mantida).');
    } finally {
      resettingDefaults = false;
    }
  }

  async function save(key: string, val: any): Promise<boolean> {
    const prev = prefs[key];
    prefs = { ...prefs, [key]: val };
    try {
      await invoke('set_app_setting', { key, valueJson: JSON.stringify(val) });
      if (key === 'discord.hideNsfw') onDiscordShieldChange(Boolean(val));
      window.dispatchEvent(new CustomEvent('nox-discord-pref-changed', { detail: { key, value: val } }));
      return true;
    } catch (e) {
      prefs = { ...prefs, [key]: prev };
      onNotify(typeof e === 'string' ? e : 'Erro ao salvar preferência do Discord.', 'err');
      return false;
    }
  }

  async function setWorkOverride(key: string, mode: string) {
    const next = { ...nsfwOverrides };
    if (mode === 'HIDE') next[key] = true;
    else if (mode === 'SHOW') next[key] = false;
    else delete next[key];
    nsfwOverrides = next;
    await save('discord.nsfwWorkOverridesJson', JSON.stringify(next));
  }

  async function saveCustomMessage() {
    const clean = sanitizeCustomMessageInput(customMessageDraft);
    customMessageDraft = clean;
    await save('discord.customMessage', clean);
  }

  async function saveAvatarUrl() {
    const trimmed = avatarUrlDraft.trim();
    const err = validateHttpUrl(trimmed, true);
    if (err) {
      avatarUrlError = err;
      onNotify(`Avatar URL inválida: ${err}`, 'err');
      return;
    }
    avatarUrlError = '';
    avatarUrlDraft = trimmed;
    await save('discord.avatarUrl', trimmed);
  }

  async function saveCompanionUrl() {
    const trimmed = companionUrlDraft.trim();
    const err = validateHttpUrl(trimmed, true);
    if (err) {
      companionUrlError = err;
      onNotify(`Companion URL inválida: ${err}`, 'err');
      return;
    }
    companionUrlError = '';
    companionUrlDraft = trimmed;
    await save('discord.companionEndpointUrl', trimmed);
  }

  async function saveAccountsJson() {
    const raw = accountsDraft.trim() || '[]';
    try {
      const parsed = JSON.parse(raw);
      if (!Array.isArray(parsed)) {
        accountsError = 'Informe uma lista válida de contas.';
        onNotify(accountsError, 'err');
        return;
      }
      const normalized = JSON.stringify(parsed);
      accountsError = '';
      accountsDraft = normalized;
      await save('discord.accountsJson', normalized);
    } catch {
      accountsError = 'Lista de contas inválida.';
      onNotify(accountsError, 'err');
    }
  }

  const previewTitle = $derived.by(() => {
    if (prefs['discord.showTitle'] === false) return 'Lendo uma obra';
    return 'Solo Leveling';
  });

  const previewState = $derived.by(() => {
    if (prefs['discord.showProgress'] === false) return String(prefs['discord.idleText'] || 'Navegando no Project Nox');
    return prefs['discord.useChapterTitles'] ? 'Capítulo 110 — O Rei das Sombras' : 'Capítulo 110';
  });
</script>

<div class="surface-card settings-section-card">
  <div class="discord-hero-head">
    <div style="display:flex;align-items:center;gap:10px;min-width:0">
      <span class="discord-brand-badge" aria-hidden="true">
        <svg viewBox="0 0 24 24" width="20" height="20" fill="currentColor"><path d="M20.317 4.37a19.79 19.79 0 0 0-4.885-1.515.074.074 0 0 0-.079.037c-.21.375-.444.864-.608 1.25a18.27 18.27 0 0 0-5.487 0 12.64 12.64 0 0 0-.617-1.25.077.077 0 0 0-.079-.037A19.736 19.736 0 0 0 3.677 4.37a.07.07 0 0 0-.032.027C.533 9.046-.32 13.58.099 18.057a.082.082 0 0 0 .031.057 19.9 19.9 0 0 0 5.993 3.03.078.078 0 0 0 .084-.028c.462-.63.874-1.295 1.226-1.994a.076.076 0 0 0-.041-.106 13.107 13.107 0 0 1-1.872-.892.077.077 0 0 1-.008-.128 10.2 10.2 0 0 0 .372-.292.074.074 0 0 1 .077-.01c3.928 1.793 8.18 1.793 12.062 0a.074.074 0 0 1 .078.01c.12.098.246.198.373.292a.077.077 0 0 1-.006.127 12.299 12.299 0 0 1-1.873.892.077.077 0 0 0-.041.107c.36.698.772 1.362 1.225 1.993a.076.076 0 0 0 .084.028 19.839 19.839 0 0 0 6.002-3.03.077.077 0 0 0 .032-.054c.5-5.177-.838-9.674-3.549-13.66a.061.061 0 0 0-.031-.028zM8.02 15.33c-1.183 0-2.157-1.085-2.157-2.419 0-1.333.956-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.956 2.418-2.157 2.418zm7.975 0c-1.183 0-2.157-1.085-2.157-2.419 0-1.333.955-2.419 2.157-2.419 1.21 0 2.176 1.096 2.157 2.42 0 1.333-.946 2.418-2.157 2.418z"/></svg>
      </span>
      <span class="pref-title" style="font-size:1rem">Discord Rich Presence</span>
    </div>
    <span class="discord-status-pill tone-{discordStatusBadge.tone}" role="status" data-testid="discord-status-badge">{discordStatusBadge.label}</span>
  </div>
  <!-- Conexão oficial OAuth2 + PKCE (sem client secret, sem raspagem de token) -->
  <div class="pref-row" style="gap:12px;flex-wrap:wrap" data-testid="discord-oauth-card">
    <div style="display:flex;align-items:center;gap:12px;flex:1;min-width:220px">
      {#if oauthConnected && oauthAccount?.avatarUrl}
        <img src={oauthAccount.avatarUrl} alt={oauthAccount.username} style="width:40px;height:40px;border-radius:999px;object-fit:cover;flex-shrink:0" />
      {/if}
      <div class="pref-copy">
        <span class="pref-title">{oauthConnected && oauthAccount ? `Conectado como @${oauthAccount.username}` : 'Conectar ao Discord'}</span>
        <span class="pref-sub">
          {#if oauthConnected && oauthAccount}
            {oauthAccount.globalName || oauthAccount.username} · Login oficial OAuth2 PKCE (token protegido fora de backups e Nox Sync).
          {:else if oauthAwaiting}
            Aguardando aprovação no navegador... Redirect local: 127.0.0.1:49219/discord/callback
          {:else if !hasCustomAppId}
            Não é necessário login OAuth2 para exibir sua atividade: o IPC local conecta automaticamente com o aplicativo Discord aberto. OAuth2 exige um Application ID próprio cadastrado em Avançado.
          {:else}
            Autenticação oficial pelo navegador (OAuth2 + PKCE S256). Nenhuma senha ou token local é coletado.
          {/if}
        </span>
      </div>
    </div>
    <div style="display:flex;gap:8px;flex-wrap:wrap">
      {#if oauthAwaiting}
        {#if oauthAuthorizeUrl}
          <button type="button" class="btn btn-tonal btn-sm" onclick={reopenDiscordOAuth}>Reabrir navegador</button>
        {/if}
        <button type="button" class="btn btn-ghost btn-sm" onclick={cancelDiscordOAuth}>Cancelar</button>
      {:else if oauthConnected}
        <button type="button" class="btn btn-tonal btn-sm" onclick={startDiscordOAuth}>Reconectar</button>
        <button type="button" class="btn btn-ghost btn-sm" onclick={disconnectDiscordOAuth}>Desconectar</button>
      {:else if hasCustomAppId}
        <button type="button" class="btn btn-primary btn-sm" onclick={startDiscordOAuth} data-testid="discord-oauth-connect-btn">
          Conectar ao Discord
        </button>
      {/if}
    </div>
  </div>
  {#if oauthError}
    <div style="font-size:0.82rem;color:#fca5a5;background:rgba(248,113,113,0.12);border:1px solid rgba(248,113,113,0.3);border-radius:10px;padding:8px 10px;margin-bottom:8px">{oauthError}</div>
  {/if}

  <div class="pref-divider"></div>

  <!-- Rich Presence local (IPC separado da conta OAuth2) -->
  <div class="pref-row" style="gap:12px;flex-wrap:wrap" data-testid="discord-ipc-card">
    <div class="pref-copy">
      <span class="pref-title">Discord Rich Presence (IPC local)</span>
      <span class="pref-sub">
        {#if ipcStatus === 'checking'}
          Procurando o aplicativo Discord neste computador...
        {:else if ipcStatus === 'connected'}
          Discord conectado via IPC persistente{ipcUser ? ` (@${ipcUser})` : ''}.{ipcAck ? ' Última presença confirmada (ACK OK).' : ''}{prefs['discord.enabled'] ? ' Sua atividade está ativa.' : ' Ative abaixo para compartilhar.'}
        {:else if ipcStatus === 'available'}
          Socket Discord detectado localmente.{prefs['discord.enabled'] ? ' Clique em Testar presença para confirmar.' : ' Ative abaixo para compartilhar.'}
        {:else if ipcStatus === 'unavailable'}
          Discord não está aberto neste momento. Abra o Discord neste computador para ativar o status.
        {:else}
          {ipcError || 'Não foi possível se comunicar com o Discord local neste momento.'}
        {/if}
      </span>
    </div>
    <div style="display:flex;gap:8px;flex-wrap:wrap">
      <button type="button" class="btn btn-ghost btn-sm" onclick={() => probeDiscordIpc(false)} disabled={ipcTesting}>
        Verificar
      </button>
      <button type="button" class="btn btn-tonal btn-sm" onclick={() => probeDiscordIpc(true)} disabled={ipcTesting}>
        {ipcTesting ? 'Enviando...' : 'Testar presença no Discord'}
      </button>
    </div>
  </div>

  <!-- Pré-visualização ao vivo -->
  <div class="discord-preview" aria-label="Pré-visualização do status no Discord">
    <div class="discord-preview-art">
      {#if prefs['discord.showCover']}
        <span>NOX</span>
      {:else}
        <span style="opacity:0.45">—</span>
      {/if}
    </div>
    <div class="discord-preview-meta">
      <div class="discord-preview-head">
        {#if validPreviewAvatar}
          <img src={validPreviewAvatar} alt="Avatar Discord" class="discord-preview-avatar" />
        {/if}
        <strong>Project Nox</strong>
      </div>
      <div class="discord-preview-line">{previewTitle}</div>
      <div class="discord-preview-sub">{previewState}</div>
      {#if prefs['discord.showTimestamp']}
        <div class="discord-preview-time">00:12 decorrido</div>
      {/if}
    </div>
  </div>

  <div class="pref-divider"></div>

  <div class="pref-row">
    <div class="pref-copy">
      <span class="pref-title">Ativar Discord Rich Presence</span>
      <span class="pref-sub">Mostra automaticamente o que você está lendo ou assistindo</span>
    </div>
    <button role="switch" aria-checked={prefs['discord.enabled']} type="button" aria-label="Ativar Discord Rich Presence" class="nox-switch" class:on={prefs['discord.enabled']} onclick={() => save('discord.enabled', !prefs['discord.enabled'])}></button>
  </div>

  <div class="pref-row">
    <div class="pref-copy">
      <span class="pref-title">{t.nsfwShield}</span>
      <span class="pref-sub">Oculta título e capa de obras +18 no Discord</span>
    </div>
    <button role="switch" aria-checked={discordShieldNsfw} type="button" aria-label={t.nsfwShield} class="nox-switch" class:on={discordShieldNsfw} onclick={() => save('discord.hideNsfw', !discordShieldNsfw)}></button>
  </div>

  <div class="pref-row">
    <div class="pref-copy">
      <span class="pref-title">Modo de proteção +18</span>
      <span class="pref-sub">Escolha como ocultar obras adultas</span>
    </div>
    <NoxSelect
      value={prefs['discord.nsfwProtectionMode']}
      options={[
        { value: 'HIDE_COMPLETELY', label: 'Ocultar completamente' },
        { value: 'MASK_TITLE', label: 'Mascarar título e capa' },
        { value: 'SHOW_SAFE_LABEL', label: 'Rótulo seguro genérico' },
      ]}
      onchange={(v) => save('discord.nsfwProtectionMode', normalizeNsfwMode(v))}
    />
  </div>

  <div class="pref-row">
    <div class="pref-copy">
      <span class="pref-title">Ocultar no modo anônimo</span>
      <span class="pref-sub">Remove sua atividade enquanto o modo anônimo estiver ligado</span>
    </div>
    <button role="switch" aria-checked={prefs['discord.hideInIncognito']} type="button" aria-label="Ocultar no modo anônimo" class="nox-switch" class:on={prefs['discord.hideInIncognito']} onclick={() => save('discord.hideInIncognito', !prefs['discord.hideInIncognito'])}></button>
  </div>

  <div class="pref-divider"></div>

  {#each [
    ['discord.showManga', 'Mostrar leitura de Mangás'],
    ['discord.showAnime', 'Mostrar reprodução de Animes'],
    ['discord.showNovel', 'Mostrar leitura de Light Novels'],
    ['discord.showStreaming', 'Mostrar reprodução de Streaming'],
    ['discord.showAppNavigation', 'Mostrar quando estiver navegando'],
    ['discord.showCover', 'Exibir capa da obra'],
    ['discord.showTitle', 'Exibir título da obra'],
    ['discord.showProgress', 'Exibir capítulo ou episódio atual'],
    ['discord.showTimestamp', 'Exibir tempo decorrido'],
    ['discord.freezeTimerOnPause', 'Pausar temporizador ao pausar vídeo'],
  ] as [key, label]}
    <div class="pref-row">
      <div class="pref-copy"><span class="pref-title">{label}</span></div>
      <button role="switch" aria-checked={prefs[key]} type="button" aria-label={label} class="nox-switch" class:on={prefs[key]} onclick={() => save(key, !prefs[key])}></button>
    </div>
  {/each}

  <div class="pref-divider"></div>

  <!-- Seletor visual de exceções +18 por obra (zero JSON manual) -->
  <div class="discord-overrides">
    <div class="pref-copy" style="margin-bottom:8px">
      <span class="pref-title">Exceções de privacidade por obra</span>
      <span class="pref-sub">Escolha individualmente quais obras da biblioteca ocultar ou sempre exibir</span>
    </div>
    <input
      class="nox-input"
      style="width:100%;margin-bottom:8px"
      bind:value={workFilter}
      placeholder="Buscar obra da biblioteca..."
    />
    {#if filteredWorks.length === 0}
      <div class="pref-sub" style="padding:8px 0">
        {libraryWorks.length === 0 ? 'Adicione obras à biblioteca para configurar exceções.' : 'Nenhuma obra encontrada.'}
      </div>
    {:else}
      <div class="discord-override-list">
        {#each filteredWorks as w (w.stableId)}
          {@const key = workOverrideKey(w)}
          <div class="discord-override-row">
            <span class="discord-override-title">{w.title}</span>
            <NoxSelect
              value={workOverrideValue(w)}
              options={[
                { value: 'DEFAULT', label: 'Padrão' },
                { value: 'HIDE', label: 'Sempre ocultar' },
                { value: 'SHOW', label: 'Sempre exibir' },
              ]}
              onchange={(v) => setWorkOverride(key, String(v))}
            />
          </div>
        {/each}
      </div>
    {/if}
    {#if overrideEntries.length > 0}
      <div class="pref-sub" style="margin-top:8px">
        {overrideEntries.length} exceção(ões) configurada(s).
      </div>
    {/if}
  </div>

  <div class="pref-divider"></div>

  <!-- Opções técnicas e avançadas recolhidas por padrão -->
  <details class="discord-advanced">
    <summary>Configurações avançadas</summary>
    <div style="display:flex;flex-direction:column;gap:10px;padding-top:12px">
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Estilo da presença</span></div>
        <NoxSelect
          value={prefs['discord.presenceStyle']}
          options={[
            { value: 'NOX_SIGNATURE', label: 'Assinatura Nox' },
            { value: 'MINIMAL', label: 'Minimalista' },
            { value: 'DETAILED', label: 'Detalhado' },
          ]}
          onchange={(v) => save('discord.presenceStyle', String(v))}
        />
      </div>

      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Fundo da capa</span></div>
        <NoxSelect
          value={prefs['discord.coverBackdropStyle']}
          options={[
            { value: 'AMBIENT_BLUR', label: 'Desfoque ambiente' },
            { value: 'DARK_SOLID', label: 'Preto sólido' },
            { value: 'PURPLE_GLOW', label: 'Brilho Obsidian Purple' },
          ]}
          onchange={(v) => save('discord.coverBackdropStyle', String(v))}
        />
      </div>

      {#each [
        ['discord.useChapterTitles', 'Usar título completo do capítulo/episódio'],
        ['discord.showButtons', 'Exibir botões do Project Nox'],
        ['discord.showSource', 'Exibir nome da fonte'],
        ['discord.useCustomAssets', 'Usar assets personalizados'],
      ] as [key, label]}
        <div class="pref-row" style="padding:4px 0">
          <div class="pref-copy"><span class="pref-title">{label}</span></div>
          <button role="switch" aria-checked={prefs[key]} type="button" aria-label={label} class="nox-switch" class:on={prefs[key]} onclick={() => save(key, !prefs[key])}></button>
        </div>
      {/each}

      <label style="font-size:13px;color:var(--text-dim)">Mensagem personalizada ({customMessageDraft.length}/128)
        <input class="nox-input" style="width:100%;margin-top:4px" maxlength="128" bind:value={customMessageDraft} placeholder="Opcional (links e menções @everyone são removidos)" onblur={saveCustomMessage} />
      </label>
      <label style="font-size:13px;color:var(--text-dim)">Texto ao navegar
        <input class="nox-input" style="width:100%;margin-top:4px" bind:value={idleTextDraft} onblur={() => save('discord.idleText', idleTextDraft.trim() || 'Navegando no Project Nox')} />
      </label>
      <div class="pref-row" style="padding:4px 0">
        <div class="pref-copy"><span class="pref-title">Status de presença</span></div>
        <NoxSelect
          value={Number(prefs['discord.status'] ?? 1)}
          options={[
            { value: 1, label: 'Online' },
            { value: 0, label: 'Ausente' },
            { value: -1, label: 'Não perturbe' },
          ]}
          onchange={(v) => save('discord.status', Number(v))}
        />
      </div>
      <label style="font-size:13px;color:var(--text-dim)">Nome exibido (opcional)
        <input class="nox-input" style="width:100%;margin-top:4px" bind:value={usernameDraft} placeholder="@usuario" onblur={() => save('discord.username', usernameDraft.trim())} />
      </label>
      <label style="font-size:13px;color:var(--text-dim)">Application ID personalizado (opcional)
        <input class="nox-input" style="width:100%;margin-top:4px" bind:value={appIdDraft} placeholder="Fallback público 962990036020756480" onblur={() => save('discord.applicationId', appIdDraft.trim())} />
        <span style="font-size:11.5px;color:var(--text-dim);display:block;margin-top:3px">Funciona automaticamente com o ID público padrão (962990036020756480) e nome "Project Nox". Preencha apenas se desejar usar um Application ID próprio.</span>
      </label>
      <label style="font-size:13px;color:var(--text-dim)">Avatar URL (opcional)
        <input class="nox-input" style="width:100%;margin-top:4px" bind:value={avatarUrlDraft} placeholder="https://cdn.discordapp.com/avatars/..." onblur={saveAvatarUrl} />
        {#if avatarUrlError}
          <span style="color:var(--danger, #f87171);font-size:12px">{avatarUrlError}</span>
        {/if}
      </label>
      <label style="font-size:13px;color:var(--text-dim)">Endpoint auxiliar (opcional)
        <input class="nox-input" style="width:100%;margin-top:4px" bind:value={companionUrlDraft} placeholder="http://127.0.0.1:..." onblur={saveCompanionUrl} />
        {#if companionUrlError}
          <span style="color:var(--danger, #f87171);font-size:12px">{companionUrlError}</span>
        {/if}
      </label>
      <label style="font-size:13px;color:var(--text-dim)">Perfis locais ({parsedAccounts.length})
        {#if parsedAccounts.length > 0}
          <div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:4px">
            {#each parsedAccounts as acc, idx (acc?.id ?? idx)}
              <span class="chip">{String(acc?.username || acc?.name || acc?.id || `Conta ${idx + 1}`)}</span>
            {/each}
          </div>
        {/if}
        <textarea class="nox-textarea" rows="2" style="width:100%;margin-top:4px" bind:value={accountsDraft} placeholder="[]" onblur={saveAccountsJson}></textarea>
        {#if accountsError}
          <span style="color:var(--danger, #f87171);font-size:12px">{accountsError}</span>
        {/if}
      </label>
    </div>
  </details>

  <div class="pref-divider"></div>

  <div class="pref-row" style="justify-content:space-between;gap:12px;flex-wrap:wrap">
    <div class="pref-copy">
      <span class="pref-title">Restaurar padrões</span>
      <span class="pref-sub">Volta todas as preferências do Discord para os valores originais</span>
    </div>
    <button
      type="button"
      class="btn btn-ghost btn-sm"
      disabled={resettingDefaults}
      onclick={restoreDefaults}
      data-testid="discord-restore-defaults-btn"
    >
      {resettingDefaults ? 'Restaurando...' : 'Restaurar padrões'}
    </button>
  </div>
</div>

<style>
  .discord-hero-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 4px 0 12px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
    margin-bottom: 8px;
    flex-wrap: wrap;
  }
  .discord-brand-badge {
    width: 34px;
    height: 34px;
    border-radius: 10px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    background: rgba(88, 101, 242, 0.22);
    color: #c7d2fe;
    border: 1px solid rgba(88, 101, 242, 0.45);
    flex-shrink: 0;
  }
  .discord-status-pill {
    font-size: 0.74rem;
    font-weight: 700;
    padding: 4px 10px;
    border-radius: 999px;
    border: 1px solid transparent;
    white-space: nowrap;
  }
  .discord-status-pill.tone-ok {
    background: rgba(52, 211, 153, 0.16);
    color: #6ee7b7;
    border-color: rgba(52, 211, 153, 0.35);
  }
  .discord-status-pill.tone-warn {
    background: rgba(251, 191, 36, 0.16);
    color: #fde68a;
    border-color: rgba(251, 191, 36, 0.35);
  }
  .discord-status-pill.tone-err {
    background: rgba(248, 113, 113, 0.16);
    color: #fca5a5;
    border-color: rgba(248, 113, 113, 0.35);
  }
  .discord-status-pill.tone-muted {
    background: rgba(148, 163, 184, 0.14);
    color: var(--text-dim);
    border-color: rgba(148, 163, 184, 0.24);
  }
  .discord-preview {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 14px;
    margin: 10px 0 6px;
    border-radius: 14px;
    background: rgba(15, 10, 28, 0.72);
    border: 1px solid rgba(var(--primary-rgb, 147, 51, 234), 0.28);
  }
  .discord-preview-art {
    width: 54px;
    height: 54px;
    border-radius: 10px;
    background: linear-gradient(145deg, rgba(var(--primary-rgb, 147, 51, 234), 0.52), rgba(30, 15, 52, 0.92));
    display: flex;
    align-items: center;
    justify-content: center;
    font-weight: 800;
    font-size: 0.78rem;
    letter-spacing: 0.08em;
    color: var(--accent, #fbbf24);
    flex-shrink: 0;
  }
  .discord-preview-meta {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .discord-preview-head {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 0.9rem;
  }
  .discord-preview-avatar {
    width: 18px;
    height: 18px;
    border-radius: 999px;
    object-fit: cover;
  }
  .discord-preview-line {
    font-size: 0.84rem;
    color: var(--text);
  }
  .discord-preview-sub,
  .discord-preview-time {
    font-size: 0.76rem;
    color: var(--text-dim);
  }
  .discord-overrides {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .discord-override-list {
    display: flex;
    flex-direction: column;
    gap: 6px;
    max-height: 240px;
    overflow-y: auto;
  }
  .discord-override-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 6px 8px;
    border-radius: 10px;
    background: rgba(255, 255, 255, 0.03);
  }
  .discord-override-title {
    font-size: 0.86rem;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    flex: 1;
  }
  .discord-advanced summary {
    cursor: pointer;
    font-size: 0.88rem;
    font-weight: 650;
    color: var(--text-dim);
    padding: 6px 0;
    user-select: none;
  }
  .discord-advanced summary:hover {
    color: var(--text);
  }
</style>
