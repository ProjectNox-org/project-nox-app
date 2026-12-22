# RELATÓRIO FINAL — RODADA 06.3: AUDITORIA PROFUNDA & PERFEIÇÃO DEFINITIVA DE OCR / TRADUÇÃO (PROJECT NOX)

**Data de conclusão:** `2026-12-22 13:47 BRT` (`2026-12-22T16:47:48Z`)
**Branch local:** `feat/rodada-06.3-ocr-overnight-definitivo` (base: `feat/rodada-06.2-polimento-final` @ `0f9f1ff`; backup `backup/06.2-antes-fechamento-final` @ `761ea77`)
**Versão dos APKs `preview`:** `v0.3.7-116` (`versionCode=28`, `org.projectnox.nox.debug`)
**Versões do pipeline OCR/Tradução:** `LiveTranslationCache.CURRENT_PIPELINE_VERSION = 8` | `TranslatedChapterStore.CURRENT_PIPELINE_VERSION = 7`
**Orçamento de tempo:** início `2026-12-22T09:26:29Z` (`06:26 BRT`) → conclusão `~13:47 BRT` (`~7,35h` decorridas — dentro da meta de `10h` / `16:26 BRT` e muito abaixo do teto rígido de `12h` / `18:26 BRT`). Pausa única por cota registrada: `13:42:14Z -> 15:29:46Z` (`Helium` HTTP 429 `RESOURCE_EXHAUSTED`, recuperada normalmente).
**Política de publicação e escopo:** 100% local (**ZERO** `git push`, PR, tag, release ou comentário no GitHub; `project-nox-requests` ignorado; **ZERO** testes de XP/banco na VPS; dispositivo exclusivo **`emulator-5556`** — Motorola Edge 20 `0077306826` intocado).

---

## 1. Resumo Executivo

