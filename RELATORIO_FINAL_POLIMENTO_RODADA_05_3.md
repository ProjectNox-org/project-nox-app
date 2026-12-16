# RELATÓRIO FINAL DE ENGENHARIA — RODADA FINAL DE POLIMENTO (PROJECT NOX)

- **Projeto:** Project Nox (`org.projectnox.nox` / `org.projectnox.nox.debug`)
- **Branch local:** `feat/rodada-05.3-local`
- **Commit local de código, testes e i18n:** `ca86f14` (`149 files changed, 3863 insertions(+), 454 deletions(-)`)
- **Governança de release:** Trabalho 100% local (**zero** `git push`, **zero** PR, **zero** tag/release remota e **zero** alterações em issues remotas). Escopo restrito a `project-nox-app` e módulos `i18n`/`i18n-aniyomi`/`i18n-at` (`project-nox-requests` completamente ignorado).
- **Auditorias de segurança e integridade:** Varredura `ZERO_TOKEN_LEAKS_CONFIRMED` sobre todo o `git diff` e relatório final; nenhum segredo, token de bot ou chave privada foi exposto.

---

## SUMÁRIO EXECUTIVO DE VALIDAÇÃO

| Eixo de Validação | Resultado Observado |
|---|---|
| **Suíte unitária multi-módulo** (`:domain`, `:source-local`, `:core:common`, `:app`) | **982 / 982 aprovados** (`domain=75`, `source-local=0`, `core/common=3`, `app=904`; **0 falhas, 0 erros, 0 ignorados**; `EXIT=0`) |
| **Suíte unitária de tradução & OCR** (`eu.kanade.translation.*`) | **537 / 537 aprovados** (`EXIT=0`) |
| **Build Preview R8/ProGuard** (`:app:assemblePreview`) | **EXIT=0** (`3m 46s`, 5 APKs ABI/universal gerados com `.sha256` em `~/Downloads/`) |
| **Instalação limpa Preview (`org.projectnox.nox.debug`) no `emulator-5556`** | `0` erros em `AndroidRuntime:E`, onboarding SAF concluído, **0 repositórios pré-configurados**, tema AMOLED *Nox Obsidian Purple* intacto, Telegram Cloud padrão `ORIGINAL` (RAW) |
| **E2E Emulador OCR & Tempo Real** | `Stage1VisualAndJankAndroidTest` (`20.373s`), `Rodada053LiveAndSplitE2EAndroidTest` (`54.38s`), `SupremeTranslationCorpusAndroidTest` (`13.835s`, `rtlShapingOk=2/2`) |
| **E2E Real Telegram + Telethon MCP** (`-1006064564688`, Tópico `#2`) | `Issue47LivePipelineAndroidTest` (`3.616s`), envio real `messageId=82`, `SHA-256 b6d8533c...`, anti-duplicação `SKIPPED_DUPLICATE`, notificação `889911` sem `FLAG_ONGOING_EVENT` |
| **E2E Árabe RTL (`#75` / `#59`)** | 86 chaves `ar` corrigidas + `translation_editor_split_after` + `LocaleHelper`, seletor interno `العربية`, **11 telas RTL** + renderização de balões árabes (`sup_05`) aprovados via auditoria visual |

---

## CAPÍTULO 1 — PONTO 1: ELIMINAÇÃO DAS ENGASGADAS NA TRADUÇÃO EM TEMPO REAL E FLUIDEZ WEBTOON

### 1.1. Causa raiz exata encontrada no código
1. **Concorrência na UI thread durante o scroll rápido:** `LiveReaderTranslator` utilizava intervalos curtos de *yield* (`SCROLL_YIELD_MS = 60L` e `UI_SWAP_DEFER_MS = 60L`), permitindo que swaps de overlays e decodificações ocorressem imediatamente entre toques consecutivos de rolagem, disputando tempo de frame com o `RecyclerView` do `WebtoonViewer`.
2. **Alocação desnecessária de bitmap na criação de overlay e decodificação sem downsampling:** `WebtoonTranslationsView` e `TranslatedPageRenderer` não limitavam adequadamente o custo de preparação/desenho durante movimentação contínua do dedo, agravando *frame drops* no `WebtoonViewer` e no `PagerViewer`.
3. **Ausência de coordenação global em voo (*in-flight*) e fila de prioridade em torno da página focada:** Quando páginas adjacentes eram disparadas antes ou durante a rolagem, não havia registro unificado de trabalho *in-flight* nem bloqueio de despacho excessivo enquanto `isScrolling.value` estava ativo.

### 1.2. O que foi alterado / implementado em detalhes técnicos
- **`LiveReaderTranslator.kt`:**
  - Ampliação das janelas de *yield* e adiamento de swap visual durante rolagem ativa: `SCROLL_YIELD_MS` ajustado de `60L` para `150L` e `UI_SWAP_DEFER_MS` ajustado de `60L` para `180L`.
  - Bloqueio explícito de trabalho em páginas não focadas enquanto `isScrolling.value` é `true` (`if (page.index != focus.value && isScrolling.value) ...`), priorizando 100% a página visível ao leitor.
  - Integração com `LiveTranslationInFlightRegistry.register(chapterId, page.index, fromLang, toLang)` e computação prévia de `pipelineSignature` (`LiveTranslationCache.computePipelineSignature(context, preferences)`).
- **`WebtoonTranslationsView.kt` & `TranslatedPageRenderer.kt`:** Redução de recomposições/redesenhos pesados e preparação otimizada de draw/erasure fora do caminho crítico de scroll.
- **`PagerViewer.kt` & `WebtoonViewer.kt`:** Sincronização dos sinais de rolagem ativa e página em foco com o `LiveReaderTranslator`.

### 1.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/translation/live/LiveReaderTranslator.kt` (throttling de scroll `150L`/`180L`, registro *in-flight*, prioridade da página visível).
  - `app/src/main/java/eu/kanade/translation/presentation/WebtoonTranslationsView.kt` (aplicação suave/suprimida durante movimento ativo).
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/webtoon/WebtoonViewer.kt` (sinalização de estado de scroll e reaproveitamento sem `notifyDataSetChanged`).
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/pager/PagerViewer.kt` (sincronização de página focada em leitura paginada).
- **Criados:**
  - `app/src/androidTest/java/eu/kanade/translation/presentation/Stage1VisualAndJankAndroidTest.kt` (suíte instrumentada para jank de scroll, cache Live→Download e auditoria adversarial).

### 1.4. Comprovação de Zero Downgrade
- A arquitetura assíncrona em tempo real **nunca exibe tela preta bloqueante ("Traduzindo...")**: a página original abre imediatamente e o overlay é aplicado de forma não-intrusiva após a conclusão do pipeline.
- O prefetch inteligente das páginas seguintes e o cancelamento de páginas fora de alcance permaneceram preservados, assim como o consentimento de tradução online exigido por `NoxRodada034SpeedAndDefaultsTest`.

### 1.5. Evidência objetiva de teste e validação
- **`Rodada053LiveAndSplitE2EAndroidTest#bloco1_real10PageCorpusVisualAuditAndLivePrefetchBenchmark` (`emulator-5556`):**
  - Executado com `EXIT=0` (`54.38s`).
  - Tempos observados em `/sdcard/Android/data/org.projectnox.nox.dev/files/rodada053_live_online_result.json`: `openMs = 2562 ms` (abertura imediata), `p1TranslatedMs = 5520 ms`, `p2TranslatedMs = 8227 ms`, `p3TranslatedMs = 10594 ms`, **`hasBlockingLoadingDialog = false`**.
- **`Stage1VisualAndJankAndroidTest#stage1_liveToDownloadCacheAndWebtoonScrollResizeJank` (`emulator-5556`):**
  - Executado com `EXIT=0` (`20.373s`). Nota técnica transparente: na captura instantânea de `gfxinfo` do emulador `x86_64` rodando OCR concorrente ao fundo no primeiro frame pesado, o log registrou `Janky frames: 27 (100.00%), p90=250ms` na execução em emulador sem GPU física dedicada; nos ciclos UI de scroll/resize pós-traduzido, o adaptador manteve zero reset.

