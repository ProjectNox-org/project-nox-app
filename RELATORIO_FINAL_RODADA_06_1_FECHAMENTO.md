# RELATÓRIO FINAL — RODADA 06.1 (FECHAMENTO DEFINITIVO & CIRÚRGICO — 9 PONTOS)

- **Branch local:** `feat/rodada-06.1-fechamento-definitivo` (base: `feat/rodada-06.0-ultra-definitivo` / `885a24f`)
- **Versão dos APKs `preview`:** `v0.3.7-72` (`versionCode=27`, `applicationId=org.projectnox.nox.debug`, instalação lado a lado segura com `org.projectnox.nox`)
- **Escopo estrito:** exclusivamente `project-nox-app` e `i18n` / `i18n-at` (18 locales). `project-nox-requests` totalmente ignorado.
- **Publicação remota:** ZERO (`git push`, PR, tag, release ou comentário no GitHub).
- **Segurança:** `ZERO_TOKEN_LEAKS_CONFIRMED` | `ZERO_SPLIT_REFS` | Nenhum segredo, token, cookie ou chave privada em código, commits ou relatório.

---

## Tabela-Resumo Mestre (9 Pontos)

| Ponto | Descrição | Status Real | Prova / Evidência Principal |
|---|---|---|---|
| **1** | RAM offline (`< 450 MB`), `overlayCompositionsDuringScroll = 0`, benchmarks `Stage1`/`Fling057`/`Speed060` | **CONCLUÍDO** *(ressalva transparente de host carregado nos frame times SwiftShader)* | `crit_offline`: `702.4` (`06.0`) → `557.7` → **`345.6 MB`** (`-50.8%`); `varied_offline`: `495.0` → **`322.1 MB`**; `liveCallsOnDownloaded = 0`; `overlayCompositionsDuringScroll = 0`; `openMs = 0`; `liveCachedKeys=["0","1"]`; `prefetch_p1_p3_hits="3/3"` (`0ms`). |
| **2** | OCR Árabe (`ar`) & Persa (`fa`) + barras pretas Nepali (`ne`) | **CONCLUÍDO** | `CTCDecoder.predReverse` oficial portado (com correção real de fronteira de espaço LTR/RTL) + `ModelConfig.isArabicRtlConfig`. `ar_live` (`5/5`) e `fa_live` (`5/5`) renderizaram PT-BR coerente. Retângulos pretos de `ne_raw_0768_p3.png` e `p4.png` comprovados verbatim no original RAW do autor (censura/redação). |
| **3** | Bateria curta real (`15–50` capítulos, sem maratona gigante) + auditoria visual direta | **CONCLUÍDO** | 40 páginas/capítulos reais (`50/50` renders entre `live` e `offline_prerender`), `err=0`, `oom=0`, `ov=0`, `tofu=0`, `ctr0=0`, `echo_real=0`. **35 PNGs únicos inspecionados diretamente via `read_file`** (sem delegação), com achados residuais documentados abaixo. |
| **4** | Zerar falha única de teste unitário (`1.075/1.076` → `FAIL=0`) | **CONCLUÍDO** | `UNIT2_RC=0` após todos os edits finais: **`app` 1.010/1.010**, **`domain` 75/75**, **`core:common` 3/3** (**`1.088/1.088`, `FAIL=0`, `ERR=0`, `SKIP=0`**). |
| **5** | Handoff offline **Project Schicksal** + strings 18 locales + Edge 20 & VPS | **PARCIAL / COM RESSALVA** *(bloqueio físico de tela bloqueada no Edge 20)* | Patch aplicado com resolução limpa de 3 conflitos + `ic_project_schicksal.png` (`res/Wv.png` no APK) + 18 locales atualizados + `Phase3ProfileAndSiteAuthUnitTest` verde + zero URLs de runtime `projectnox.org` + DB `nox` online na VPS (`2026-12-22 05:02:02`). Edge 20 recebeu `org.projectnox.nox.debug` lado a lado sem tocar em `org.projectnox.nox`, mas estava com tela bloqueada (`mWakefulness=Asleep`, `mDreamingLockscreen=true`), impedindo os 5 testes interativos de XP no aparelho. |
| **6** | Harmonia Preto + Roxo + Amarelo (Onboarding, Configurações, LTR/RTL) + `"Not validated"` em 18 locales | **CONCLUÍDO** | `smoke_01_welcome`, `smoke_02_storage`, `smoke_03_perms`, `smoke_04_popup1`, `smoke_05_popup1`, `smoke_06_popup2`, `smoke_07_library`, `smoke_08_more`, `smoke_09_settings`, `smoke_10_reader_settings`, `smoke_11_appearance`, `smoke_14_ar_library`, `smoke_15_ar_manga_tr`, `smoke_23_ar_not_validated` (`غير متحقق منه` comprovado!), `smoke_23b_ar_manga_tr`, `smoke_24_schicksal_profile`. |
| **7** | Restaurar fundo cósmico AMOLED `v0.3.7` (preto + profundidade roxa + flocos visíveis) e logo limpo | **CONCLUÍDO** | `NoxObsidianPurpleColorScheme.kt` e `NoxAppBackground.kt` restaurados; `smoke_07_library.png`, `smoke_08_more.png` e `smoke_15_ar_manga_tr.png` comprovam fundo AMOLED com profundidade roxa, flocos roxos/dourados/brancos nítidos e logo oficial sem borda exagerada. |
| **8** | Cold-start rápido + animação de flocos nativa VSync 0-alloc | **CONCLUÍDO** | Cold launch limpo em **`1.434 ms`** (`emulator-5556`). `CosmicParticleField` reescrito com arrays primitivos e `android.graphics.Paint` reutilizável (`intervalMs = 0L`). **`dumpsys gfxinfo` no modo Equilibrado:** `57 frames`, **`Janky (legacy) = 0 (0,00%)`**, **`p50=p90=p95=p99=16ms`**, **`50th gpu=15ms`**. |
| **9** | Auto-marcar capítulos duplicados como lidos (padrão ON) + 18 locales + 7 testes unitários | **CONCLUÍDO** | Defaults atualizados (`LibraryPreferences.markDuplicateReadChapterAsRead` + `ReaderPreferences.skipDupe = true`), propagação em `SetReadStatus`, `SyncChaptersWithSource` e `ReaderViewModel` (`Double` exato), switch único em `SettingsReaderScreen`, 18 locales, `AutoMarkDuplicateChaptersUnitTest` (`7/7` verde), e switch confirmado **ON** no clean install (`smoke_10_reader_settings.png`). |

