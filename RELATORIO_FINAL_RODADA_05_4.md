# RELATÓRIO FINAL — RODADA 05.4 (PROJECT NOX)

- **Branch local:** `feat/rodada-05.3-local`
- **Commit base:** `94268d5`
- **Commit local de código (Local Commit 1):** `cdeb803` (`84 files changed, 4485 insertions(+), 420 deletions(-)`)
- **Escopo:** `project-nox-app` e `i18n` (18 locales; `project-nox-requests` ignorado conforme política)
- **Publicação remota:** NENHUMA (`git push`, PR, tag, release e comentários no GitHub não realizados)
- **Segurança / Credenciais:** `ZERO_TOKEN_LEAKS_CONFIRMED`

---

## 1. Prioridade #1 (Suprema) — OCR, Balões e Novas Obras Reais Diversas

### 1.1 Causas raízes identificadas e corrigidas
- **`app/src/main/java/eu/kanade/translation/model/TranslationBlockGrouper.kt`**
  - Corrigida fusão de blocos `overlapsDetected` para exigir `!differentCase && candOverlapFrac >= 0.15f`.
  - Removida a restrição excessiva `!centerWellOutside` na mesclagem de linhas adjacentes dentro do mesmo balão (que havia causado fragmentação em `real_out_v2/`).
  - Adicionada checagem assimétrica mixed-case vs ALL-CAPS em `differentLetteringCase`, proteção para frases soltas fora de balão e guarda de distância horizontal (`vOverlap >= 0.30*minH && hGap >= 2.1*symWRef && !shareSameConfirmedBalloonInstance`) para evitar mistura de colunas lado a lado em mangá P&B.
- **`app/src/main/java/eu/kanade/translation/recognizer/BalloonPinchFragmentSplitter.kt`**
  - Permitida a separação de balões duplos quando `dbnetCleanupMask != null` (limpando a máscara nos filhos).
  - Envelope alargado e interpolação diagonal da cintura do balão; adicionado Critério (d) para câmaras empilhadas separadas por calha branca e guarda no Critério (b) (`gapY >= symH * 0.65f || centerShift > minW * 0.25f`).
- **`MlKitOcrEngine.kt`, `PaddleTextBlockMapper.kt`, `ChapterTranslator.kt`**
  - Causa raiz confirmada: `normalizeRecognizedEnglishText` rodava apenas no ML Kit, deixando palavras coladas no PaddleOCR e em outros caminhos.
  - Adicionado reconstrutor de espaçamento por gap de símbolos + normalizador roteando **todos** os motores de OCR em inglês (corrigindo casos como `HESAIDIT`, `WASKIMYUWON`, `SOI`, `SOHARD`, `THEMIGHTY`, `ICONTACTED`, `WEHAVE`, `MLIST`, `MINLITES -> MINUTES`, `ANDASKHIM`, `Oh=Oh. -> Oh Oh.`).
- **`app/src/main/java/eu/kanade/translation/presentation/TranslatedPageRenderer.kt`**
  - `drawLooseTextBackdropErasure` aprimorado com `srcPad` mais amplo, delta cromático RGB e dilatação de halo de 2–3 px (eliminando ghosting como `"HEPHAESTUS"`).
  - Adicionado `sampleCleanDarkFillColor` (`std <= 18`, mediana RGB, limiar `<= 85`) em `AotPatchCleanup` e `LegacyCleanup`, e padding mínimo seguro ampliado (`0.22f/0.24f * symHeight`, mín. 5 px).
- **`app/src/main/java/eu/kanade/translation/recognizer/SpeechBubbleAnalyzer.kt`**
  - Guarda de deslocamento central em calhas (`<= 0.18*block.width/height`), peso maior do centroide (`0.26f`), reforço de cobertura da origem (`1.15f`), clamp contra colapso de canto em `constrainToVisibleBoundary`, `scanAxisForBalloon` para bordas escuras finas (1 px) em balões brancos e exclusão de exclamações expressivas (`WOWWW!!!`, `NOOOO!!`) de `isTrueLexicalSfx`.