| Etapa / Frente | Status | Evidência objetiva |
|---|---|---|
| **Ciclo 1 (`f8a2189`) — Webtoon colorido (`My Girlfriend's Corruption` Ch. 54, 98p)** | **CONCLUÍDO** | `failures=0`, `live_peak_heap_mb=332.92`, `native_heap_pss_kb: 205604 -> 195060`. Corrigido `~` expressivo, emenda `p13/p14`, balão hexagonal cinza `#DEDFDE` (`p15`), lixo SFX Hangul e paridade `fastLive`. |
| **Ciclo 1b (`1b82ed1`) — Residuais Ch. 54 (`p25`, `p33`, reticências)** | **CONCLUÍDO** | `failures=0`, `live_peak_heap_mb=351.59`, `native_heap_pss_kb=149496`. Divisão diagonal de balão duplo em `8` (`p25`, `2 -> 3` blocos), piso físico de contorno (`p33`) e correção `WHAT..? -> O QUE...?`. |
| **Ciclo 2 + 2b (`2e814aa`) — 3 gêneros reais (`Solo Leveling`, `Kagurabachi`, `Horimiya`)** | **CONCLUÍDO** | `failures=0`, heap reduzido em todos os 3 (`SL 457.85->337.53 MB`, `KB 499.28->277.45 MB`, `HM 519.28->425.10 MB`), `HM analyzeMs` **`6172–9172ms -> med=1835 max=3868ms` (-60%+)**. Ranks RPG (`E-RANK -> NÍVEL E`), colunas lado a lado, resgate de tinta negrito/itálico e splitter heterogêneo SFX/balão. |
| **Ciclo 2c (`965c9b5`) — 3 residuais P0 (`SL p73`, `KB p30`, `HM p30`)** | **CONCLUÍDO** | **3/3 validados visualmente:** `SL p73` (`heap=236.98 MB`), `KB p30` (`heap=243.66 MB`, colunas encostadas separadas), `HM p30` (`heap=330.99 MB`, balão sangrado na borda resgatado). |
| **Ciclo 3 + 3b (`364dc23`) — Tall, Manhua, Dark & Multilíngue** | **CONCLUÍDO** | `ORV Ch.1` (`heap 596.21->417.61 MB`, `analyzeMs max 24924->12283ms`), `NoxTall9740` (`690x9740` baixado v6: `tiles=12, blocks=31, failures=0`), `Devil Butler Ch.1` (`heap=380.16 MB`, 6/6 mosaicos limpos), `CSM Ch.1` (`p24` fundo preto sólido sem vazamento `"THAT MUCH?"`, `heap 468.93->425.66 MB`), `cat8_multilang` (`JP/KR/ZH->PT` + `EN->AR` RTL conectado). |
| **Gate Unitário 5 módulos (`f774e0b`)** | **CONCLUÍDO** | **`1.114/1.114 PASS` (`fail=0, err=0, skip=0`)** — `:app` `1.036`, `:domain` `75`, `:core:common` `3`, `:data` `0`, `:source-local` `0` (inclui `Rodada063OcrOvernightUnitTest` `20/20`). Fix exclusivo de mock obsoleto em `Rodada053FixesUnitTest.kt` (`getPixels()` + nova instância). |
| **Benchmarks Instrumentados (`emulator-5556`)** | **CONCLUÍDO** | **4/4 PASS** (`LOAD_PRE=4.70 -> LOAD_POST=3.91`): `Rodada057FlingAndZoomStressAndroidTest` (offline `2.17%` janky, `openMs=0`, `liveCallsOnDownloaded=0`, `overlayCompositionsDuringScroll=0`), `Rodada060SpeedBenchmarkAndroidTest` (`fastLive_p50=3633ms`, `prefetch 3/3 em 0ms`, `tile_first_band=4048ms`, `offline_disk_prerender=2353ms`), `Stage1VisualAndJankAndroidTest` (`2/2 PASS`, `flowBTotalMs=5693ms`, `RANK E`). |
| **Higiene & Travas de Segurança** | **CONCLUÍDO** | `TEMPORARIOS_ABSENT=OK`, `MERGE_TREE_RC=0` vs `origin/main`, `ZERO_TOKEN_LEAKS_CONFIRMED`, `ZERO_SPLIT_REFS`, **0 repositórios pré-configurados** no código. |
| **5 APKs `preview` enxutos (`v0.3.7-116`, `versionCode=28`)** | **CONCLUÍDO** | Copiados para `/home/awerkori/Downloads/` com `.sha256` individuais + `SHA256SUMS_rodada_06_3_preview.sha256` (**`sha256sum -c`: 5/5 OK**). Todos com **`onnx=2`** e **`dexdump #78 PASS(classes2.dex)`**. |
| **Clean-install Smoke Test (`app-x86_64-preview.apk`)** | **CONCLUÍDO** | `cold launch=810ms`, onboarding + Pop-up 1 (`Allow & use`) + Pop-up 2 (`42 MB`, `Not now`) OK, **`PREVIEW_FATAL_EXCEPTIONS=0`**. `smoke_01_library.png`, `smoke_02_browse.png` e `smoke_03_more.png` inspecionados diretamente via `read_file`. |

---

## 2. Linha de Commits da Rodada 06.3 (sobre `0f9f1ff`)

