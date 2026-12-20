# RELATÓRIO FINAL — AUDITORIA RIGOROSA E FECHAMENTO REAL (RODADA 05.4) — PROJECT NOX

- **Branch local:** `feat/rodada-05.3-local`
- **Commit base da auditoria:** `ecbfb36`
- **Commit 1 (código, testes e polimento visual):** `d02351b` (`d02351bcf0b52dfaccdabdf3649e156262ae57c5`)
- **Escopo estrito:** `project-nox-app` e `i18n` (repositório `project-nox-requests` completamente ignorado)
- **Publicação remota:** **ZERO** (`git push`, PR, tags, releases e comentários no GitHub não executados)
- **Dispositivo de validação:** exclusivamente emulador `emulator-5556` (`nox_test_api35`, Android 15 / API 35); aparelho físico `0077306826` intacto e não acessado
- **Segurança de credenciais:** `ZERO_TOKEN_LEAKS_CONFIRMED` — nenhum token, hash de API, telefone, handle pessoal ou nome de exibição de grupo privado consta em código, commits, logs ou neste relatório

---

## 1. Resumo Executivo

| Eixo | Status | Evidência principal |
| :--- | :--- | :--- |
| **1. OCR Real Sem Delegação** | **APROVADO (com 2 ressalvas menores honestas)** | 40 páginas reais / 11 capítulos / 10 obras (`stageA`, `stageD`, `stageE`), 100% paridade `dl == live`, inspeção visual direta pelo agente principal via `read_file` |
| **2. Fluidez Webtoon em Tempo Real** | **APROVADO (ganho real medido)** | `BALANCED`: janky `35.29% → 27.27%` (`-8.02 pp`), `p90` `-36%`, `flowBTotalMs` `-22.8%`; `MAX_PERFORMANCE`: janky `42.19% → 30.43%` (`-11.76 pp`), `p95` `-11%` |
| **3. Telegram Real no App + Telethon/MCP + Bot API** | **APROVADO (com 2 bugs reais corrigidos + notas de escala)** | Teste real TDLib dentro de `org.projectnox.nox.dev` contra `-1002084353799`: **758 obras**, **757/758 capas**, **676/758 sinopses**, **504/758 tags**, **5.830 arquivos**, `getPopularManga` em `15ms`; Bot API validada em `-1006064564688` |
| **4. Identidade Visual Roxo & Amarelo (LTR + Árabe RTL)** | **APROVADO** | 8 arquivos centrais refinados; capturas LTR e Árabe RTL inspecionadas diretamente sem cortes nem perda de legibilidade |
| **5. Perfil / Showcase Desacoplado do Site** | **APROVADO** | Card "Conta Oficial Project Nox", `NoxSiteAccountManager` e botão "Import from site" removidos de `NoxShowcaseScreen.kt`; 100% perfil/showcase local em LTR e RTL |
| **6. Reauditoria Prática (`#76`, `#77`, `#78`, CBZ/RAW)** | **APROVADO** | `#76` (3 toggles + History único em More), `#77` (painel completo aberto + 6/6 prefs zerados após `Reset`), `#78` (`dexdump` confirma `HttpException.getCode()I` no APK `preview`), CBZ/RAW pop-up + `stageC` OK (`59.158s`) |
| **7. Gate Unitário (4 módulos)** | **1.003 / 1.004 (1 falha externa Cloudflare)** | `:domain` 75/75, `:core:common` 3/3, `:app` 925/926 (`I18nCompletenessTest` 2/2, `OcrRootCauseFixesTest` 7/7, 7 suítes `SpeechBubble*` verdes). Única falha: desafio WAF HTML 403 do Cloudflare em teste de rede não-mockado |
| **8. 5 APKs `preview` + Clean Install** | **APROVADO** | 5 APKs gerados e validados com `.sha256` em `/home/awerkori/Downloads/`; instalação limpa de `org.projectnox.nox.debug` com `ZERO_FATAL_EXCEPTIONS` |
| **9. Limpeza de Sessão TDLib** | **CONFIRMADO** | `pm clear org.projectnox.nox.dev` + `TDLIB_SESSION_WIPED_CONFIRMED` |

---

## 2. Prioridade #1 — OCR Real Sem Delegação

Todas as imagens renderizadas reais (`pulled_v3/`, `cbz_extracted_v3/`) foram abertas e inspecionadas **diretamente pelo agente principal** (sem delegação para subagentes).

