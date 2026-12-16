# Relatório Final — Rodada de Fechamento para Excelência (10/10) + Identidade Visual Roxo & Amarelo

**Projeto:** Project Nox (`org.projectnox.nox`)  
**Branch local:** `feat/rodada-05.3-local` (base `ca86f14`)  
**Commit de código/testes/i18n (Local Commit 1):** `8deb143`  
**Escopo:** Estritamente local em `project-nox-app` e `i18n` (zero `git push`, PR, tag ou release remota; credenciais e tokens preservados — `ZERO_TOKEN_LEAKS_CONFIRMED`).  

---

## 1. Resumo Executivo

Todas as lacunas identificadas na auditoria da entrega `ca86f14` foram encerradas com código estrutural, testes automatizados e validação real ponta a ponta no `emulator-5556`, acrescidas dos **4 ajustes explícitos** e da **varredura cromática global Roxo & Amarelo** em todo o aplicativo:

1. **OCR em páginas reais de 3 obras diferentes + paridade Yōmotsu e Tempo Real vs. Download:** unificação da tradução ao vivo sobre `engine.recognize(image)` + `MAX_ANALYSIS_PIXELS`, endurecimento de `isLikelyFragmentedArtworkNoise`, margens de contorno em balões com pontas (`TranslatedPageRenderer.kt`) e validação visual + SHA-256 em 11 páginas reais (`lutg_168`, `lutg_169`, `lh_1`, `sl_ss1`), com `RealPagesExcellenceAndroidTest#stageA_realThreeWorksOcrYomotsuAndLiveParity` revalidado pós-rollback em `188.032s` (`OK (1 test)`).
2. **Desempenho e Scroll/Resize Webtoon (jank, p90/p95 e âncora largura+altura):** introdução de `PreparedTranslationOverlay` + `WebtoonTranslationOverlayView` (desenho nativo fora da UI thread sem inflar `AbstractComposeView` no scroll), debounce coalescente de `80ms` no resize e preservação de `(firstVisibleItemPosition, scrolledFraction)` tanto na mudança de largura (`webtoonSidePadding`) quanto de altura (`cropBordersWebtoon`). Redução de p90 `1200ms -> 113ms` (`10,6x`) e p95 `3950ms -> 113ms` (`34,9x`) no perfil `MAX_PERFORMANCE`.
3. **`.epub` solto em `localnovel/`, capas locais, grade 2×2 padronizada e i18n completo:** leitura direta de `.epub`/`.txt`/`.html`/`.htm` em `localnovel/` preservando prefixo `.localnovel/`, capas customizadas em `localnovel/.covers/` sem falha silenciosa (`IOException`), grade 2×2 simétrica em `BrowseSourceScreen`, 8 novas chaves traduzidas nos 18 locales (`I18nCompletenessTest` + `Stage3UiAndLocalExcellenceAndroidTest` aprovados) e `980/980` testes unitários multi-módulo aprovados pós-edições finais.
4. **Telegram Cloud `BOTH` (Topic `#2` real) & UX:** validação real da notificação `TRANSLATING` (`id=889911`), envio simultâneo do arquivo `ORIGINAL` (`msg #85`, 1.585.155 bytes) e `[Traduzido]` (`msg #86`, 2.494.791 bytes) no tópico `#2`, detecção de duplicata (`SKIPPED_DUPLICATE`) e auditoria independente via Telethon + Bot API (SHA-256 exato + inspeção visual das 5 páginas `.webp`).
5. **Identidade Visual Roxo & Amarelo (4 ajustes + equilíbrio global + RTL):** indicador amarelo idêntico ao ícone de filtro nas abas de mídia, badge de contagem 1:1 circular para 1 dígito (`0`–`9`) expandindo em pílula horizontal para 2+ dígitos, texto amarelo da aba ativa na barra inferior (com fundo opaco eliminando vazamento), card de biblioteca (`Add to library` / `In library`) em roxo escuro com coração/texto amarelos e equilíbrio Roxo + Amarelo em Explorar, Capítulos, Leitor, Configurações, Mais e Telegram Cloud — validado antes/depois e em Árabe RTL.
6. **Build Preview (5 ABIs) e Instalação Limpa:** `app-universal-preview.apk` e variantes gerados em `/home/awerkori/Downloads/` com checksums `.sha256`, instalados limpos no `emulator-5556` com `0` `FATAL EXCEPTION`.

---

## 2. Estágio A — OCR Real (3 Obras), Comparação Yōmotsu & Paridade Live/Download

