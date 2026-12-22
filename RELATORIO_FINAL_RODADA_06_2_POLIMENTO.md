# RELATÓRIO FINAL — RODADA 06.2 (Polimento Final, Desempenho Real, Protocolo v2, AMOLED & LivePix)

- **Repositório / Worktree:** `/home/awerkori/.local/share/opencode/nox-workspace/laboratorios/antigravity/project-nox-rodada-05.0`
- **Branch local:** `feat/rodada-06.2-polimento-final` (base: `bb54ee1` / `feat/rodada-06.1-fechamento-definitivo`)
- **Commit 1 (código, i18n e testes):** `f40d316` (`68 files changed, 1566 insertions(+), 587 deletions(-)`)
- **Commit 2 (relatório):** commit local imediatamente posterior a `f40d316`
- **Versão dos APKs `preview`:** `v0.3.7-74` (`versionCode=27`, `targetSdk=36`)
- **Escopo estrito respeitado:**
  - `ZERO_OCR_ENGINE_EDITS` (nenhum arquivo do pipeline OCR/tradução/inpainting/shaper/LiveReader alterado; nenhuma maratona OCR executada).
  - **ZERO** testes de XP na VPS / PostgreSQL executados.
  - **ZERO** `git push`, PR, tag, release ou comentário no GitHub.
  - **ZERO** `pm clear` ou alteração em `org.projectnox.nox` no Motorola Edge 20 (`0077306826`).
  - **ZERO** delegação de `read_file`, diagnóstico ou edição de código a subagentes.
  - `ZERO_TOKEN_LEAKS_CONFIRMED` e `ZERO_SPLIT_REFS`.

---

## 1. Tabela-Resumo Mestre

| Bloco | Status real | Prova principal | Observações / Ressalvas honestas |
|---|---|---|---|
| **Ponto 1 — Lag na troca de abas & otimização cósmica** | **CONCLUÍDO** | Edge 20 `dumpsys gfxinfo`: `p50` `36ms → 16ms` (`-55,6%`), `gpu p50` `7–8ms → 5ms` (idle `3ms`). Emulator 8 taps: **`0,00%` jank legado**, `p50=p90=p95=p99=16ms`, `Slow UI thread: 0`. | No Edge 20 (120 Hz no toque = orçamento `8,34 ms`), o cap de flocos em `60 Hz` (`intervalMs=16L`) reporta `~30–71%` de frames acima do orçamento no `framestats` bruto, embora GPU esteja em `3–5 ms` e `p50=16ms`. |
| **Ponto 2 + Adendo 1 — AMOLED roxo profundo, flocos brancos & `BlendMode.DstIn`** | **CONCLUÍDO** | Inspeção visual direta (`read_file`) de `e20v3_06_manga_details.png`, `e20v3_02..04`, `emuv3_01..04`, `emuv4_01..04`: preto/obsidiana uniforme, zero corte seco na capa, zero tarja preta no chevron `v` da sinopse, flocos pequenos 100% `#FFFFFF`, destaques amarelos preservados. | Nenhuma regressão visual encontrada. |
| **Ponto 3 — Unificação App ⇄ Project Schicksal Protocolo v2 (`v1.6.6`)** | **CONCLUÍDO COM RESSALVA** | 5 arquivos do handoff com `DIFF_LINES=0` vs `protocolo-v2-unificacao-app.patch`; `SchicksalProtocolV2UnitTest` **4/4 PASS**; `v1.6.6` (`versionCode=106006`) instalado no Edge 20 e `Ongoing • Project Schicksal (PT-BR)` visível em `e20v3_06_manga_details.png`. | Ressalva honesta: `e20v3_05_schicksal_browse.png` acabou registrando uma página de capítulo (o usuário tocou na tela durante a captura), e no fechamento o usuário estava ativo no Instagram (`com.instagram.android`), portanto **não** interrompemos a tela para recapturar o banner `PROJECT SCHICKSAL OFICIAL` ao vivo. Nenhum teste de XP na VPS foi executado, conforme solicitado. |
| **Ponto 4 — i18n de `OcrEngineCatalog`/`TranslatorEngineCatalog` (18 locales) + limpeza `app/temporarios/`** | **CONCLUÍDO** | 7 chaves adicionadas nos **18 locales** de `i18n-at`; `OcrCatalogI18nUnitTest` verde; auditoria visual EN LTR (`emuv3_05_en_catalog.png`) e AR RTL (`emuv3_06_ar_catalog.png`) com zero vazamento de PT. `app/temporarios/` removido antes do commit. | Nota técnica: `OcrSupremo500ChaptersStressTest.kt` recria `app/temporarios/rodada-05.6-ocr/stress500_metrics.json` automaticamente toda vez que `:app:testDebugUnitTest` roda (cwd=`app/`). Mantido intacto por trava de não editar testes/OCR. |
| **Adendo 2 — "Apoiar o projeto" (padrão Mihon) exclusivamente LivePix** | **CONCLUÍDO** | `URL_DONATE_LIVEPIX = "https://livepix.gg/projectnox"` em `Constants.kt`; 5 novas chaves + `donationCampaign.paragraph2` atualizados nos **18 locales** de `i18n`; zero Patreon/OpenCollective/`discord.gg/mihon`; `OcrCatalogI18nUnitTest` verde; inspeção visual direta em EN LTR (`emuv4_01_more_en_scrolled.png`, `emuv4_02_support_en.png`) e AR RTL (`emuv4_03_more_ar.png`, `emuv4_03_more_ar_scrolled.png`, `emuv4_04_support_ar.png`), `PREVIEW_FATAL_EXCEPTIONS=0`. | Zero segredos, chaves de API ou webhooks do LivePix no APK ou no diff. |
| **Ponto 5 — Gate unitário, benchmarks `emulator-5556`, `merge-tree` `origin/main` & 5 APKs `preview`** | **CONCLUÍDO** | Gate 5 módulos: **`1.094/1.094` PASS** (`FAIL=0`, `ERR=0`, `SKIP=0`). `Stage1VisualAndJankAndroidTest` **2/2 PASS** e `Rodada057FlingAndZoomStressAndroidTest` **1/1 PASS** (`openMs=0`, `liveCallsOnDownloaded=0`, `overlayCompositionsDuringScroll=0`). 5 APKs `preview` com `onnx=2`, `dexdump_#78=PASS(classes2.dex)` e `sha256sum -c` OK. | Durante `Stage1` e `Fling057`, o daemon Gradle já estava encerrado, mas apps desktop (`fluxer`, `DiscordPTB`, `steamwebhelper`, `firefox`, `umbriel`) mantiveram `loadavg` em `5.30` (pré) e `7.67` (pós). Registrado com transparência. |