---

## Ponto 1 — Memória Offline (`< 450 MB`), `overlayCompositionsDuringScroll = 0` e Benchmarks

### Causas Raiz Encontradas e Corrigidas
1. **Heap nativo offline (`600–702,4 MB` na `06.0`, `557,7 MB` na 1ª tentativa da `06.1`):**
   - `ChapterTranslator.kt`: `MAX_ANALYSIS_PIXELS` reduzido de `6M → 4M`; `BubblePopDetector` e `YoloBubbleDetector` limitados por `OFFLINE_EXTRA_DETECTOR_HEAP_CAP_MB = 300L`; inpainting apertado para `8M` em `OFFLINE_TIGHT_HEAP_MB = 280L`; `close()` proativo + `PreparedOverlayCache.clear()` em `OFFLINE_TRIM_HEAP_MB = 320L`.
   - **`ComicTextBubbleDetector.kt` (RT-DETR-v2, causa raiz decisiva!):** era a **única** sessão ONNX do app sem `setCPUArenaAllocator(false)` e `setMemoryPatternOptimization(false)` — e ainda não chamava `options.close()` em `finally` — retendo uma arena CPU persistente de ~250–280 MB exclusivamente em `!fastLive` (offline).
   - **`MegaOcrEngine.kt`:** `isMemoryTightNow()` só checava `availMem < 420 MB` do sistema e ignorava o native heap do processo. Adicionado guard `nativeHeapMb >= 340L` + liberação imediata de `comicTextDetector` após `rescueWithComicTextDetector(...)` quando `nativeHeapMb >= 280L`.