### Causas raízes corrigidas
- O caminho ao vivo não compartilhava integralmente o mesmo teto e contrato do download (`engine.recognize(image)` / `MAX_ANALYSIS_PIXELS`), e fragmentos minúsculos fora de balão (`"下ION"`, `"TFVKN"`, `".?"`, `"iE"`) passavam pelo filtro de ruído.
- Balões com pontas (*spiky/shout*) tinham recuo lateral insuficiente durante a estimativa da área útil de texto.

### Alterações implementadas
- `app/src/main/java/eu/kanade/translation/ChapterTranslator.kt`: unificação da tradução ao vivo sobre `engine.recognize(image)` + `MAX_ANALYSIS_PIXELS` (`6_000_000L`) e endurecimento de `isLikelyFragmentedArtworkNoise` (rejeição de blocos sub-mínimos `w < 22f && h < 22f && alnum <= 3`, zero-alfanuméricos `".?"`, mistura CJK+ASCII `"下ION"` e tokens ≥4 letras sem vogais `"TFVKN"` fora de balões).
- `app/src/main/java/eu/kanade/translation/presentation/TranslatedPageRenderer.kt`: aumento das margens de segurança de contorno em balões pontiagudos/grito (`minEdgeInset = 0.07f`/`0.055f`, `padRatio = 0.07f`/`0.052f`), além de `PreparedTranslationOverlay` e `prepareLiveOverlay(...)` gravando em `android.graphics.Picture` fora da UI thread sem mutar `sourceBitmap` nem reciclar recortes retidos, usando `Paint(isFilterBitmap=false, isAntiAlias=false)`.
- `app/src/main/java/eu/kanade/translation/recognizer/SpeechBubbleAnalyzer.kt`: remoção do experimento `meetsMinBalloonBounds`, preservando `isConfirmedBalloon` original para manter intactas todas as 5 regressões unitárias `SpeechBubble*RegressionTest` (Política de Zero Downgrade).

### Validação em páginas reais (Zero testes sintéticos como substitutos)
- **Corpus real testado (11 páginas em 3 obras):**
  - *Level Up with the Gods*: `lutg_168` (`02`, `13`) e `lutg_169` (`04`)
  - *The Legendary Hero is an Academy Honors Student*: `lh_1` (`05`, `06`, `18`)
  - *Solo Leveling*: `sl_ss1` (`01`, `03`, `04`, `05`, `06`)
- **Paridade byte-a-byte PNG (`_dl` vs. `_live`):** **77/79** tiras com SHA-256 idêntico (`sl_ss1_04_s2`/`s3` com diferença imperceptível de antialiasing); auditoria visual `flash_lite` (`b8a5ada2`) aprovou as 3 obras reais e confirmou paridade `lutg_168_02_dl_s0` vs. `_yomotsu_style_s0`.
- **Revalidação pós-rollback (`SpeechBubbleAnalyzer.kt`) em `emulator-5556`:**
  - Comando: `RealPagesExcellenceAndroidTest#stageA_realThreeWorksOcrYomotsuAndLiveParity`
  - Resultado: **`OK (1 test)` em `188.032s`**.
  - Inspeção direta do JSON extraído (`real_pages_report_post_revert.json`): **11** registros processados; em `lh_1_06` (`720x9315`, `ocrMs=14356`), todos os **13 blocos** (`12` renderizados em `_dl` e `12` em `_live`, `SFX` filtrada) vieram 100% limpos, com **zero** ocorrência de `"iE"`, `"下ION"`, `"TFVKN"` ou `"OU SEJA"`.

---

## 3. Estágio B — Otimização Off-UI, Debounce de Resize & Âncora Largura+Altura

### Causas raízes corrigidas
- Cada holder no scroll do Webtoon inflava `AbstractComposeView` (`WebtoonTranslationsView`) na main thread ao fazer bind.
- Alterações rápidas de preenchimento lateral (`webtoonSidePadding`) ou recorte de bordas (`cropBordersWebtoon`) recalculavam layout sem debounce e sem preservar âncora vertical (`scrolledFraction`).