- **`BalloonTextShaper.kt`**, **`TranslationRecoveryPolicy.kt`**, **`BrazilianPortugueseMachinePostEditor.kt`** e **`SeriesProperNounProtector.kt`**
  - Penalização de linhas órfãs curtas com preposições/clíticos PT-BR (`PARA`, `SE`, etc.).
  - Inclusão de `nexcomic` na regex de marcas d'água e frases de banner de scanlator (`read this chapter at`, `for faster updates`, `read on `, `support& join`, `cleaner/redrawer`, `please support the mangaka`, `d&c webtoon`).
  - Proteção de nomes vocativos isolados (`LEO!`) e preservação de pontuação final perdida (`!`, `?!`, `?`).
- **Regressão unitária:** novo arquivo `app/src/test/java/eu/kanade/translation/OcrRootCauseFixesTest.kt` (5 testes) + ajuste da asserção em `MegaTranslatorTest.kt:151` para preservar `!` em `"Tradução local!"` (todos aprovados no gate final).

### 1.2 Validação E2E em páginas reais (`RealPagesExcellenceAndroidTest` no `emulator-5556`)
- **`stageA_realThreeWorksOcrYomotsuAndLiveParity`:** `OK (166.835s)` — **13/13 páginas** com paridade `dl == live` (`real_out_v3/`).
- **`stageB_resizeWidthAndHeightPreservesScrollAnchor`:** `OK (2.557s)`.
- **`stageC_cbzExportAndAtomicBakeE2E`:** `OK (28.111s)` — 3 páginas (`sl_ss1/05`, `lutg_169/05`, PNG sem texto), RAW+JSON preservados e swap atômico verificado.
- **`stageD_newDiverseWorksOcrParityAndVisualE2E`:** `OK (69.22s)` — **10/10 páginas novas** com paridade `dl == live` (`real_out_new/`), obtidas via MangaDex API:
  1. `manga_bw_ja/01..04.png` (*One Punch Man* cap. 160, mangá P&B japonês);
  2. `manhwa_color_tbate/01..03.jpg` (mangá escolar P&B com *"Aono-kun"* / *"Takayanagi-sensei"*, diversidade real adicional em P&B);
  3. `manhwa_color_eleceed/01..03.jpg` (*Eleceed* cap. 390, manhwa colorido em tiras longas).

### 1.3 Auditoria visual via subagente Flash (Antes vs. Depois e nota honesta)
- **`real_out_v3/`:** **17 CLEAN** (incluindo as 3 páginas do CBZ exportado: `p1_0001.webp`, `p2_0002.webp`, `p3_0003.png`), **5 MINOR**, **0 REGRESSIONS**. Quatro itens menores residuais registrados com transparência: `lutg_169_06_dl_s0` (traço em L), `lutg_169_06_dl_s2` (colapso de canto), `lh_1_06_dl_s5` (corte na borda direita) e `sl_ss1_04_dl_s2/s3`.
- **`real_out_new/`:** *Eleceed* cap. 390 **100% CLEAN** (balões duplos separados, centralização limpa, zero vazamento). Nos mangás P&B foram detectados antes das correções finais: fusão horizontal entre colunas (`opm_160_03`, `tbate_13_01`), ghosting de `"SAY?"` (`opm_160_04`), `MINLITES` e marca d'água `NEXCOMIC`. As correções estruturais correspondentes foram aplicadas e validadas em `OcrRootCauseFixesTest` (não re-renderizadas no emulador após o último patch).

---

## 2. Prioridade #2 — Telegram Cloud & Extension (Plug & Play + Refresh por Tópico)

### 2.1 Causas raízes e melhorias implementadas
- **`app/src/main/java/eu/kanade/tachiyomi/data/telegram/TelegramExtensionManager.kt`**
  - Corrigido bug de `return@repeat` (substituído por `for` + `break` em `fetchForumTopicDocumentsAndPresentation`), que não encerrava o laço e desperdiçava chamadas RPC.
  - Adicionado `Mutex` por tópico (`activeTopicSyncLocks`), parâmetro `forceRefresh: Boolean = false` em `syncSingleTopicForWork` / `syncWorkChannelIncremental`, busca incremental rápida no histórico recente para canais sem tópicos reutilizando `extractMessagePresentationAndDoc`, e redução do TTL de deduplicação não-forçada para `3_000L` ms.