---

## 2. Ponto 1 — Lag na Troca de Abas & Ultra-Otimização do Fundo Cósmico

### Causa raiz encontrada
1. `HomeScreen.kt` usava `AnimatedContent` destrutivo ao trocar de aba, desmontando e recompondo `Library`, `Browse`, `History` e `More` a cada toque.
2. `BrowseTab.kt` instanciava `ViewModel`s de todas as mídias mesmo quando inativas, e atualizações do Discord Rich Presence rodavam sem isolamento em `Dispatchers.Default`/gate de aba ativa.
3. `NoxAppBackground.kt` desenhava 4 gradientes Skia sobrepostos em tela cheia (~10,3M pixels sombreados/frame) + ~70 `drawCircle` + `.shadow()` / `tonalElevation` em tempo real nas barras inferiores flutuantes, saturando `eglSwapBuffers` (`16,8 ms`) sob taxa de toque 120 Hz no Edge 20 (`8,34 ms`/frame).

### Alterações aplicadas
- `HomeScreen.kt`: host keep-alive preguiçoso com `.layout {}` customizado (abas inativas pulam measure/place/draw/touch/semantics), `HomeBottomBarOverlay` isolado em `.graphicsLayer {}`, remoção de `.shadow()` em tempo real e `tonalElevation = 0.dp` nas barras flutuantes `NOX`/`TADAMI`, wiring de `onClickSupportUs` no `YokaiOverflowDialog`.
- `BrowseTab.kt`: criação preguiçosa de `viewModel<>()` apenas para a mídia ativa (`feedViewModel` somente se `!hideFeedTab`); Discord Rich Presence em `Dispatchers.Default` com gate `isTabActive`.
- `LibraryTab.kt`: `BackHandler` e `showBottomNav` com gate `isTabActive`; Discord Rich Presence em `Dispatchers.Default`.
- `SourcesTab.kt`, `ExtensionsTab.kt`, `AnimeSourcesTab.kt`, `AnimeExtensionsTab.kt`, `NovelSourcesTab.kt`, `NovelsTab.kt`, `FeedTab.kt`: todos os `BackHandler`s limitados a `LocalTabNavigator.current.current.key == BrowseTab.key`.
- `SourcesViewModel.kt`, `AnimeSourcesViewModel.kt`, `NovelSourcesViewModel.kt`: `.map { it.trim() }.distinctUntilChanged()` + `.flowOn(Dispatchers.Default)`.
- `NoxAppBackground.kt`: pré-assamento (pre-bake) dos 4 gradientes em um único `ImageBitmap` cacheado `128×256` (`FilterQuality.Medium`); isolamento de `NoxCosmicParticlesLayer` / `AmoledStarsParticlesLayer` em `Canvas` folha com `.graphicsLayer {}` e cap de **60 Hz (`intervalMs = 16L`)**.