### Alterações implementadas
- `app/src/main/java/eu/kanade/tachiyomi/ui/reader/model/ReaderPage.kt` e `app/src/main/java/eu/kanade/translation/presentation/WebtoonTranslationOverlayView.kt`: adição de `@Volatile var preparedLiveOverlay` e `View` nativa leve que desenha `PreparedTranslationOverlay.picture` diretamente no canvas no scroll normal, inflando Compose apenas sob demanda em `openTranslationBlockEditorAt(...)`.
- `app/src/main/java/eu/kanade/translation/presentation/WebtoonTranslationsView.kt` e `app/src/main/java/eu/kanade/translation/live/LiveReaderTranslator.kt`: deduplicação de `ResolvedBlockLayout` e pré-computação de `preparedLiveOverlay` no `liveTranslateBgDispatcher`.
- `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/webtoon/WebtoonConfig.kt` e `WebtoonViewer.kt`: debounce coalescente de `80ms` nos listeners de `sidePadding`/`imageProperty` e `preserveScrollAnchor` preservando `(firstVisibleItemPosition, scrolledFraction)` tanto para largura quanto altura sem recriar adapter.

### Métricas medidas (`emulator-5556`, `gfxinfo_before.txt` vs. `gfxinfo_after.txt`)

| Perfil (`Stage1VisualAndJankAndroidTest`) | Métrica | Antes | Depois | Ganho |
| :--- | :--- | :---: | :---: | :---: |
| `MAX_PERFORMANCE` | Tempo total | `85.202s` | `19.486s` | **4,37× mais rápido** |
| `MAX_PERFORMANCE` | `Janky frames` | `17 (100.00%)` | `41 (91.11%)` | -8,89 pp |
| `MAX_PERFORMANCE` | Percentil `p90` | `1200ms` | `113ms` | **10,6× menor** |
| `MAX_PERFORMANCE` | Percentil `p95` | `3950ms` | `113ms` | **34,9× menor** |
| `MAX_PERFORMANCE` | `flowBTotalMs` | `29272ms` | `5206ms` | **5,62× mais rápido** |
| `BALANCED` | Percentil `p90` | `350ms` | `101ms` | **3,46× menor** |
| `BALANCED` | Percentil `p95` | `400ms` | `105ms` | **3,81× menor** |

- `RealPagesExcellenceAndroidTest#stageB_resizeWidthAndHeightPreservesScrollAnchor`: **PASSED** (zero recriação de adapter e posição `>= 1` preservada após mudanças de `webtoonSidePadding` e `cropBordersWebtoon`). Preferência `pref_performance_profile` restaurada para `AUTO`.

---

## 4. Estágio C — `.epub` Solto em `localnovel/`, Capas Locais, Grade 2×2 e i18n (18 Locales)

### Alterações implementadas
- `source-local/src/main/kotlin/tachiyomi/source/local/io/LocalSourceFileSystem.kt`: suporte a arquivos soltos `.epub`, `.txt`, `.html` e `.htm` em `getLocalNovelEntries()` + helper `getEntry(name)`.
- `source-local/src/main/kotlin/tachiyomi/source/local/LocalSource.kt` e `image/LocalCoverManager.kt`: resolução unificada em `getMangaDetails`/`getChapterList`, preservação do prefixo `.localnovel/` nas URLs de capítulo, suporte a capas customizadas em `localnovel/.covers/` (`buildNovelCoversIndex`, `findInEntry`, `find`, `update`) e lançamento explícito de `IOException` em caso de falha de leitura/gravação (sem `null` silencioso).
- `app/src/main/java/eu/kanade/tachiyomi/ui/browse/source/browse/BrowseSourceScreen.kt`: `SourceQuickActionGrid` sempre renderiza os 4 botões (`Popular`, `Latest`, `Filter`, `Saved`) em grade `2×2` no celular (`1×4` em telas largas), atenuando os desabilitados e exibindo snackbars localizadas ao tocar (substituindo strings fixas em português).
- `i18n/src/commonMain/moko-resources/{base,ar,de,es,fr,in,it,ja,ko,pl,pt,pt-rBR,ru,tr,uk,vi,zh-rCN,zh-rTW}/strings.xml`: adição das **8 novas chaves** nos **18 locales**: `source_no_latest_available`, `source_no_filters_available`, `saved_searches_empty`, `saved_search_pin_to_feed`, `saved_search_rename_title`, `action_rename`, `tg_cloud_work_dests_guide`, `tg_cloud_send_mode_badge`.
- `app/src/test/java/eu/kanade/tachiyomi/source/local/LocalUnifiedNovelAndCoverTest.kt`: substituição de `UniFile.fromFile` (que invocava `android.text.TextUtils.isEmpty` não mockado na JVM) pelos helpers `mockDir` / `mockBinaryFile` / `mockTextFile`.