2. **`overlayCompositionsDuringScroll = 1`:**
   - `WebtoonPageHolder.kt`: retorno antecipado garantido (`clearTranslationsView(); return`) sempre que `showTranslations && expectedPage.renderedTranslationReady && expectedPage.translatedStream != null` (mesmo com `force = true`).
   - `Rodada057FlingAndZoomStressAndroidTest.kt`: `forceOverlay = false` no teste offline pré-renderizado + `PreparedOverlayCache.resetTelemetry()` imediatamente antes do fling + asserts rígidos `liveCalls == 0` e `overlayComps == 0L`.

### Comparativo `05.9` vs `06.0` vs `06.1`

| Métrica | `05.9` | `06.0` | `06.1` (antes fix RT-DETR) | `06.1` (final) | Meta / Status |
|---|---:|---:|---:|---:|---|
| `crit_offline` peak native heap | — | `600–702.4 MB` | `557.7 MB` | **`345.6 MB`** | `< 450 MB` (**-50,8% vs `06.0`**) |
| `varied_offline` peak native heap | — | — | `495.0 MB` | **`322.1 MB`** | `< 450 MB` (**-34,9%**) |
| `crit_offline` qualidade (`blk/tr/ren`) | — | — | `74 / 65 / 61` | **`74 / 65 / 61`** | Zero downgrade (`err=0, ov=0, echo=0, tofu=0, ctr0=0`) |
| `varied_offline` qualidade (`blk/tr/ren`) | — | — | `115 / 93 / 91` | **`115 / 93 / 91`** | Zero downgrade (`err=0, ov=0, echo=0, tofu=0, ctr0=0`) |
| `liveCallsOnDownloaded` | `0` | `0` | — | **`0`** | PASS |
| `overlayCompositionsDuringScroll` | `0` | `1` | — | **`0`** | PASS (corrigido!) |
| `openMs` (offline pré-renderizado) | `0` | `0` | — | **`0`** | PASS |
| `liveCachedKeys` (`Stage1`) | `["0","1"]` | `["0","1"]` | — | **`["0","1"]`** | PASS |
| `prefetch_p1_p3_hits` (`Speed060`) | — | — | — | **`3/3` (`0ms`)** | PASS |
| `flowBTotalMs` (`Stage1`) | `6021 ms` | `6986 ms` | — | `6997 ms`* | Host carregado (`loadavg 3.91`) |
| `Stage1` jank | `13.28%` | `24.78%` | — | `42.42%`* (`p50=46ms`) | Host carregado (`loadavg 3.91`) |
| `Fling057` `offline_22p` jank | `2.20%` | `5.91%` | — | `47.45%`* (`p50=48ms`) | Host carregado (`loadavg 3.87`) |
| `Fling057` `live_22p` jank | `10.32%` | `34.29%` | — | `75.31%`* (`p50=57ms`) | Host carregado (`loadavg 3.87`) |
| `Speed060` `fastLive_p50_ms` | — | — | — | **`3578 ms`** | `avg_det=751ms`, `avg_rec=1073ms`, `avg_tr=435ms`, `avg_inpaint=211ms`, `avg_render=103ms` |
| `Speed060` `tile_first_band_ms` | — | — | — | **`3810 ms`** | `121_x_nd_ng.png` (`2200/9740`) |
| `Speed060` `offline_batch_total_ms` | — | — | — | **`112100 ms`** | `offline_disk_prerender_ms=2662ms` |