### Resultados `dumpsys gfxinfo` (Antes vs. Depois)

| Cenário / Dispositivo | Frames | Janky | `p50` | `p90` | `p95` | `p99` | GPU `p50` |
|---|---|---|---|---|---|---|---|
| **Edge 20 ANTES** (`org.projectnox.nox.dev`, swipe+tab) | 537 | 515 (95,90%) | 34 ms | 42 ms | 46 ms | 65 ms | 8 ms |
| **Edge 20 ANTES** (`org.projectnox.nox.debug` v1, 8 taps) | 353 | 341 (96,60%) | 36 ms | 48 ms | 57 ms | 97 ms | 7 ms |
| **Edge 20 DEPOIS v3** (`org.projectnox.nox.debug`, 8 taps) | — | ~30–71%* | **16 ms (-55,6%)** | 34 ms | 40 ms | 53 ms | **5 ms** (idle: **3 ms**) |
| **Emulator `emulator-5556` v3** (8 taps limpos) | 40 | **0 (0,00% legado)** | **16 ms** | **16 ms** | **16 ms** | **16 ms** | 15 ms (`Slow UI thread: 0`) |

*\*Nota técnica sobre 120 Hz no Edge 20:* ao toque, o painel do Motorola Edge 20 sobe de 60 Hz para 120 Hz (orçamento de `8,34 ms`/frame). Como a camada de flocos foi propositalmente limitada a `60 Hz` (`intervalMs = 16L`) para economizar GPU/bateria, o relatório `framestats` bruto de 120 Hz sinaliza frames de `16 ms` como acima de `8,34 ms`, embora a GPU opere em apenas `3–5 ms` e a mediana `p50` tenha caído de `36 ms` para `16 ms` (`-55,6%`).

- **Cold launch (`emulator-5556`):** `1.105 ms` (v3) / `1.159 ms` (build final v4 com Adendo 2).

---

## 3. Ponto 2 + Adendo 1 — AMOLED Roxo Profundo, Flocos Brancos & Cortes Suaves (`DstIn`)

- **Paleta AMOLED obsidiana profunda (`NoxAppBackground.kt`):** fundo quase preto uniforme de ponta a ponta (`0xFF000000`, `0xFF080312`, `0xFF020005`) com brilhos roxos contidos (`0x28581C87`, `0x226B21A8`, `0x22581C87`), eliminando o roxo estourado/lavado.
- **Flocos delicados iguais ao site:** **100% branco (`#FFFFFF`)**, raios pequenos (`0.55–1.45 dp`), halo suave limitado a no máximo 6 flocos próximos. Nenhum floco amarelo ou roxo.
- **Telas de Configurações envolvidas em `NoxAppBackground`:** `SettingsScreen.kt`, `SettingsMainScreen.kt`, `PreferenceScaffold.kt` com `Scaffold`/`AppBar` transparentes quando `bgActive`.
- **`MangaInfoHeader.kt` — eliminação dos dois defeitos visuais do Adendo 1:**
  - **Corte seco horizontal do backdrop da capa:** substituído por `CompositingStrategy.Offscreen` + `BlendMode.DstIn` (dissolve alfa suave sem linha reta).
  - **Tarja preta sólida atrás do chevron `v` da sinopse recolhida:** substituída por fade `BlendMode.DstIn` no texto recolhido + `Box` transparente atrás do ícone `v`.