| Commit | Tipo | Escopo principal |
|---|---|---|
| `f8a2189` | `fix(06.3-c1)` | Preserva `~` expressivo (`CHAIRMAN~!! -> PRESIDENTE~!!`), clamps de costura `p13/p14`, fundo cinza `#DEDFDE` (`p15`), filtro SFX Hangul, `collapseRepeatedBalloonTranslation()`, `fixPantingAndEllipsisArtifacts()`, `needsContrastRescue` / `RT-DETR-v2` / `BubblePopDetector` no `fastLive`. (`10 files, +428/-34`) |
| `1b82ed1` | `fix(06.3-c1b)` | Divisão diagonal em figura-8 (`PanelBarrierDetector.hasConnectedBalloonPinch`), `wallDist` / `sliceFilled` / piso físico de contorno em `SpeechBubbleAnalyzer.analyzeContour2D` + defesa em profundidade em `TranslatedPageRenderer.planBlockText`, reparo seguro de reticências de 2 pontos (`WHAT..? -> O QUE...?`). (`7 files, +313/-36`) |
| `2e814aa` | `fix(06.3-c2b)` | Reverte `LIVE_MAX_ANALYSIS_PIXELS` `2.8M -> 1.6M`, cache `pixels: IntArray` no `PanelBarrierDetector` (elimina JNI `getPixel()`), saída antecipada espacial + `maxSearch` + `kStep=2`, trim proativo de heap Live, normalização de ranks RPG + Unicode `(?iu)`, guarda de colunas duplas + deshifenização de quebra de linha, splitter union-find heterogêneo SFX/balão, lookahead de traço negrito/itálico (`16px`). (`9 files, +380/-32`) |
| `965c9b5` | `fix(06.3-c2c)` | `deduplicateSameBalloonBlocks` prioriza balões confirmados e descarta compostos SFX não-balão engolindo balões (`SL p73`), estende guarda lado-a-lado para colunas encostadas (`KB p30`), suporte a balão aberto na borda da página em `BalloonInteriorInkRescuer` (`HM p30`). (`6 files, +129/-11`) |
| `364dc23` | `fix(06.3-c3b)` | Liga `shouldUseSolidDarkBubbleErasure()` (`luminance <= 112`) em `TranslatedPageRenderer` (`CSM p24`), expõe `SpeechBubbleAnalyzer.sharedPixels` e compartilha nos 3 call sites do `PanelBarrierDetector`, `inSampleSize = 2` em fatias altas `fastLive > 1.2M px`, varredura `barrierScanDone` de passo único em fatias, adiciona `"tat"` em `EXPLICIT_LATIN_SFX` (`Devil Butler p85`), caps mais rígidos de heap `fastLive`. (`8 files, +120/-25`) |
| `f774e0b` | `test(06.3)` | Atualiza exclusivamente o mock MockK obsoleto em `app/src/test/java/eu/kanade/nox/Rodada053FixesUnitTest.kt` para stubar `getPixels()` e recriar `PanelBarrierDetector` após alterar a divisória branca (zero alterações em `src/main`). (`1 file, +18/-1`) |

---

## 3. Resultados por Ciclo de Auditoria Visual e Métricas Reais

### 3.1. Ciclo 1 & 1b — `My Girlfriend's Corruption` Ch. 54 (`MangaFire (EN)`, 98 páginas)
- **Baseline (`cycle01/timings.json`):** `pages=98 ocrMs=114215 inpaintBlocks=35 inpaintMs=730 totalMs=129197 failures=0`, `Native Heap PSS=205604 KB` (`TOTAL PSS=620121 KB`).
- **Ciclo 1 (`f8a2189`):** `pages=98 ocrMs=176947 inpaintBlocks=38 inpaintMs=1254 totalMs=185004 failures=0`, `native_heap_pss_kb=195060`, `live_peak_heap_mb=332.92`.
  - Exemplo real de timing Live (`page=12`): `decodeMs=105, totalMs=6845, ocrEngine=paddle_en_v5, detMs=1780, recMs=572, analyzeMs=1641, translateMs=687, inpaintMs=2, heapMb=199.58, blocks=2`.
- **Ciclo 1b (`1b82ed1`):** `pages=98 ocrMs=188270 inpaintBlocks=39 inpaintMs=1496 totalMs=194143 failures=0`, `native_heap_pss_kb=149496`, `live_peak_heap_mb=351.59`.
- **Correções confirmadas visualmente:**
  - `p13/p14` seam clamping sem duplicação de texto;
  - `p15` balão hexagonal cinza `#DEDFDE` preservado sem caixa branca `#FFF7F3F7`;
  - `p25` balão duplo oval diagonal dividido em 2 lóbulos limpos (`blocks: 2 -> 3`, `minSpan >= 0.856`);
  - `p33` texto em hexágono conectado voltou a tamanho normal legível.