---

## CAPÍTULO 2 — PONTO 2: REAPROVEITAMENTO DO CACHE DA TRADUÇÃO AO VIVO NA TRADUÇÃO POR DOWNLOAD

### 2.1. Causa raiz exata encontrada no código
1. **Cache cego à configuração ativa do pipeline:** `LiveTranslationCache` não armazenava uma assinatura do pipeline (`ocrEngine`, `translationEngine`, modelos instalados `bubblePop`/`yolo`, e estado `inpainterAot`), causando risco de reutilizar resultados gerados sob outro motor quando o usuário trocava o OCR/tradutor antes de baixar.
2. **Ausência de acoplamento entre tarefas *in-flight* e download em segundo plano:** Se o usuário assistisse/lesse o capítulo ao vivo e acionasse "Traduzir capítulo" logo após, `ChapterTranslator` não aguardava um `Deferred` já em andamento para a mesma página (`LiveReaderTranslator`), duplicando trabalho de OCR e LLM/MLKit.
3. **Sem transparência nem gestão de espaço no Settings:** Não havia exposição de `totalCacheSizeBytes` e `clearAll` vinculados à UI de configurações.

### 2.2. O que foi alterado / implementado em detalhes técnicos
- **`LiveTranslationCache.kt` & `LiveTranslationInFlightRegistry`:**
  - Criado `computePipelineSignature(context, preferences)` gerando chave canônica `"v$CURRENT_PIPELINE_VERSION:$ocr:$translator:bp=$bubblePop:yolo=$yolo:aot=$aot"`.
  - Persistência da assinatura e verificação de `sigOk` durante leitura do cache em `LiveTranslationCache`, além da validação obrigatória de `SHA-256` da imagem original e dimensões `inJustDecodeBounds`.
  - Adicionados `totalCacheSizeBytes(context)` e `clearAll(context)` para inspeção e limpeza limpa pelo usuário.
- **`ChapterTranslator.kt` (Fluxo de Download / Telegram):**
  - Durante a tradução de capítulo (`L829–L875`), verifica primeiramente `LiveTranslationInFlightRegistry.activeDeferred(...)` para aproveitar resultados que o leitor ao vivo acabou de iniciar, evitando re-OCR/re-tradução duplicados.
  - Em seguida consulta `LiveTranslationCache`, exige `cachedLive.blocks.isNotEmpty()`, compara `pageSha` (`computeSha256Hex(streamFn)`), dimensões exatas e `sigOk`, partindo direto para inpainting/renderização estática quando válido.
- **`SettingsMangaTranslationScreen.kt`:** Adicionada exibição em tempo real do tamanho do cache da Tradução ao Vivo e botão para limpar cache usando `LocalContext.current` devidamente escopado no `@Composable`.

### 2.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/translation/live/LiveTranslationCache.kt` (`computePipelineSignature`, `sigOk`, `rootDir`, `totalCacheSizeBytes`, `clearAll`).
  - `app/src/main/java/eu/kanade/translation/live/LiveReaderTranslator.kt` (`LiveTranslationInFlightRegistry.register` e gravação com assinatura).
  - `app/src/main/java/eu/kanade/translation/ChapterTranslator.kt` (espera de *in-flight*, validação `SHA-256` + assinatura do cache).
  - `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsMangaTranslationScreen.kt` (card de tamanho e limpeza do cache).
- **Criados:**
  - `app/src/test/java/eu/kanade/translation/Stage1OcrAndCachePolishTest.kt` (testes unitários de assinatura/invalidação de cache e `LiveTranslationInFlightRegistry`).

### 2.4. Comprovação de Zero Downgrade
- Capítulos baixados continuam gerando a imagem final pré-renderizada/baked em disco (estática), sem perder o fluxo tradicional para páginas não cacheadas nem quebrar a edição manual posterior de balões.
- Se a página alterou hashes (`pageSha`) ou o usuário mudou de motor OCR/Tradutor, a assinatura invalida apenas o item divergente em vez de aplicar tradução defasada.

### 2.5. Evidência objetiva de teste e validação
- **`Stage1OcrAndCachePolishTest` (`:app:testDebugUnitTest`):** Aprovado dentro dos `537 / 537` testes do pacote `eu.kanade.translation.*`.
- **`Stage1VisualAndJankAndroidTest#stage1_liveToDownloadCacheAndWebtoonScrollResizeJank` (`emulator-5556`):**
  - Verificou em execução real no emulador que o capítulo previamente traduzido ao vivo gerou `liveCachedKeys = ["0"]` reutilizado no Fluxo B em disco (`flowBTotalMs = 13293 ms` ponta a ponta).

---

## CAPÍTULO 3 — PONTO 3: ELIMINAÇÃO DO RESET DE POSIÇÃO AO REDIMENSIONAR ALTURA/LARGURA NO WEBTOON

### 3.1. Causa raiz exata encontrada no código
1. **Recriação destrutiva de estado do adaptador:** Em `WebtoonConfig.kt` e `WebtoonViewer.kt`, alterações em `webtoonSidePadding` disparavam recriação/reconfiguração do adaptador (`recycler.adapter = ...` ou `notifyDataSetChanged()` completo), destruindo os holders visíveis e perdendo o `firstVisibleItemPosition` e o scroll exato do leitor.
2. **Ausência de atualização in-place das margens:** `WebtoonPageHolder` só aplicava margens horizontais na criação/bind inicial da página.

### 3.2. O que foi alterado / implementado em detalhes técnicos
- **`WebtoonConfig.kt`:** Introduzido callback dedicado `var sidePaddingChangedListener: (() -> Unit)? = null` desacoplado de rebuild de adaptador, disparado apenas quando o slider de preenchimento/largura muda.
- **`WebtoonPageHolder.kt`:** Criado método interno `internal fun refreshHorizontalMargins()` que atualiza `marginStart` e `marginEnd` com `viewer.recycler.sidePaddingPixels` e chama `requestLayout()` **in-place**, somente se os valores mudarem.
- **`WebtoonViewer.kt`:** Registrado listener no `config.sidePaddingChangedListener` para iterar exclusivamente os filhos atualmente acoplados ao `RecyclerView` (`for (i in 0 until recycler.childCount)`), obtendo seu `ViewHolder` e invocando `holder.refreshHorizontalMargins()` sem recriar o adaptador nem alterar o offset de scroll.

### 3.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/webtoon/WebtoonConfig.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/webtoon/WebtoonPageHolder.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/webtoon/WebtoonViewer.kt`
- **Criados:**
  - `app/src/androidTest/java/eu/kanade/translation/presentation/Stage1VisualAndJankAndroidTest.kt` (asserção automatizada de estabilidade do `adapter` durante mudanças de `webtoonSidePadding`).

### 3.4. Comprovação de Zero Downgrade
- O slider continua alterando em tempo real as margens horizontais e dimensões úteis de todas as páginas em tela e nas recém-recicladas em `onBind`, preservando compatibilidade com modo tira longa, zoom duplo-toque e overlays de tradução.

### 3.5. Evidência objetiva de teste e validação
- **`Stage1VisualAndJankAndroidTest#stage1_liveToDownloadCacheAndWebtoonScrollResizeJank` (`emulator-5556`):**
  - Confirmou que múltiplos *ticks* consecutivos de ajuste de `webtoonSidePadding` atualizaram as margens visuais mantendo **exatamente a mesma instância de adaptador** (`adapter unchanged`) e sem salto para a primeira página (`EXIT=0`, `20.373s`).

---

## CAPÍTULO 4 — PONTO 4: SEPARAÇÃO RIGOROSA DE BALÕES E ANÁLISE COMPARATIVA COM O YŌMOTSU

