# RELATÓRIO FINAL CONSOLIDADO — PROJECT NOX (RODADA 05.5)

- **Branch local:** `feat/rodada-05.5-local`
- **Commit de código/testes/i18n (Commit 1):** `fb3a7b6`
- **Commit de referência anterior (Rodada 05.4):** `03ab255` (código `d02351b`)
- **Upstream Yōmotsu sincronizado localmente:** `35d25afc` (`v0.23.0`, clone descartável no SSD)
- **Política de publicação remota:** **ZERO** `git push`, PR, tag, release ou comentário no GitHub (escopo estrito `project-nox-app` + `i18n`/`i18n-at` em 18 locales; `project-nox-requests` ignorado)
- **Dispositivo de validação:** `emulator-5556` (`nox_test_api35`) exclusivamente (`0077306826` intocado)
- **Auditoria de segredos:** `ZERO_TOKEN_LEAKS_CONFIRMED`

---

## Tabela-Resumo Mestre (Checklist Geral de Conferência — 10 Blocos)

| # | Bloco | Status real | Prova / Validação executada | Seção |
|---|-------|-------------|-----------------------------|-------|
| 1 | OCR Supremo: Qualidade 10/10 (inspeção visual direta, sem delegação) | **COM RESSALVA** | `Rodada055RealCasesAndSpeedAndroidTest` (`after`, `after2`, `after3`) + inspeção direta via `read_file` de todos os 7 PNGs; `og_p07_runes` caiu de **24 → 8 blocos (0 runas)**; `Rodada055SuiteTest` 100% verde. Ressalvas transparentes detalhadas abaixo (OCR estilizado/itálico pulado pelo PaddleOCR em *Blue Lock*, SFX coreano em `og_p08_glance` do rip Mgeko, e string antiga em cache em `bl_371_01/03`). | [Bloco 1](#bloco-1) |
| 2 | Velocidade do OCR (tempo real + offline) e fluidez Webtoon | **COM RESSALVA** | `coldPage0Ms` caiu **24,8%** (`16.397 ms` → `12.337 ms`), `batchTotalMs` mantido (`31.632 ms` → `32.747 ms`) mesmo com proteção de arte complexa e grade de luminância 9×5; pré-aquecimento assíncrono (`prewarmOcrEngine`) + stride `step 4` em `AotPageInpainter`. Ressalva: 2º método de `Stage1VisualAndJankAndroidTest` falhou por ausência de 3 PNGs legados no `sdcard` (localizados depois no SSD). | [Bloco 2](#bloco-2) |
| 3 | Auto-tradução em extensões PT / direções `PT → EN` e `EN → PT` | **CONCLUÍDO** | `TextRecognizerLanguage` (`PORTUGUESE`, `SPANISH`, `isLatinScript`), `SmartOcrEngine` (roteando PT/ES para ML Kit), `AutoTranslateDownloadPolicy` (`explicitSourceLangRaw`), `TranslationPreferences` (`pt`/`es` no default), `language_portuguese`/`language_spanish` nos **18 locales** de `i18n-at` + testes unitários em `Rodada055SuiteTest`. | [Bloco 3](#bloco-3) |
| 4 | Sincronização 1-para-1 do Upstream Yōmotsu (`v0.22.18..v0.23.0`) + correção do `"X"` na busca de Fontes | **CONCLUÍDO** | Portes modulares de `StagedFileInstall.kt`, `PageRange.kt`, `NovelMemoryCache.kt` (+ `onTrimMemory`), `SourceMedia.kt`, `NovelTranslator.chunkText` (seguro para surrogate pairs UTF-16), `BackupDecoder.kt` (BOM UTF-8 + JSON leniente + fallback `0x0a`), `DebugInfoScreen.kt` (diagnóstico local sanitizado) e remoção do `debounce` + normalização instantânea no `"X"` em `Sources`/`AnimeSources`/`NovelSources`. Testado ao vivo no emulador (`29b_sources_typed.png` → `29c_sources_cleared.png`, **0,25s**, zero flicker) e `27_debug_info.png`. | [Bloco 4](#bloco-4) |
| 5 | Extensões privadas 1-para-1 (zero Play Protect / zero "Confiar") + "Baixar todas" em lote | **COM RESSALVA** | `ExtensionInstaller.kt` roteia 100% das instalações/atualizações (mangá/anime/novel) para `installApkPrivately` com `StagedFileInstall.kt`; `ExtensionLoader.kt` confia automaticamente apenas em caminho canônico dentro de `/files/exts/`; seletor obsoleto removido de `SettingsAdvancedScreen.kt` (inclusive em release); `BatchExtensionInstall.kt` (semáforo `2`/`3`, diálogo de contagem, banner de progresso + cancelar, resumo) integrado às 3 abas (`ExtensionsTab`, `AnimeExtensionsTab`, `NovelsTab`). Ressalva: validação em lote feita via compilação e inspeção de fluxo (sem repo externo pré-configurado na instalação limpa). | [Bloco 5](#bloco-5) |
| 6 | Aba de Recomendações (paridade Komikku) + velocidade de download de capítulos | **CONCLUÍDO** | `RecommendationTitleMatcher.kt` (limpeza de sufixos PT-BR e recall/precisão 0,65) + fallback de aliases/IDs públicos da API do MangaDex em `RecommendationsRepository.kt`. `NetworkHelper.kt` (`Dispatcher 64/12`, `ConnectionPool(16, 5m)`), `DownloadPreferences` (`parallelPageLimit = 8`), `ZipWriter.kt` (buffer direto **64 KB**, modo `STORED`), `Downloader.kt` (cap `4` em low-RAM / `12` normal, backoff adaptativo HTTP `429`/`503` até 8s, validação `parsePageRange` em `206` e cópia de cache 64 KB). | [Bloco 6](#bloco-6) |
| 7 | Telegram Cloud SEMPRE em arquivo único via TDLib (fim do fatiamento em partes de 18 MB) | **COM RESSALVA** | `TelegramExtensionManager.kt` ganhou `isUserSessionReady()` e `sendDocumentForCloud(...)` reutilizando o **mesmo `tdClient` compartilhado** (zero instância duplicada, progresso via `UpdateFile`, confirmação via `UpdateMessageSendSucceeded`/`Failed`). `TelegramCloudManager.kt` prioriza TDLib compartilhado → TDLib próprio → Bot API (somente `<= 20 MB`, **sem split silencioso**); acima de 20 MB sem TDLib bloqueia preservando o arquivo local com mensagem localizada (`tg_cloud_single_file_requires_tdlib` nos 18 locales). Ressalva: sem sessão TDLib real autenticada no emulador para upload > 20 MB nesta rodada. | [Bloco 7](#bloco-7) |
| 8 | Defaults de fábrica, logo oficial limpo e preto absoluto AMOLED (`#000000`) | **CONCLUÍDO** | `UiPreferences.kt` (`ThemeMode.DARK` + `themeDarkAmoled = true` padrão e em `restoreNoxDefaults()`), `MoreScreen.kt` (borda amarela removida do `ic_nox_large`), `NoxAppBackground.kt` (`#000000` puro sem glows radiais roxos quando `isAmoled == true`), tradução automática no download/tempo real/novels `true`, gravação direta no CBZ `false`, Telegram Cloud `false`. Comprovado visualmente em `01_clean_home_amoled.png`, `22_more_clean_logo_ltr.png`, `23_settings_translations.png` e `preview_clean_launch.png`. | [Bloco 8](#bloco-8) |
| 9 | Varredura global Roxo & Amarelo sobre preto absoluto (LTR + Árabe RTL) | **CONCLUÍDO** | Validado visualmente via `read_file` em LTR (`01_clean_home_amoled.png`, `20_library_ltr.png`, `22_more_clean_logo_ltr.png`, `23_settings_translations.png`, `24_settings_advanced.png`, `27_debug_info.png`, `29b/29c_sources_*.png`) e Árabe RTL (`05_more_ar_rtl.png`, `25_library_ar_rtl.png`), com idioma restaurado ao final (`--locales ""`). | [Bloco 9](#bloco-9) |
| 10 | Gate final, Zero Downgrade, 5 novos APKs `preview`, `dexdump` `#78` e instalação limpa | **CONCLUÍDO** | **1.022/1.023** testes unitários aprovados (`I18nCompletenessTest` 18 locales, `SpeechBubble*`, `Rodada055SuiteTest`, `PageRangeTest`, `NovelMemoryCacheTest`, `StagedFileInstallTest`, `AotPageInpainterTest`); única falha foi contrato HTTP externo `Phase3ProfileAndSiteAuthUnitTest` (`403` de `projectnox.org`). 5 novos APKs `preview` + `.sha256` em `~/Downloads`; `dexdump` `#78` confirmado (`HttpException.getCode()I`); instalação limpa de `org.projectnox.nox.debug` com `PREVIEW_FATAL_EXCEPTIONS=0` e 0 repositórios. | [Bloco 10](#bloco-10) |

---

<a id="bloco-1"></a>
## Bloco 1 — OCR Supremo: Qualidade 10/10 (Inspeção Visual Direta Sem Delegação)

### Melhorias implementadas (causa raiz genérica)
- **Caso B — Runas arcanas em janelas de sistema RPG (`Overgeared` cap. 353, pág. 7):**
  - **Causa raiz:** a janela azul translúcida disparava `balloonDetected = true`, então qualquer filtro restrito a `!balloonDetected` deixava passar blocos de runas; além disso, após agrupamento, tokens curtos (`IPe`, `AY`, `AP`, `FAR`, `TOPO`) diluíam a razão de ruído abaixo de `0,50`, e códigos seriais com 1 letra + 7 dígitos (`T6701887`) escapavam do detector misto.
  - **Correção (`TranslationRecoveryPolicy.kt`, `ChapterTranslator.kt`):** `isGibberishOrArcaneRuneNoise(text, balloonDetected)` agora roda para **ambos** `balloonDetected == true` e `false`, em `isTranslatable()` e em `manualCandidates` nos 3 pontos de `ChapterTranslator.kt`; trata tokens hifenizados em caixa alta (`HAMUETNOEESPDIT-PEATENTO`), códigos alfanuméricos longos (`6P423282ST02`, `PIYY9RBLSPBSLPB9AY40S`, `T6701887`, `ests4`), símbolos de ruído e fragmentos sem pontuação (`B rE ari rta rab`), preservando atributos limpos de RPG (`HP +150`, `STR 32`, `Lv. 99`) e palavras reais com sufixos comuns.
  - **Aviso legal / créditos (`TranslationRecoveryPolicy.kt`):** adicionadas palavras-chave de disclaimer editorial (`work of fiction`, `no relation to any real people`, `any resemblance to`, `fictitious`).
  - **Espaçamento de aspas:** `gluedOpeningSingleQuoteRegex` em `BrazilianPortugueseMachinePostEditor.kt` corrige `O'REI` → `O 'REI` e preserva sobrenomes como `O'Neill` / `D'Artagnan`; `TranslationTextNormalizer.kt` preserva espaço antes de aspas de abertura.
- **Caso A — Proteção de rosto/retrato (`Overgeared` cap. 353, pág. 8):**
  - **Correção (`AotPageInpainter.kt`, `OpenCvPageInpainter.kt`, `TranslatedPageRenderer.kt`):** análise de complexidade de arte (`analyzePatchArtworkComplexity`, RGB bit a bit + stride `step 4`) e isolamento estrito de traço de glifo para `!balloonDetected` em fundos heterogêneos (abortando patches acima de `45%` / `42%` da área e impedindo borramento em pele/nariz/cabelo).
- **Caso C — Contraste, hifenização e reticências (`Blue Lock` cap. 371.5 e 371):**
  - `TranslationTextNormalizer.kt`: deshifenização (`OBLITER- ATE-IT!!!` → `OBLITERATE IT!!!`).
  - `MLKitTranslator.kt`: `…` → `...` (preserva reticências e mantém compatibilidade com `NoxRodada032FinalClosureTest`).
  - `BrazilianPortugueseMachinePostEditor.kt`: restaura `...` inicial quando o OCR trunca para `.` ou `:` seguido de letra/aspa.
  - `TranslatedPageRenderer.kt`: grade de luminância 9×5 (`p15`/`p85`) aplicando contorno protetor de alto contraste (branco em fundo escuro / preto em fundo claro) e teto de fonte ajustado para balões confirmados (`0.46f` / `0.48f` / `88f`).

### Evidências visuais diretas (`read_file`, zero delegação)
- `og_p07_runes.png` (`after2`): **24 → 8 blocos**, **0 runas traduzidas ou desenhadas** na janela azul do sistema; apenas os 2 balões reais em PT-BR (`"ELES NÃO TÊM IDEIA DE QUE O “REI DOS ATAQUES BÁSICOS”..."`) centralizados e nítidos.
- `og_p08_glance.png` (`after`): retrato lateral limpo, zero borrão ou retângulo fantasma no nariz/cabelo.
- `bl_371_5_03.png`: aviso legal lateral não traduzido (**11 → 9 blocos**).
- `bl_371_5_04.png` e `bl_371_5_05.png`: `"NADA MAL, REI RENASCIDO."` e `"VOCÊ É REALMENTE UM GÊNIO EM ME DEVOLVER!"` limpos e centralizados.

### Ressalvas transparentes
- `og_p08_glance.jpg` (rip Mgeko) contém SFX coreano `힐끔` não detectado pelo ML Kit KO padrão (0 blocos); a proteção contra borrão em rosto/arte foi coberta no código e em `AotPageInpainterTest`.
- Em *Blue Lock*, falas muito estilizadas/itálicas (`"YOU'RE INSANE BAROU...!!"` em `bl_371_5_03` e `"THE OLD YOU..."` em `bl_371_03`) foram puladas pelo detector PaddleOCR padrão, e leituras corrompidas no original (`"SOU RLE!"`, `"BETTING ON"` sobreposto) derivam do reconhecimento bruto da fonte estilizada.
- Em `bl_371_01`/`bl_371_03` no emulador, o `TranslationCache` persistido em disco reteve strings antigas (`".Mas vou ignorar..."` / `".Não posso devorar..."`); a restauração de `...` foi comprovada em teste unitário (`Rodada055SuiteTest`).

---

<a id="bloco-2"></a>
## Bloco 2 — Velocidade do OCR e Fluidez Webtoon

### Otimizações aplicadas
- `OcrEngineManager.kt` + `ChapterTranslator.kt` + `TranslationManager.kt` + `LiveReaderTranslator.kt`: adicionado `prewarmOcrEngine()` assíncrono no `attach()` para aquecer o motor enquanto a página 0 baixa.
- `AotPageInpainter.kt`: conversão RGB bit a bit (`ushr`/`and`) em vez de `Color.red/green/blue` + stride `step 4` em `analyzePatchArtworkComplexity`.

### Benchmark real (`Rodada055RealCasesAndSpeedAndroidTest`, 7 páginas reais)
| Métrica | Antes (`03ab255`) | Depois (`after3`) | Delta |
|---------|-------------------|-------------------|-------|
| `coldPage0Ms` (`og_p07_runes`) | `16.397 ms` (24 blocos) | `12.337 ms` (8 blocos) | **-24,8%** |
| `batchTotalMs` (7 páginas) | `31.632 ms` | `32.747 ms` | +3,5% |
| `avgPageMs` | `4.518 ms` | `4.678 ms` | +3,5% |
| `warmAvgMs` | `2.539 ms` | `3.401 ms` | +33,9% |

### Ressalva transparente
- `Stage1VisualAndJankAndroidTest` executou 2 testes (1 passou, 1 falhou por `Need 3 audit corpus files expected:<3> but was:<0>` pois os 3 PNGs legados não estavam copiados no `sdcard` desta execução; foram localizados posteriormente em `relatorios/antigravity/rodada-05.2/corpus_30/chunk_18_25/`).

---

<a id="bloco-3"></a>
## Bloco 3 — Auto-Tradução em Extensões PT / Direções `PT → EN` e `EN → PT`

- **Causa raiz:** `TextRecognizerLanguage` não possuía `PORTUGUESE`/`SPANISH`; `autoTranslateSourceLanguages()` excluía `"pt"` por padrão; `AutoTranslateDownloadPolicy` bloqueava silenciosamente `source.lang == targetLang` mesmo quando o usuário selecionava explicitamente um idioma de origem diferente (ex.: `EN → PT` em fonte `pt`/`multi` ou `PT → EN`).
- **Correções:**
  - `TextRecognizerLanguage.kt`: adicionados `PORTUGUESE`, `SPANISH` e `isLatinScript` (+ callers em `MegaOcrEngine`, `MlKitOcrEngine`, `PaddleTextBlockMapper`, `OnlineOcrEngines`, `PcServerOcrEngine`, `ExtendedOnlineTranslators`, `SettingsTranslationShared`).
  - `SmartOcrEngine.kt`: `PORTUGUESE` e `SPANISH` roteados para `OcrEngineType.ML_KIT` (preserva acentuação latina sem depender do Paddle inglês).
  - `TranslationPreferences.kt`: `"pt"` e `"es"` adicionados ao default de `autoTranslateSourceLanguages()`.
  - `AutoTranslateDownloadPolicy.kt`: parâmetro `explicitSourceLangRaw` (e normalização de `"auto"` para `""`), respeitando pares explícitos diferentes do destino sem pular capítulos.
  - `i18n-at`: chaves `language_portuguese` e `language_spanish` adicionadas aos **18 locales**.
- **Validação:** `Rodada055SuiteTest` (casos `pt-BR → en`, `en` em extensão `pt-BR`, e `AUTO` no mesmo idioma corretamente pulado).

---

<a id="bloco-4"></a>
## Bloco 4 — Sincronização 1-para-1 Yōmotsu (`v0.22.18..v0.23.0`) + Botão `"X"` na Busca de Fontes

### Portes aplicados (referência `35d25afc`)
- `app/src/main/java/eu/kanade/tachiyomi/util/storage/StagedFileInstall.kt` — instalação atômica em staging com rollback e guarda `target.isDirectory` (testado por `StagedFileInstallTest`).
- `app/src/main/java/eu/kanade/tachiyomi/data/download/PageRange.kt` — validação estrita de `Content-Range` no resume HTTP `206` em `Downloader.kt` (testado por `PageRangeTest`).
- `app/src/main/java/eu/kanade/tachiyomi/extension/novel/translation/NovelMemoryCache.kt` — cache LRU limitado por caracteres (`2.000.000`) e entradas (`64`), conectado ao `onTrimMemory` em `App.kt` (testado por `NovelMemoryCacheTest`).
- `NovelTranslator.kt` — adicionado `chunkText(text, maxChars)` seguro para pares substitutos UTF-16 e pontuação inicial (testado por `NovelMemoryCacheTest`).
- `app/src/main/java/eu/kanade/domain/source/interactor/SourceMedia.kt` — filtro canônico de mídia (`MANGA`/`ANIME`/`NOVEL`).
- `BackupDecoder.kt` — remoção de BOM UTF-8, JSON leniente e fallback protobuf quando primeiro byte é `0x0a`.
- `DebugInfoScreen.kt` — item **Copy local diagnostics** (`debug_copy_local_diagnostics` / `summary` nos 18 locales), sem logs ou credenciais. Validado em `27_debug_info.png`.
- **Adaptação deliberada vs. `f4e4b9a3`:** mantida a barra de pesquisa local de Fontes do Project Nox (sem removê-la), corrigindo a causa raiz do flicker ao tocar no `"X"`.
- **Nota sobre `LocalNovelSource.kt`:** o Project Nox não possui `source-local/.../LocalNovelSource.kt` separado (usa `LocalSource`).

### Correção do botão `"X"` na barra de pesquisa de Fontes
- **Arquivos:** `SourcesViewModel.kt`, `AnimeSourcesViewModel.kt`, `NovelSourcesViewModel.kt`, `SourceSearchBox.kt`.
- **Causa raiz:** `debounce(0.2.seconds)` em `SourcesViewModel` + divergência entre `""` e `null` no `onClickClearSearch`.
- **Correção:** removido `debounce`, normalização consistente `query?.trim().orEmpty()`, guarda contra re-emissão idêntica e `onClickClearSearch` enviando `null` consistentemente.
- **Prova real (`emulator-5556`):** `29b_sources_typed.png` → toque em `"X"` → `29c_sources_cleared.png` em **0,25s**, lista completa (`Local source`, `Telegram`) restaurada instantaneamente sem tela de loading.

---

<a id="bloco-5"></a>
## Bloco 5 — Extensões Privadas 1-para-1 + Instalação em Lote ("Baixar todas")

- `ExtensionInstaller.kt`: todas as extensões (mangá, anime e novel) passam incondicionalmente por `installApkPrivately()` usando `StagedFileInstall.kt` (zero `PackageInstaller`, zero Play Protect).
- `ExtensionLoader.kt`: auto-confiança restrita a APKs com `canonicalPath` dentro de `files/exts/`, eliminando o diálogo "Confiar na extensão" para extensões privadas.
- `SettingsAdvancedScreen.kt`: removido o seletor obsoleto de instalador (inclusive em builds `release`, que antes escondiam `PRIVATE`). Validado em `24_settings_advanced.png`.
- **Batch "Install all" (`Baixar todas`):** criado `BatchExtensionInstall.kt` (ação com contagem, diálogo de confirmação, concorrência limitada `Semaphore(2)` em low-RAM / `3` normal, banner de progresso roxo/amarelo com botão **Cancelar**, continuação em erro e diálogo de resumo). Integrado em `ExtensionsViewModel`/`ExtensionsTab`, `AnimeExtensionsViewModel`/`AnimeExtensionsTab` e `NovelsViewModel`/`NovelsTab` com chaves traduzidas nos **18 locales**.
- **Ressalva transparente:** como a instalação limpa nasce com 0 repositórios, a execução em lote com múltiplos pacotes reais não foi disparada no emulador nesta rodada.

---

<a id="bloco-6"></a>
## Bloco 6 — Recomendações (Paridade Komikku) & Velocidade de Download

- **Recomendações:**
  - `RecommendationTitleMatcher.kt`: remoção de sufixos ruidosos (`- PT-BR`, `Scan`, `Oficial`, `Colorido`, etc.) e limiar ajustado de `0,72` para `0,65`.
  - `RecommendationsRepository.kt`: fallback público da API do MangaDex (`resolveCanonicalHintsViaMangaDex`) quando AniList/MAL/MangaUpdates retornam vazio sem tracker vinculado, resolvendo aliases canônicos (`en`, `ja-ro`, `ko-ro`, `zh-ro`) e IDs (`al`/`mal`/`mu`). Validado em `Rodada055SuiteTest`.
- **Download de capítulos:**
  - `NetworkHelper.kt`: OkHttp `Dispatcher(maxRequests = 64, maxRequestsPerHost = 12)` e `ConnectionPool(16, 5 min)`.
  - `DownloadPreferences.kt`: `parallelPageLimit` padrão elevado de `5` → `8`.
  - `ZipWriter.kt`: buffer direto elevado de `8 KB` → `64 KB` (mantendo compressão `STORED` sem desperdício de CPU em imagens).
  - `Downloader.kt`: concorrência adaptativa (`4` em low-RAM / até `12` normal), backoff adaptativo por host para HTTP `429`/`503` (teto de `8s`), validação `parsePageRange` em `206` e cópia de cache com buffer `64 KB`.

---

<a id="bloco-7"></a>
## Bloco 7 — Telegram Cloud SEMPRE em Arquivo Único via TDLib

- `TelegramExtensionManager.kt`:
  - Adicionados `isUserSessionReady()` e `sendDocumentForCloud(...)` reutilizando a **mesma sessão `tdClient`** (zero cliente TDLib duplicado).
  - Rastreamento de progresso real via `UpdateFile` (`uploadedSize`) e conclusão/falha via `UpdateMessageSendSucceeded` / `UpdateMessageSendFailed`, com staged hardlink/cópia de 64 KB sem carregar o arquivo em RAM.
- `TelegramCloudManager.kt`:
  - Limite máximo elevado para `4.000 MB` (2 GB padrão / 4 GB Premium).
  - Prioridade estrita de arquivo único: (1) TDLib compartilhado do `TelegramExtensionManager`; (2) TDLib próprio do Cloud; (3) Bot API apenas para arquivos `<= 20 MB` sem split.
  - **Eliminado o fatiamento silencioso automático em partes de 18 MB** no envio; acima de 20 MB sem TDLib, o envio é bloqueado preservando o arquivo local intacto com mensagem localizada (`tg_cloud_single_file_requires_tdlib` nos 18 locales). Compatibilidade de *download* multipart legado mantida.
- **Ressalva transparente:** validação feita por compilação, auditoria de roteamento e contrato; não havia sessão pessoal TDLib autenticada no emulador para teste de upload > 20 MB ao vivo nesta rodada.

---

<a id="bloco-8"></a>
## Bloco 8 — Defaults de Fábrica, Logo Oficial Limpo e Preto Absoluto AMOLED

- `UiPreferences.kt`: `themeMode = ThemeMode.DARK` e `themeDarkAmoled = true` tanto no default quanto em `restoreNoxDefaults()`.
- `MoreScreen.kt`: removida a borda amarela exagerada ao redor de `ic_nox_large` (logo oficial limpo igual à `v0.3.7`).
- `NoxAppBackground.kt`: `NoxCosmicBackground` desenha `#000000` puro sem glows radiais roxos quando `isAmoled == true`.
- `TranslationPreferences.kt` / `TelegramPreferences.kt`: `autoTranslateAfterDownload = true`, `liveTranslateOnline = true`, `autoTranslateNovels = true`, `saveTranslationDirectlyInCbz = false`, `enableTelegramCloud = false` (confirmado em `Rodada055SuiteTest`).
- **Provas visuais:** `01_clean_home_amoled.png` (`Dark` + `Nox Obsidian Purple` + preto puro), `22_more_clean_logo_ltr.png` (logo limpo sem borda amarela + `#000000`), `23_settings_translations.png` (`Mega OCR • Mega Translator` ativos de fábrica) e `preview_clean_launch.png`.

---

<a id="bloco-9"></a>
## Bloco 9 — Varredura Global Roxo & Amarelo sobre Preto Absoluto (LTR + Árabe RTL)

- Telas inspecionadas diretamente via `read_file` no `emulator-5556`:
  - **LTR:** Onboarding (`01_clean_home_amoled.png`, `preview_clean_launch.png`), Biblioteca (`20_library_ltr.png`), Explorar/Fontes (`29b_sources_typed.png`, `29c_sources_cleared.png`), Mais (`22_more_clean_logo_ltr.png`), Traduções (`23_settings_translations.png`), Avançado (`24_settings_advanced.png`) e Debug info (`27_debug_info.png`).
  - **Árabe RTL:** Onboarding (`05_more_ar_rtl.png`) e Configurações Avançadas (`25_library_ar_rtl.png`) — espelhamento RTL íntegro, cabeçalhos em amarelo (`المكتبة`), switches roxos e zero vazamentos em inglês. Idioma restaurado após o teste (`--locales ""`).

---

<a id="bloco-10"></a>
## Bloco 10 — Gate Final, Zero Downgrade, 5 Novos APKs `preview`, `dexdump` `#78` e Instalação Limpa

### Testes unitários (4 módulos)
- `:domain:testDebugUnitTest`: **75/75 aprovados**
- `:core:common:testDebugUnitTest`: **3/3 aprovados**
- `:source-local:testDebugUnitTest`: **0 testes**
- `:app:testDebugUnitTest`: **944/945 aprovados** (`I18nCompletenessTest` nos **18 locales**, todas as suítes `SpeechBubble*`, `Rodada055SuiteTest`, `PageRangeTest`, `NovelMemoryCacheTest`, `StagedFileInstallTest`, `AotPageInpainterTest`, `NoxRodada032FinalClosureTest` verdes).
  - **Única falha (externa):** `Phase3ProfileAndSiteAuthUnitTest::liveContractSiteLoginDoesNotReturn403OrigemInvalidaWhenCookieJarHasAuthCookie()` recebeu HTTP `403` ao vivo de `projectnox.org`.
- **Total:** **1.022 / 1.023 aprovados**.

### 5 Novos APKs `preview` em `/home/awerkori/Downloads/` (+ `.sha256`)
| APK | Tamanho | SHA-256 |
|-----|---------|---------|
| `app-universal-preview.apk` | 286 MB | `0d3e5fe0e263a09aa608c25651e66150911d6514c1dcbe733ddb6030a8bea088` |
| `app-arm64-v8a-preview.apk` | 110 MB | `870d53f04a087ca82888fd431cb7687ba2743c49676ffecade7dec67c655189b` |
| `app-armeabi-v7a-preview.apk` | 99 MB | `907c2a438bb06984836cdf457fc7221356964ddc5d751da55ba39309d33f232a` |
| `app-x86-preview.apk` | 116 MB | `6d7651f84853704b71a001a6f9703a83c4470787f1548cbd6c9f4209b0001c84` |
| `app-x86_64-preview.apk` | 123 MB | `285258335fe138b7578502ce82f39aa89c14904ece7eea3282121ca281c6f697` |

### Verificação `dexdump` `#78` no novo `app-universal-preview.apk`
```text
Class descriptor  : 'Leu/kanade/tachiyomi/network/HttpException;'
    name          : 'getCode'
    type          : '()I'
```

### Instalação limpa & higiene
- `org.projectnox.nox.debug` (`app-universal-preview.apk`) instalado em `emulator-5556`, `pm clear`, aberto: **`PREVIEW_FATAL_EXCEPTIONS=0`**, `Dark` + `Nox Obsidian Purple` + preto puro `#000000` (`preview_clean_launch.png`).
- **Dados de teste limpos no emulador:** `pm clear org.projectnox.nox.dev`, `pm clear org.projectnox.nox.debug`, `rodada05_5_*` removido e locale restaurado (`""`).
- **Segurança:** `ZERO_TOKEN_LEAKS_CONFIRMED`.
- **Remoto:** ZERO `git push`, PR, tag, release ou comentário no GitHub.