### 2.1. Correções de causa raiz aplicadas
- **`app/src/main/java/eu/kanade/translation/presentation/TranslatedPageRenderer.kt`**
  - Corrigido `solidDarkBubble` para exigir `block.balloonDetected &&` (extraídos helpers `shouldUseSolidDarkBubbleErasure` e `shouldUseSolidWhiteBubbleErasure`), eliminando manchas pretas irregulares em textos soltos sobre fundos escuros/estrelados (`me_01_06`, `tbate_13_01`).
  - Priorização de preenchimento sólido BFS em balões brancos sobre patches neurais/TELEA.
  - Adicionado `drawLooseTextBackdropErasure` complementar quando `!block.balloonDetected` e `cleanup.region` não cobre `block.sourceRegion()`, garantindo cobertura total do texto original com padding ampliado.
  - Adicionado `patchBmp.prepareToDraw()` fora da UI thread.
- **`app/src/main/java/eu/kanade/translation/recognizer/MlKitOcrEngine.kt`**
  - Adicionado `mergeSplitOcrFragments()` para reconstruir tokens maiúsculos quebrados pelo PaddleOCR em mangás P&B (`PE OP L E`, `OT H E R`, `HE E`, `SE RVE S`, `RI GH T`, `N O G OIN G`, `TH EY'RE`, `DE AD`, `WR O NG`, `M E AN`), preservando pares válidos (`I AM`, `IN A`, `TO BE`, `GO ON`, `SO I`, `NOT FOR`, `NO WAY`, `OF MY`) e deduplicando `SERVES SERVES → SERVES`.
- **`app/src/main/java/eu/kanade/translation/model/TranslationRecoveryPolicy.kt`**
  - Expandido filtro de watermarks/banners de scanlators (`thunderscans`, `hunderscans`, `demonicscans`, `lagoonscans`, `read at `, `reader that does not support`).
- **`app/src/main/java/eu/kanade/translation/recognizer/SpeechBubbleAnalyzer.kt` e `BalloonTextShaper.kt`**
  - Limitado deslocamento `bodyCenterX/Y` a `±0.25 * source` com guarda de recentralização em `constrainToVisibleBoundary` para evitar colapso em cantos.
  - Protegido `computeVisualCenterXFraction` contra `inscribedRect` reduzido (`< 0.35f`), mantendo faixa `0.36f..0.64f`.
- **`app/src/test/java/eu/kanade/translation/OcrRootCauseFixesTest.kt`**: expandido para **7/7 testes aprovados**.

### 2.2. Execução E2E real (`RealPagesExcellenceAndroidTest`)
- `stageA_realThreeWorksOcrYomotsuAndLiveParity`: **OK (`195.811s`)** — 15/15 páginas reais, incluindo as 5 tiras únicas de *Level Up with the Gods* cap. 169 (`lutg_169_02..06`, cobrindo integralmente a cena ~14/19), 100% `dl == live`.
- `stageB_resizeWidthAndHeightPreservesScrollAnchor`: **OK (`2.031s` na execução pós-código final)**.
- `stageC_cbzExportAndAtomicBakeE2E`: **OK (`59.158s` na execução pós-código final)**.
- `stageD_newDiverseWorksOcrParityAndVisualE2E`: **OK (`88.975s`)** — 10/10 páginas reais (*Kagurabachi* cap. 139 P&B, *TBATE* cap. 255, *Eleceed* cap. 390), 100% `dl == live`.
- `stageE_randomNewChaptersRealOcrParityAndVisualE2E`: **OK (`126.386s`)** — 15/15 páginas reais (*Dandadan* cap. 253, *ORV* cap. 262, *Magic Emperor* cap. 1, *Nano Machine* cap. 338.2) + exportação `.cbz` autônoma sem `.json`.