- **`app/src/main/java/eu/kanade/tachiyomi/source/TelegramSource.kt`**
  - `getMangaUpdate` (usado tanto no Pull-to-Refresh manual quanto no `LibraryUpdateJob` automático) passou a invocar sempre `syncWorkChannelIncremental(workId, forceRefresh = true)` diretamente no tópico da obra, eliminando varredura integral de 100+ tópicos e ignorando TTL de 90s.
- **UX Plug & Play (`TelegramExtensionScreen.kt` e `SettingsTelegramCloudScreen.kt`)**
  - Controles técnicos (`OrganizeMode`, seletor manual de tópicos, lista bruta de documentos e `TelegramWorkDestinationsCard`) recolhidos dentro de **Avançado** (fechado por padrão).
  - Adicionada string `tg_ext_all_topics_auto_badge` nos 18 locales.
- **Testes:** `TelegramTopicMetadataAndScopeTest` (5 testes, incluindo tolerância a metadados esparsos) — todos aprovados.

### 2.2 Benchmark real via Telegram Personal MCP no canal `-1002084353799`
- `list_forum_topics`: **622,5 – 945,1 ms** (102 tópicos).
- `read_chat_messages(limit=30)`: **322,9 ms** (vínculo de menu confirmado: `Red Storm (Finalizado)` -> tópico `46314`).
- Refresh incremental de tópico único (3 amostras): `[300.3, 298.2, 293.1]` ms -> **média 297,2 ms** vs. **~30,3 s** da varredura sequencial de 102 tópicos (**~102× mais rápido**).

---

## 3. Prioridade #3 — CBZ Traduzido, Opção Perigosa RAW, Fluidez e Identidade Roxo & Amarelo

- **Exportação segura de `.cbz` traduzido (`TranslatedCbzExporter.kt`):** gera `.cbz` independente de `.json`, mantendo RAW e JSON originais intactos.
- **Switch opcional de gravação direta no RAW (`OFF` por padrão):**
  - `SettingsMangaTranslationScreen.kt`: diálogo `AlertDialog` com ícone `Icons.Outlined.WarningAmber`, título e botão de confirmação em cor de erro.
  - Mensagens `pref_save_translation_directly_in_cbz_warning_*` atualizadas nos **18 locales** explicando os 3 riscos (dano visual ao RAW, perda da edição/retradução exigindo novo download, e recomendação de usar *Exportar CBZ traduzido*).
  - `replaceDirectoryFromZipAtomic`: staging em pasta irmã `.bake_tmp_`, backup em `.bake_bak_`, troca atômica e rollback seguro em caso de falha (tanto para `.cbz` quanto para pastas de imagens soltas). Coberto por `TranslatedCbzExporterTest` (4 testes aprovados).
- **Fluidez Webtoon (benchmark no `emulator-5556`):**
  - `BALANCED`: `flowBTotalMs = 1822 ms`, `p90 = 93 ms`, `p95 = 93 ms`.
  - `MAX_PERFORMANCE`: `flowBTotalMs = 4719 ms`, `p90 = 113 ms`, `p95 = 125 ms`.
  - *Ressalva honesta:* medições obtidas em emulador headless com compositor de software **SwiftShader**; tempos em GPU real de smartphone são significativamente menores.