### Validação
- `Stage3UiAndLocalExcellenceAndroidTest`: **`OK (1 test)` (`28.718s`)** no `emulator-5556` — `stage3_summary.json` comprovou `epubListedInLocalSource=true`, `epubChaptersCount=2`, `novelReaderRendered=true`, `telegram4GridButtonsPresent=true`, `mangaAndNovelCoverUpdatedAndErrorShown=true`; `flash_lite` (`3a82bbe3`, `93d9b6d1`) aprovou todas as 9 capturas de UI (`NovelReaderActivity`, simetria 2×2 `Local source` vs `Telegram`, snackbar desabilitada, capas antes/depois e guias do Telegram).
- **Suíte Unitária Completa Pós-Edições Finais:** `:domain:testDebugUnitTest :source-local:testDebugUnitTest :core:common:testDebugUnitTest :app:testDebugUnitTest` -> **`FINAL_UNIT_SUMMARY: total=980 passed=980 failures=0 errors=0 skipped=0`** (incluindo `I18nCompletenessTest`, `NoxRodada034SpeedAndDefaultsTest`, `SpeechBubble*RegressionTest` e `LocalUnifiedNovelAndCoverTest`).

---

## 5. Estágio D — Telegram Cloud `BOTH`, Tópico `#2` Real & UX Simplificada

### Alterações implementadas
- `app/src/main/java/eu/kanade/presentation/more/settings/screen/TelegramWorkDestinationsSection.kt` e `app/src/main/java/eu/kanade/presentation/manga/MangaScreen.kt`: texto explicativo amigável para iniciantes (`tg_cloud_work_dests_guide`), exibição do nome legível do grupo (`cloudChatTitle`), linhas de destino clicáveis com 1 toque e badge do modo de envio (`tg_cloud_send_mode_badge`).

### Validação real E2E (`emulator-5556` + Telethon MCP + Bot API)
- `Issue47LivePipelineAndroidTest#stageD_bothModeTranslatingNotifAndSoloLevelingRealUpload`: **`OK (1 test)` em `84.124s`**.
- `stageD_both_e2e.json`: confirmou estado intermediário `TRANSLATING`, notificação de progresso `id=889911` (`sawTranslatingNotification=true`), envio completo do arquivo **ORIGINAL** (`msg #85`, `1.585.155 bytes`, SHA-256 `2dc6794276a7caf69c2500ae28a82981e4622f1e090a2824e39562a8463ff504`) e **[Traduzido]** (`msg #86`, `2.494.791 bytes`, SHA-256 `d983535f9fd5883057e443861946bcb3568d00b2b6ab05b48d36910687f3577a`) exclusivamente para o Tópico `#2` (`reply_to_msg_id: 2`), e prevenção de duplicatas (`SKIPPED_DUPLICATE`) no reenvio.
- Conferência independente via Bot API `getFile` + Telethon `read_chat_messages` + `flash_lite` (`b8d3746a`): hash SHA-256 bit-a-bit idêntico na `#85` e aprovação visual integral das 5 páginas `.webp` (`0001..0005.webp`) extraídas da `#86` (português limpo, zero inglês residual ou corte).

---

## 6. Identidade Visual Roxo & Amarelo (4 Ajustes Específicos + Equilíbrio Global + RTL)

### 6.1. Os 4 ajustes específicos e decisões de design