### 2.3. Resultados visuais confirmados & ressalvas menores honestas
- **Corrigido:** `cbz_extracted_v3/03_me_01_06.webp` (*Magic Emperor*) — mancha preta irregular e vazamento de inglês eliminados; fundo estrelado preservado.
- **Corrigido:** `lutg_169_06_dl_s2.png` — `"ELABORAÇÃO DE ITENS."` amplo e centralizado no lóbulo esquerdo.
- **Corrigido:** `cbz_extracted_v3/01_dandadan_253_07.webp` e `dandadan_253_15_dl_s0.png` — textos legíveis sem fragmentos quebrados.
- **Corrigido:** `tbate_13_01_dl_s1.png` — artefato preto removido preservando o céu estrelado (banner externo `"READ AT EN-THUNDERSCANS.COM"` fica em bloco separado).
- **Corrigido:** `opm_160_04_dl_s0.png` — `"... ELES SÃO TUDO MORTO."`.
- **Ressalvas menores (transparentes, não mascaradas):**
  1. `lutg_169_06_dl_s0.png`: resquício residual fino (~1 px vertical `|`) à esquerda de `"VOCÊ"`.
  2. `opm_160_02_dl_s0` (`"...W-WHY..?!"` → OCR `"SHY.?!"`) e `opm_160_04_dl_s0` (`"BUT I PRAYED."` → OCR `"PRUT I."`): erros de reconhecimento do modelo OCR base em fontes itálicas/estilizadas muito pequenas.

---

## 3. Prioridade #2 — Fluidez Real Webtoon em Tempo Real (Antes vs. Depois)

### 3.1. Otimizações aplicadas
- `WebtoonTranslationOverlayView.kt`: uso de `View.INVISIBLE` em vez de `View.GONE` (draw-only, sem layout pass) + curto-circuito por identidade (`===`).
- `WebtoonPageHolder.kt`: pré-anexação única do `overlayView` no `init`, `refreshLayoutParams()` sem alocação repetida, `refreshHorizontalMargins()` retornando `Boolean`, preservação do `overlayView` anexado em `recycle()`.
- `WebtoonViewer.kt`: removido `adapter.notifyItemChanged(position)` off-screen em `refreshTranslations()`; `recycler.requestLayout()` condicionado a `anyChanged`.
- `LiveReaderTranslator.kt`: workers de prefetch em segundo plano rebaixados para `THREAD_PRIORITY_LOWEST` com yield durante scroll/fling ativo.
- `TranslatedPageRenderer.kt`: `patchBmp.prepareToDraw()` off-UI.

### 3.2. Métricas reais (`dumpsys gfxinfo` em `emulator-5556`, 10 passos de scroll + 3 ticks de `webtoonSidePadding`)

| Perfil | Métrica | Antes (`cdeb803`) | Depois (`d02351b`) | Delta |
| :--- | :--- | :---: | :---: | :---: |
| **`BALANCED`** | Total frames | 68 | 66 | -2 |
| **`BALANCED`** | **Janky frames (%)** | **24 (35.29%)** | **18 (27.27%)** | **-8.02 pp** |
| **`BALANCED`** | p50 | 34 ms | 32 ms | -2 ms |
| **`BALANCED`** | **p90** | **69 ms** | **44 ms** | **-36%** |
| **`BALANCED`** | **p95** | **85 ms** | **65 ms** | **-24%** |
| **`BALANCED`** | p99 | 200 ms | 200 ms | 0 ms |
| **`BALANCED`** | **`flowBTotalMs`** | **16.369 ms** | **12.643 ms** | **-22.8%** |
| **`MAX_PERFORMANCE`** | Total frames | 64 | 69 | +5 |
| **`MAX_PERFORMANCE`** | **Janky frames (%)** | **27 (42.19%)** | **21 (30.43%)** | **-11.76 pp** |
| **`MAX_PERFORMANCE`** | p50 | 32 ms | 32 ms | 0 ms |
| **`MAX_PERFORMANCE`** | p90 | 57 ms | 61 ms | +4 ms |
| **`MAX_PERFORMANCE`** | **p95** | **73 ms** | **65 ms** | **-11%** |
| **`MAX_PERFORMANCE`** | p99 | 200 ms | 300 ms | +100 ms |
| **`MAX_PERFORMANCE`** | `flowBTotalMs` | 11.558 ms | 11.807 ms | +2.2% |

---

## 4. Prioridade #3 — Telegram Real (Dentro do App TDLib + Telethon/MCP + Bot API)