- **Destaques amarelos preservados:** `Add to library` (coração/texto), FAB de play (triângulo amarelo em botão roxo), badge `v0.3.7-74`, aba ativa na bottom bar, ícones/bordas do LivePix.
- **Auditoria visual direta (`read_file`):**
  - `e20v3_06_manga_details.png` (Edge 20 físico): transição da capa 100% suave, sinopse sem tarja preta atrás do `v`, fundo AMOLED roxo profundo, flocos brancos delicados, destaques amarelos nítidos, `Ongoing • Project Schicksal (PT-BR)`.
  - `e20v3_02_browse.png`, `e20v3_03_more.png`, `e20v3_04_settings.png`, `emuv3_01..04`, `emuv4_01..04`: coerência visual total, logo oficial limpo sem borda amarela artificial em `MoreScreen`.

---

## 4. Ponto 3 — Unificação App ⇄ Project Schicksal Protocolo v2 (`v1.6.6`)

- **Arquivos sincronizados com o handoff oficial (`DIFF_LINES=0` vs `handoff-schicksal-unificacao-v2/protocolo-v2-unificacao-app.patch`):**
  - `app/src/main/java/eu/kanade/domain/nox/NoxSiteAccountManager.kt`
  - `app/src/main/java/eu/kanade/presentation/browse/components/NoxSourceBrandHeader.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/browse/extension/details/SourcePreferencesScreen.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceViewModel.kt`
- **Testes unitários:** `app/src/test/java/eu/kanade/domain/nox/SchicksalProtocolV2UnitTest.kt` (**4/4 PASS**).
- **Verificação no Motorola Edge 20 (`0077306826`):**
  - Extensão `eu.kanade.tachiyomi.extension.pt.projectnox` instalada em **`v1.6.6` (`versionCode=106006`, `minSdk=26`, `targetSdk=37`)**.
  - App `org.projectnox.nox.debug` atualizado silenciosamente (`install -r`, `lastUpdateTime=2026-12-22 04:57:58`, `versionName=0.3.7-74`) sem tocar em `org.projectnox.nox`.
  - `e20v3_06_manga_details.png` comprova obra carregada ao vivo pela fonte `Project Schicksal (PT-BR)` (`Ongoing • Project Schicksal (PT-BR)`).
  - **Ressalva honesta:** `e20v3_05_schicksal_browse.png` acabou registrando uma página aberta do leitor (não o banner do `Browse`), e durante o fechamento o usuário estava usando o Instagram (`com.instagram.android`), motivo pelo qual evitamos interromper a tela para recapturar o banner `PROJECT SCHICKSAL OFICIAL` e `SourcePreferencesScreen`.
- **Restrição cumprida:** **zero** testes de XP na VPS / PostgreSQL ou consultas ao banco da VPS.

---

## 5. Ponto 4 — i18n dos Catálogos OCR/Tradutor (18 Locales) & Limpeza

- **7 novas chaves adicionadas em todos os 18 locales de `i18n-at`:**
  - `ocr_category_local_offline`, `ocr_category_online_api`, `ocr_category_lan_pc`
  - `translator_pricing_local_free`, `translator_pricing_online_free`, `translator_pricing_online_api_key`, `translator_pricing_self_hosted`
- **Wiring:** `localizedOcrCategoryLabel` e `localizedTranslatorPricingSummary` em `SettingsTranslationShared.kt`, conectados em `SettingsTranslationDialogs.kt`.
- **Validação:** `OcrCatalogI18nUnitTest` verde + auditoria visual direta em EN LTR (`emuv3_05_en_catalog.png`, `Not validated`, zero PT) e AR RTL (`emuv3_06_ar_catalog.png`, `غير متحقق منه`, 100% Árabe RTL, zero PT).
- **Limpeza de `app/temporarios/`:** removido antes do Commit 1 e confirmado ausente em `git status`. Nota: o teste existente `app/src/test/java/eu/kanade/translation/OcrSupremo500ChaptersStressTest.kt` (linha 237) recria `app/temporarios/rodada-05.6-ocr/stress500_metrics.json` ao executar `:app:testDebugUnitTest`; não alteramos esse arquivo para respeitar a trava de não mexer no módulo/testes de OCR.

---

## 6. Adendo 2 — "Apoiar o projeto" (Padrão Mihon) Exclusivamente LivePix

- **URL pública oficial (ZERO segredos, tokens ou webhooks):**
  - `core/common/src/main/kotlin/tachiyomi/core/common/Constants.kt`: `const val URL_DONATE_LIVEPIX = "https://livepix.gg/projectnox"`.
  - Confirmada localmente nos repositórios públicos da org (`FUNDING.yml`, `README.md`, `ProjectNox-org.github.io`, `donations.ts`).