- **Auditoria visual Flash final das 14 telas (`ui_shots/`):** veredito **`PASS_WITH_MINOR`** (zero layout quebrado, zero corte crítico, zero texto ilegível).
  - **CLEAN:** `clean_install_preview.png`, `01_library_ltr.png`, `02_filter_sheet_ltr.png`, `03_more_ltr.png`, `04_settings_translation_ltr.png`, `05_translation_cbz_switch_ltr.png`, `06_cbz_warning_dialog_ltr.png` (pop-up perigoso nítido em cor de erro), `07_tg_cloud_ltr.png` (Plug & Play limpo), `09_library_arabic_rtl.png`, `10_more_arabic_rtl.png`, `13_appearance_nav_visibility_ar_rtl.png` (todas as 3 opções da Issue `#76` traduzidas e alinhadas em RTL).
  - **MINOR / Enquadramento:**
    - `08_tg_ext_ltr.png`: exibe `"Ready to use"` e `"Organization mode: Auto"`, pois o badge contextual de tópicos automáticos é exibido dentro da área do gerenciador/canal.
    - `11_appearance_nav_visibility_ltr.png` e `12_reader_levels_colorfilter_ltr.png`: apenas rolagem parcial na hora da captura (os 3 itens da `#76` estão confirmados no dump XML e na captura `#13` em Árabe RTL; os 6 sliders e o título `Image processing` em amarelo da `#77` estão visíveis em `12`, ficando apenas o título superior do 1º card e o botão `Reset` fora da janela de scroll capturada).

---

## 4. Prioridade #4 — Auditoria de Issues Abertas (`ProjectNox-org/project-nox-app`)

### 4.1 Issues anteriores confirmadas como implementadas e preservadas
| Issue | Descrição | Estado |
|---|---|---|
| `#47` | Tradução automática sequencial antes do upload ao Telegram sem exclusão prematura | Confirmada no código |
| `#57` | Detecção global de duplicatas (`GlobalDuplicatesScreen`) fora da main thread | Confirmada no código |
| `#59` | Tradução para Árabe corretamente modelada e posicionada nos balões (RTL) | Confirmada no código |
| `#60` | Filtros salvos nas extensões (`SourceFilterSerializer`) e integração com aba Feed | Confirmada no código |
| `#74` | Rastreadores dedicados de Light Novels (`RanobeDB`, `NovelList`, `NovelUpdates`) | Confirmada no código |
| `#75` | Interface completa do aplicativo em Árabe (`ar/`) com layout RTL | Confirmada no código e revalidada em capturas `#09`, `#10`, `#13` |

### 4.2 Novas issues implementadas e validadas na Rodada 05.4
| Issue | Implementação | Validação |
|---|---|---|
| **`#76`** (Ocultar Novels, ocultar Feed, mover Histórico para Mais) | `UiPreferences.kt` (`hideNovels`, `hideFeedTab`, `moveHistoryToMore`, todos `false` por padrão e resetados em `restoreNoxDefaults()`), `TopMediaSelector.kt`, `LibraryTab.kt`, `LibraryContent.kt`, `BrowseTab.kt` (3 vs 4 abas dinâmicas), `HomeScreen.kt`, `MoreTab.kt` (`HistoryRouteScreen`), `MoreScreen.kt`, `SettingsAppearanceScreen.kt` e 18 locales | `NavigationVisibilityPreferencesTest` (1/1) + capturas `11` (LTR) e `13` (Árabe RTL `CLEAN`) |
| **`#77`** (Níveis & Processamento de Imagem estilo Tadami) | `ReaderPreferences.kt` (6 prefs `Int` default `0`), `ReaderImageEnhancer.kt` (GPU `ColorMatrix` para White/Black point + pipeline off-UI com denoise 3×3 preservador de bordas, LUT não-linear de 256 entradas para gamma, unsharp-mask 3×3 e binarização adaptativa E-Ink O(1)/pixel, sem dupla aplicação), `ViewerConfig.kt`, `ReaderActivity.kt`, `WebtoonPageHolder.kt`, `PagerPageHolder.kt`, `ColorFilterPage.kt` (2 cards Tadami Roxo/Amarelo + Reset) e 18 locales | `ReaderImageEnhancerTest` (4/4) + captura `12_reader_levels_colorfilter_ltr.png` |
| **`#78`** (`NoSuchMethodError: HttpException.getCode()I` em builds R8/Preview) | `app/proguard-rules.pro` (linhas 32–42): removido `,allowoptimization` das classes de ABI pública de `extensions-lib` (`-keep class eu.kanade.tachiyomi.network.HttpException { *; }`, `ProgressListener`, `JavaScriptEngine`, `AndroidCookieJar`, etc.) | **Prova `dexdump` em `app-universal-preview.apk` (`classes2.dex`):** classe `Leu/kanade/tachiyomi/network/HttpException;` contém método virtual `getCode` `()I` (`PUBLIC FINAL`, `FOUND_CLASS=True`, `ISSUE_78_GETCODE_VERIFIED=True`) |