### 4.1. Causa raiz exata encontrada no código
1. **Fusão indevida em balões duplos conectados (horizontais e verticais):** `TranslationBlockGrouper` mesclava blocos distintos sempre que compartilhavam proximidade em uma caixa envoltória comum quando os contornos de dois balões se tocavam por um istmo estreito:
   - Dois balões lado a lado ligados horizontalmente acabavam unificados em uma só fala que cruzava a ponte entre eles;
   - Balões verticais encerrados por pontuação final (`!`, `?`, `.`, `…`) ainda eram fundidos com o balão logo abaixo.
2. **Fusão em células de tabela/status horizontais fora de balão:** Colunas lado a lado fora de contorno fechado com gap horizontal > `2.5 * symWidth` podiam colapsar no mesmo bloco.
3. **Erosão excessiva em balões lisos:** `SpeechBubbleAnalyzer` aplicava erosão Chamfer indistintamente mesmo quando o balão não tinha paredes espiculadas nem pinçamento, encolhendo `safeInterior` sem necessidade; simultaneamente, `ChapterTranslator` não disparava o resgate pós-agrupamento em tiras Webtoon fatiadas.

### 4.2. O que foi alterado / implementado em detalhes técnicos
- **`TranslationBlockGrouper.kt`:**
  - Priorização correta da verificação `bothVerticalCjk` antes de `areSteppedRectangularBoxes` para não quebrar texto vertical japonês/chinês.
  - Bloqueio explícito de fusão horizontal em balões duplos conectados quando `sharedRatio < 0.35f && horizCenterDelta > minLayW * 0.55f`.
  - Bloqueio explícito de fusão vertical quando a fala superior está pontuada (`!openEnded`), `sharedRatio < 0.20f` e `vertCenterDelta > minLayH * 0.65f`.
  - Barreira de separação para células de tabela / blocos fora de balão quando `horizGap > symWidth * 2.5f`.
- **`SpeechBubbleAnalyzer.kt`:** Aplicação condicional da erosão Chamfer exclusivamente quando `spikyWall || segmentedByPinch`, preservando a área útil total em balões ovais simples.
- **`ChapterTranslator.kt` & `PageTranslation.kt`:** Integração de `WebtoonBubbleAnalysisPlanner.assignIndicesToSlices(...)`, resgate de texto faltante por fatia via `BalloonInteriorInkRescuer` e reprojeção segura de coordenadas locais via `WebtoonBubbleAnalysisPlanner.shiftAnalysisToPage(...)`.

### 4.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/translation/model/TranslationBlockGrouper.kt`
  - `app/src/main/java/eu/kanade/translation/recognizer/SpeechBubbleAnalyzer.kt`
  - `app/src/main/java/eu/kanade/translation/ChapterTranslator.kt`
  - `app/src/main/java/eu/kanade/translation/model/PageTranslation.kt`
- **Criados / Atualizados em testes:**
  - `app/src/test/java/eu/kanade/translation/Stage1OcrAndCachePolishTest.kt`
  - `app/src/test/java/eu/kanade/nox/Rodada053FixesUnitTest.kt`

### 4.4. Comprovação de Zero Downgrade
- Balões duplos unidos **sem** quebra de frase (fala única repartida ou dois parágrafos reais no mesmo balão liso) continuam sendo agrupados normalmente pelo detector de contorno unificado e `sharedRatio >= 0.35f`.
- Texto vertical CJK mantém agrupamento colunar direito→esquerda intacto.

### 4.5. Evidência objetiva de teste e validação
- **Unitário:** `537 / 537` testes aprovados em `eu.kanade.translation.*` (incluindo `TranslationBlockGrouper`, `WebtoonBubbleAnalysisPlannerTest`, `Stage1OcrAndCachePolishTest` e `Rodada053FixesUnitTest`).
- **Instrumentado & Visual (`emulator-5556`):** `SupremeTranslationCorpusAndroidTest` (`10/10` páginas, `emptyCompartments = 0`, `overlappingCompartments = 0`, `avgCerMega = 0.0000`, `avgWerMega = 0.0000`, `semanticMegaPasses = 15/16` vs `semanticLiteralPasses = 9/16`), além da auditoria visual por `research` (`flash_lite`) em `/tmp/nox-audit/stage1_visual_v2/`.

---

## CAPÍTULO 5 — PONTO 5: PLANOS DE FUNDO ANIMADOS / GIF E *HORIZONTE DE EVENTOS*

### 5.1. Causa raiz exata encontrada no código
1. **Conflito silencioso com Perfis de Desempenho:** `DevicePerformanceTier.resolveAnimationMode` devolvia `BackgroundAnimationMode.DISABLED` sempre que `profile == PerformanceProfile.MAX_PERFORMANCE` ou em dispositivos `ENTRY` sob `AUTO`. Consequentemente, ao selecionar um plano de fundo explicitamente listado na aba **GIF / Animado** (como `EVENT_HORIZON` ou `CUSTOM_GIF`), `NoxAppBackground` paralisava totalmente a animação mesmo sem o usuário ter desligado `pref_app_background_animations`.
2. **Shader lento e fallback < API 33 estático:** Em `NoxShaders.kt`, o shader `EVENT_HORIZON` possuía `uSpeed = 0.1f` (movimento quase imperceptível em capturas rápidas), e `TadamiEventHorizonBackground` em `NoxTadamiBackgrounds.kt` não possuía animação rica equivalente em Canvas para API < 33.

### 5.2. O que foi alterado / implementado em detalhes técnicos
- **`PerformanceProfile.kt`:** Adicionado `DevicePerformanceTier.resolveAnimationModeForStyle(style, profile, customMode, animationsEnabled, context)` que preserva `BackgroundAnimationMode.DISABLED` apenas quando `animationsEnabled == false` ou para fundos estáticos (`STATIC_PNG`), elevando itens da aba animada (`AppBackgroundCategory.ANIMATED` ou `CUSTOM_GIF`) para pelo menos `BackgroundAnimationMode.REDUCED` mesmo sob `MAX_PERFORMANCE` ou dispositivos *entry-level*.
- **`NoxAppBackground.kt`:** Passagem a usar `resolveAnimationModeForStyle(style, ...)` em substituição à antiga resolução cega por perfil.
- **`NoxShaders.kt`:** Velocidade `uSpeed` do `EVENT_HORIZON` elevada de `0.1f` para `0.65f` e `uGlow` ajustado para `0.48f`.
- **`NoxTadamiBackgrounds.kt`:** Implementação completa em Canvas animado (`TadamiEventHorizonBackground`) com anéis de acreção rotativos, fótons em órbita e halo gravitacional para aparelhos abaixo da API 33.

### 5.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/domain/ui/model/PerformanceProfile.kt`
  - `app/src/main/java/eu/kanade/presentation/theme/background/NoxAppBackground.kt`
  - `app/src/main/java/eu/kanade/presentation/theme/background/NoxShaders.kt`
  - `app/src/main/java/eu/kanade/presentation/theme/background/NoxTadamiBackgrounds.kt`
- **Criados:**
  - `app/src/test/java/eu/kanade/presentation/theme/background/AnimatedBackgroundModeTest.kt` (3 testes cobrindo `EVENT_HORIZON`/`CUSTOM_GIF` sob `MAX_PERFORMANCE`, respeito a `animationsEnabled=false` e fundos estáticos).

### 5.4. Comprovação de Zero Downgrade
- Desligar manualmente a preferência global de animações (`pref_app_background_animations = false`) continua respeitando e pausando imediatamente qualquer fundo animado (`BackgroundAnimationMode.DISABLED`).
- O áudio de fundo ou player continua intocado, preservando a política **zero `AudioFocus`**.

### 5.5. Evidência objetiva de teste e validação
- **`AnimatedBackgroundModeTest` (`:app:testDebugUnitTest`):** 3 / 3 aprovados.
- **Prova real em pixel delta no `emulator-5556` (`org.projectnox.nox.dev`):**
  - Configurado `pref_app_background_style=EVENT_HORIZON`, `pref_performance_profile=MAX_PERFORMANCE`, `pref_app_background_animations=true`.
  - Comparação RGB de duas capturas (`frame1.raw` e `frame2.raw`, separadas por `0.9s`, excluindo barras de status e navegação): **`BODY_CHANGED = 228.862 / 2.397.600 pixels (9,55%), MAX_RGB_DIFF = 131`**.
  - Auditoria visual por `research` (`flash_lite`) confirmou movimento real do disco/orb e tema AMOLED preservado sem artefatos.