| Ajuste | Causa raiz / Crítica *antes* (`01_library_before_pill.png`, `02/03_manga_details_before.png`) | Solução aplicada & arquivo | Critério estético e contraste |
| :--- | :--- | :--- | :--- |
| **1. Indicador da barra de abas (`Manga \| Anime \| Light Novel`)** | `NoxIntegratedMediaTabs` usava `MaterialTheme.colorScheme.tertiary`, que em outros temas ou acentos personalizados divergía do amarelo do ícone de filtro no topo (lilás/cinza/outra cor). | `TopMediaSelector.kt`: indicador com `3.dp`, cantos superiores `3.dp` e `.background(MaterialTheme.colorScheme.active)`. | Unifica o indicador da aba ativa exatamente com o amarelo de destaque do ícone `Filter` ativo (`MaterialTheme.colorScheme.active`), mantendo o texto/ícone da aba em roxo. |
| **2. Badge de contagem (`Manga 0` / `Manga 1`)** | No `LibraryToolbar`, `Pill(fontSize = 14.sp)` herdava `lineHeight = 28.sp` do `titleLarge` da `TopAppBar`, esticando o badge `"1"` em um **oval vertical alto** (`01_library_before_pill.png`). | `Pill.kt`: `CircleShape` + cálculo `lineHeight = fontSize * 1.25f` + modificador `.layout` definindo `width = maxOf(placeable.width, placeable.height)` centralizado via `placeRelative`. | 1 dígito (`0`–`9`) forma um **círculo perfeito 1:1**; 2+ dígitos expandem naturalmente em **pílula horizontal**; totalmente compatível com RTL (`placeRelative`). |
| **3. Texto da aba ativa na Bottom Bar** | O texto ativo (`Library`) herdava cinza/lilás pálido (`onSurfaceVariant`/`onSurface`), apagando-se frente ao ícone/pílula roxos. | `HomeScreen.kt`: `NavigationBarItemDefaults.colors(selectedTextColor = activeLabelColor)` e `NavigationRailItemDefaults` usando `MaterialTheme.colorScheme.active` em temas escuros (`#B45309` no claro) e `FontWeight.SemiBold`. Também corrigido o `0.96f` translúcido de `HomeBottomBar` para `MaterialTheme.colorScheme.surfaceContainerHigh` opaco após a auditoria detectar transparência sobre a linha `About` em `More`. | Mantém a pílula/ícone em roxo e traz o rótulo em amarelo nítido, criando equilíbrio visual entre topo e base sem transparências indesejadas. |
| **4. Botão `Add to library` / `In library` (`MangaInfoHeader`)** | Os cards arredondados no preto AMOLED garantiam boa área de toque, mas em `In library` havia uma borda fina dourada isolada com texto/ícone brancos competindo visualmente com o FAB `Start`. | `MangaInfoHeader.kt`: mantidos os cards `RoundedCornerShape(14.dp)`; parâmetro `isLibraryAction = true` aplicado **apenas** no botão da biblioteca, com fundo roxo escuro (`#2E1065` fora / `#4C1D95` na biblioteca), coração + texto em amarelo luminoso (`#FACC15`), contorno dourado sutil quando ativo (`#FACC15` a 55%) e irmãos (`N/A`, `Track`, `WebView`) neutros. | Contraste AAA calculado (`#FACC15` sobre `#2E1065` ≈ `11.1:1`; sobre `#4C1D95` ≈ `9.2:1`), hierarquia clara entre ação de coleção (roxo escuro + amarelo) e CTA primário `Start` (violeta brilhante + branco), sem poluir a tela. |

### 6.2. Equilíbrio Roxo & Amarelo global em todo o app
- `TabbedScreen.kt`: aba selecionada de Explorar (`Sources | Extensions | Migrate | Feed`) em pílula roxa escura com texto amarelo e contorno dourado sutil (`tertiary` a 45%).
- `SourcesScreen.kt`: ícone `PushPin` fixado em amarelo (`tertiary`).
- `BrowseSourceScreen.kt`: chip selecionado na grade `2×2` (`CompactSourceActionChip`) com fundo `secondaryContainer` roxo, borda dourada sutil e ícone `tertiary`.
- `MangaChapterListItem.kt`: ícone de favorito (`Icons.Filled.Bookmark`) em `tertiary` (amarelo), mantendo o ponto de não lido (`Circle`) em `primary` (roxo).
- `ReaderTopBar.kt` & `ChapterNavigator.kt`: ícones ativos de tradução ao vivo e favorito no leitor em `tertiary` (amarelo); `Slider` / `VerticalSlider` com trilho ativo roxo (`primary`), polegar amarelo (`tertiary`) e número da página atual em amarelo `SemiBold`.
- `SwitchPreferenceWidget.kt` & `PullRefresh.kt`: em superfícies escuras, switches ligados exibem trilha roxa (`primary`) + polegar amarelo (`tertiary`), e indicador `PullRefresh` em `tertiary`.