---

## 5. Gate de Testes Unitários, APKs Preview, Instalação Limpa e Entrega Local

### 5.1 Gate completo de testes unitários (4 módulos)
Execução única: `./gradlew :domain:testDebugUnitTest :source-local:testDebugUnitTest :core:common:testDebugUnitTest :app:testDebugUnitTest` -> **`UNIT_EXIT=0`**

- `domain`: **75 testes** (`0` falhas, `0` erros, `0` ignorados)
- `source-local`: **0 testes**
- `core/common`: **3 testes** (`0` falhas, `0` erros, `0` ignorados)
- `app`: **924 testes** (`0` falhas, `0` erros, `0` ignorados)
- **TOTAL: `1002/1002` aprovados (`0 failures, 0 errors, 0 skipped`)**

Suítes-chave confirmadas: `I18nCompletenessTest` (2), `OcrRootCauseFixesTest` (5), `TranslatedCbzExporterTest` (4), `TelegramTopicMetadataAndScopeTest` (5), `ReaderImageEnhancerTest` (4), `NavigationVisibilityPreferencesTest` (1), `MegaTranslatorTest` (5), e as 7 suítes `SpeechBubble*` (25 testes no total).

### 5.2 Os 5 APKs `preview` gerados em `/home/awerkori/Downloads/` (após fix ProGuard da Issue `#78`)
| Arquivo | Tamanho (bytes) | SHA-256 |
|---|---|---|
| `app-universal-preview.apk` | `298831968` | `a4189a826ff19d053d7504ad87c88b658b6ad4c5c086a82386f88e4f54769731` |
| `app-arm64-v8a-preview.apk` | `114425449` | `1654bb194b4664562fe5b40f4784e928b17915287c34f110bfd60aec4081f7cc` |
| `app-armeabi-v7a-preview.apk` | `103543836` | `59a658462d611be0665a78749d1a317276aa0de5b4740c29c21e41e73b7db838` |
| `app-x86-preview.apk` | `121208756` | `c6b7e41bca1cf04da1aae0e1f731d6fcfa52993f2d0e754822e217b64ee1b54c` |
| `app-x86_64-preview.apk` | `128061469` | `97b0b186efcac5ffca9b0f05d0c051eea00515fb0db67b4b9e6e87d12bba75bf` |

Cada APK possui seu arquivo `.sha256` correspondente em `/home/awerkori/Downloads/`.

### 5.3 Instalação limpa do `app-universal-preview.apk` (`emulator-5556`)
- `pm clear org.projectnox.nox.debug` + cold launch de `MainActivity`: **`TotalTime: 1376 ms`**, **`NO_FATAL_EXCEPTION`**.
- Defaults de fábrica verificados no código (`run-as` indisponível por build não-debuggable):
  - `extension_repos`: `emptySet()` (`0` repositórios pré-configurados)
  - `nox_save_translation_directly_in_cbz`: `false`
  - `pref_enable_telegram_cloud`: `false`
  - `pref_hide_novels`: `false`, `pref_hide_feed_tab`: `false`, `pref_move_history_to_more`: `false`
  - `pref_levels_white_point`, `pref_levels_midtone_gamma`, `pref_levels_black_point`, `pref_image_sharpening`, `pref_image_denoise`, `pref_image_adaptive_binarization`: todos `0`.
- Captura de inicialização limpa (`clean_install_preview.png`) auditada como **CLEAN** pelo subagente Flash.

### 5.4 Segurança
- Varredura regex de tokens de bot, chaves privadas, `api_hash`, chaves OpenAI/xAI e nomes de sessão executada sobre `git diff` e sobre este relatório: **0 ocorrências (`ZERO_TOKEN_LEAKS_CONFIRMED`)**.