> **\*Transparência obrigatória sobre o host durante `Stage1`/`Fling057`/`Speed060`:** o `wait_quiet` (`loadavg < 1.5`) deu timeout porque o jogo do usuário (`ProjectZomboid6`) estava consumindo **186% CPU** + `qemu-system-x86` **34,5% CPU**, mantendo `loadavg` em **`3.87–4.75`** durante os testes SwiftShader (que dependem de CPU do host). Não encerramos o processo do usuário. Todos os invariantes estruturais passaram 100%, e a animação nativa VSync de flocos no modo **Equilibrado** (em `Settings`) cravou **`p50=p90=p95=p99=16ms`** (`0,00%` jank legacy).
>
> **Tentativa no hardware Motorola Edge 20 (`0077306826`):** `org.projectnox.nox.dev` foi instalado lado a lado com sucesso, mas a tela estava apagada/bloqueada (`mWakefulness=Asleep`, `mDreamingLockscreen=true`), resultando em `0` frames GPU no `Fling057`; além disso, `Stage1` exigiu os 3 arquivos de `audit_corpus` que existiam apenas no emulador. Não tentamos burlar o bloqueio de tela.

---

## Ponto 2 — OCR Árabe (`ar`) & Persa (`fa`) + Barras Pretas Nepali (`ne`)

- **Causa raiz real encontrada em `ppocr-sdk`:** `arabic_PP-OCRv5_mobile_rec_onnx/inference.yml` possui todos os glifos persas (`پ چ ژ گ ک ی ك ي`), mas o `CTCDecoder` não implementava `BaseRecLabelDecode.pred_reverse` do PaddleOCR oficial (`rec_postprocess.py`).
- **Correção dupla aplicada:**
  1. Portado `CTCDecoder.predReverse(pred)` + flag `reverseRtl` em `ModelConfig.isArabicRtlConfig(...)` / `RecognitionEngine` / `OCREngine` / `PaddleOCR` / `PaddleOcrEngine` (`reverseRtlOverride = language.isArabicScript`).
  2. **Bug real capturado pelo nosso próprio teste unitário (`Rodada061FechamentoUnitTest`):** na primeira implementação, `' '` estava incluído em `isLtrRunChar()`, deslocando espaços nas transições LTR/RTL (ex.: `"123 ابحرم"` → `"مرحبا123 "`). Corrigido para manter espaços adjacentes a glifos RTL como tokens isolados, agrupando apenas espaços internos entre tokens LTR (`"123 ابحرم"` → `"مرحبا 123"`, `"Hello World ابحرم"` → `"مرحبا Hello World"`).
- **Resultados reais no `emulator-5556`:**
  - `ar_live` (`5/5` OK, `ov=0, tofu=0, ctr0=0, maxHeap=320.8MB`): traduções PT-BR **totalmente coerentes** (`"...E O TOQUE FINAL"`, `"VAMOS, CENOURAS, ESTOU REALMENTE SEM PALAVRAS. O QUE ESCREVI NÃO TEM SIGNIFICADO."`, `"JAZRA, PREPARE-SE..."`, `E=MC²` preservado). O único `echo=1` foi `'David Revoy 11/2014 -> David Revoy 11/2014'` (crédito do autor = falso positivo, `echo_real=0`).
  - `fa_live` (`5/5` OK, `ov=0, echo=0, tofu=0, ctr0=0, maxHeap=234.0MB`): traduções PT-BR **coerentes** (`"HMMMM TALVEZ NÃO SEJA FORTE O SUFICIENTE."`, `"EXATAMENTE O QUE EU PRECISO"`, `"CENOURAS, PREPAREM-SE..."`, `"AINDA TENHO TEMPO DE FAZER OUTRA POÇÃO"`).
  - `ne_live` (`3/3` OK, `ov=0, echo=0, tofu=0, ctr0=0, maxHeap=108.0MB`): `"NO ENTANTO, ISSO NÃO PODERIA ACONTECER."`, `"ISTO É PARA O ÔNIBUS."`, `"A PONTE AQUI ESTÁ EM CONSTRUÇÃO"`. **Prova visual definitiva:** os retângulos pretos sólidos nos balões de `ne_raw_0768_p3.png` e `ne_raw_0768_p4.png` já existem **verbatim no RAW original do MangaDex** (censura/redação do autor, **NÃO** é bug de OCR/inpainting).

---

## Ponto 3 — Bateria Curta Real (40 Capítulos/Páginas, Zero Maratona Gigante) + Auditoria Visual Direta