### 4.1. Bugs reais descobertos e corrigidos em `TelegramExtensionManager.kt`
A primeira execução de `TelegramRealChannelAuditAndroidTest` dentro do emulador revelou **dois bugs reais de sessão nova do TDLib**:
1. `resolveChat()` chamava apenas `TdApi.GetChat(chatId)` sem carregar a lista de chats nem criar o chat do supergrupo — retornando `NOT_FOUND` em **3 ms** para `-1002084353799` em sessões recém-autenticadas. **Correção:** passou a reutilizar `resolveChatForCloud(chatId)` com `LoadChats(ChatListMain)` + `LoadChats(ChatListArchive)` + fallback `GetSupergroup` / `CreateSupergroupChat`.
2. `listJoinedChannels()` chamava `TdApi.GetChats(ChatListMain)` sem antes disparar `LoadChats` (nem incluir `ChatListArchive`). **Correção:** passou a carregar Main e Archive antes de listar e deduplicar os IDs.

### 4.2. Validação real dentro do app (`org.projectnox.nox.dev` → `-1002084353799`)
- `authState`: **`Ready`** (`authWaitMs = 500 ms`)
- `joinedChannelsOk`: **`true`** (`86` chats listados, `3` fóruns, canal alvo encontrado)
- `channelIsForum`: **`true`**, `channelStatus`: **`READY`**, `channelErrorDetail`: `""`
- `channelDocsCount`: **`5.830` arquivos indexados**
- `worksCount`: **`758` tópicos de obra reais** (`758/758` com `topicId`)
- **Metadados extraídos automaticamente:**
  - Capas: **`757 / 758` (99.87%)**
  - Sinopses: **`676 / 758` (89.18%)**
  - Tags/gêneros: **`504 / 758` (66.49%)**
- `TelegramSource.getPopularManga(1)`: **`15 ms`** (`extLoad=0ms`, `slice=30/758`, `hasNext=true`)
- **Obra inspecionada (`Red Storm`, `topicId = 46314`):**
  - Capa: `true` (`26.465 bytes`)
  - Sinopse: `true` (`796 chars`)
  - Gêneros (`8`): `Ação`, `Aventura`, `Artes Marciais`, `Drama`, `Fantasia`, `Sobrenatural`, `Shounen`, `AnimaRegina 🐉`
  - Capítulos retornados: **`20` pacotes** (`Capítulos 381–388.5 • 60.2 MB` até `Capítulos 1–20 • 134.1 MB`)
  - `singleTopicRefresh1Ms = 8.570 ms`, `singleTopicRefresh2Ms = 15.076 ms`
- **Telas reais inspecionadas diretamente:**
  - `tg_ext_connected_ltr.png` e `tg_cloud_connected_ltr.png`: sessão pessoal TDLib compartilhada entre Extensão e Cloud confirmada visualmente.
  - `tg_ext_manager_connected_ltr.png`: `My Channels (1) | Series (758)`, `758 series • 5839 files`, aviso Plug & Play `"All topics sync automatically"`.
  - `tg_browse_works_ltr.png`: grade com capas reais carregadas instantaneamente.
  - `tg_work_details_ltr.png` / `tg_work_details_chapters_ltr.png`: capa, tags, capítulos e botões em Roxo & Amarelo.
- **Notas técnicas honestas de escalabilidade/UI observadas:**
  1. A sincronização inicial completa de **758 tópicos + 757 capas** levou `777.370 ms` (~13 min) sem flood-wait ou crash, mas gravou o catálogo em `SharedPreferences` XML (`5.37 MB`). Recomenda-se futuramente migrar o catálogo da Extensão Telegram para arquivo JSON/SQLite dedicado — o que também explicaria/reduziria o custo de `singleTopicRefresh` (`8.6–15.1 s`).
  2. Em `Red Storm`, a sinopse apareceu duplicada no texto exibido (provavelmente duas mensagens/legendas de abertura idênticas no tópico mescladas sem deduplicação de parágrafo).
  3. O detector sequencial de lacunas do Mihon exibe `"Missing 19 chapters"` entre pacotes agrupados (`381–388.5`, `361–380`, etc.) — comportamento esperado para nomes de pacote com intervalo.

### 4.3. Validação independente Telethon/MCP e Telegram Cloud Bot API
- **Telethon/MCP (`-1002084353799`):** `list_forum_topics_ms = 1426.7 ms` (primeiros 200 tópicos da página), `read_chat_messages(40) = 428.0 ms`, 5 menus identificados.
- **Bot API (`-1006064564688`, via `~/.config/project-nox/secrets/telegram-bot.env`, sanitizado):**
  - `getMe_ok = true`, `bot_is_bot = true`, `getChat_ok = true`, `chat_type = supergroup`, `chat_is_forum = true`, `getChatMember_ok = true`.
  - **Observação honesta:** `bot_member_status = "member"` (`can_manage_topics = null`, `can_post_messages = null`) — o bot de teste atualmente não está promovido a administrador nesse grupo.

