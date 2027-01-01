<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';
  import { formatCount } from '../lib/pluralize';
  import { renderQrSvg } from '../lib/qrcode';
  import type { SyncOverview } from '../lib/types';
  import Icon from './Icon.svelte';
  import NoxSelect from './ui/NoxSelect.svelte';

  let {
    syncInfo,
    onRefresh,
    onNotify,
  }: {
    syncInfo: SyncOverview | null;
    onRefresh: () => Promise<void> | void;
    onNotify: (msg: string, kind?: 'ok' | 'err') => void;
  } = $props();

  let lanPeers = $state<any[]>([]);
  let scanning = $state(false);
  let showAdvanced = $state(false);
  let showHelp = $state(false);
  let pairHost = $state('');
  let pairPort = $state('49210');
  let pairCode = $state('');
  let pairing = $state(false);
  let quickPairPeer = $state<any | null>(null);
  let quickPairCode = $state('');
  let lastSyncError = $state('');
  let lastSyncSummary = $state<any | null>(null);
  let codeRemainingSec = $state(0);
  let autoScannedOnce = $state(false);
  let snapshots = $state<Array<{ snapshotId: string; fileName: string; sizeBytes: number }>>([]);
  let showSnapshots = $state(false);
  let peerDiffPreview = $state<Record<string, any>>({});

  // Automatic First-Sync Modal (default: Priorizar o celular — Recomendado)
  // 16 granular categories: 15 checked by default + Downloads unchecked!
  let showFirstSyncModal = $state(false);
  let showFirstSyncSummary = $state(false);
  let firstSyncMode = $state<'remote' | 'local' | 'merge'>('remote');
  let syncCats = $state({
    libraryWorks: true,
    libraryCategories: true,
    readingProgress: true,
    animeProgress: true,
    novelProgress: true,
    history: true,
    profileShowcase: true,
    achievementsXp: true,
    appearanceTheme: true,
    accentColors: true,
    readerPrefs: true,
    playerPrefs: true,
    feedSavedSearches: true,
    extensionsRepos: true,
    trackers: true,
    downloads: false,
  });
  // ADENDO 02 §03.2: Explicit individual opt-in toggles for account/integration sync (all OFF by default!)
  let optInAccounts = $state({
    anilist: false,
    mal: false,
    discord: false,
    telegram: false,
  });
  let connectedServicesHint = $state<string[]>([]);
  let firstSyncBusy = $state(false);
  let firstSyncStatus = $state('');
  let autoPromptedForPeer = $state('');
  let estimatedSummary = $state<{ localWorks: number; localProgress: number; localRepos: number; hasBackup: boolean }>({
    localWorks: 0,
    localProgress: 0,
    localRepos: 0,
    hasBackup: false,
  });

  const SYNC_CATEGORY_ITEMS: Array<{ key: keyof typeof syncCats; label: string }> = [
    { key: 'libraryWorks', label: 'Obras da biblioteca' },
    { key: 'libraryCategories', label: 'Categorias e organização' },
    { key: 'readingProgress', label: 'Progresso de mangás' },
    { key: 'animeProgress', label: 'Progresso de animes' },
    { key: 'novelProgress', label: 'Progresso de light novels' },
    { key: 'history', label: 'Histórico de leitura e reprodução' },
    { key: 'profileShowcase', label: 'Perfil, avatar e banner' },
    { key: 'achievementsXp', label: '176 conquistas, XP e ofensiva' },
    { key: 'appearanceTheme', label: 'Aparência e fundo cósmico' },
    { key: 'accentColors', label: 'Cor principal e secundária' },
    { key: 'readerPrefs', label: 'Preferências do leitor' },
    { key: 'playerPrefs', label: 'Preferências do player' },
    { key: 'feedSavedSearches', label: 'Feed e pesquisas salvas' },
    { key: 'extensionsRepos', label: 'Extensões e repositórios' },
    { key: 'trackers', label: 'Rastreadores (sem tokens)' },
    { key: 'downloads', label: 'Downloads (opcional)' },
  ];

  function selectAllSyncCategories() {
    for (const item of SYNC_CATEGORY_ITEMS) {
      syncCats[item.key] = true;
    }
  }

  function resetRecommendedCategories() {
    for (const item of SYNC_CATEGORY_ITEMS) {
      syncCats[item.key] = item.key !== 'downloads';
    }
  }

  function buildSelectionPayload() {
    return {
      library: syncCats.libraryWorks,
      categories: syncCats.libraryCategories,
      progress: syncCats.readingProgress || syncCats.animeProgress || syncCats.novelProgress,
      history: syncCats.history,
      profile_xp: syncCats.profileShowcase || syncCats.achievementsXp,
      repos_extensions: syncCats.extensionsRepos,
      preferences:
        syncCats.appearanceTheme ||
        syncCats.accentColors ||
        syncCats.readerPrefs ||
        syncCats.playerPrefs ||
        syncCats.feedSavedSearches,
      source_prefs: syncCats.readerPrefs || syncCats.playerPrefs || syncCats.extensionsRepos,
      trackers: syncCats.trackers,
      media_assets: syncCats.profileShowcase || syncCats.downloads,
      progress_manga: syncCats.readingProgress,
      progress_anime: syncCats.animeProgress,
      progress_novel: syncCats.novelProgress,
      achievements_xp: syncCats.achievementsXp,
      appearance_theme: syncCats.appearanceTheme,
      accent_colors: syncCats.accentColors,
      reader_prefs: syncCats.readerPrefs,
      player_prefs: syncCats.playerPrefs,
      feed_saved_searches: syncCats.feedSavedSearches,
      downloads: syncCats.downloads,
    };
  }

  const qrSvg = $derived.by(() => {
    const uri = syncInfo?.qrUri || '';
    if (!uri) return null;
    try {
      return renderQrSvg(uri, 3);
    } catch {
      return null;
    }
  });

  async function openSummaryPreview() {
    showFirstSyncSummary = !showFirstSyncSummary;
    if (!showFirstSyncSummary) return;
    const activePeer = syncInfo?.trustedPeers.find((p) => !p.revoked);
    if (activePeer?.deviceId) {
      try {
        const pv = await invoke<any>('nox_sync_preview_diff', { peerId: activePeer.deviceId });
        estimatedSummary = {
          localWorks: Number(pv?.localCounts?.library ?? 0),
          localProgress: Number(pv?.localCounts?.progress ?? 0),
          localRepos: Number(pv?.localCounts?.repos ?? 0),
          hasBackup: Boolean(pv?.hasPreSyncBackup),
        };
      } catch {}
    }
  }

  function openOfficialReconnect(serviceName: string) {
    const lower = serviceName.toLowerCase();
    const target = lower.includes('telegram') ? 'telegram' : 'tracking';
    window.dispatchEvent(new CustomEvent('nox-open-settings-section', { detail: { section: target, service: serviceName } }));
    onNotify(`Abrindo reconexão oficial para ${serviceName} (nenhum token é transferido entre dispositivos).`, 'ok');
  }

  // Sync preferences (non-secret endpoints & automation)
  let syncService = $state<number>(0);
  let webDavUrl = $state('');
  let webDavFolder = $state('');
  let webDavUsername = $state('');
  let syncYomiHost = $state('');
  let s3Endpoint = $state('');
  let s3Region = $state('auto');
  let s3Bucket = $state('');
  let s3ObjectKey = $state('nox/nox_sync.proto');
  let syncOnAppStart = $state(false);
  let syncOnChapterRead = $state(false);
  let lastSyncEtag = $state('');
  let lastPushedHash = $state('');
  let lastSyncTimestamp = $state(0);
  let localDeviceId = $state('');

  async function saveSyncPref(key: string, val: any) {
    try {
      await invoke('set_app_setting', { key, valueJson: JSON.stringify(val) });
      window.dispatchEvent(new CustomEvent('nox-sync-pref-changed', { detail: { key, value: val } }));
    } catch {}
  }

  $effect(() => {
    invoke<Record<string, string>>('get_all_app_settings')
      .then((all) => {
        const g = (k: string) => { try { return all[k] !== undefined ? JSON.parse(all[k]) : undefined; } catch { return undefined; } };
        if (g('sync.service') !== undefined) syncService = Number(g('sync.service')) || 0;
        if (typeof g('sync.webDavUrl') === 'string') webDavUrl = g('sync.webDavUrl');
        if (typeof g('sync.webDavFolder') === 'string') webDavFolder = g('sync.webDavFolder');
        if (typeof g('sync.webDavUsername') === 'string') webDavUsername = g('sync.webDavUsername');
        if (typeof g('sync.syncYomiHost') === 'string') syncYomiHost = g('sync.syncYomiHost');
        if (typeof g('sync.s3Endpoint') === 'string') s3Endpoint = g('sync.s3Endpoint');
        if (typeof g('sync.s3Region') === 'string') s3Region = g('sync.s3Region');
        if (typeof g('sync.s3Bucket') === 'string') s3Bucket = g('sync.s3Bucket');
        if (typeof g('sync.s3ObjectKey') === 'string') s3ObjectKey = g('sync.s3ObjectKey');
        if (g('sync.onAppStart') !== undefined) syncOnAppStart = Boolean(g('sync.onAppStart'));
        if (g('sync.onChapterRead') !== undefined) syncOnChapterRead = Boolean(g('sync.onChapterRead'));
        if (typeof g('sync.lastEtag') === 'string') lastSyncEtag = g('sync.lastEtag');
        if (typeof g('sync.lastPushedHash') === 'string') lastPushedHash = g('sync.lastPushedHash');
        if (g('sync.lastSyncTimestamp') !== undefined) lastSyncTimestamp = Number(g('sync.lastSyncTimestamp')) || 0;
        if (typeof g('sync.deviceId') === 'string') localDeviceId = g('sync.deviceId');
        const hints = g('sync.remote_connected_services_hint');
        if (Array.isArray(hints)) {
          connectedServicesHint = hints.filter((x): x is string => typeof x === 'string' && x.trim().length > 0);
        }
      })
      .catch(() => {});
  });

  // Auto-open mandatory first-sync pop-up when a new trusted peer is paired and not yet synced
  $effect(() => {
    const info = syncInfo;
    if (!info) return;
    if (!autoScannedOnce) {
      autoScannedOnce = true;
      void scanLan(true);
    }
    const activePeers = info.trustedPeers.filter((p) => !p.revoked);
    if (activePeers.length > 0 && info.pendingOutbox === 0 && !info.lastSyncAt) {
      const pid = activePeers[0].deviceId;
      if (autoPromptedForPeer !== pid) {
        autoPromptedForPeer = pid;
        showFirstSyncModal = true;
      }
    }
  });

  // Live pairing code expiry countdown + automatic renewal before it silently expires
  $effect(() => {
    const exp = Number(syncInfo?.pairingExpiresAtMs || 0);
    if (!exp) { codeRemainingSec = 0; return; }
    const tick = () => {
      const left = Math.max(0, Math.ceil((exp - Date.now()) / 1000));
      codeRemainingSec = left;
      if (left === 0 && !pairing) {
        void invoke<SyncOverview>('nox_sync_renew_code').then(() => onRefresh()).catch(() => {});
      }
    };
    tick();
    const id = setInterval(tick, 1000);
    return () => clearInterval(id);
  });

  async function scanLan(silent = false) {
    if (scanning) return;
    scanning = true;
    try {
      const found = await invoke<any[]>('nox_sync_scan_lan').catch(() => []);
      const myId = syncInfo?.deviceId || '';
      lanPeers = found.filter((p) => !myId || p?.deviceId !== myId);
      if (!silent) {
        onNotify(
          lanPeers.length > 0
            ? `${lanPeers.length} ${lanPeers.length === 1 ? 'dispositivo encontrado' : 'dispositivos encontrados'} na rede local.`
            : 'Nenhum dispositivo encontrado no momento. Verifique se ambos estão na mesma rede.',
          'ok'
        );
      }
    } finally {
      scanning = false;
    }
  }

  async function renewCode() {
    await invoke<SyncOverview>('nox_sync_renew_code');
    await onRefresh();
    onNotify('Código de pareamento renovado.', 'ok');
  }

  async function pairByAddress(host: string, port: number, code: string) {
    if (!host.trim() || !code.trim()) {
      onNotify('Informe o endereço e o código de pareamento.', 'err');
      return;
    }
    pairing = true;
    try {
      await invoke('nox_sync_pair_peer', {
        host: host.trim(),
        port: port || 49210,
        code: code.trim(),
      });
      await onRefresh();
      pairCode = '';
      onNotify('Dispositivo conectado! Escolha como deseja fazer a primeira sincronização.', 'ok');
      showFirstSyncModal = true;
    } catch (e) {
      const raw = typeof e === 'string' ? e : 'Não foi possível conectar ao dispositivo.';
      const msg = /Tempo esgotado|timed out/i.test(raw)
        ? `${raw} (No Windows, libere o Project Nox / porta TCP 49210 no Firewall do Windows.)`
        : raw;
      onNotify(msg, 'err');
    } finally {
      pairing = false;
    }
  }

  async function loadSnapshots() {
    snapshots = await invoke<typeof snapshots>('nox_sync_list_snapshots').catch(() => []);
    showSnapshots = true;
  }

  async function confirmFirstSync() {
    firstSyncBusy = true;
    firstSyncStatus = '';
    try {
      const selectedCats = Object.entries(syncCats)
        .filter(([, v]) => v)
        .map(([k]) => k);
      if (selectedCats.length === 0) {
        firstSyncStatus = 'Selecione pelo menos uma categoria para sincronizar.';
        return;
      }
      // Save user preference locally so bilateral confirmation tracks it cleanly
      await invoke('set_app_setting', {
        key: 'sync.categories',
        valueJson: JSON.stringify(selectedCats),
      }).catch(() => {});
      const activePeer = syncInfo?.trustedPeers.find((p) => !p.revoked);
      const res = await invoke<any>('nox_sync_submit_first_choice', {
        localChoice: firstSyncMode,
        remoteChoice: firstSyncMode,
        remotePeerId: activePeer?.deviceId ?? null,
        remotePlatform: activePeer?.platform ?? 'android',
      });
      if (res?.agreed) {
        const label =
          firstSyncMode === 'remote'
            ? 'Priorizar o celular'
            : firstSyncMode === 'local'
              ? 'Priorizar o computador'
              : 'Unificar os dispositivos';
        let extra = '';
        let failed = false;
        if (activePeer?.deviceId) {
          try {
            const exec = await invoke<any>('nox_sync_execute_sync', {
              peerId: activePeer.deviceId,
              selection: buildSelectionPayload(),
            });
            lastSyncSummary = exec;
            failed = Boolean(exec?.partialFailure) || exec?.ok === false;
            lastSyncError = failed ? ((exec?.errors || []).join(' · ') || 'Sincronização incompleta.') : '';
            extra = ` (${exec.sentWorks ?? 0} obras enviadas, ${exec.receivedApplied ?? 0} recebidas, ${exec.mediaReceived ?? 0} mídias recebidas)`;
            window.dispatchEvent(new CustomEvent('nox-sync-applied'));
          } catch (syncErr) {
            failed = true;
            lastSyncError = typeof syncErr === 'string' ? syncErr : 'Falha ao executar sincronização com o dispositivo.';
            extra = ` (Erro: ${lastSyncError})`;
          }
        }
        if (failed) {
          firstSyncStatus = `Sincronização parcial com falha${extra}. Verifique a conexão e tente novamente.`;
          onNotify(lastSyncError || 'Sincronização incompleta.', 'err');
        } else {
          firstSyncStatus = `Tudo pronto! Cópia de segurança criada automaticamente antes de sincronizar (${label})${extra}.`;
          onNotify('Primeira sincronização concluída com segurança.', 'ok');
          setTimeout(() => {
            showFirstSyncModal = false;
            firstSyncStatus = '';
          }, 1200);
        }
        await onRefresh();
      } else {
        firstSyncStatus =
          'Os dois dispositivos escolheram opções diferentes. Escolha a mesma opção nos dois para continuar.';
      }
    } catch (e) {
      firstSyncStatus = typeof e === 'string' ? e : 'Falha ao confirmar sincronização.';
    } finally {
      firstSyncBusy = false;
    }
  }