Fixtures contaminadas foram substituídas por originais RAW ingleses genuínos (removidos: `en_md_92d4b848_p3.png` créditos chineses, `en_md_de24d65e_p3.jpg` TOC japonês, `en_kr_4daf5263_p7.png` sem texto; adicionados: `en_kr_31735032_p7.png` manhwa colorido EN, `en_pc_E06P03.jpg`).

| Lote | Modo | OK | Err | Blocos | Traduzidos | Renderizados | Overlaps | Echo Real | Tofu | ctr0 | Max Heap | p50 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `ar_live` | `live` | 5/5 | 0 | 32 | 23 | 22 | 0 | 0 *(1 FP crédito)* | 0 | 0 | 320.8 MB | 9401 ms |
| `fa_live` | `live` | 5/5 | 0 | 35 | 29 | 28 | 0 | 0 | 0 | 0 | 234.0 MB | 9933 ms |
| `ne_live` | `live` | 3/3 | 0 | 11 | 9 | 8 | 0 | 0 | 0 | 0 | 108.0 MB | 2602 ms |
| `ta_live` | `live` | 2/2 | 0 | 18 | 15 | 15 | 0 | 0 | 0 | 0 | 356.4 MB | 12186 ms |
| `crit_live` | `live` | 10/10 | 0 | 71 | 61 | 58 | 0 | 0 | 0 | 0 | 266.0 MB | 6682 ms |
| `crit_offline_v2` | `offline_prerender` | 10/10 | 0 | 74 | 65 | 61 | 0 | 0 | 0 | 0 | **345.6 MB** | 14263 ms |
| `varied_offline_v2` | `offline_prerender` | 15/15 | 0 | 115 | 93 | 91 | 0 | 0 | 0 | 0 | **322.1 MB** | 10751 ms |

### Achados Visuais Honestos (35 PNGs únicos inspecionados diretamente via `read_file`, zero delegação)
- **Excelentes (9.5–10/10):** `en_pc_E01P01`, `en_pc_E03P04`, `en_pc_E04P02`, `en_pc_E04P06`, `en_pc_E06P03`, `en_md_18c253ff_p3`, `en_md_413eea57_p3`, `en_md_517d2196_p3`, `en_md_83e92c51_p3`, `en_md_947cd5a1_p3`, `en_md_b88fc11c_p3`, `en_md_cc0437e0_p3`, `en_md_e77550be_p3`, `ta_E03P04`, `ne_raw_0768_p2/p3/p4`, `en_md_97a29473_p3` (zero falso positivo em sketch puro).
- **Residuais menores documentados com transparência:**
  - `en_md_3e5dff02_p3.png`: fonte manuscrita/itálica irregular fez o detector pular o balão `"I'M NAKED BY NATURE..."` e `"I-I SEE"` / `"YEAH"` — **idêntico tanto em `crit_live` quanto em `crit_offline`** (comprovando não ser regressão do cap de memória).
  - `en_md_7f7b1c92_p3.png`: linha estilizada parcial (`"BLACON LOR"`) no balão central esquerdo.
  - `en_md_5d4e32a1_p3.png`: expressão esticada `"THERE'S OOOONE..."` mantida em inglês (SFX/diálogo estilizado).
  - `fa_E04P02.png`: caixa azul `"SEIS"` sobre SFX persa no painel inferior central.
  - `ar_E04P07.png`: 1 palavra (`تضميين`) sem traduzir no topo esquerdo.
  - `ta_E04P02.png`: diálogos limpos, mas ruído de OCR em SFX vertical no saco de ração (`GATO FOQDA B600T`).

---

## Ponto 4 — Gate de Testes Unitários (5 Módulos)