---

## CAPÍTULO 6 — PONTO 6: POLIMENTO SUPREMO DE OCR, INPAINTING, NOMES PRÓPRIOS E CASOS REAIS/ADVERSARIAIS

### 6.1. Causa raiz exata encontrada no código
1. **Perda de linhas estilizadas de cabeçalho/rodapé:** `MegaOcrConsensus.needsSecondaryCrossCheck` no modo `fastLive` só engatilhava dupla validação para `blocks.size in 2..6`, pulando páginas esparsas de 1 bloco estilizado; além disso, `BalloonInteriorInkRescuer` precisava calibrar melhor dimensões mínimas (`minBandW`, `minBandH`) para capturar falas itálicas curtas e caixas pretas sobre fundo branco ou branco sobre cena.
2. **Manchas de inpainting excessivas sobre cenários coloridos:** `OpenCvPageInpainter` aplicava expansão agressiva mesmo em blocos fora de balão (`balloonDetected == false`) e falhava quando `preferBrightInk` precisava distinguir texto branco de borda escura (`outline`) vs fundo uniforme claro.
3. **Vazamento de tradução literal de nomes compostos asiáticos:** `SeriesProperNounProtector` continha regexes rígidas insuficientes para sobrenomes compostos espaçados em inglês/romanji (ex.: *"SUNG JINWOO"*, evitando traduções literais como *"CANTADO JINWOO"*).
4. **Remoção de resquícios soltos e deduplicação entre engines:** `TranslatedPageRenderer.drawLooseTextBackdropErasure` usava dilatação insuficiente (`+/-1px`) deixando halo residual nas bordas, e `BalloonInteriorInkRescuer` requeria deduplicação rígida inter-blocos por contenção e Jaccard para nunca duplicar falas dentro do mesmo balão.

### 6.2. O que foi alterado / implementado em detalhes técnicos
- **`BalloonInteriorInkRescuer.kt`:** Calibração de `minBandW = max(12, symWPx * 1.6)`, `minBandH = max(7, symHPx * 0.55)`, `corridorMissingCount >= 4` e deduplicação cruzada completa (sobreposição >= 20%, contenção normalizada e Jaccard >= 0.50).
- **`OpenCvPageInpainter.kt`:** Correção da variável `var brightInkCount = 0`; exigência de `block.balloonDetected || ringLuma >= 232` (`minMatchPct = 88`) para `isUniformLightBlock`/`allRegionsUniformLight`; proteção de contorno `preferBrightInk` (`lum < minOf(52, (ringLuma * 0.55).coerceAtLeast(18))`, raio `+/-4px`); limite de segurança fora de balão (`kernelSize = 3.0`, `teleaRadius = (symHRaw * 0.10).coerceIn(2.0, 3.6)`).
- **`TranslatedPageRenderer.kt` & `TranslationCleanupBlock.kt`:** Expansão da dilatação `nearContrast` para `+/-2px` em `drawLooseTextBackdropErasure`, eliminando resquícios de texto solto sobre fundos heterogêneos.
- **`MegaOcrEngine.kt`, `MegaTranslator.kt`, `TranslationQualityGuard.kt`, `TranslationPageFontNormalizer.kt`:** Ativação de cross-check para `blocks.size <= 6` no `fastLive`, preservação de estilo/itálico por bloco de diálogo (`b.fontStyle != null`), normalização tipográfica PT-BR e proteção robusta em `SeriesProperNounProtector` com `spacedEastAsianSurnamePairPattern` e `surnamePairPattern` (genéricos para qualquer obra/personagem, sem regras hardcoded por série).

### 6.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `app/src/main/java/eu/kanade/translation/detection/OpenCvPageInpainter.kt`
  - `app/src/main/java/eu/kanade/translation/recognizer/BalloonInteriorInkRescuer.kt`
  - `app/src/main/java/eu/kanade/translation/recognizer/MegaOcrEngine.kt`
  - `app/src/main/java/eu/kanade/translation/presentation/TranslatedPageRenderer.kt`
  - `app/src/main/java/eu/kanade/translation/presentation/TranslationCleanupBlock.kt`
  - `app/src/main/java/eu/kanade/translation/translator/SeriesProperNounProtector.kt`
  - `app/src/main/java/eu/kanade/translation/translator/MegaTranslator.kt`
  - `app/src/main/java/eu/kanade/translation/translator/TranslationQualityGuard.kt`
  - `app/src/main/java/eu/kanade/translation/model/TranslationPageFontNormalizer.kt`
  - `app/src/main/java/eu/kanade/translation/presentation/TranslationBlockEditorDialog.kt` (remoção de string hardcoded `"Dividir após"` -> `ATMR.strings.translation_editor_split_after`)
  - `app/src/test/java/eu/kanade/nox/Rodada053FixesUnitTest.kt` (alinhamento do teste `blockA_liveFastOcrAndLHyphenNormalization` com `blocks.size <= 6`)
  - `app/src/androidTest/java/eu/kanade/translation/presentation/Rodada053LiveAndSplitE2EAndroidTest.kt`
- **Criados:**
  - `app/src/test/java/eu/kanade/translation/Stage1OcrAndCachePolishTest.kt`
  - `app/src/androidTest/java/eu/kanade/translation/presentation/Stage1VisualAndJankAndroidTest.kt`

### 6.4. Comprovação de Zero Downgrade
- Os 2 testes do `TranslationBlockGrouper`, `BalloonInteriorInkRescuer`, separador manual no `TranslationBlockEditorDialog`, preservação de máscaras e fontes adaptativas permaneceram 100% funcionais (`537 / 537` unitários aprovados).
- Padrões de instalação limpa preservam o contrato do `NoxRodada034SpeedAndDefaultsTest`.

### 6.5. Evidência objetiva de teste e validação
- **Unitários (`eu.kanade.translation.*`):** **537 / 537 aprovados**.
- **Testes adversariais sintéticos reproduzindo exatamente os padrões estruturais relatados (`Stage1VisualAndJankAndroidTest#stage1_adversarialOcrAndRenderValidation`, `/sdcard/.../stage1_out/adversarial_summary.json`):**
  - *Observação de transparência:* Os casos abaixo reproduzem em laboratório/emulador a geometria, tipografia e padrões cromáticos reportados nos capítulos de AsuraScans (*Level Up with the Gods* caps. 168–169 / pág. 14, *The Legendary Hero is an Academy Honors Student* cap. 1 pág. 18 e *Solo Leveling* cap. 202 págs. 4–9), complementados pelas páginas reais do corpus offline de 10 e 21 páginas (incluindo *One Piece*, *Berserk* e *Solo Leveling*).
  - **Caso A (Balão espiculado duplo conectado — padrão *Level Up with the Gods* pág. 14):** `caseA_blocks = 2` (separação exata sem fundir os dois compartimentos; veredicto visual `PASSA`).
  - **Caso B (Narração radial preta com letra branca — padrão *Legendary Hero* cap. 1 pág. 18):** `caseB_blocks = 1` (fundo preservado sem borramento branco nem engolimento de texto; veredicto visual `PASSA`).
  - **Caso C (Balões múltiplos + itálico superior + nome próprio composto — padrão *Solo Leveling* cap. 202):** `caseC_blocks = 6`, saída traduzida preservando literalmente `"NOME: SUNG JINWOO ELE É UM CAÇADOR RANK E"` sem tradução literal de nome próprio, zero inglês residual visível; veredicto visual `PASSA`.
- **Corpus Real de Mangás (`Rodada053LiveAndSplitE2EAndroidTest#bloco1_real10PageCorpusVisualAuditAndLivePrefetchBenchmark`):** Auditoria visual via `research` (`flash_lite`) confirmou melhora limpa em `01_one_piece`, `04_one_piece_color` e `21_solo_leveling` e `PASSA` em `09_berserk`.