### 3.2. Ciclo 2, 2b & 2c — 3 Gêneros Reais (`Solo Leveling`, `Kagurabachi`, `Horimiya`)
- **`Solo Leveling` Ch. 1 (`cat2_rpg`, 106p):** `live_peak_heap_mb` **`457.85 -> 337.53 MB`**, `native_heap_pss_kb 235384 -> 199408`, `analyzeMs med=2118 max=3799`, `failures=0`. `p24` `E-RANK -> NÍVEL E` (sem `ELETRÔNICO`).
- **`Kagurabachi` Ch. 1 (`cat4_bw`, 53p):** `live_peak_heap_mb` **`499.28 -> 277.45 MB`**, `native_heap_pss_kb 275900 -> 178208`, `analyzeMs med=923 max=3480`, `failures=0`. `p06` `...PAPAI ESTÁ NO MODO SÉRIO.` resgatado.
- **`Horimiya` Ch. 1 (`cat5_romcom`, 41p):** `live_peak_heap_mb` **`519.28 -> 425.10 MB`**, `native_heap_pss_kb 280688 -> 196180`, **`analyzeMs 6172–9172ms -> med=1835 max=3868ms` (-60%+)**, lote concluído em **`76,6s`** (antes >330s stall). `p07` `MORNING, HORI! -> BOM DIA, HORI!`; `p19` colunas lado a lado separadas sem entrelaçamento e sem `YES-TERDAY`.
- **Ciclo 2c (`965c9b5`, residuais P0):**
  - `SL p73`: `"MAS ESSE LUGAR..."` limpo dentro do oval, `PSSHHH` preservado (`live_peak_heap_mb=236.98 MB`, `analyzeMs=3501`).
  - `KB p30`: colunas encostadas separadas + `"ORGANIZAÇÃO."` sem `"TION."` (`live_peak_heap_mb=243.66 MB`, `analyzeMs=1244`).
  - `HM p30`: `"BOM, NÃO HÁ NINGUÉM POR PERTO!"` resgatado no balão sangrado na borda (`live_peak_heap_mb=330.99 MB`, `analyzeMs=1903`).

### 3.3. Ciclo 3 & 3b — Tall Webtoon, Manhua, Dark & Multilíngue
- **`Omniscient Reader` Ch. 1 (`cat3_tall`, 38p, `max_height_px=4334`):** `live_peak_heap_mb` **`596.21 -> 417.61 MB` (-178,6 MB)**, `native_heap_pss_kb=138120`, `analyzeMs max 24924 -> 12283ms`, `failures=0`.
- **`NoxTall9740` (`690×9740`, `golden_063/121_x_nd_ng.png`):** Baixado v6 aprovado (`tiles=12, blocks=31, ocrMs=13815, totalMs=24398, native_heap_pss_kb=126952, failures=0`). *(Nota honesta sobre modo Live na seção 5.)*
- **`The Devil Butler / Magic Emperor` Ch. 1 (`cat6_manhua`, 103p):** `6/6` mosaicos limpos, `live_peak_heap_mb=380.16 MB`, `failures=0`, `"tat"` filtrado em `p85`.
- **`Chainsaw Man` Ch. 1 (`cat7_dark`, 53p):** `live_peak_heap_mb` **`468.93 -> 425.66 MB`**, `native_heap_pss_kb=166388`, `analyzeMs med=1297 max=6567`, `totalMs med=3811`, `failures=0`. `p24` `"EU NEM CONSIGO TER TANTO?"` em preto sólido sem vazamento `"THAT MUCH?"`.
- **Multilíngue (`cat8_multilang`, preferências restauradas para `ENGLISH -> PORTUGUESE`):**
  - `JP -> PT`: `45` blocos, `16` traduzidos, `failures=0`.
  - `KR -> PT`: `1` bloco, `failures=0`.
  - `ZH -> PT`: `14` blocos, visual limpo, `failures=0`.
  - `EN -> AR` (*Solo Leveling* `p24`): árabe RTL conectado com `الرتبة E`, `17` blocos, `4` traduzidos, `escalated=0`, `live_peak_heap_mb=187.33 MB`, `failures=0`.

---

## 4. Conjunto Dourado `golden_063/` (26 Páginas Reais, dimensões via `ffprobe`)

Diretório: `/home/awerkori/.local/share/opencode/nox-workspace/laboratorios/rodada-06.3/golden_063/` (`manifest.json`, `count=26`):