---

## 5. Direção de Arte Roxo & Amarelo + Perfil/Showcase Desacoplado

### 5.1. Desacoplamento do Perfil / Showcase (`NoxShowcaseScreen.kt`)
- Removidos integralmente `NoxSiteAccountManager`, `noxSession`, o card `"Conta Oficial Project Nox"` (`NoxShowcaseCloudSection`) e o botão `"Import from site"` no diálogo de edição.
- Tela validada em LTR (`showcase_ltr.png`) e Árabe RTL (`showcase_ar_rtl.png`): 100% focada no perfil e showcase locais (banner, avatar, nome, bio, nível/XP, sequência diária, estatísticas e conquistas).

### 5.2. Equilíbrio Roxo & Amarelo (8 arquivos centrais)
Títulos principais de listas e descrições foram mantidos em branco/cinza-claro para máxima legibilidade, reservando o amarelo (`tertiary` `#FBBF24` no escuro) para hierarquia e estados ativos:
- `HomeScreen.kt`: ícone ativo + rótulo da barra/rail inferior em amarelo sobre pílula roxa (`primaryContainer`); `Badge` de contagem em amarelo (`tertiary`/`onTertiary`).
- `PreferenceGroupHeader.kt`: cabeçalhos de seção de Configurações em amarelo semi-bold no escuro.
- `MoreScreen.kt`: borda sutil amarela no logo Nox, badge de versão `v0.3.7-56` em pílula âmbar/amarela e cabeçalho de grupo em amarelo.
- `MediaFilterChips.kt`: texto amarelo sobre fundo roxo no segmento selecionado.
- `SettingsItems.kt`: `HeadingItem` em amarelo no escuro.
- `Slider.kt`: trilha ativa roxa (`primary`) + polegar amarelo (`tertiary`) no escuro.
- `NoxShowcaseScreen.kt`: barras `LinearProgressIndicator` de XP/conquistas em amarelo sobre trilha roxa translúcida.
- `MangaScreen.kt`: FABs `Start`/`Resume`/`Watch` em roxo com ícone `PlayArrow` amarelo.
- **Validação visual direta:** `library_ltr`, `browse_ltr`, `more_ltr`, `showcase_ltr`, `settings_appearance_ltr`, `nav_visibility_ltr_full`, `reader_levels_panel_top_ltr`, `reader_levels_panel_bottom_ltr`, `tg_browse_works_ltr`, `tg_work_details_ltr`, `library_ar_rtl`, `more_ar_rtl`, `showcase_ar_rtl`, `nav_visibility_ar_rtl` — todos aprovados em LTR e Árabe RTL.

---

## 6. Reauditoria Prática (`#76`, `#77`, `#78`, CBZ/RAW)

- **Issue `#76` (Visibilidade de navegação):**
  - Os 3 toggles (`Hide Light Novels`, `Hide Feed tab`, `Move History to More`) confirmados visualmente sem corte em `nav_visibility_ltr_full.png` e RTL (`nav_visibility_ar_rtl.png`).
  - Título duplicado `"History"` ao abrir pela aba `More` corrigido em `HistoryScreen.kt`, `HistoryTab.kt` e `MoreTab.kt`.
- **Issue `#77` (Levels & Image Processing):**
  - Painel completo aberto em leitor real (`reader_levels_panel_top_ltr.png` e `reader_levels_panel_bottom_ltr.png`) exibindo os 2 cards (`Levels & paper whitening`, `Image processing`), os 6 sliders com trilha roxa e polegar amarelo (`35%`, `40`, `30%`, `60`, `25`, `55`) e o botão `Reset`.
  - Após tocar `Reset` (`reader_levels_after_reset_ltr.png`), todos os 6 prefs foram confirmados em `0` no XML:
    - `pref_levels_white_point = 0`
    - `pref_levels_midtone_gamma = 0`
    - `pref_levels_black_point = 0`
    - `pref_image_sharpening = 0`
    - `pref_image_denoise = 0`
    - `pref_image_adaptive_binarization = 0`