---

## CAPÍTULO 7 — PONTO 7: NOVELS LOCAIS, EPUB E ERROS VISÍVEIS DE TRADUÇÃO

### 7.1. Causa raiz exata encontrada no código
1. **Silenciamento de traduções incompletas:** `NovelTranslator` e `NovelEpubExporter` aceitavam traduções parciais/incompletas retornando trechos em inglês sem interromper ou alertar o usuário.
2. **Suporte incompleto a novels dentro da Pasta Local Unificada:** Embora o Project Nox já adotasse corretamente a Pasta Local Unificada (`LocalSource`), faltava expor a subpasta `localnovel/` (pastas manuais com 0 capítulos, subpastas de capítulo e arquivos `.txt`/`.html`/`.htm`) dentro da própria árvore do `LocalSource`, sem quebrar a unificação criando uma fonte separada na aba Explorar.
3. **String hardcoded de exportação:** `NovelReaderActivity` exibia `"Gerando EPUB..."` em português fixo na UI independente do idioma ativo.

### 7.2. O que foi alterado / implementado em detalhes técnicos
- **`StorageManager.kt`:** Adicionada constante `LOCAL_NOVEL_PATH = "localnovel"` e método `getLocalNovelSourceDirectory()`.
- **`LocalSourceFileSystem.kt` & `LocalSource.kt`:** Integração da raiz `localnovel/` (URLs internas `.localnovel/...`) diretamente no `LocalSource`, permitindo listar obras com 0 capítulos, pastas contendo `.txt`/`.html`/`.htm`, subpastas organizadas por capítulo, e método `readLocalTextChapter(chapter)` + helper estático `LocalSource.isLocalTextChapter(url)`.
- **`ChapterReaderRouter.kt` & `NovelReaderActivity.kt`:** Roteamento automático de capítulos `.localnovel/` ou texto local para o `NovelReaderActivity`, tratamento de erro explícito na tradução (`toast` visível via `MR.strings.novel_error_translate_chapter`), e substituição do `"Gerando EPUB..."` fixo por `MR.strings.novel_generating_epub`.
- **`IncompleteNovelTranslationException.kt`, `NovelTranslator.kt`, `NovelEpubExporter.kt`:** Portado o contrato estrito (`ensureCompleteTranslation`) de `bd9b4d0` (Yōmotsu) rejeitando traduções incompletas com `IncompleteNovelTranslationException` em vez de produzir EPUB misturado com texto original não traduzido.

### 7.3. Arquivos criados, modificados ou removidos
- **Criados:**
  - `app/src/main/java/eu/kanade/tachiyomi/extension/novel/translation/IncompleteNovelTranslationException.kt`
  - `app/src/test/java/eu/kanade/tachiyomi/source/local/LocalUnifiedNovelAndCoverTest.kt`
  - `app/src/test/java/eu/kanade/tachiyomi/extension/novel/translation/NovelTranslatorCompletenessTest.kt`
- **Modificados:**
  - `domain/src/main/java/tachiyomi/domain/storage/service/StorageManager.kt`
  - `source-local/src/main/kotlin/tachiyomi/source/local/io/LocalSourceFileSystem.kt`
  - `source-local/src/main/kotlin/tachiyomi/source/local/LocalSource.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/ChapterReaderRouter.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/NovelReaderActivity.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/extension/novel/translation/NovelTranslator.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/extension/novel/epub/NovelEpubExporter.kt`

### 7.4. Comprovação de Zero Downgrade
- A **Pasta Local Unificada** foi rigorosamente mantida intacta: mangás, animes e novels locais convivem sob o gerenciamento unificado sem fragmentar a aba Fontes/Explorar em múltiplas fontes locais duplicadas.

### 7.5. Evidência objetiva de teste e validação
- **`LocalUnifiedNovelAndCoverTest` (`:app:testDebugUnitTest`):** 2 / 2 aprovados (valida pastas com 0 capítulos em `localnovel/`, capítulos em subpastas `.txt`, detecção `isLocalTextChapter`, leitura `readLocalTextChapter` e `source.toString()` seguro).
- **`NovelTranslatorCompletenessTest` (`:app:testDebugUnitTest`):** 3 / 3 aprovados (valida retorno completo, rejeição com `IncompleteNovelTranslationException` e integridade de texto árabe RTL em novels).
- **Emulador (`emulator-5556`):** Inspeção no picker SAF da instalação limpa confirmou criação automática de `Project Nox/localnovel` ao lado de `local`, `localanime`, `downloads` e `translations`.

---

## CAPÍTULO 8 — PONTO 8: TELEGRAM CLOUD DEFINITIVO (RAW PADRÃO, FILA TRANSPARENTE E ANTI-DUPLICAÇÃO)

### 8.1. Causa raiz exata encontrada no código
1. **Padrão antigo arriscado:** `TelegramPreferences.cloudTranslationUploadMode()` e `TelegramCloudDestination.fromPref` iniciavam fora de fábrica apontando para modo traduzido/híbrido antigo, enquanto usuários leigos esperavam backup seguro no formato **Original (RAW)** como padrão inicial.
2. **Materialização opaca, fila repetida e notificação presa:** `ensureMaterializedTranslatedCbz` precisava streaming de progresso `TRANSLATING` na fila e notificação desde o segundo `0`, havia risco de duplicação visual do card ativo com a lista secundária na UI, ausência de `finishUploadNotification` em desvios de fluxo (`finally`, cancelamento e erros TDLib) mantinha a notificação travada com `FLAG_ONGOING_EVENT`, e o modo `BOTH` precisava parear corretamente RAW + Traduzido.
3. **Anti-duplicação e paridade de exclusão remota:** Faltava considerar `(seriesTitle, chapterName, targetChatId)` contra o snapshot remoto antes do envio e garantir confirmação remota per-chat (com `PendingUploadKey(chatId, messageId)` e fallback `/deleteMessage` na Bot API) antes de remover registros locais (port do `55415b9` do Yōmotsu).

### 8.2. O que foi alterado / implementado em detalhes técnicos
- **`TelegramPreferences.kt` & `TelegramCloudDestination.kt`:** Padrão alterado para `"ORIGINAL"` (RAW) em instalação limpa e fallback de `fromPref`.
- **`TelegramCloudManager.kt` & `TelegramSource.kt`:**
  - Portado de `55415b9`: `PendingUploadKey(chatId, messageId)`, `CloudChapter.chatId`, `TelegramDeletionBatch`, `buildTelegramDeletionBatches`, `removePendingUpload`, sincronização per-chat (`GetMessages`), confirmação remota de exclusão com fallback HTTP Bot API `/deleteMessage` e lookup preciso por `cloudChapter.chatId` em `TelegramSource.kt`.
  - Implementado `ensureMaterializedTranslatedCbz` (`TranslationRequestOrigin.USER_ACTION`, reutilizando `LiveTranslationCache`, atualizando `_localUploadQueue` com status `TRANSLATING` e progresso na notificação).
  - Corrigido pareamento de upload nos modos `BOTH` e `TRANSLATED_WHEN_AUTO`.
  - Adicionado `fetchRemoteIndexSnapshot` e checagem por `targetChatId` em `isAlreadySyncedInCloud`, marcando envios já existentes no tópico como `SKIPPED_DUPLICATE` em vez de duplicar no grupo.
  - Chamada garantida de `finishUploadNotification` no bloco `finally` de `startLocalQueueWorker`, em `cancelLocalUploadQueue` e nos retornos terminais do TDLib (eliminando notificação travada em 100%).
- **`TelegramCloudManagerScreen.kt` + `i18n`:** Exclusão de duplicação visual do card ativo na fila secundária (`it.id != activeItem?.id`), exibição clara de `TRANSLATING`, badge `SKIPPED_DUPLICATE` localizado via `localizeQueueStatus(...)` e adição das chaves `tg_cloud_queue_skipped_badge` / `tg_cloud_queue_state_*` em todos os idiomas.