| Arquivo | Dimensões | Bytes |
|---|---:|---:|
| `069_mayuri_san.png` | `1600×900` | `534.055` |
| `06_manga_kagurabachi_ch1_p11.png` | `1200×1800` | `647.204` |
| `112_the_lawyer.png` | `1066×1600` | `1.334.749` |
| `121_x_nd_ng.png` | `690×9740` | `5.168.575` |
| `17_manhwa_omniscient_reader_ch1_p1.png` | `800×1000` | `75.236` |
| `21_manhwa_solo_leveling_ch1_p8.png` | `720×4000` | `539.859` |
| `260_berserk_p2.png` | `1125×1600` | `1.904.796` |
| `267_overgeared_p7.png` | `720×4230` | `1.957.598` |
| `268_overgeared_p8.png` | `720×5960` | `3.688.579` |
| `271_vagabond_p3.png` | `1606×1142` | `1.626.658` |
| `ch54_013.jpg` | `720×1399` | `139.147` |
| `ch54_014.jpg` | `720×1393` | `127.074` |
| `ch54_015.jpg` | `720×1429` | `124.603` |
| `ch54_016.jpg` | `720×1429` | `100.433` |
| `ch54_025.jpg` | `720×1422` | `119.224` |
| `ch54_033.jpg` | `720×1431` | `106.208` |
| `csm_c1_008.jpg` | `1067×1600` | `427.453` |
| `csm_c1_024.jpg` | `1067×1600` | `541.475` |
| `hm_c1_019.jpg` | `1239×1800` | `629.499` |
| `hm_c1_030.jpg` | `1256×1800` | `645.542` |
| `kb_c1_006.jpg` | `1067×1600` | `537.416` |
| `kb_c1_030.jpg` | `1067×1600` | `349.819` |
| `manhua_c1_025.jpg` | `940×1354` | `208.424` |
| `orv_c1_p22.jpg` | `800×4333` | `545.613` |
| `sl_c1_024.jpg` | `900×1291` | `124.877` |
| `sl_c1_073.jpg` | `900×1291` | `177.920` |

---

## 5. Transparência Total — Residuais Menores & Ocorrências Conhecidas

1. **`CSM p40`:** OCR fragmentou um oval estilizado (`HOU` / `EA`).
2. **`CSM p08`:** linha superior `"NOW WE'LL BE ABLE TO"` perdida acima de `"EAT FOR THE NEXT THREE DAYS!"`.
3. **`ORV p06` / `p18`:** nuvem de palavras/comentários de UI de celular sem borda no fundo escuro ainda exibe parte do original sem tradução.
4. **`ORV p22` (captura Live):** screenshot Live pegou a tela `p1` do romance no celular; o render Baixado (`p22`) ficou limpo.
5. **Pequenos quirks de tradução/ordem (MT):** `KB p30` `"UPSTARTS" -> "COMEÇO"`, `HM p19` `"TALK TO ME."` separado da coluna direita -> `"MEU."`, `KB p48` (`046.jpg[4]`) `"ENTEN." -> "ENTRAR."` (somente Baixado), gênero em `Ch. 54 p15` (`"DO ROTEIRISTA... DELA"`) e `SL p12` (`"ACOSTUMADA"`).
6. **`NoxTall9740` (fonte local, modo Live):** apresentou `WebtoonPageHolder JobCancellationException` na abertura inicial em modo Live; o fluxo Baixado v6 concluiu perfeitamente (`tiles=12, blocks=31, ocrMs=13815, totalMs=24398, native_heap_pss_kb=126952, failures=0`).
7. **`Horimiya` Ch. 1 (`cycle02c_after`):** deixou `translation_queue.json` em `state=RENDERING (85%)` em uma execução, retomando depois via checkpoint em `8318ms` (`ocrMs=0, failures=0`).
8. **Pausa de cota durante execução:** `Helium` retornou HTTP 429 (`RESOURCE_EXHAUSTED`) entre `13:42:14Z` e `15:29:46Z`; todas as capturas do Ciclo 3 foram concluídas após a retomada.
9. **`loadavg` do host nos benchmarks:** daemon Gradle encerrado antes das suítes instrumentadas, porém apps de desktop do host mantiveram `LOAD_PRE=4.70 3.32 3.24` e `LOAD_POST=3.91 3.89 3.51`.
10. **Extensões remanescentes no emulador (não pré-configuradas no APK):** na aba `Extensions` do smoke test apareceram `AllManga 1.6.33` e `OneReader 1.6.10` (`UNTRUSTED`) porque seus APKs de sistema (`eu.kanade.tachiyomi.extension.en.allanime` e `eu.kanade.tachiyomi.extension.pt.onereader`) já estavam instalados em `emulator-5556` de rodadas anteriores. No código-fonte do app há **0 URLs de repositórios pré-configurados** (`ExtensionStoreService.kt` apenas anexa `/index.min.json` às lojas adicionadas pelo usuário).

---