- **Remoção total de Patreon / OpenCollective / Discord do Mihon:**
  - `app/src/main/java/mihon/feature/support/SupportUsScreen.kt` reescrito com layout limpo padrão Mihon, fundo `NoxAppBackground` transparente, destaque roxo profundo + amarelo e **exclusivamente LivePix**.
  - Wired em `MoreScreen.kt` (layouts padrão/Komikku/Mihon e `TadamiMoreGroupCard`), `MoreTab.kt`, `YokaiOverflowDialog.kt` e `HomeScreen.kt`.
- **18 locales em `i18n/src/commonMain/moko-resources/*/strings.xml`:**
  - 5 novas chaves (`support_us_livepix_subtitle`, `support_us_intro`, `support_us_donation_platform_livepix`, `support_us_livepix_card_subtitle`, `support_us_free_forever_note`) + `donationCampaign.paragraph2` atualizado para citar exclusivamente LivePix.
- **Testes e auditoria visual direta (`read_file` no `emulator-5556` limpo com APK `preview` final):**
  - `OcrCatalogI18nUnitTest.supportUsUsesExclusiveLivePixUrlAndAll18Locales`: **PASS**.
  - **EN LTR (`emuv4_01_more_en_scrolled.png`, `emuv4_02_support_en.png`):** entrada `Support Us` / `Support Project Nox via LivePix` posicionada entre `Settings` e `About`; tela `Support Us` exibindo apenas `Support via LivePix` (`Fast & direct contribution via LivePix (PIX)`), zero Patreon/OpenCollective.
  - **AR RTL (`emuv4_03_more_ar.png`, `emuv4_03_more_ar_scrolled.png`, `emuv4_04_support_ar.png`):** 100% Árabe RTL (`إدعمنا` / `ادعم Project Nox عبر LivePix` / `الدعم عبر LivePix`), seta de retorno espelhada no topo direito, ícone de link externo à esquerda, zero corte/sobreposição, logo oficial limpo sem borda amarela artificial.
  - `PREVIEW_FATAL_EXCEPTIONS=0` no `logcat`.
- **Scan de segredos no `git diff`:** nenhuma chave, segredo, token ou webhook do LivePix presente; únicas menções a `patreon`/`opencollective` no diff são linhas removidas (`-`).

---

## 7. Ponto 5 — Gates, Benchmarks, `merge-tree` e Entregáveis `preview`

### 7.1. Gate unitário (5 módulos — `UNIT4_RC=0`)
| Módulo | Testes | Falhas | Erros | Ignorados |
|---|---:|---:|---:|---:|
| `:app` | 1.016 | 0 | 0 | 0 |
| `:domain` | 75 | 0 | 0 | 0 |
| `:data` | 0 | 0 | 0 | 0 |
| `:core:common` | 3 | 0 | 0 | 0 |
| `:source-local` | 0 | 0 | 0 | 0 |
| **Total** | **1.094** | **0** | **0** | **0** |

### 7.2. Benchmarks instrumentados pós-Rodada 06.2 (`emulator-5556`, build `--no-daemon`, Gradle daemon encerrado)
- **Condições do host (`uptime` / `/proc/loadavg`):**
  - Pré-benchmark: `load average: 5.30, 4.57, 4.41` (apps desktop ativos: `fluxer` 25,9%, `DiscordPTB` 12,9%, `qemu-system-x86` 11,9%, `steamwebhelper` 9,1%, `firefox` 9,1%, `umbriel` 7,9%; `java`/Gradle = encerrado).
  - Pós-benchmark: `load average: 7.67, 5.29, 4.66`.
- **`Stage1VisualAndJankAndroidTest` (`STAGE1_RC=0`, `OK (2 tests)`, `29.805s`):**
  - `adversarial_summary.json`: `caseA_blocks=2`, `caseB_blocks=1`, `caseC_blocks=6` (todos os 6 blocos traduzidos para PT-BR).
  - `jank_and_cache_metrics.json`:
    - `performanceMode`: `"AUTO"`
    - `totalFrames`: `123`, `jankyFrames`: `23 (18.70%)`
    - `p50=34ms`, `p90=48ms`, `p95=57ms`, `p99=69ms`
    - `liveCachedKeys`: `["0", "1"]`
    - `flowBTotalMs`: `6146`