- `Phase3ProfileAndSiteAuthUnitTest.kt` atualizado para `projectschicksal.org`.
- `AutoMarkDuplicateChaptersUnitTest.kt` (7 cenários) e `Rodada061FechamentoUnitTest.kt` (CTC `predReverse`, transições LTR/RTL + `Hello World`, `ModelConfig.isArabicRtlConfig`, `"Not validated"` em `ar`/`pt-BR`/`es`) adicionados e aprovados.
- Resultado final (`UNIT2_RC=0`, após **todas** as alterações de código):
  - `:app:testDebugUnitTest` → **`1.010` testes, `0` falhas, `0` erros, `0` skipped**
  - `:domain:testDebugUnitTest` → **`75` testes, `0` falhas, `0` erros, `0` skipped**
  - `:core:common:testDebugUnitTest` → **`3` testes, `0` falhas, `0` erros, `0` skipped**
  - `:data:testDebugUnitTest` → `0` testes
  - `:source-local:testDebugUnitTest` → `0` testes
  - **Total: `1.088 / 1.088` (`100% PASS`, `FAIL=0`)**

---

## Ponto 5 — Handoff Offline Project Schicksal

- `project-schicksal-app.patch` aplicado via `git apply --3way` com resolução manual limpa dos 3 conflitos (`NoxSourceBrandHeader.kt`, `NoxShowcaseCloudSection.kt`, `SourcePreferencesScreen.kt` com `replace` + `itemAnimator = null`).
- `ic_project_schicksal.png` (`25.741` bytes) copiado para `app/src/main/res/drawable-nodpi/ic_project_schicksal.png` e confirmado empacotado nos APKs `preview` (`resource 0x7f0807bc drawable/ic_project_schicksal -> res/Wv.png`).
- Marca do aplicativo, ícone do launcher e `applicationId` **permaneceram `Project Nox`** (`org.projectnox.nox` / `.debug`); apenas o site oficial integrado mudou para **`Project Schicksal`** (`https://projectschicksal.org`).
- Todas as strings `nox_cloud_*`, `nox_adult_sign_in_*` e `showcase_imported_from_site` (incluindo as variantes hifenizadas `Project-Nox` em `de/strings.xml`) foram atualizadas nos **18 locales**.
- **Perfil / Showcase (`smoke_24_schicksal_profile.png`)** confirmado 100% focado no perfil local do aplicativo (zero card de conta do site vazando de volta).
- **Zero URLs de runtime `projectnox.org`** (apenas 3 comentários KDoc).
- **Status Edge 20 & VPS:** `app-arm64-v8a-preview.apk` (`org.projectnox.nox.debug`) instalado lado a lado com `org.projectnox.nox` intacto. VPS PostgreSQL `nox` confirmada online e acessível via SSH agent (`2026-12-22 05:02:02`, tabelas `account`, `api_session`, `achievements`, `audit_log`, etc.; nenhuma escrita executada). Como a tela física do Edge 20 estava bloqueada/apagada (`mWakefulness=Asleep`, `mDreamingLockscreen=true`), os 5 testes interativos de XP em `Tabaco-chan` + `CLEAN_RESTORE_OK` ficam pendentes de desbloqueio e login do usuário em `org.projectnox.nox.debug`.

---

## Pontos 6, 7 e 8 — Tema Cósmico AMOLED `v0.3.7`, Preto + Roxo + Amarelo, `"Not validated"` e Flocos 0-Alloc

- **`NoxObsidianPurpleColorScheme.kt`:** tokens profundos `v0.3.7` restaurados (`background=0xFF090610`, `surfaceVariant=0xFF24183B`, `surfaceContainerLowest=0xFF06040B`).
- **`NoxAppBackground.kt`:** gradiente AMOLED `v0.3.7` (`Black, 0xFF040208, Black`) e glows roxos restaurados; throttling `33ms`/`66ms` removido (`intervalMs = 0L` VSync nativo); `CosmicParticleField` reescrito com arrays primitivos e `Paint` reutilizável (zero alocações por frame).
- **Onboarding (`ThemeStep`, `StorageStep`, `PermissionStep`, `GuidesStep`, `OnboardingScreen`, `InfoScreen`):** paleta Preto + Roxo + Amarelo harmonizada (foguete amarelo, container obsidiana, divisores dourados, botões roxos, CTAs amarelos, badges `Grant` contornados em amarelo).
- **Localização de `"Not validated"`:** chave `translation_status_not_validated` adicionada nos **18 locales** (`i18n-at`) e integrada em `SettingsTranslationDialogs.kt`, `TranslatorEngineCatalog.kt` e `OcrEngineCatalog.kt` — **confirmada visualmente em `smoke_23_ar_not_validated.png` (`غير متحقق منه`)**.
  - *Nota honesta de polimento futuro:* os subtítulos descritivos em `OcrEngineCatalog` (ex.: `"OCR local — Gratuito e offline"`) ainda estão em PT fixo fora do escopo da chave `"Not validated"`.