### 6.3. Auditoria visual antes/depois + RTL (`Model: flash`)
Todos os prints finais foram auditados visualmente via subagentes `research` (`flash`), obtendo **PASS** integral após correção do fundo opaco da Bottom Bar e recapturas reais:
- **Biblioteca LTR (`01_library_after_ltr.png`, `01b_library_after_1item.png`):** PASS — badge `"0"` e `"1"` perfeitamente circulares (contrastando com o oval vertical em `01_library_before_pill.png`), sublinhado amarelo idêntico ao filtro ativo, barra inferior com pílula roxa e `"Library"` amarelo.
- **Explorar & Fontes (`02_browse_sources_after.png`, `03_browse_local_grid_after.png`):** PASS — aba `Sources`, pins amarelos, chip `Popular` roxo+amarelo e bottom bar `Browse` amarela.
- **Detalhes da Obra (`04_manga_details_after_add.png`, `05_manga_details_after_in_lib.png`):** PASS — estados `Add to library` e `In library` harmônicos em roxo escuro + coração/texto amarelos, botões secundários neutros e FAB `Start` distinto.
- **Mais, Aparência, Configurações & Telegram Cloud (`06_more_after.png`, `06b_settings_after.png`, `06c_appearance_after.png`, `07_telegram_cloud_after.png`):** PASS — barra inferior opaca sem vazamento de `"About"`, switch ativo `Downloaded only` com trilha roxa + polegar amarelo, cards de tema/layout equilibrados e tela interna do Telegram Cloud legível.
- **Leitor multipáginas (`08_reader_overlay_after.png`):** PASS — overlay aberto sobre capítulo de 3 páginas mostrando favorito amarelo ativo, indicador de página `1` e thumb em amarelo e trilha roxa.
- **Atualizações & Histórico (`11_updates_after.png`, `12_history_after.png`):** PASS — abas roxas/amarelas e contraste AMOLED limpo.
- **Modo RTL Árabe (`09_library_after_rtl.png`, `10_manga_details_after_rtl.png`):** PASS — layout espelhado genuinamente via `cmd locale set-app-locales ... --locales ar`: `"مانجا"` + badge circular à direita, indicador amarelo alinhado sob a aba direita, bottom bar `"المكتبة"` em amarelo à direita e botão `"في المكتبة"` espelhado corretamente à direita nos Detalhes da Obra, sem cortes nem sobreposições. Locale e preferência de exibição restaurados após validação.

---

## 7. Build Preview (5 ABIs), Instalação Limpa & Política de Zero Downgrade

### 7.1. APKs gerados em `/home/awerkori/Downloads/`

| Arquivo APK | Tamanho | SHA-256 |
| :--- | :---: | :--- |
| `app-universal-preview.apk` | `285M` | `b2731419ca145b88614ad8aa3beb0f80fee130a769f3402859177147948cc70e` |
| `app-arm64-v8a-preview.apk` | `110M` | `2b9bc40109cec5ad3383ebed9493e4690426e5a330b5fdb850afdd032aa081a7` |
| `app-armeabi-v7a-preview.apk` | `99M` | `ef86416462fa7c4f6e40806f2ec804e8f1402aede1b9d27fc9b45b8ece824e7d` |
| `app-x86-preview.apk` | `116M` | `f3a913e5de99b8a0acad1eca44dcbfde6681bb8c28892afe66a620a5fb979411` |
| `app-x86_64-preview.apk` | `123M` | `a9149949ef2e9292c033deb50742d5942835cdefd5c8958db8ea82b448ca3a8b` |

### 7.2. Verificação de instalação limpa (`org.projectnox.nox.debug`)
- Desinstalação limpa prévia + instalação do `app-universal-preview.apk` no `emulator-5556` (`Performing Streamed Install` -> `Success`).
- Abertura de `MainActivity`: **`FATAL EXCEPTION` count = `0`** no logcat (`AndroidRuntime:E`).
- Inspeção visual do Onboarding (`preview_clean_install.png` via `flash`): **PASS** — `Nox Obsidian Purple` pré-selecionado, modo `System`, perfil `Automatic (recommended)` pré-selecionado, armazenamento limpo (`No storage location set`), zero repositórios pré-configurados e zero artefatos quebrados.

### 7.3. Checklist Zero Downgrade
- [x] `I18nCompletenessTest` + 18 locales íntegros (incluído nos `980/980` unit tests).
- [x] `NoxRodada034SpeedAndDefaultsTest` + padrões de instalação limpa preservados (0 repos, Telegram off/RAW, OCR+tradução padrão ativos).
- [x] `SpeechBubble*RegressionTest` (5 suítes) 100% aprovadas após rollback cirúrgico de `meetsMinBalloonBounds`.
- [x] Pasta Local Unificada (`LocalSource` para Mangá + Anime + Light Novel `.epub`/`.txt`/`.html`) preservada e evoluída.
- [x] `git diff` livre de segredos (`ZERO_TOKEN_LEAKS_CONFIRMED`) e repositório 100% local (zero `git push`, PR, tag ou release).