- **`Rodada057FlingAndZoomStressAndroidTest` (`FLING057_RC=0`, `OK (1 test)`, `9.472s`):**
  - **`offline_22p_fling_scroll_zoom`:** `totalFrames=185`, **`janky=6 (3.24%)`**, `p50=20ms`, `p90=29ms`, `p95=31ms`, `p99=32ms`, `wallMs=3586`, **`openMs=0`**, **`liveCallsOnDownloaded=0`**, **`overlayCompositionsDuringScroll=0`**, `deferredDuringFling=10`, `cancelledOnRecycle=8`.
  - **`live_22p_fling_scroll_zoom`:** `totalFrames=130`, **`janky=10 (7.69%)`**, `p50=31ms`, `p90=34ms`, `p95=42ms`, `p99=48ms`, `wallMs=2721`, `deferredDuringFling=4`, `cancelledOnRecycle=2`.

### 7.3. Verificação somente leitura `origin/main` (`merge-tree`)
- `FETCH_HEAD`: `9d12a38` (`ci(auto-merge): add Snyk status handling and dependabot codeql-action group`).
- Resultado: `MERGE_TREE_RC=1` — **13 arquivos conflitantes**:
  1. `app/src/main/java/eu/kanade/presentation/manga/components/MangaRecommendations.kt`
  2. `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt`
  3. `app/src/main/java/eu/kanade/presentation/more/onboarding/PermissionStep.kt`
  4. `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/DebugInfoScreen.kt`
  5. `app/src/main/java/eu/kanade/presentation/more/settings/screen/player/PlayerSettingsDecoderScreen.kt`
  6. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDiscordScreen.kt`
  7. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsMangaTranslationScreen.kt`
  8. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTelegramCloudScreen.kt`
  9. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTranslationDialogs.kt`
  10. `app/src/main/java/eu/kanade/presentation/reader/appbars/ReaderTopBar.kt`
  11. `app/src/main/java/eu/kanade/presentation/updates/UpdatesScreen.kt`
  12. `app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryTab.kt`
  13. `app/src/main/java/eu/kanade/tachiyomi/ui/profile/NoxShowcaseScreen.kt`

### 7.4. Os 5 APKs `preview` finais (`/home/awerkori/Downloads/`)
Todos verificados com `PREVIEW4_RC=0`, `onnx=2`, `dexdump_#78=PASS(classes2.dex)` e **`sha256sum -c SHA256SUMS_rodada_06_2_preview.sha256`: 5/5 OK**:

| Arquivo | Tamanho | ONNX | `dexdump #78` | SHA-256 |
|---|---:|---:|---|---|
| `app-arm64-v8a-preview.apk` | 109 MB | 2 | `PASS(classes2.dex)` | `6a38e70842a2081bf7b54737a7507c8c523373d61d182df3511651bda26e6d2a` |
| `app-armeabi-v7a-preview.apk` | 98 MB | 2 | `PASS(classes2.dex)` | `d3f78b26acc4f48e8989f341461c7ec7d793e87f7cb488a6422cee2af9f7e8f4` |
| `app-universal-preview.apk` | 285 MB | 2 | `PASS(classes2.dex)` | `2d5484fa5261c2c946772ff0ebff41da24ee522d813248b4398b8f3b7b77b48c` |
| `app-x86-preview.apk` | 115 MB | 2 | `PASS(classes2.dex)` | `fe61434a843615c1a9b2c085f810a4992be5e8566a909712c5d817fbad6aa8a8` |
| `app-x86_64-preview.apk` | 122 MB | 2 | `PASS(classes2.dex)` | `efdcd4f2cef1edf714dea0065c1f03f44197dd18b36b53e7d6af3bdae58b2ed8` |

### 7.5. Higiene, segurança e encerramento
- `ZERO_OCR_ENGINE_EDITS`: confirmado via `git diff --name-only`.
- `ZERO_SPLIT_REFS`: confirmado em `app/src/main/java/eu/kanade/tachiyomi/data/telegram/` (única linha correspondente é o comentário `// Priority 2/3: No silent 18 MB multipart split.`).
- `ZERO_TOKEN_LEAKS_CONFIRMED`: scan do `git diff` limpo; apenas `URL_DONATE_LIVEPIX = "https://livepix.gg/projectnox"` foi adicionado.
- Emulador `emulator-5556` encerrado, temporários do emulador (`/sdcard/ui.xml`, `/sdcard/Download/NoxPreviewTest`, `/sdcard/*.png`, `/sdcard/*.xml`) e do host (`temporarios/rodada-06.2/`, `/tmp/nox062_*`, `app/temporarios/`) removidos.
- Entregáveis em `/home/awerkori/Downloads/` preservados intactos.