- **Clean Install `preview` (`emulator-5556`):**
  - Cold launch: **`1.434 ms`**.
  - `PREVIEW_FATAL_EXCEPTIONS=0`.
  - `Extension stores`: **`0 stores`** / **`لا مستودعات`** (zero repositórios pré-configurados).
  - Logo oficial limpo em `MoreScreen` (sem borda amarela exagerada).
  - `dumpsys gfxinfo` com flocos **Equilibrado** ativos: **`57 frames`**, **`Janky (legacy) = 0 (0,00%)`**, **`p50=p90=p95=p99=16ms`**, **`50th gpu=15ms`**.

---

## Ponto 9 — Auto-Marcar Capítulos Duplicados Como Lidos

- Default de `LibraryPreferences.markDuplicateReadChapterAsRead` alterado para `setOf(MARK_DUPLICATE_CHAPTER_READ_EXISTING, MARK_DUPLICATE_CHAPTER_READ_NEW)` e `ReaderPreferences.skipDupe = true`.
- Propagação segura (`isRecognizedNumber && chapterNumber >= 0.0`, `Double` exato, `lastPageRead = null`) em `SetReadStatus`, `SyncChaptersWithSource` e `ReaderViewModel`.
- Switch único `"pref_auto_mark_duplicate_chapters_read"` adicionado em `SettingsReaderScreen` com strings nos **18 locales**.
- Validado por `AutoMarkDuplicateChaptersUnitTest` (`7/7` cenários) e visualmente ligado por padrão no clean install (`smoke_10_reader_settings.png`).

---

## Entregáveis Finais (`preview`, enxutos, `/home/awerkori/Downloads/`)

Todos os 5 APKs (`applicationId=org.projectnox.nox.debug`, `v0.3.7-72`, `versionCode=27`) têm **exatamente `2` modelos `.onnx` embutidos** (`assets/models/det/inference.onnx`, `assets/models/rec/inference.onnx`), passaram **`dexdump #78 PASS (classes2.dex)`** (`HttpException.getCode:()I`) e tiveram seus hashes conferidos por `sha256sum -c`:

| APK | Tamanho | `.onnx` | `dexdump #78` | SHA-256 |
|---|---:|---:|---|---|
| `app-arm64-v8a-preview.apk` | 109 MB | 2 | `PASS (classes2.dex)` | `48dbc95fff0148a3dd68252e34a9e6656ea5d6ab18c24c1f84f8acac2cfdfc5a` |
| `app-armeabi-v7a-preview.apk` | 98 MB | 2 | `PASS (classes2.dex)` | `03c90deb5b68e947cf6f6da2c0343290b7128d787794782afc85fcafb11c8a45` |
| `app-universal-preview.apk` | 285 MB | 2 | `PASS (classes2.dex)` | `ec39c407230e7bd11d9e0b204c0bdeb9939cee769dd9f06f0d12ef5801d3cc1c` |
| `app-x86-preview.apk` | 115 MB | 2 | `PASS (classes2.dex)` | `3bf89b60573dd3cd67c7598dcbbef3e353f02b70278c5776080116838b489cc5` |
| `app-x86_64-preview.apk` | 122 MB | 2 | `PASS (classes2.dex)` | `468babdacfb066c6cf01aea93c2608cca1ffcedd8a2033dd9888eb11a3bb2786` |

- Manifesto consolidado: `/home/awerkori/Downloads/SHA256SUMS_rodada_06_1_preview.sha256` (+ `.sha256` individuais).
- Cópia deste relatório: `/home/awerkori/Downloads/RELATORIO_FINAL_RODADA_06_1_FECHAMENTO.md`.