- **Issue `#78` (`HttpException.getCode()I` sob R8 no APK `preview`):**
  - `dexdump` executado diretamente no novo `/home/awerkori/Downloads/app-universal-preview.apk` confirmou:
    `invoke-virtual {v8}, Leu/kanade/tachiyomi/network/HttpException;.getCode:()I // method@dcdf`
- **CBZ/RAW:**
  - Diálogo de aviso validado (`cancel → false`, `confirm → true`, `restore → false`) e `stageC_cbzExportAndAtomicBakeE2E` **OK (`59.158s`)**.

---

## 7. Gate Final de Testes Unitários (4 Módulos)

| Módulo | Suítes | Testes | Falhas | Erros | Ignorados |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `:domain` | 8 | 75 | 0 | 0 | 0 |
| `:source-local` | 0 | 0 | 0 | 0 | 0 |
| `:core:common` | 1 | 3 | 0 | 0 | 0 |
| `:app` | 184 | 926 | 1* | 0 | 0 |
| **TOTAL** | **193** | **1.004** | **1\*** | **0** | **0** |

- Suítes críticas verdes: `I18nCompletenessTest` (2/2, 18 locales), `OcrRootCauseFixesTest` (7/7), todas as 7 suítes `SpeechBubble*RegressionTest` (25/25).
- \*Única falha: `Phase3ProfileAndSiteAuthUnitTest.liveContractSiteLoginDoesNotReturn403OrigemInvalidaWhenCookieJarHasAuthCookie` — teste de rede **externo não-mockado** que recebeu `HTTP/2 403 text/html` com página WAF **`Attention Required! | Cloudflare`** (confirmado via `curl` sem cookies). O teste determinístico com `MockWebServer` (`buildNoxApiClientStripsAuthCookiesAndOriginRefererOnMihonApiOnly`) passou 100%.

---

## 8. 5 APKs `preview` Finais & Instalação Limpa

Gerados por `./gradlew :app:assemblePreview --console=plain` (`PREVIEW_BUILD_RC=0`, 2m 53s) e copiados para `/home/awerkori/Downloads/` com `.sha256` regenerados:

| ABI | Tamanho (bytes) | SHA-256 |
| :--- | :---: | :--- |
| `universal` | `298.783.232` | `6dbda1ff80a930bb0135d656063105b43c78b9fce5a08c73eb0d3c2840c62813` |
| `arm64-v8a` | `114.376.713` | `83ef33b83df71ee898435c8cd6b77946a1c0a2305ecb7bb73093dcd550867ddb` |
| `armeabi-v7a` | `103.495.100` | `2e26b03aee044463af9cd34a68379797663e112b7f96d863572827054e281d4d` |
| `x86` | `121.160.024` | `48d1e2111e71ed20ac0a469bda11d7d19d04b0a60eb817be255d5a17b0ea5772` |
| `x86_64` | `128.012.733` | `4dee05a7367fa74347bdac876a36a0e49b56daf84ce863e153fbdd50dc42350a` |

- **Instalação limpa (`org.projectnox.nox.debug`, `app-universal-preview.apk`):** `Success`, **`ZERO_FATAL_EXCEPTIONS`**, onboarding limpo (`Nox Obsidian Purple`, `Automatic (recommended)`), zero repositórios pré-configurados (`preview_clean_install_ltr.png` inspecionado diretamente).
- **Nota:** pacote `preview` (`org.projectnox.nox.debug`) é não-debugável (`run-as` bloqueado pelo Android, como esperado em build minificado R8).

---

## 9. Limpeza de Segurança & Integridade Final

- Sessão pessoal TDLib removida do emulador (`pm clear org.projectnox.nox.dev` → `ls: files/tdlib_ext_user: No such file or directory` → **`TDLIB_SESSION_WIPED_CONFIRMED`**).
- Fixtures temporárias removidas de `/sdcard/Android/data/org.projectnox.nox.dev/files/` e `/sdcard/NoxStorage/local/AuditLevelsDemo`.
- Varredura de segredos em `git diff`, novo teste instrumentado e neste relatório: **`ZERO_TOKEN_LEAKS_CONFIRMED`**.
- Diretório temporário em SSD `/home/awerkori/.local/share/opencode/nox-workspace/temporarios/rodada-05.4-auditoria/` e logs `/tmp/nox_*.log` removidos após geração deste relatório.