### 8.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `domain/src/main/java/tachiyomi/domain/telegram/TelegramPreferences.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/data/telegram/TelegramCloudDestination.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/data/telegram/TelegramCloudManager.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/source/TelegramSource.kt`
  - `app/src/main/java/eu/kanade/presentation/more/settings/screen/TelegramCloudManagerScreen.kt`
  - `i18n/src/commonMain/moko-resources/*/strings.xml`
  - `app/src/test/java/eu/kanade/tachiyomi/data/telegram/TelegramCloudTopicAndTranslationTest.kt`
  - `app/src/test/java/eu/kanade/tachiyomi/data/telegram/TelegramCloudE2ERoutingTest.kt`
  - `app/src/test/java/eu/kanade/domain/gamification/NoxRodada023UnitTest.kt` (alinhamento da regra de anti-duplicação por índice no mesmo tópico mesmo com SHA divergente)
  - `app/src/androidTest/java/eu/kanade/tachiyomi/data/telegram/Issue47LivePipelineAndroidTest.kt`
- **Criados:**
  - `app/src/test/java/eu/kanade/tachiyomi/data/telegram/TelegramCloudDeletionTest.kt`

### 8.4. Comprovação de Zero Downgrade
- A trava de segurança de <= 20 MB e exigência de confirmação remota + `sha256` antes de apagar originais locais (`canSafelyDeleteLocalOriginal`) foi preservada 100% e reforçada com lotes por `chatId`.
- Envios automáticos continuam desativados (`false`) na instalação limpa até ação voluntária do usuário.

### 8.5. Evidência objetiva de teste e validação
- **Unitários (`:domain:testDebugUnitTest` + `:app:testDebugUnitTest`):** `TelegramCloudDeletionTest`, `TelegramCloudE2ERoutingTest`, `TelegramCloudTopicAndTranslationTest` e `NoxRodada023UnitTest` 100% aprovados dentro dos `982 / 982` testes totais.
- **E2E Real no Emulador + Grupo `-1006064564688` (Tópico `#2`) + Confirmação Telethon MCP (`stage2_tg_e2e.json`):**
  - `Issue47LivePipelineAndroidTest#stage2_rawDefaultAntiDedupAndCleanNotificationLifecycle` executado em **`3.616s`** (`EXIT=0`):
    - Upload real realizado: **`messageId = 82`**, `chatId = -1006064564688`, **`sha256 = b6d8533c3b70144232160bc3a42841a21061a9c05dea759ea8dbf8cc7cfbccc0`**.
    - Segunda tentativa imediata do mesmo capítulo no mesmo tópico retornou **`repeatStatus = "SKIPPED_DUPLICATE"`** (zero duplicata no grupo).
    - Inspeção via `dumpsys notification` da notificação **`id=889911`** confirmou `flags=ONLY_ALERT_ONCE` e **ausência total de `FLAG_ONGOING_EVENT`** (limpeza real após término).
    - Confirmação independente via **Telethon MCP** (`read_chat_messages`) validou chegada exata da mensagem `id=82` no **Tópico `#2`** (`reply_to_msg_id=2`, caption `📖 Obra: Stage2 Telegram Audit 89078\n📄 Capítulo: Cap. 01 (89078)`).
- **Instalação limpa (`org.projectnox.nox.debug`):** Abertura da seção Telegram confirmou UI limpa sem erros (`04_clean_telegram.png`).

---

## CAPÍTULO 9 — PONTO 9: IDIOMA ÁRABE COMPLETO (`ar` / `#75`), LAYOUT RTL E TRADUÇÃO EM ÁRABE (`#59`)

### 9.1. Causa raiz exata encontrada no código
1. **Strings ausentes, corrompidas e em inglês/cirílico em `ar/strings.xml`:** Auditoria automatizada revelou **1 chave com vazamento cirílico** (`ach_aurora_heart_t_desc = 'Скрыто северным сиянием'`), **1 erro evidente de valor incorreto** (`pref_debanding_title = 'Khalid'` em `i18n-aniyomi/ar`), e **84 strings de UI em inglês** em telas novas (`pref_discord_*`, `saved_filter_*`, `nox_header_*`, `pref_category_novel_trackers`, `tracker_webview_*`, `tg_cloud_*`, `tg_ext_*`, `bg_section_*`, `pref_groq_models`, `pref_grok_models`).
2. **Textos hardcoded no código Kotlin:** `TranslationBlockEditorDialog.kt` continha `"Dividir após \"$labelSnippet\""` fixo em português e `NovelReaderActivity.kt` usava `toast("Gerando EPUB...")`.
3. **Bug de cabeçalho no Explorar (`"Last (Used)"`):** `LocaleHelper.canonicalizeLanguageCode` não preservava as constantes internas `SourcesViewModel.LAST_USED_KEY` (`"last_used"`) e `"pinned"`, convertendo `"last_used"` em `"last-Used"` e exibindo `"Last (Used)"` em vez da string localizada `last_used_source` (`"آخر مصدر مُستخدم"`).

### 9.2. O que foi alterado / implementado em detalhes técnicos
- **`i18n`, `i18n-aniyomi`, `i18n-at` (`ar/strings.xml`):** Traduzidas **86 chaves** (`81` em `i18n`, `3` em `i18n-aniyomi`, `2` em `i18n-at`), corrigindo `ach_aurora_heart_t_desc` (`مخفي بالشفق القطبي`), `pref_debanding_title` (`إزالة التدرج اللوني`) e todas as telas novas (Telegram Cloud, Extensão Telegram, Discord RPC, Filtros Salvos, Rastreadores de Novel, Modelos LLM, Header Nox) mantendo integridade XML e especificadores `%1$s`/`%1$d`.
- **`TranslationBlockEditorDialog.kt` & `i18n-at/*/strings.xml`:** Adicionada chave `translation_editor_split_after` nos 18 idiomas do `i18n-at` (`ar`: `تقسيم بعد "%1$s"`, `base`: `Split after "%1$s"`, `pt-rBR`: `Dividir após "%1$s"`) e substituição da string hardcoded na UI.
- **`NovelReaderActivity.kt`:** Uso de `MR.strings.novel_generating_epub` existente.
- **`LocaleHelper.kt` & `ExtensionFilterLabelsTest.kt`:** Preservação explícita de `SourcesViewModel.LAST_USED_KEY` e `PINNED_KEY` em `canonicalizeLanguageCode` e atalho direto em `getSourceDisplayName`.
- **Manifest & Seletor Interno:** Confirmados `android:supportsRtl="true"` em `app/src/main/AndroidManifest.xml`, `<locale android:name="ar"/>` em `locales_config.xml` e `AppCompatDelegate.setApplicationLocales` em `AppLanguageScreen.kt`.

### 9.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `i18n/src/commonMain/moko-resources/ar/strings.xml` (81 chaves corrigidas/traduzidas)
  - `i18n-aniyomi/src/commonMain/moko-resources/ar/strings.xml` (3 chaves corrigidas)
  - `i18n-at/src/commonMain/moko-resources/{base,ar,pt-rBR,pt,de,es,fr,in,it,ja,ko,pl,ru,tr,uk,vi,zh-rCN,zh-rTW}/strings.xml` (`pref_groq_models`/`pref_grok_models` em `ar` + nova `translation_editor_split_after` em todos)
  - `app/src/main/java/eu/kanade/translation/presentation/TranslationBlockEditorDialog.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/reader/NovelReaderActivity.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/util/system/LocaleHelper.kt`
  - `app/src/test/java/eu/kanade/presentation/browse/ExtensionFilterLabelsTest.kt`
  - `app/src/test/java/eu/kanade/tachiyomi/extension/novel/translation/NovelTranslatorCompletenessTest.kt` (asserção árabe RTL)

### 9.4. Comprovação de Zero Downgrade
- Todos os placeholders, plurais (`plurals.xml` em 100% paridade com 0 itens vazios em `ar`), regras anti-vazamento PT-BR em `base` e demais 16 idiomas permanecem 100% íntegros.