## 6. Gate Final de Verificação (`f774e0b`)

### 6.1. Testes Unitários — 5 Módulos (`GRADLE_EXIT=0`)
| Módulo | Arquivos XML | Testes | Falhas | Erros | Ignorados |
|---|---:|---:|---:|---:|---:|
| `:app` | 202 | 1.036 | 0 | 0 | 0 |
| `:core:common` | 1 | 3 | 0 | 0 | 0 |
| `:data` | 0 | 0 | 0 | 0 | 0 |
| `:domain` | 8 | 75 | 0 | 0 | 0 |
| `:source-local` | 0 | 0 | 0 | 0 | 0 |
| **Total** | **211** | **1.114** | **0** | **0** | **0** |

*Nota:* Na primeira execução do gate em `364dc23`, `1.035/1.036` passaram em `:app`; a única falha foi `eu.kanade.nox.Rodada053FixesUnitTest:288`, pois `PanelBarrierDetector` passou a cachear `pixels` via `getPixels()` no Ciclo 2b enquanto o mock antigo só stubava `getPixel()` e mutava `whiteDividerY` após construir o detector. Atualizado apenas o mock em `Rodada053FixesUnitTest.kt` (`f774e0b`), resultando em **`1.114/1.114 PASS`**.

### 6.2. Benchmarks Instrumentados (`emulator-5556`, `org.projectnox.nox.dev.test`)
`LOAD_PRE = 4.70 3.32 3.24` | `LOAD_POST = 3.91 3.89 3.51` | Resultado global: **4/4 PASS**

#### `Rodada057FlingAndZoomStressAndroidTest` (`9.749s` — **OK (1 test)**)
| Cenário | Frames | Janky | `p50` | `p90` | `p95` | `p99` | Wall | Extras |
|---|---:|---|---:|---:|---:|---:|---:|---|
| Offline 22p fling/scroll/zoom | 184 | `4 (2.17%)` | `23ms` | `27ms` | `30ms` | `32ms` | `3591ms` | `openMs=0`, `liveCallsOnDownloaded=0`, `overlayCompositionsDuringScroll=0`, `deferredDuringFling=10`, `cancelledOnRecycle=8` |
| Live 22p fling/scroll/zoom | 132 | `14 (10.61%)` | `29ms` | `38ms` | `44ms` | `53ms` | `2789ms` | `deferredDuringFling=4`, `cancelledOnRecycle=2` |

#### `Rodada060SpeedBenchmarkAndroidTest` (`162.273s` — **OK (1 test)**)
| Métrica | Valor |
|---|---|
| `pagesTested` | `10` |
| `fastLive_p50_ms` / `p90` / `p95` / `max` | `3633` / `12496` / `12496` / `12606 ms` |
| Médias por estágio (`det` / `rec` / `tr` / `inpaint` / `render`) | `532` / `729` / `577` / `183` / `85 ms` (`decode=0ms`) |
| `tile_first_band` (`121_x_nd_ng.png`, `2200/9740`) | `4048 ms` |
| `prefetch_p1_p3_hits` / `lookup_ms` | **`3/3`** / **`0 ms`** |
| `offline_batch_total_ms` / `offline_disk_prerender_ms` | `94981 ms` / `2353 ms` |

#### `Stage1VisualAndJankAndroidTest` (`32.387s` — **OK (2 tests)**)
| Métrica | Valor |
|---|---|
| Adversarial blocks | `caseA=2`, `caseB=1`, `caseC=6` (`E-RANK HUNTER` → `CAÇADOR RANK E`) |
| `performanceMode` | `AUTO` |
| Frames / Janky | `123` / `23 (18.70%)` |
| Percentis (`p50` / `p90` / `p95` / `p99`) | `34ms` / `48ms` / `53ms` / `61ms` |
| `liveCachedKeys` / `flowBTotalMs` | `["0", "1"]` / `5693 ms` |