</script>

<div class="sync-shell">
  <div class="sync-hero card">
    <div class="sync-hero-copy">
      <h3>Sincronização entre celular e computador</h3>
      <p>
        Mantenha sua biblioteca, histórico, progresso, conquistas, aparência e extensões alinhados
        entre Android, Linux e Windows pela sua rede local — sem depender de nuvem.
      </p>
    </div>
    <button type="button" class="icon-btn" title="Como funciona" aria-label="Ajuda" onclick={() => (showHelp = true)}>
      <Icon name="info" size={18} />
    </button>
  </div>

  {#if syncInfo}
    <div class="sync-cards">
      <div class="sync-stat card">
        <span class="sync-label">Código para conectar</span>
        <div style="display:flex;align-items:center;gap:14px;flex-wrap:wrap">
          {#if qrSvg}
            <div
              data-testid="sync-qr-code"
              aria-label="QR Code de pareamento Nox Sync"
              style="width:108px;height:108px;background:#fff;border-radius:10px;padding:4px;flex-shrink:0;display:flex;align-items:center;justify-content:center"
            >
              <svg viewBox={qrSvg.viewBox} width="100%" height="100%" shape-rendering="crispEdges">
                <rect width={qrSvg.size} height={qrSvg.size} fill="#fff" />
                <path d={qrSvg.path} fill="#0a0612" />
              </svg>
            </div>
          {/if}
          <div style="display:flex;flex-direction:column;gap:6px;min-width:0;flex:1">
            <div class="sync-code-row">
              <span class="sync-code">{syncInfo.pairingCode}</span>
              <button
                type="button"
                class="btn btn-ghost btn-sm"
                onclick={() => {
                  navigator.clipboard?.writeText(syncInfo!.pairingCode);
                  onNotify('Código copiado!', 'ok');
                }}
              >Copiar</button>
              <button type="button" class="btn btn-ghost btn-sm" onclick={renewCode} title="Gerar novo código">
                <Icon name="refresh" size={15} />
              </button>
            </div>
            {#if codeRemainingSec > 0}
              <span class="sync-muted" style="font-size:11.5px">Válido por {codeRemainingSec}s (renova automaticamente)</span>
            {/if}
            {#if syncInfo.qrUri}
              <button
                type="button"
                class="btn btn-tonal btn-sm"
                style="align-self:flex-start"
                onclick={() => {
                  navigator.clipboard?.writeText(syncInfo!.qrUri);
                  onNotify('Link do QR Code copiado!', 'ok');
                }}
              >Copiar link QR</button>
            {/if}
            {#if syncInfo.lanIps.length === 0}
              <span class="sync-muted" style="font-size:12px">Nenhuma rede local detectada ainda. Conecte Wi-Fi ou cabo LAN.</span>
            {/if}
          </div>
        </div>
      </div>

      <div class="sync-stat card">
        <span class="sync-label">Status</span>
        <div class="sync-status-main">
          {syncInfo.trustedPeers.filter((p) => !p.revoked).length} {syncInfo.trustedPeers.filter((p) => !p.revoked).length === 1 ? 'dispositivo conectado' : 'dispositivos conectados'}
        </div>
        <span class="sync-muted">
          {#if syncInfo.trustedPeers.filter((p) => !p.revoked).length === 0}
            Nenhum dispositivo conectado ainda
          {:else if lastSyncError}
            Última tentativa com falha: {lastSyncError}
          {:else if syncInfo.pendingOutbox > 0}
            {syncInfo.pendingOutbox} {syncInfo.pendingOutbox === 1 ? 'alteração aguardando envio' : 'alterações aguardando envio'}
          {:else if syncInfo.lastSyncAt}
            Última sincronização concluída sem erros
          {:else}
            Aguardando primeira sincronização
          {/if}
        </span>
      </div>
    </div>

    <div class="sync-actions">
      <button type="button" class="btn btn-primary" onclick={() => scanLan(false)} disabled={scanning}>
        <Icon name="search" size={16} />
        <span>{scanning ? 'Procurando...' : 'Procurar dispositivos próximos'}</span>
      </button>
      <button type="button" class="btn btn-tonal" onclick={() => (showFirstSyncModal = true)}>
        Configurar primeira sincronização
      </button>
      <button type="button" class="btn btn-ghost" onclick={loadSnapshots}>
        Cópias de segurança
      </button>
    </div>

    {#if connectedServicesHint.length > 0}
      <div class="card sync-list" data-testid="sync-reconnect-block">
        <h4>Contas encontradas no outro dispositivo</h4>
        <p class="sync-muted" style="margin:0">
          Por segurança, tokens e senhas nunca são copiados. Reconecte suas contas pelos fluxos oficiais com 1 clique:
        </p>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          {#each connectedServicesHint as svc}
            <button type="button" class="btn btn-tonal btn-sm" onclick={() => openOfficialReconnect(svc)}>
              Reconectar {svc}
            </button>
          {/each}
        </div>
      </div>
    {/if}

    {#if lanPeers.length > 0}
      <div class="card sync-list">
        <h4>Dispositivos encontrados na sua rede</h4>
        {#each lanPeers as peer}
          <div class="sync-row">
            <div>
              <strong>{peer.displayName || 'Project Nox'}</strong>
              <div class="sync-muted">{peer.platform || 'Dispositivo'}</div>
            </div>
            <button
              type="button"
              class="btn btn-accent btn-sm"
              onclick={() => {
                quickPairPeer = peer;
                quickPairCode = '';
                pairHost = peer.host || '';
                pairPort = String(peer.port || 49210);
              }}
            >Conectar</button>
          </div>
        {/each}
        {#if quickPairPeer}
          <div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap;padding:10px;border-radius:10px;background:rgba(var(--primary-rgb, 147, 51, 234),0.12);border:1px solid rgba(var(--primary-rgb, 147, 51, 234),0.45)">
            <span style="font-size:13px;flex:1;min-width:180px">Código exibido em <strong>{quickPairPeer.displayName || 'dispositivo'}</strong>:</span>
            <input class="nox-input" style="max-width:140px;text-transform:uppercase;letter-spacing:0.12em" maxlength="6" placeholder="ABC123" bind:value={quickPairCode} />
            <button type="button" class="btn btn-primary btn-sm" disabled={pairing || quickPairCode.trim().length < 6} onclick={async () => { await pairByAddress(quickPairPeer.host || '', Number(quickPairPeer.port || 49210), quickPairCode); quickPairPeer = null; quickPairCode = ''; }}>Parear</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => { quickPairPeer = null; quickPairCode = ''; }}>Cancelar</button>
          </div>
        {/if}
      </div>
    {/if}

    <div class="card sync-list">
      <h4>Dispositivos conectados</h4>
      {#if syncInfo.trustedPeers.filter((p) => !p.revoked).length === 0}
        <p class="sync-muted" style="margin:0">
          Nenhum dispositivo conectado ainda. Abra a sincronização no outro aparelho e use o código acima.
        </p>
      {:else}
        {#each syncInfo.trustedPeers.filter((p) => !p.revoked) as peer}
          <div class="sync-row">
            <div>
              <strong>{peer.displayName}</strong>
              <div class="sync-muted">{peer.platform}</div>
            </div>
            <div style="display:flex;gap:8px;flex-wrap:wrap">
              <button
                type="button"
                class="btn btn-tonal btn-sm"
                onclick={async () => {
                  try {
                    const prev = await invoke<any>('nox_sync_preview_diff', { peerId: peer.deviceId });
                    peerDiffPreview = { ...peerDiffPreview, [peer.deviceId]: prev };
                    onNotify('Pré-visualização de sincronização atualizada.', 'ok');
                  } catch (e) {
                    onNotify(typeof e === 'string' ? e : 'Falha ao pré-visualizar sincronização.', 'err');
                  }
                }}
              >Pré-visualizar</button>
              <button
                type="button"
                class="btn btn-primary btn-sm"
                onclick={async () => {
                  try {
                    const exec = await invoke<any>('nox_sync_execute_sync', {
                      peerId: peer.deviceId,
                      selection: buildSelectionPayload(),
                    });
                    window.dispatchEvent(new CustomEvent('nox-sync-applied'));
                    await onRefresh();
                    onNotify(`Sincronizado! ${exec.sentWorks ?? 0} enviadas, ${exec.receivedApplied ?? 0} recebidas, ${exec.mediaTransferred ?? 0} mídias.`, 'ok');
                  } catch (e) {
                    onNotify(typeof e === 'string' ? e : 'Dispositivo offline ou indisponível.', 'err');
                  }
                }}
              >Sincronizar agora</button>
              <button
                type="button"
                class="btn btn-danger btn-sm"
                onclick={async () => {
                  await invoke('nox_sync_revoke_peer', { deviceId: peer.deviceId });
                  await onRefresh();
                  onNotify('Dispositivo desconectado.', 'ok');
                }}
              >Desconectar</button>
            </div>
          </div>
          {#if peerDiffPreview[peer.deviceId]}
            {@const pv = peerDiffPreview[peer.deviceId]}
            <div class="sync-muted" style="font-size:12px;padding:6px 10px;border-radius:8px;background:rgba(255,255,255,0.04)">
              Local: {formatCount(pv.localCounts?.library ?? 0, 'obra', 'obras')} · {formatCount(pv.localCounts?.progress ?? 0, 'progresso', 'progressos')} · {formatCount(pv.localCounts?.repos ?? 0, 'repo', 'repos')} ·
              Dif. (só local / só cache): {pv.diff?.worksOnlyInLocal ?? 0}/{pv.diff?.worksOnlyInCachedStore ?? 0} ·
              Pendentes: {pv.pendingOutbox ?? 0} · Rollback disponível: {pv.hasPreSyncBackup ? 'sim' : 'não'}
            </div>
          {/if}
        {/each}
      {/if}
    </div>

    <div class="card sync-advanced">
      <button type="button" class="sync-adv-toggle" onclick={() => (showAdvanced = !showAdvanced)}>
        <span>Conexão manual (avançado)</span>
        <span class="sync-muted">{showAdvanced ? 'Ocultar' : 'Mostrar'}</span>
      </button>
      {#if showAdvanced}
        <div class="sync-adv-body">
          <div class="sync-muted">
            Endereço deste computador na rede:
            <strong>{syncInfo.lanIps[0] ?? '127.0.0.1'}:{syncInfo.listenPort}</strong>
          </div>
          <div class="sync-pair-form">
            <input class="nox-input" placeholder="Endereço IP (ex.: 192.168.1.50)" bind:value={pairHost} />
            <input class="nox-input" placeholder="Porta" bind:value={pairPort} style="max-width:100px" />
            <input class="nox-input" placeholder="Código" bind:value={pairCode} style="max-width:170px" />
            <button
              type="button"
              class="btn btn-accent btn-sm"
              disabled={pairing}
              onclick={() => pairByAddress(pairHost, parseInt(pairPort, 10) || 49210, pairCode)}
            >{pairing ? 'Conectando...' : 'Conectar'}</button>
          </div>
          <div style="margin-top:12px;display:flex;flex-direction:column;gap:8px;font-size:13px">
            <strong style="font-size:12px;opacity:0.8">Automação e provedores alternativos (WebDAV / SyncYomi / S3)</strong>
            <label style="display:flex;align-items:center;justify-content:space-between;gap:8px">
              <span>Sincronizar ao abrir o aplicativo</span>
              <input type="checkbox" checked={syncOnAppStart} onchange={(e) => { syncOnAppStart = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.onAppStart', syncOnAppStart); }} />
            </label>
            <label style="display:flex;align-items:center;justify-content:space-between;gap:8px">
              <span>Sincronizar ao concluir capítulo/episódio</span>
              <input type="checkbox" checked={syncOnChapterRead} onchange={(e) => { syncOnChapterRead = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.onChapterRead', syncOnChapterRead); }} />
            </label>
            <div style="margin-top:8px;padding:10px;border-radius:10px;border:1px solid rgba(var(--primary-rgb, 168, 85, 247),0.28);background:rgba(var(--primary-rgb, 168, 85, 247),0.06);display:flex;flex-direction:column;gap:6px">
              <strong style="font-size:12px">Sincronização opcional de contas e integrações (consentimento explícito)</strong>
              <span class="sync-muted" style="font-size:11px">Desativada por padrão. Senhas em texto puro e sessões TDLib vinculadas ao dispositivo nunca são transferidas — apenas preferências permitidas e atalho de reautorização oficial.</span>
              <label style="display:flex;align-items:center;justify-content:space-between;gap:8px"><span>AniList (preferências e status)</span><input type="checkbox" checked={optInAccounts.anilist} onchange={(e) => { optInAccounts.anilist = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.optInAccount.anilist', optInAccounts.anilist); }} /></label>
              <label style="display:flex;align-items:center;justify-content:space-between;gap:8px"><span>MyAnimeList (preferências e status)</span><input type="checkbox" checked={optInAccounts.mal} onchange={(e) => { optInAccounts.mal = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.optInAccount.mal', optInAccounts.mal); }} /></label>
              <label style="display:flex;align-items:center;justify-content:space-between;gap:8px"><span>Discord RPC (configurações seguras)</span><input type="checkbox" checked={optInAccounts.discord} onchange={(e) => { optInAccounts.discord = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.optInAccount.discord', optInAccounts.discord); }} /></label>
              <label style="display:flex;align-items:center;justify-content:space-between;gap:8px"><span>Telegram Cloud (somente preferências, sem sessão TDLib)</span><input type="checkbox" checked={optInAccounts.telegram} onchange={(e) => { optInAccounts.telegram = (e.currentTarget as HTMLInputElement).checked; saveSyncPref('sync.optInAccount.telegram', optInAccounts.telegram); }} /></label>
            </div>
            <div class="sync-pair-form">
              <NoxSelect
                minWidth="210px"
                value={syncService}
                options={[
                  { value: 0, label: 'Nox Sync Local (LAN)' },
                  { value: 1, label: 'WebDAV' },
                  { value: 2, label: 'SyncYomi' },
                  { value: 3, label: 'S3 Compatível' },
                ]}
                onchange={(v) => { syncService = Number(v); saveSyncPref('sync.service', syncService); }}
              />
              <input class="nox-input" placeholder="ID do dispositivo" value={localDeviceId || syncInfo?.deviceId || ''} onchange={(e) => { localDeviceId = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.deviceId', localDeviceId); }} />
            </div>
            {#if syncService === 1}
              <div class="sync-pair-form">
                <input class="nox-input" placeholder="URL WebDAV" value={webDavUrl} onchange={(e) => { webDavUrl = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.webDavUrl', webDavUrl); }} />
                <input class="nox-input" placeholder="Pasta WebDAV" value={webDavFolder} onchange={(e) => { webDavFolder = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.webDavFolder', webDavFolder); }} />
                <input class="nox-input" placeholder="Usuário WebDAV" value={webDavUsername} onchange={(e) => { webDavUsername = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.webDavUsername', webDavUsername); }} />
              </div>
            {:else if syncService === 2}
              <div class="sync-pair-form">
                <input class="nox-input" placeholder="Host SyncYomi (https://...)" value={syncYomiHost} onchange={(e) => { syncYomiHost = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.syncYomiHost', syncYomiHost); }} />
              </div>
            {:else if syncService === 3}
              <div class="sync-pair-form">
                <input class="nox-input" placeholder="Endpoint S3" value={s3Endpoint} onchange={(e) => { s3Endpoint = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.s3Endpoint', s3Endpoint); }} />
                <input class="nox-input" placeholder="Região S3" style="max-width:120px" value={s3Region} onchange={(e) => { s3Region = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.s3Region', s3Region); }} />
                <input class="nox-input" placeholder="Bucket S3" value={s3Bucket} onchange={(e) => { s3Bucket = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.s3Bucket', s3Bucket); }} />
                <input class="nox-input" placeholder="Objeto S3" value={s3ObjectKey} onchange={(e) => { s3ObjectKey = (e.currentTarget as HTMLInputElement).value; saveSyncPref('sync.s3ObjectKey', s3ObjectKey); }} />
              </div>
            {/if}
            {#if lastSyncEtag || lastPushedHash || lastSyncTimestamp > 0}
              <div class="sync-muted" style="font-size:11px;word-break:break-all">
                {#if lastSyncTimestamp > 0}Último sync: {new Date(lastSyncTimestamp).toLocaleString()} · {/if}
                ETag: {lastSyncEtag || '—'} · Hash: {lastPushedHash || '—'}
              </div>
            {/if}
          </div>
        </div>
      {/if}
    </div>

    {#if showSnapshots}
      <div class="card sync-list">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
          <h4 style="margin:0">Cópias de segurança automáticas</h4>
          <div style="display:flex;gap:8px;flex-wrap:wrap">
            <button
              type="button"
              class="btn btn-tonal btn-sm"
              onclick={async () => {
                try {
                  await invoke('nox_sync_rollback_pre_sync');
                  await onRefresh();
                  onNotify('Última sincronização desfeita via .pre_sync.bak!', 'ok');
                } catch (e) {
                  onNotify(typeof e === 'string' ? e : 'Nenhum backup .pre_sync.bak disponível.', 'err');
                }
              }}
            >Desfazer última sincronização (.pre_sync.bak)</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={() => (showSnapshots = false)}>Fechar</button>
          </div>
        </div>
        {#if snapshots.length === 0}
          <p class="sync-muted" style="margin:0">Nenhuma cópia criada ainda. Uma cópia é salva automaticamente antes da primeira sincronização.</p>
        {:else}
          {#each snapshots as sn}
            <div class="sync-row">
              <span style="font-size:13px">{sn.fileName || sn.snapshotId} · {Math.max(1, Math.round(sn.sizeBytes / 1024))} KB</span>
              <button
                type="button"
                class="btn btn-tonal btn-sm"
                onclick={async () => {
                  await invoke('nox_sync_restore_snapshot', { snapshotId: sn.snapshotId });
                  onNotify('Cópia restaurada com sucesso!', 'ok');
                }}
              >Restaurar</button>
            </div>
          {/each}
        {/if}
      </div>
    {/if}
  {/if}
</div>

{#if showFirstSyncModal}
  <div class="modal-backdrop" role="dialog" aria-modal="true" aria-label="Primeira sincronização">
    <div class="modal-card sync-modal">
      <div style="display:flex;justify-content:space-between;align-items:center;gap:12px">
        <h3 style="margin:0">Como deseja fazer a primeira sincronização?</h3>
        <button type="button" class="icon-btn" onclick={() => (showFirstSyncModal = false)} aria-label="Fechar">
          <Icon name="close" size={18} />
        </button>
      </div>
      <p class="sync-muted" style="margin:0">
        Antes de alterar qualquer dado, o Project Nox cria automaticamente uma cópia de segurança
        para você poder desfazer se precisar.
      </p>

      <div class="sync-mode-grid" role="radiogroup" aria-label="Modo de resolução da primeira sincronização">
        <button type="button" role="radio" aria-checked={firstSyncMode === 'remote'} class="sync-mode" class:active={firstSyncMode === 'remote'} onclick={() => (firstSyncMode = 'remote')}>
          <span class="sync-radio-dot" aria-hidden="true">{firstSyncMode === 'remote' ? '●' : '○'}</span>
          <span class="sync-mode-copy">
            <strong>Priorizar o celular — Recomendado</strong>
            <span>Usa a biblioteca, progresso e configurações do celular como referência principal.</span>
          </span>
        </button>
        <button type="button" role="radio" aria-checked={firstSyncMode === 'local'} class="sync-mode" class:active={firstSyncMode === 'local'} onclick={() => (firstSyncMode = 'local')}>
          <span class="sync-radio-dot" aria-hidden="true">{firstSyncMode === 'local' ? '●' : '○'}</span>
          <span class="sync-mode-copy">
            <strong>Priorizar o computador</strong>
            <span>Mantém os dados deste computador como referência principal para os demais aparelhos.</span>
          </span>
        </button>
        <button type="button" role="radio" aria-checked={firstSyncMode === 'merge'} class="sync-mode" class:active={firstSyncMode === 'merge'} onclick={() => (firstSyncMode = 'merge')}>
          <span class="sync-radio-dot" aria-hidden="true">{firstSyncMode === 'merge' ? '●' : '○'}</span>
          <span class="sync-mode-copy">
            <strong>Unificar os dispositivos</strong>
            <span>Combina obras, histórico e progresso mais recente dos dois lados sem duplicar XP.</span>
          </span>
        </button>
      </div>

      <div class="sync-cats">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
          <div class="sync-label">O que sincronizar ({Object.values(syncCats).filter(Boolean).length}/16)</div>
          <div style="display:flex;gap:6px;flex-wrap:wrap">
            <button type="button" class="btn btn-ghost btn-sm" onclick={selectAllSyncCategories}>Selecionar tudo</button>
            <button type="button" class="btn btn-ghost btn-sm" onclick={resetRecommendedCategories}>Personalizar</button>
            <button type="button" class="btn btn-tonal btn-sm" onclick={openSummaryPreview}>
              {showFirstSyncSummary ? 'Ocultar resumo' : 'Ver resumo'}
            </button>
          </div>
        </div>
        <div class="sync-cat-grid" data-testid="sync-16-checkboxes">
          {#each SYNC_CATEGORY_ITEMS as item (item.key)}
            <label><input type="checkbox" bind:checked={syncCats[item.key]} /> {item.label}</label>
          {/each}
        </div>
      </div>

      {#if showFirstSyncSummary}
        <div class="sync-summary-box" data-testid="sync-first-summary">
          <strong>Resumo antes de sincronizar</strong>
          <div class="sync-muted">
            Origem principal: <strong>{firstSyncMode === 'remote' ? 'Celular' : firstSyncMode === 'local' ? 'Este computador' : 'Mesclar ambos'}</strong> ·
            Categorias ativas: <strong>{Object.values(syncCats).filter(Boolean).length}/16</strong> ·
            Obras locais: <strong>{estimatedSummary.localWorks}</strong> ·
            Progressos: <strong>{estimatedSummary.localProgress}</strong> ·
            Repositórios: <strong>{estimatedSummary.localRepos}</strong>
          </div>
          <div class="sync-muted">
            Backup automático: uma cópia <code>.pre_sync.bak</code> é salva antes de qualquer alteração. Conquistas já desbloqueadas não duplicam XP nem reabrem pop-ups.
          </div>
        </div>
      {/if}

      {#if connectedServicesHint.length > 0}
        <div class="sync-summary-box">
          <strong>Contas encontradas no outro dispositivo</strong>
          <div style="display:flex;gap:6px;flex-wrap:wrap;margin-top:4px">
            {#each connectedServicesHint as svc}
              <button type="button" class="btn btn-tonal btn-sm" onclick={() => openOfficialReconnect(svc)}>
                Reconectar {svc}
              </button>
            {/each}
          </div>
        </div>
      {/if}

      {#if firstSyncStatus}
        <div class="sync-feedback">{firstSyncStatus}</div>
      {/if}

      <div style="display:flex;justify-content:flex-end;gap:10px;flex-wrap:wrap">
        <button type="button" class="btn btn-ghost" onclick={() => (showFirstSyncModal = false)}>Cancelar</button>
        <button type="button" class="btn btn-primary" disabled={firstSyncBusy} onclick={confirmFirstSync}>
          {firstSyncBusy ? 'Criando cópia e confirmando...' : 'Confirmar sincronização'}
        </button>
      </div>
    </div>
  </div>
{/if}

{#if showHelp}
  <div class="modal-backdrop" role="dialog" aria-modal="true">
    <div class="modal-card sync-modal">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <h3 style="margin:0">Como funciona a sincronização</h3>
        <button type="button" class="icon-btn" onclick={() => (showHelp = false)}><Icon name="close" size={18} /></button>
      </div>
      <p class="sync-muted" style="margin:0;line-height:1.6">
        Conecte o Project Nox do celular e do computador na mesma rede local. Tudo é transferido de
        forma direta e criptografada, sem enviar sua biblioteca para servidores externos.
      </p>
      <div style="display:flex;justify-content:flex-end">
        <button type="button" class="btn btn-primary" onclick={() => (showHelp = false)}>Entendi</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .sync-shell {
    width: 100%;
    max-width: var(--page-reading-max-w);
    margin: 0 auto;
    padding-bottom: 132px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .card {
    background: var(--glass-bg, var(--surface-high));
    border: 1px solid var(--glass-border, var(--outline-variant));
    backdrop-filter: blur(var(--glass-blur, 0px));
    -webkit-backdrop-filter: blur(var(--glass-blur, 0px));
    border-radius: 16px;
    padding: 16px 18px;
  }
  :global(.app[data-glass-enabled="false"]) .card {
    background: var(--surface-high);
    border-color: var(--outline-variant);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
  .sync-hero {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 12px;
  }
  .sync-hero h3 {
    margin: 0 0 6px;
    font-size: 18px;
  }
  .sync-hero p {
    margin: 0;
    color: var(--text-dim);
    font-size: 13.5px;
    line-height: 1.5;
  }
  .sync-cards {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
    gap: 12px;
  }
  .sync-stat {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .sync-label {
    font-size: 12px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.05em;
    color: var(--text-dim);
  }
  .sync-code-row {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .sync-code {
    font-size: 26px;
    font-weight: 800;
    letter-spacing: 0.14em;
    color: var(--accent);
  }
  .sync-status-main {
    font-size: 18px;
    font-weight: 700;
  }
  .sync-muted {
    font-size: 12.5px;
    color: var(--text-dim);
  }
  .sync-actions {
    display: flex;
    gap: 10px;
    flex-wrap: wrap;
    align-items: center;
  }
  .sync-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .sync-list h4 {
    margin: 0;
    font-size: 14px;
  }
  .sync-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 10px;
    padding: 8px 0;
    border-top: 1px solid var(--outline-variant);
  }
  .sync-adv-toggle {
    width: 100%;
    background: transparent;
    border: none;
    color: var(--text);
    font-weight: 600;
    font-size: 13.5px;
    display: flex;
    justify-content: space-between;
    cursor: pointer;
    padding: 2px 0;
  }
  .sync-adv-body {
    margin-top: 12px;
    padding-top: 12px;
    border-top: 1px solid var(--outline-variant);
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .sync-pair-form {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
    align-items: center;
  }
  .sync-modal {
    width: min(760px, 95vw);
    max-height: 92vh;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 18px 20px;
  }
  .sync-mode-grid {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }
  .sync-mode {
    text-align: left;
    padding: 9px 11px;
    border-radius: 11px;
    background: var(--surface-highest);
    border: 1.5px solid var(--outline-variant);
    color: var(--text);
    cursor: pointer;
    display: flex;
    flex-direction: row;
    align-items: flex-start;
    gap: 8px;
    font-size: 12px;
  }
  .sync-radio-dot {
    font-size: 18px;
    line-height: 1.1;
    color: var(--text-dim);
    flex-shrink: 0;
  }
  .sync-mode.active .sync-radio-dot {
    color: var(--accent);
  }
  .sync-mode-copy {
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .sync-mode.active {
    border-color: var(--accent);
    background: color-mix(in srgb, var(--accent) 12%, var(--surface-highest));
  }
  .sync-mode span {
    font-size: 12.5px;
    color: var(--text-dim);
  }
  .sync-cats {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .sync-cat-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
    gap: 5px 10px;
    font-size: 12px;
  }
  .sync-cat-grid label {
    display: flex;
    align-items: center;
    gap: 8px;
    cursor: pointer;
  }
  .sync-feedback {
    font-size: 13px;
    color: var(--accent);
    padding: 8px 12px;
    border-radius: 10px;
    background: var(--surface-highest);
  }
  .sync-summary-box {
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: 12.5px;
    padding: 10px 12px;
    border-radius: 10px;
    border: 1px solid rgba(var(--accent-rgb, 251, 191, 36), 0.35);
    background: rgba(var(--accent-rgb, 251, 191, 36), 0.08);
  }
</style>