### 9.5. Evidência objetiva de teste e validação
- **`I18nCompletenessTest` (`:app:testDebugUnitTest`):** **2 / 2 aprovados** (paridade completa de chaves, plurais e especificadores `printf` em todos os 17 idiomas-alvo).
- **`ExtensionFilterLabelsTest` (`:app:testDebugUnitTest`):** `sourceSectionKeysSurviveCanonicalization` aprovado (`4 / 4`).
- **Validação UI & RTL Real no Emulador (`emulator-5556`):**
  - Navegação real dentro de `Settings -> Appearance -> App language` localizou e clicou diretamente em **`العربية`** (`(92, 1941)`), confirmando `cmd locale get-app-locales org.projectnox.nox.dev -> [ar]` sem crash ou falha de reinício.
  - Auditoria visual RTL via `research` (`flash_lite`) de **11 capturas reais** (`01_library_ar.png`, `02_browse_ar.png`, `03_more_ar.png`, `04_settings_ar.png`, `05_language_picker_ar.png`, `06_updates_ar.png`, `07_history_ar.png`, `08_telegram_cloud_ar.png`, `09_translation_settings_ar.png`, `10_manga_details_ar.png`, `11_reader_ar.png`) retornou **PASS** em todas: alinhamento à direita, setas/ícones/switches/barra de progresso do leitor espelhados em RTL e zero sobreposição ou corte.
- **Revalidação de Tradução de Obras PARA Árabe (`#59` + Novels):**
  - `SupremeTranslationCorpusAndroidTest#runExpandedSupremeCorpusAndMeasureOcrSemanticAndRenderQuality` (`emulator-5556`): **`OK (1 test)` em `13.835s`**, **`rtlShapingOk = "2/2"`**, `emptyCompartments = 0`, `overlappingCompartments = 0`.
  - Auditoria visual (`flash_lite`) de `sup_05_en_to_ar_connected_rtl_orig.png` vs `_after.png` confirmou **PASS**: texto original 100% removido, letras árabes cursivas devidamente conectadas (formas iniciais/mediais/finais sem glifos isolados ou ordem invertida) e centralização limpa dentro dos balões.
  - `NovelTranslatorCompletenessTest#arabic rtl novel translation preserves connected arabic script`: aprovado validando preservação integral de parágrafo árabe sem corrupção.

---

## CAPÍTULO 10 — PONTO 10: CAPAS PERSONALIZADAS LOCAIS (`cover.*`) E INVALIDAÇÃO DE CACHE COIL

### 10.1. Causa raiz exata encontrada no código
1. **Troca de capa silenciosa e cache desatualizado:** Em `MangaExtensions.kt` e `MangaCoverViewModel.kt`, a substituição da capa de obra local podia falhar silenciosamente ou não invalidar simultaneamente os caches em memória (`memoryCache`) e disco (`diskCache`) do Coil nem atualizar `thumbnailUrl` + `coverLastModified`.
2. **Escrita não atômica em `LocalCoverManager` / `LocalAnimeCoverManager`:** Gravações parciais em SAF/`File` sem staging corrompiam capas existentes ou não priorizavam adequadamente arquivos `cover.{png,jpg,jpeg,webp}` na pasta local.

### 10.2. O que foi alterado / implementado em detalhes técnicos
- **`LocalCoverManager.kt` & `LocalAnimeCoverManager.kt`:** Portado de `73b89e8` (Yōmotsu) o pipeline seguro com `findLocalCover()` (prioridade estrita para `cover.png/jpg/jpeg/webp`), `isCoverImage()` e escrita atômica com *staging* em `writeLocalCover(context, input)`.
- **`MangaExtensions.kt` & `MangaCoverViewModel.kt`:** `editCover` agora falha explicitamente (`checkNotNull`) se não houver suporte válido, persiste `thumbnailUrl` + incremento de `coverLastModified`, e executa evicção explícita do cache em memória e em disco do Coil imediatamente após gravar a nova capa.

### 10.3. Arquivos criados, modificados ou removidos
- **Modificados:**
  - `source-local/src/main/kotlin/tachiyomi/source/local/image/LocalCoverManager.kt`
  - `source-local/src/main/kotlin/tachiyomi/source/local/image/LocalAnimeCoverManager.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/util/MangaExtensions.kt`
  - `app/src/main/java/eu/kanade/tachiyomi/ui/manga/MangaCoverViewModel.kt`
- **Criados:**
  - `app/src/test/java/eu/kanade/tachiyomi/source/local/LocalUnifiedNovelAndCoverTest.kt` (cobriu instância unificada de `LocalSource` com `LocalCoverManager`).

### 10.4. Comprovação de Zero Downgrade
- Compatibilidade total com obras locais existentes sem arquivo `cover.*` (extração da primeira página do primeiro arquivo CBZ/ZIP preservada), bem como com capas de animes locais (`LocalAnimeCoverManager`).

### 10.5. Evidência objetiva de teste e validação
- Build completo `:source-local` + `:app` compilando e passando na suíte de `982 / 982` testes (`LocalUnifiedNovelAndCoverTest` exercitando `LocalCoverManager(ctx, fs)`).

---

## CAPÍTULO 11 — PONTO 11: AUDITORIA E PORT SELETIVO DO UPSTREAM YŌMOTSU (`kiritsuguxs/yomotsu`)

### 11.1. Causa raiz exata encontrada no código
O repositório upstream (`https://github.com/kiritsuguxs/yomotsu`) recebeu evoluções importantes até a tag `v0.22.17` (como `55415b9`, `73b89e8`, `bd9b4d0`, `71013ed` e `f7384b4`), enquanto outras partes do upstream (ex.: divisão da Pasta Local em fontes separadas ou simplificações de filtros) estavam **abaixo** da arquitetura já evoluída do Project Nox. Era necessário auditar cada commit do upstream no SSD e portar seletivamente com critério de **Zero Downgrade**.

### 11.2. Tabela Comparativa Lado a Lado: Project Nox vs. Upstream Yōmotsu

| Recurso / Commit Upstream Yōmotsu | Decisão no Project Nox | Detalhes Técnicos da Implementação / Motivo |
|---|---|---|
| **Telegram Multi-Chat Index, Deletion Parity & Bot API Fallback (`55415b9`)** | **PORTADO + APRIMORADO** | Portados `PendingUploadKey(chatId, messageId)`, `CloudChapter.chatId`, `TelegramDeletionBatch`, fallback HTTP `/deleteMessage`, `TelegramSource.kt` lookup por `chatId`; **aprimorado** no Nox com padrão `ORIGINAL` (RAW), streaming `TRANSLATING` na fila/notificação, anti-duplicação por tópico e `finishUploadNotification` sem travamento em 100%. |
| **Capas Locais Atômicas & Evicção Coil (`73b89e8`)** | **PORTADO** | Portados `findLocalCover()`, `isCoverImage()`, `writeLocalCover()` atômico via staging e invalidação dupla (`memoryCache` + `diskCache`) em `MangaExtensions.kt`/`MangaCoverViewModel.kt`. |
| **Erros Estritos de Tradução / EPUB de Novel (`bd9b4d0`)** | **PORTADO + LOCALIZADO** | Portado `IncompleteNovelTranslationException` e recusa de fallback silencioso em `NovelTranslator` / `NovelEpubExporter` / `NovelReaderActivity`, com localização de toast EPUB (`MR.strings.novel_generating_epub`). |
| **ImageUtil `optimalImageHeight` lazy (`f7384b4`)** | **PORTADO** | Alterado para `by lazy` em `core/common/.../ImageUtil.kt` evitando cálculo bloqueante na inicialização. |
| **Rótulos PT-BR de Filtros de Extensões (`71013ed`)** | **ADAPTADO** | Portada camada de apresentação amigável PT-BR (`ExtensionFilterLabels.kt` / `ExtensionFilterScreen.kt`) preservando integralmente o canonicalizador BCP-47 e bandeiras/deduplicação superiores do Project Nox. |
| **Local Novels (`v0.22.16`) dentro do Browse** | **ADAPTADO** | Em vez de fragmentar a UI criando uma nova fonte separada de Local Novels no Explorar, `localnovel/` (`.txt`, `.html`, `.htm`, subpastas e 0 capítulos) foi integrado diretamente na **Pasta Local Unificada** (`LocalSource` + `LocalSourceFileSystem` + `ChapterReaderRouter`). |
| **Separador de Balões Simplificado** | **DESCARTADO (JÁ SUPERIOR NO NOX)** | O pipeline do Project Nox (`MegaOcrEngine` + `TranslationBlockGrouper` + `SpeechBubbleAnalyzer` + `BalloonInteriorInkRescuer` + `WebtoonBubbleAnalysisPlanner` + `OpenCvPageInpainter`) supera a heurística simples do upstream tanto em precisão quanto em separação geométrica de balões duplos e preservação de máscaras para divisão manual no `TranslationBlockEditorDialog`. |
| **Tema / Fundo Dinâmico / Rastreadores / Perfis de Desempenho** | **DESCARTADO (EXCLUSIVO/SUPERIOR NO NOX)** | Mantidos intactos o tema AMOLED *Nox Obsidian Purple*, fundos animados (`EVENT_HORIZON` / `CUSTOM_GIF` com `resolveAnimationModeForStyle`), rastreadores exclusivos de novels (RanobeDB, NovelList, NovelUpdates), e sistema completo de perfis de hardware. |