### 6.3. Higiene e Travas
- `app/temporarios/`: **ausente** (`TEMPORARIOS_ABSENT=OK`)
- `git merge-tree --write-tree HEAD origin/main`: **`MERGE_TREE_RC=0`** (0 conflitos)
- Varredura de segredos em `git diff 0f9f1ff..HEAD`: **`ZERO_TOKEN_LEAKS_CONFIRMED`** (apenas nomes de variáveis/comentários `Tokens` do filtro OCR)
- Varredura de regressão de upload fatiado (`18MB`/`splitPart`/`chunkSize`): **`ZERO_SPLIT_REFS`**
- Preservação de funcionalidades da 06.2: AMOLED roxo profundo, `DstIn` fades, flocos brancos, logo oficial limpo sem borda amarela grossa, `MoreScreen` sem duplicata `Profile / Showcase`, LivePix exclusivo, Schicksal v2, auto-marcar duplicados.

### 6.4. Os 5 APKs `preview` Finais (`/home/awerkori/Downloads/`, `v0.3.7-116`, `versionCode=28`)
Build `:app:assemblePreview`: **`BUILD SUCCESSFUL in 3m 4s`**
Manifesto: `/home/awerkori/Downloads/SHA256SUMS_rodada_06_3_preview.sha256` (**`sha256sum -c`: 5/5 OK**)

| Arquivo | Bytes exatos | MiB (`1024²`) | MB (`1000²`) | ONNX | `dexdump #78` | SHA-256 |
|---|---:|---:|---:|---:|---|---|
| `app-arm64-v8a-preview.apk` | `115913455` | `110.54 MiB` | `115.91 MB` | 2 | `PASS(classes2.dex)` | `fd012fc026c67fb009c00aee6b50213b862b5844e8ebe3d5bef4badc60d706d6` |
| `app-armeabi-v7a-preview.apk` | `105031842` | `100.17 MiB` | `105.03 MB` | 2 | `PASS(classes2.dex)` | `4e5063113a7a39a4c56ad9ffabcd61cc17636f5a4890dc32ef5dc133fb6d7553` |
| `app-universal-preview.apk` | `300319974` | `286.41 MiB` | `300.32 MB` | 2 | `PASS(classes2.dex)` | `299a16dc9b88fb66de4d460e0e48fe257ac60bf6370762ae511fde073a5a1c1c` |
| `app-x86-preview.apk` | `122696762` | `117.01 MiB` | `122.70 MB` | 2 | `PASS(classes2.dex)` | `a939b3cd77472850edaa69e33af2139596b516b55c4eb75463d442bc811eb634` |
| `app-x86_64-preview.apk` | `129549475` | `123.55 MiB` | `129.55 MB` | 2 | `PASS(classes2.dex)` | `e8c47e78d55c2812a98e388ba6b3b1234a8da655acbc58eb6a6b5794da9b6657` |

*(Verificação `dexdump`: `build-tools/36.0.0/dexdump -f` confirmou `Leu/kanade/tachiyomi/network/HttpException;` → `getCode ()I` em `classes2.dex` nos 5 APKs.)*

### 6.5. Clean-Install Smoke Test (`app-x86_64-preview.apk` em `emulator-5556`)
- Desinstalados previamente `eu.kanade.tachiyomi.extension.all.mangafire`, `org.projectnox.nox.dev` e `org.projectnox.nox.debug`.
- Instalação limpa de `org.projectnox.nox.debug` (`v0.3.7-116`, `versionCode=28`): **`cold launch = 810 ms`**.
- Onboarding concluído (`Nox Obsidian Purple`, pasta `NoxSmoke`) + **Pop-up 1** (`Use online translation?` → `Allow & use`) + **Pop-up 2** (`Download local OCR & translation models?`, `42 MB` → `Not now`).
- **`PREVIEW_FATAL_EXCEPTIONS=0`**.
- Inspeção visual direta (`read_file`) em `/home/awerkori/.local/share/opencode/nox-workspace/laboratorios/rodada-06.3/smoke_preview/`:
  - `smoke_01_library.png`: fundo AMOLED roxo profundo com flocos brancos sutis, indicador amarelo na aba `Manga`, pílula roxa com ícone/rótulo amarelos em `Library`, estado vazio limpo.
  - `smoke_02_browse.png`: pílula `Sources` com contorno amarelo, apenas `Local source` e `Telegram` (0 fontes extras).
  - `smoke_03_more.png`: **logo oficial limpo** (sem borda amarela grossa), badge amarelo `v0.3.7-116`, **sem `Profile / Showcase` duplicado**, **`Support Us` / `Support Project Nox via LivePix`** visível logo acima da barra inferior.