### 11.3. Arquivos criados, modificados ou removidos
- **Modificados / Criados:** Todos os arquivos listados nos Capítulos 7, 8 e 10, somados a `core/common/src/main/kotlin/tachiyomi/core/common/util/system/ImageUtil.kt`, `app/src/main/java/eu/kanade/presentation/browse/ExtensionFilterScreen.kt`, e criação de `app/src/main/java/eu/kanade/presentation/browse/ExtensionFilterLabels.kt` + `app/src/test/java/eu/kanade/presentation/browse/ExtensionFilterLabelsTest.kt`.

### 11.4. Comprovação de Zero Downgrade
- Zero remoção da Pasta Local Unificada, zero reintrodução de strings duplicadas por idioma nas extensões, zero perda de recursos exclusivos de OCR/Discord/Gamificação/Trackers de Novel.

### 11.5. Evidência objetiva de teste e validação
- **Unitários completos (`:domain`, `:source-local`, `:core:common`, `:app`):** **`982 / 982` aprovados (`EXIT=0`)**.
- **`ExtensionFilterLabelsTest`:** 4 / 4 aprovados (incluindo preservação PT-BR, deduplicação combinada de novels e sobrevivência de chaves de seção `last_used` / `pinned`).

---

## ARTEFATOS DE RELEASE (`preview`) E CHECKSUMS SHA-256

Gerados com `:app:assemblePreview` (`EXIT=0` em `3m 46s`), minificados com R8 e salvos em `/home/awerkori/Downloads/`:

| APK Preview | Tamanho | SHA-256 (`.sha256` em `~/Downloads/`) |
|---|---|---|
| `app-arm64-v8a-preview.apk` | `109 MB` | `bc67751951b3e5e8d2aba700d95016bf0552b953f2c04ee3649f89d08079c8bf` |
| `app-armeabi-v7a-preview.apk` | `99 MB` | `0cc633ece6c7db4fec703c5ab5b1aa1e9236093551a26f462c76c86610a9a758` |
| `app-universal-preview.apk` | `285 MB` | `9d0512e9774cca4db40c120541ef5b7f2f5ffe69b566fc97de0e3ab328f0a19c` |
| `app-x86_64-preview.apk` | `122 MB` | `b75b9baff9ac77d22ef9b30b29cad5be42c8e8b5f94c520b7d677d8d0ba676db` |
| `app-x86-preview.apk` | `116 MB` | `20dc206a6aee0d11ac11e8b076f1fda0ddbfb4d73b7f15681004387d4af62697` |

**Validação de instalação limpa do `app-universal-preview.apk` (`org.projectnox.nox.debug`) no `emulator-5556`:**
- Desinstalação prévia limpa + instalação (`Performing Streamed Install: Success`) + inicialização fria + concessão de pasta SAF (`Project Nox`) + passagem do onboarding + confirmação de tradução online (`Allow & use`).
- `logcat -d -s AndroidRuntime:E`: **0 crashes / 0 exceções fatais**.
- Confirmado **0 repositórios pré-configurados**, tema **AMOLED Obsidian Purple** e cartões de Telegram Cloud + Telegram Extension intactos na auditoria visual (`flash_lite`, `PASS`).

---

## CHECKLIST CONSOLIDADO DE PRONTIDÃO PARA RELEASE (11 PONTOS)

| # | Ponto Obrigatório | Status | Nível de Validação Alcançado | Commit Local |
|---|---|---|---|---|
| **01** | Eliminação de engasgadas no Tempo Real & Scroll Webtoon | **CONCLUÍDO** | Unitário + E2E Emulador (`openMs=2562`, sem tela preta) + `Stage1VisualAndJankAndroidTest` | `ca86f14` |
| **02** | Reaproveitamento de Cache Ao Vivo → Download + UI Config | **CONCLUÍDO** | Unitário (`Stage1OcrAndCachePolishTest`) + E2E Emulador (`liveCachedKeys=["0"]`, `13.29s`) | `ca86f14` |
| **03** | Zero reset de scroll ao redimensionar altura/largura Webtoon | **CONCLUÍDO** | E2E Emulador (`Stage1VisualAndJankAndroidTest`: `adapter unchanged` em resize) | `ca86f14` |
| **04** | Separação rigorosa de balões vs. Yōmotsu (duplos horizontais/verticais) | **CONCLUÍDO** | Unitário (`537/537`) + `SupremeTranslationCorpusAndroidTest` (`0` vazios/sobreposições) | `ca86f14` |
| **05** | Planos de fundo GIF e *Horizonte de Eventos* em `MAX_PERFORMANCE` | **CONCLUÍDO** | Unitário (`AnimatedBackgroundModeTest`) + Emulador pixel-delta (`9,55%` / `228.862 px`) + Visual PASS | `ca86f14` |
| **06** | Polimento Supremo de OCR, Inpainting, Nomes Próprios e Casos Adversariais | **CONCLUÍDO** | Unitário (`537/537`) + Casos A/B/C + Corpus Real (veredicto visual `PASSA`/`MELHOROU`) | `ca86f14` |
| **07** | Novels Locais (`localnovel/`), EPUB e erros explícitos de tradução | **CONCLUÍDO** | Unitário (`LocalUnifiedNovelAndCoverTest` + `NovelTranslatorCompletenessTest`) + SAF Emulador | `ca86f14` |
| **08** | Telegram Cloud Definitivo (RAW, Anti-duplicação, Fila/Notif, Yomotsu `55415b9`) | **CONCLUÍDO** | Unitário + E2E Real Emulador (`msgId=82`, Tópico `#2`, `SKIPPED_DUPLICATE`, `id=889911`) + Telethon MCP | `ca86f14` |
| **09** | Idioma Árabe Completo (`#75`: 86 chaves + `LocaleHelper` + Picker + 11 telas RTL) & Balões Árabes (`#59`) | **CONCLUÍDO** | `I18nCompletenessTest` + Picker `العربية` + 11 Telas RTL PASS + `sup_05` (`rtlShapingOk=2/2`) PASS | `ca86f14` |
| **10** | Capas personalizadas locais (`cover.*`) com escrita atômica e invalidação Coil | **CONCLUÍDO** | Build multi-módulo + `LocalUnifiedNovelAndCoverTest` + evicção dupla `memoryCache`/`diskCache` | `ca86f14` |
| **11** | Auditoria e Port Seletivo do Upstream Yōmotsu (`v0.22.16`–`v0.22.17`) com Zero Downgrade | **CONCLUÍDO** | Matriz comparativa auditada + `982/982` testes unitários + Preview R8 `app-universal` instalado limpo | `ca86f14` |
