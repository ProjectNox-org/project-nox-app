# RELATÓRIO FINAL — RODADA 06.0 (ULTRA OCR & ULTRA TRADUÇÃO DEFINITIVO)

**Projeto:** Project Nox (`org.projectnox.nox` / `org.projectnox.nox.debug` — `v0.3.7-70`)
**Branch local:** `feat/rodada-06.0-ultra-definitivo` (base `866c812` / `v0.3.7-68`)
**Commit 1 (código, testes e harnesses):** `ae48a7c` (`17 files changed, 1320 insertions(+), 77 deletions(-)`)
**Commit 2:** este relatório consolidado (100% local, **ZERO** `git push`, PR, tag, release ou comentário remoto)
**Data:** 2026-12-21 / 2026-12-22
**Dispositivo alvo exclusivo:** `emulator-5556` (`nox_test_api35`, SwiftShader) — aparelho físico `0077306826` (`motorola edge 20`) estritamente isolado após incidente transparente em `task-25924` (detalhado na Seção 2.3).

---

## 1. TABELA-RESUMO MESTRE & GOVERNANÇA

| # | Frente / Requisito | Status Real | Evidência Objetiva |
|---|---|---|---|
| 1 | **Maratona 2.000+ Obras / 10.000+ Capítulos Reais** | **CONCLUÍDO** | `40/40` lotes (`batch_01..40`), `2.060` obras únicas, **`10.288` OK** (`live=5.094`, `offline_prerender=2.549`, `strict_offline=2.645`), `err=0`, `oom=0`, `tofu=0`, `liveDl=0`, `peak_heap=702.4 MB` |
| 2 | **Regra do 1% (`real_ov`, `ctr0`, `echo_bruto`, `echo_real`)** | **CONCLUÍDO** | `real_ov=2/62.407=0,00320%` (33 lotes seguidos `0,00%`), `ctr0=214/59.895=0,357%`, `echo_bruto=625/79.861=0,783%`, todos os 10 lotes `WARN:echo` auditados (`echo_real=0,00%–0,31%`, zero Hard Stop) |
| 3 | **Adendo 1 — Auditoria 100% dos `echoSamples` (`WARN:echo`)** | **CONCLUÍDO** | `272/272` amostras de `batch_04, 08, 10, 12, 16, 20, 24, 28, 32, 36` auditadas e classificadas em `bruto / real / falso-positivo` (Seção 2.1) |
| 4 | **Adendo 2 — Expansão Multi-Idioma (18 idiomas, zero capas `P00`)** | **CONCLUÍDO COM RESSALVAS TRANSPARENTES** | `35` execuções base + `3` cross-checks live = **`38` execuções (`950` capítulos)**, `err=0, oom=0, tofu=0, ov=0,00%`. Saída (`en → target`) nítida nos **18/18** idiomas. Ressalvas honestas: `mr` (`0` caps públicos nativos), `he`/`bn` (sem pack PP-OCRv5 dedicado), `ar`/`fa` (transliteração no OCR PP-OCRv5 de entrada) |
| 5 | **Adendo 3 — Isolamento Absoluto do Edge 20 (`0077306826`)** | **CONCLUÍDO** | Nota transparente sobre `task-25924` (Gradle sem `ANDROID_SERIAL`; sem `pm clear`, sem perda de dados) + isolamento estrito (`-s emulator-5556` / `ANDROID_SERIAL=emulator-5556`) em 100% dos comandos subsequentes |
| 6 | **Adendo 4 — Benchmarks Finais & Outliers `05.8`/`batch_01`** | **CONCLUÍDO** | `Stage1` (`janky=24,78%`, `flowB=6.986ms`), `Fling057` (`offline_22p=5,91%`, `liveDl=0`), `Speed060` (`p50=3.093ms`, `tile_first_band=3.415ms`, `prefetch=3/3 em 0ms`, `disk_prerender=236,5ms/p`). Proveniência de `critical_fixtures`, outliers `05.8` e notas de `batch_01` documentados honestamente |
| 7 | **Modelos Oficiais `15/15` ONNX + `25/25` ML Kit + Novels RPG** | **CONCLUÍDO** | `4` packs atualizados para `PaddlePaddle/*_PP-OCRv5_mobile_rec_onnx` (`ar, hi, ta, te`), `15/15` ONNX, `25/25` ML Kit (`unsupported=[]`), **`10/10`** Novels RPG de 20 parágrafos (`20/20`, `break=true`) |
| 8 | **Inspeção Visual Direta (ZERO Delegação)** | **CONCLUÍDO** | **`315` PNGs únicos** abertos e inspecionados diretamente via `read_file` (`302` de OCR/maratona/multilíngue/Stage1 + `13` screenshots do smoke test `preview` LTR e Árabe RTL) |
| 9 | **Gate de Testes Unitários (5 módulos)** | **CONCLUÍDO (1 DRIFT EXTERNO)** | `206` suítes, `1.076` testes: **`1.075` PASS**, `1` FAIL externo (`Phase3ProfileAndSiteAuthUnitTest.liveContractSiteLoginDoesNotReturn403OrigemInvalidaWhenCookieJarHasAuthCookie`: esperado `403`, endpoint remoto retornou `410 Gone`) |
| 10 | **5 APKs `preview` Enxutos + `dexdump #78` + SHA-256** | **CONCLUÍDO** | `BUILD SUCCESSFUL` (`2m 46s`), `2` `.onnx` embutidos em **todos os 5 APKs**, `HttpException.getCode:()I` confirmado em `classes2.dex` e `classes3.dex`, copiados para `/home/awerkori/Downloads/` |
| 11 | **Smoke Test Clean-Install `preview` (LTR + Árabe RTL)** | **CONCLUÍDO** | `org.projectnox.nox.debug` (`v0.3.7-70`), `PREVIEW_FATAL_EXCEPTIONS=0`, Pop-up 1→2 OK, AMOLED `#000000`, logo sem borda, Roxo & Amarelo, `0` repositórios pré-configurados, `SearchableLanguagePickerDialog` OK, Árabe RTL limpo |
| 12 | **Segurança, Zero Split & Escopo Local** | **CONCLUÍDO** | `ZERO_TOKEN_LEAKS_CONFIRMED`, `ZERO_SPLIT_REFS`, `project-nox-requests` ignorado, zero ação remota |

---

## 2. ADENDO OBRIGATÓRIO (4 PONTOS DE ATENÇÃO)

### 2.1. Ponto 1 — Auditoria 100% dos `echoSamples` nos 10 lotes `WARN:echo` (`1,0%–2,5%`)

No `run_wave_060.sh`, o limite estrito de `< 1,0%` foi mantido para idiomas não-latinos e o modo `WARN` (`1,0%–2,5%`) foi adotado em `EN → PT` mediante auditoria obrigatória de **100% dos `echoSamples`**. Todos os **272** `echoSamples` registrados nos 10 lotes que dispararam `WARN:echo` foram lidos e auditados manualmente:

| Lote | Modo | `blk` | `echo_bruto` (`%`) | `echo_real` (`%`) | `falsos_positivos` | Exemplos de `echo_real` (diálogo inglês) | Perfil dominante dos falsos positivos |
|---|---|---:|---:|---:|---:|---|---|
| `batch_04` | `strict_offline` | 2.047 | 32 (`1,56%`) | 3 (`0,15%`) | 29 | `"THERES SCHOOL"`, `"AHH, TRUE."`, `"WHOA, RUDE!"` | Créditos (`SOUARE ENIX.`, `QC-er: Lat`), URL (`starry-heaven.holy-grail.us/`), SFX (`SFX: pat pat`), nomes (`Evangeline`, `MOKOCCHI?`, `Fujimaru, Mash.`) |
| `batch_08` | `strict_offline` | 1.990 | 23 (`1,16%`) | 3 (`0,15%`) | 20 | `"SHUT"` (×2), `"IISN'T"` | Nomes (`BOUDICA?`, `RIRISU?`, `YUUTO'S`, `SABER'S`), SFX (`SFX: GRAB!`, `SFX: FLEX!`), publisher (`mike RiCHaROSON`), timestamps/garbles |
| `batch_10` | `offline_prerender` | 1.897 | 23 (`1,21%`) | 0 (`0,00%`) | 23 | *(nenhum diálogo real)* | Nomes (`SHUUJI?`, `YUITO?`, `FIONA!`, `Konno chiaki`), SFX (`OINK! OINK!`), créditos (`MIKE RICHARDSON`), OCR garbles (`btLExxlttO!o`, `M7IT≡H λ7!`) |
| `batch_12` | `strict_offline` | 1.993 | 32 (`1,61%`) | 2 (`0,10%`) | 30 | `"your-"`, `"ONIISAN STINGY."` | Cards/nomes (`No.9 Chishiya`, `No.11 Kuina`, `No.3 Mahiru`, `HIRAYAMA`), SFX (`DO-N!!`, `PAF PAPAF POF`, `FX: BEEP`), títulos (`Puclla Magi Madoka Magica`) |
| `batch_16` | `strict_offline` | 1.930 | 21 (`1,09%`) | 6 (`0,31%`) | 15 | `"WHAAT?!"`, `"Magical girl"`, `"ISALLPART OF."`, `"AH GEEZ! GEZ!"`, `"Suprised?"`, `"SWORD SKILL..."` | Nomes (`HIMAWARI`, `KEI-KUN`, `ULSTER`, `RACHEL`, `CHIERI`, `KYOYA`), SFX (`DUNN DA-DUN`), copyright (`MEDIBANG INC.`) |
| `batch_20` | `strict_offline` | 2.091 | 23 (`1,10%`) | 4 (`0,19%`) | 19 | `"GRAND... PA..?"`, `"WEL- H O M E."`, `"DUNGEON MASTER?!"`, `"L ET'S"` | `ISBN`, `FILE-I FILE-2`, nomes (`MIDORI?`, `AKI..?`, `HARU!?`, `Abbacchio?`), romaji (`RASHIIDESUYO?`), garbles |
| `batch_24` | `strict_offline` | 2.019 | 25 (`1,24%`) | 3 (`0,15%`) | 22 | `"HERO'S MATCH"`, `"ART ABILIT..."`, `"messing around"` | Copyright (`© Frontwing`, `STUDIO PROTEUS`), nomes (`Elysion?`, `RIO'S`, `HIMARI?`, `MINAMI`, `YUUKO`), SFX (`GUNYAKO!`, `Ker-Thunk`), títulos romaji |
| `batch_28` | `strict_offline` | 1.924 | 33 (`1,72%`) | 3 (`0,16%`) | 30 | `"CANT"`, `"UGH, GEEZ."`, `"Huff, huf!"` | Nomes/elenco (`LYNETTE`, `KOUHEI`, `KIRISHIMA`, `SUGIHARA`, `KAIDO HIKARI`, `SAKURA`), `mangapanda`, SFX (`NAH-HAHA HA!`), garbles |
| `batch_32` | `strict_offline` | 1.947 | 33 (`1,69%`) | 5 (`0,26%`) | 28 | `"Idiot"`, `"SCHOOL LOUNGE"`, `"lynching?"`, `"th-the devil.."`, `"Sulking..."` | Créditos/nomes (`KAL OKAWA`, `KRUSHASAMA`, `KAZEMARU`, `Suga Odou`, `HARUCHIKA`), SFX (`flash!`, `SWISH, WHOOSH`, `KOAA (CAW)`), garbles |
| `batch_36` | `strict_offline` | 1.942 | 27 (`1,39%`) | 5 (`0,26%`) | 22 | `"CAN'T REACH REMOTE"`, `"Y-YOU"`, `"WHAAAT?!"`, `"OH, UHH..."`, `"OUCHIE, OUCHIE..."` | `SHONEN JUMP MANGA EDITION`, nomes (`KINDAICHI`, `SAKURA'S`, `SYD CRAFT`, `MISTCAT`), SFX (`KAH, PASHA`, `ZAWA, ZAWA`), números de capítulo |

**Conclusão do Ponto 1:** **10/10 lotes abaixo de `1,0%` de eco real** (faixa **`0,00%–0,31%`**, média `0,17%`, `34` ecos reais em `19.880` blocos detectados nos 10 lotes). Além disso, os padrões recorrentes `"WHAAT"`, `"OUCHIE"`, `"Y-YOU"`, `"Sulking"`, `"Idiot"`, `"GEEZ"`, `"Huff"`, `"CANT"`, `"THERES"` e `"WHOA"` já receberam tratamento estrutural na raiz em `MLKitTranslator.kt` (`expandColloquialEnglishForOfflineMt` + `COMIC_INTERJECTION_PT` + remoção de alongamento vocálico).

### 2.2. Ponto 2 — Cobertura Multi-Idioma Completa (18 idiomas, páginas internas reais, zero capas `P00`)

Foram executadas **35 baterias base** (`17` de entrada nativa + `18` de saída a partir de `ml060_en_dense25`) + **3 cross-checks `live`** (`out_el_live`, `in_hi_live`, `in_he_live`), totalizando **38 execuções / 950 capítulos** com **`err=0, oom=0, tofu=0, ov=0,00%`**.

#### Tabela A — Entrada Nativa (`idioma → PT`, 25 capítulos reais cada)

| Run | Modo | OK | `err`/`oom` | `blk/tr/ren` | `bal` | `ctr0` | `ov` | `echo` | `tofu` | `p50`/`max` ms | Heap MB | Diagnóstico Visual Direto (`read_file`) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `in_ar` | `live` | 25 | 0/0 | 106/86/77 | 57 | 0 (`0%`) | 0% | 2 (`1,89%`) | 0 | 4.321 / 30.366 | 300,3 | **Ressalva OCR entrada:** PP-OCRv5 Árabe translitera/embaralha falas (`"IMAMT"`, `"ENTÃO, ENGOLINDO"`) em `E03P04`; SFX `E02P04` limpo |
| `in_bn` | `strict_offline` | 25 | 0/0 | 103/55/42 | 41 | 0 (`0%`) | 0% | 3 (`2,91%`) | 0 | 5.298 / 20.579 | 597,0 | **Ressalva OCR entrada:** sem pack Bengali PP-OCRv5, cai no fallback CJK/Han (`"公市"`, `"可四因四龄可!"` em `E03P04`; detectou `"গাজর!"`) |
| `in_el` | `live` | 25 | 0/0 | 124/108/102 | 69 | 1 (`1,45%`) | 0% | 2 (`1,61%`) | 0 | 3.829 / 22.781 | 289,5 | **EXCELENTE** (`"HA! EU ENCONTREI!"`, `"EXATAMENTE O QUE EU PRECISO!"`, `"CENOURAS!"`) |
| `in_fa` | `live` | 25 | 0/0 | 114/100/90 | 66 | 0 (`0%`) | 0% | 5 (`4,39%`) | 0 | 3.969 / 30.354 | 265,2 | **Ressalva OCR entrada:** PP-OCRv5 Árabe/Persa translitera (`"YEZIJ NOME CZAR. MURAD MAZAL HEK"`) |
| `in_he` | `strict_offline` | 25 | 0/0 | 103/75/65 | 82 | 0 (`0%`) | 0% | 12 (`11,65%`) | 0 | 5.948 / 11.912 | 599,1 | **Ressalva OCR entrada:** sem pack Hebraico PP-OCRv5, fallback gera lixo (`"ONK KID SEPHILE"`, `"SIC 213N"`) |
| `in_he_live` | `live` | 25 | 0/0 | 96/69/60 | 72 | 0 (`0%`) | 0% | 9 (`9,38%`) | 0 | 4.178 / 8.963 | 365,8 | Cross-check `live` confirma que a limitação está no **reconhecimento OCR** (ausência de pack Hebraico), não no tradutor |
| `in_hi` | `strict_offline` | 25 | 0/0 | 118/84/72 | 69 | 1 (`1,45%`) | 0% | 12 (`10,17%`) | 0 | 5.676 / 9.418 | 589,7 | Oficial `hi_PP-OCRv5_mobile_rec_onnx` ativo; offline tem eco alto |
| `in_hi_live` | `live` | 25 | 0/0 | 109/79/72 | 64 | 2 (`3,13%`) | 0% | **1 (`0,92%`)** | 0 | 4.132 / 9.092 | 338,2 | **FORTE no `live`:** eco caiu de `10,17%` para **`0,92%`**, sem tofu |
| `in_id` | `strict_offline` | 25 | 0/0 | 127/108/88 | 67 | 0 (`0%`) | 0% | 3 (`2,36%`) | 0 | 7.396 / 27.857 | 617,3 | **EXCELENTE** (`"OH...! EU SEI ...ISSO É TUDO QUE EU PRECISO!"`) |
| `in_ne` | `live` | 25 | 0/0 | 119/92/83 | 71 | 0 (`0%`) | 0% | **0 (`0%`)** | 0 | 4.590 / 9.748 | 275,7 | **BOM** (`"ISTO É PARA O ÔNIBUS."`, `"A PONTE ESTÁ EM CONSTRUÇÃO"`); 1 balão esquerdo em `ne_md_0768ef59_p2.png` exibiu tarjas pretas |
| `in_nl` | `live` | 25 | 0/0 | 114/106/93 | 66 | 0 (`0%`) | 0% | **1 (`0,88%`)** | 0 | 4.447 / 23.341 | 309,9 | **EXCELENTE** (`"OH! EU ENTENDI! ..É EXATAMENTE DISSO QUE EU PRECISO!"`) |
| `in_pl` | `strict_offline` | 25 | 0/0 | 118/100/87 | 66 | 0 (`0%`) | 0% | 4 (`3,39%`) | 0 | 7.433 / 31.066 | 645,2 | **BOM** (`"OH! EU TENHO!"`, `"CENOURA!"`, pequeno erro OCR `"SKTAS"`) |
| `in_ta` | `live` | 25 | 0/0 | **108/96/94** | 68 | 0 (`0%`) | 0% | 2 (`1,85%`) | 0 | 3.563 / 24.539 | 307,1 | **Salto massivo:** oficial `ta_PP-OCRv5_mobile_rec_onnx` subiu de `5` blocos (`05.9`) para **`108` blk / `94` ren (`87,0%`)** |
| `in_te` | `strict_offline` | 25 | 0/0 | **185/139/127** | 156 | 0 (`0%`) | 0% | **1 (`0,54%`)** | 0 | 5.470 / 13.325 | 499,1 | **FORTE:** oficial `te_PP-OCRv5_mobile_rec_onnx`, `0,54%` eco, detectou Telugu real |
| `in_th` | `strict_offline` | 25 | 0/0 | **185/164/156** | 163 | 2 (`1,23%`) | 0% | **0 (`0%`)** | 0 | 6.027 / 10.511 | 589,2 | **EXCELENTE** (`"PARA TESTAR CORAGEM?"`, `"QUAIS SÍMBOLOS?"`, `"FLORES ORIENTAIS"`; 1 legenda flutuante curta preservada) |
| `in_tr` | `live` | 25 | 0/0 | 120/106/96 | 73 | 0 (`0%`) | 0% | 2 (`1,67%`) | 0 | 4.101 / 25.524 | 371,8 | **EXCELENTE** (`"AH...! EU SEI ...ISSO É O QUE EU PRECISO! CENOURA!"`) |
| `in_uk` | `live` | 25 | 0/0 | 125/107/98 | 65 | 0 (`0%`) | 0% | 2 (`1,6%`) | 0 | 3.919 / 21.358 | 309,9 | **EXCELENTE** (`"ISSO É EXATAMENTE O QUE É NECESSÁRIO! CENOURA!"`) |
| `in_vi` | `strict_offline` | 25 | 0/0 | 114/96/83 | 65 | 0 (`0%`) | 0% | 3 (`2,63%`) | 0 | 5.999 / 23.590 | 616,8 | **Ressalva OCR:** diacríticos vietnamitas confundiram o OCR latino em `E03P04` (`"BOBINA"`, `"...YING"`) |
| `in_zhtw` | `live` | 25 | 0/0 | 126/96/91 | 68 | 0 (`0%`) | 0% | **1 (`0,79%`)** | 0 | 4.389 / 20.937 | 389,7 | **FORTE**, eco `< 1%`, zero tofu |

> **Transparência `mr` (Marathi):** tanto a fonte pública *Pepper&Carrot* quanto a API pública do *MangaDex* retornaram **`0` capítulos nativos em Marathi** durante a coleta, sendo impossível rodar `in_mr` com páginas reais públicas. A direção de saída **`out_mr` (`EN → mr`)** foi integralmente validada (`196/170/167`, **`0%` eco**, `tofu=0`).

#### Tabela B — Saída (`EN → idioma`, 25 capítulos reais em `ml060_en_dense25`)

| Run | Modo | OK | `err`/`oom` | `blk/tr/ren` | `bal` | `ctr0` | `ov` | `echo` | `tofu` | `p50`/`max` ms | Heap MB | Observação Visual Direta (`read_file`) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `out_ar` | `strict_offline` | 25 | 0/0 | 193/168/153 | 143 | 0 | 0% | 17 (`8,81%`) | 0 | 12.301 / 31.401 | 625,3 | Script árabe nítido, RTL limpo; `strict_offline` deixou `"I'm s"`/`"POUMA!"` em `en_dense_18` |
| `out_bn` | `live` | 25 | 0/0 | 196/170/167 | 145 | 0 | 0% | **0 (`0%`)** | 0 | 7.225 / 19.878 | 362,1 | **10/10** bengali nítido, zero tofu, ambos balões traduzidos |
| `out_el` | `strict_offline` | 25 | 0/0 | 193/168/150 | 143 | 0 | 0% | 23 (`11,92%`) | 0 | 10.108 / 31.523 | 563,6 | Offline misturou `"A -e-teamness"` / `"I'm s"` |
| `out_el_live` | `live` | 25 | 0/0 | 196/170/160 | 145 | 0 | 0% | 13 (`6,63%`) | 0 | 7.985 / 20.686 | 348,8 | **Muito superior ao offline:** grego nítido (`"Μια περίοδος καλοσύνης..."`, `"ΤΡΕΧΕΤΕ ΓΙΑ..."`). Echo residual inclui `en_crit_*` já em PT e 2 falas em itálico fino |
| `out_fa` | `live` | 25 | 0/0 | 196/170/162 | 145 | 0 | 0% | 15 (`7,65%`) | 0 | 7.585 / 20.125 | 193,0 | **FORTE**, persa nítido, zero tofu |
| `out_he` | `live` | 25 | 0/0 | 196/170/166 | 145 | 0 | 0% | 7 (`3,57%`) | 0 | 8.010 / 25.525 | 360,4 | **10/10** hebraico RTL nítido, zero tofu |
| `out_hi` | `live` | 25 | 0/0 | 194/168/165 | 143 | 0 | 0% | **0 (`0%`)** | 0 | 8.552 / 19.811 | 261,9 | **10/10** devanágari nítido, zero tofu |
| `out_id` | `live` | 25 | 0/0 | 196/170/160 | 145 | 0 | 0% | 2 (`1,02%`) | 0 | 7.365 / 20.842 | 373,4 | **10/10** indonésio limpo |
| `out_mr` | `live` | 25 | 0/0 | 196/170/167 | 145 | 0 | 0% | **0 (`0%`)** | 0 | 7.935 / 25.113 | 360,6 | **10/10** marathi nítido, zero tofu |
| `out_ne` | `live` | 25 | 0/0 | 195/169/159 | 145 | 0 | 0% | 20 (`10,26%`) | 0 | 7.157 / 18.789 | 272,8 | **FORTE**, nepali nítido em `en_dense_12` |
| `out_nl` | `strict_offline` | 25 | 0/0 | 193/168/148 | 143 | 0 | 0% | 14 (`7,25%`) | 0 | 10.903 / 31.245 | 598,4 | Holandês limpo (offline misturou `"IS-ISTEDUISTE"` em `en_dense_12`) |
| `out_pl` | `live` | 25 | 0/0 | 196/170/161 | 145 | 0 | 0% | 7 (`3,57%`) | 0 | 7.632 / 18.995 | 360,4 | **FORTE**, polonês natural (`"OKRES ŻYCZLIWOŚCI..."`) |
| `out_ta` | `strict_offline` | 25 | 0/0 | 193/168/152 | 143 | 0 | 0% | 16 (`8,29%`) | 0 | 11.375 / 30.875 | 618,2 | Tâmil nítido; ML Kit offline vazou `"isextinguished,"` em `en_dense_12` |
| `out_te` | `live` | 25 | 0/0 | 196/170/167 | 145 | 0 | 0% | **0 (`0%`)** | 0 | 8.046 / 21.703 | 348,7 | **10/10** telugu nítido, zero tofu |
| `out_th` | `live` | 25 | 0/0 | 196/170/166 | 145 | 0 | 0% | 3 (`1,53%`) | 0 | 8.447 / 22.882 | 344,7 | **10/10** tailandês nítido, zero tofu |
| `out_tr` | `strict_offline` | 25 | 0/0 | 193/168/148 | 143 | 0 | 0% | 12 (`6,22%`) | 0 | 10.820 / 31.942 | 549,9 | Turco nítido; offline vazou `"ISLEXTINGUISHED"` em `en_dense_12` |
| `out_uk` | `strict_offline` | 25 | 0/0 | 193/168/150 | 143 | 0 | 0% | 22 (`11,4%`) | 0 | 20.090 / 35.535 | 586,0 | Ucraniano legível; offline vazou `"isextingsued"` |
| `out_vi` | `live` | 25 | 0/0 | 195/169/158 | 145 | 0 | 0% | 8 (`4,1%`) | 0 | 7.393 / 19.739 | 258,9 | **10/10** vietnamita nítido (`"Một thời ân nghĩa kéo dài mãi mãi-.-"`) |
| `out_zhtw` | `live` | 25 | 0/0 | 195/169/164 | 145 | 0 | 0% | **0 (`0%`)** | 0 | 8.722 / 19.757 | 270,0 | **10/10** chinês tradicional nítido, zero tofu |

> **Observação visual recorrente (honesta):** em `en_dense_18_mp_9829.png`, duas falas flutuantes em fonte **brush-itálico fina** sobre fundo branco no quadro central direito (`"THIS IS NOTHING!"` e `"IT'S HOW WE STRIVE WITHOUT OUR KING..."`) foram ignoradas pelo detector OCR em todas as 18 saídas.

### 2.3. Ponto 3 — Isolamento do Dispositivo Físico `0077306826` (`motorola edge 20`)

* **Nota transparente de governança:** no início da rodada, a tarefa `task-25924` executou Gradle de instalação sem `ANDROID_SERIAL`, fazendo com que o APK debug/androidTest fosse também enviado ao aparelho físico `0077306826` (`motorola edge 20`) conectado por USB. **NÃO** houve `pm clear`, desinstalação nem perda de dados no aparelho físico.
* **Correção permanente aplicada imediatamente:** a partir desse momento, **100%** dos comandos `adb` usaram `-s emulator-5556` e **100%** das instalações/testes Gradle usaram `ANDROID_SERIAL=emulator-5556`. O aparelho físico não foi mais tocado em nenhuma etapa.

### 2.4. Ponto 4 — Benchmarks Finais, Proveniência de `critical_fixtures`, Outliers `05.8` e Notas de `batch_01`

#### A. Benchmarks Finais em Host Silencioso (`task-26496`, todos `EC=0`)
Ambiente: `emulator-5556` (`nox_test_api35`, SwiftShader), `load average` inicial `3.36` (`Stage1`), `4.32` (`Fling057`), `5.97`→`7.06` (`Speed060`).

| Benchmark | Métricas Principais |
|---|---|
| **`Stage1VisualAndJankAndroidTest`** (`jank_and_cache_metrics.json`, `20,3s`) | `performanceMode=AUTO`, `totalFrames=113`, **`janky=28 (24,78%)`** *(melhorou de `30,63%`!)*, `p50=36ms`, `p90=53ms`, `p95=65ms`, `p99=97ms`, `liveCachedKeys=["0","1"]`, **`flowBTotalMs=6.986ms`** |
| **`Rodada057FlingAndZoomStressAndroidTest`** (`fling_zoom_stress_metrics.json`, `9,5s`) | **`offline_22p`**: `totalFrames=186`, **`janky=11 (5,91%)`**, `p50=27ms`, `p90=34ms`, `p95=36ms`, `p99=48ms`, `wallMs=3.664`, `openMs=0`, **`liveCallsOnDownloaded=0`**, `overlayCompositionsDuringScroll=1`, `deferredDuringFling=10`, `cancelledOnRecycle=8`, `cacheUsed=697.776 / 16.777.216 B` <br> **`live_22p`**: `totalFrames=105`, `janky=36 (34,29%)`, `p50=34ms`, `p90=48ms`, `p95=57ms`, `p99=73ms`, `wallMs=2.777`, `deferredDuringFling=4`, `cancelledOnRecycle=2` |
| **`Rodada060SpeedBenchmarkAndroidTest`** (`rodada060_speed_metrics.json`, `10p`, `152,5s`) | **`fastLive_p50=3.093ms`** *(caiu de `3.316ms`)*, **`p90=10.956ms`** *(caiu de `12.088ms`)*, `p95=10.956ms`, **`max=14.423ms`** *(caiu de `15.501ms`)* <br> Médias por estágio: `decode=0ms`, `det=592ms`, `rec=806ms`, `tr=408ms`, `inpaint=182ms`, **`render=86ms`** <br> **`tile_first_band`:** `121_x_nd_ng.png` (`2200/9740 px`) em **`3.415ms`** (**`4,2×` mais rápido** que a página completa de `14.423ms`) <br> **`prefetch_p1_p3`:** **`3/3` hits**, lookup **`0ms`** <br> **`offline_batch_total_ms=95.344ms`**, **`offline_disk_prerender_ms=2.365ms` (`236,5 ms/página`)** |

*Detalhe por página (`Speed060` — `FAST_LIVE`):*
`069_mayuri_san.png` `2.343ms` (`4 blk`), `06_manga_kagurabachi_ch1_p11.png` `2.550ms` (`7 blk`), `112_the_lawyer.png` `3.093ms` (`5 blk`), `121_x_nd_ng.png` `14.423ms` (`7 blk`), `17_manhwa_omniscient_reader_ch1_p1.png` `2.516ms` (`2 blk`), `21_manhwa_solo_leveling_ch1_p8.png` `3.493ms` (`5 blk`), `260_berserk_p2.png` `4.116ms` (`8 blk`), `267_overgeared_p7.png` `10.956ms` (`13 blk`), `268_overgeared_p8.png` `4.127ms` (`9 blk`), `271_vagabond_p3.png` `2.458ms` (`8 blk`).

#### B. Proveniência de `critical_fixtures`, Outliers `05.8` e Notas de `batch_01`
* **Descoberta crítica de proveniência (`critical_fixtures`):** a auditoria visual direta revelou que `cache/rodada058_critical` (puxado para `critical_fixtures/` no início da `06.0`) continha imagens **já renderizadas em português** na `05.8` (confirmado em `271_vagabond_p3.png` e `069_mayuri_san.png`). Por isso `critical_060` sinalizou palavras PT (`"NOIVOS"`, `"RABISCOS"`) como ecos e os runs `out_*` retraduziram parcialmente as páginas `en_crit_*` (enquanto as 18 páginas `en_dense_*` brutas em inglês renderizaram 100% limpas no idioma alvo!).
* **Outliers cross-panel `05.8` (`en_mp_2335_c5_p1.png` e `en_mp_4466_c4_p1.png`):** PNGs `BEFORE` preservados e inspecionados diretamente via `read_file`; os URLs brutos upstream no MangaPill retornaram HTTP `404`. A correção estrutural de colisão cross-panel (`TranslationLayoutCollisionResolver.kt`, 4 passes + fallback midpoint + guard de segurança) foi comprovada em escala real nos 40 lotes (**`0,00320%`** de overlaps reais) e em `Rodada059UltraOcrUnitTest` / `Rodada060UltraDefinitivoUnitTest`.
* **2 notas visuais de `batch_01`:**
  * `en_mp_1858_c21`: texto flutuante de SFX com contorno laranja não foi capturado pelo detector de balões (trade-off intencional de preservação de arte para não borrar personagens/efeitos).
  * `en_mp_135_c111`: micro-typo estilizado de OCR (`"HMAT!"`) em fonte diminuta/deformada.

---

## 3. TABELA COMPLETA DA MARATONA — 40/40 LOTES (`batch_01..40`)

**Manifesto:** `marathon_060_manifest.json` (`seed=20260600`, **`2.060` obras estritamente únicas**, `10.300` capítulos planejados, `40` lotes).

| Lote | Modo | Obras | OK | `err` | `oom` | `blk/tr/ren` | `bal` | `ctr0` (`%`) | `ov` bruto (`%`) | `echo` bruto (`%`) | `tofu` | `sys` | `shout` | `tilted` (`%`) | `p50/p90/p95/max` (ms) | Heap MB | `liveDl` | `pre_hit` |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `batch_01` | `live` | 51 | 255 | 0 | 0 | 1890/1678/1558 | 1406 | 3 (0.21%) | 10* (0.64%) | 12 (0.63%) | 0 | 6 | 3 | 70 (3.7%) | 4923/9828/11864/25144 | 358.7 | 0 | 0% |
| `batch_02` | `offline_prerender` | 51 | 255 | 0 | 0 | 2179/1795/1631 | 1575 | 8 (0.51%) | 24* (1.47%) | 15 (0.69%) | 0 | 11 | 2 | 97 (4.45%) | 8069/14248/16358/42341 | 643.2 | 0 | 100% |
| `batch_03` | `live` | 51 | 255 | 0 | 0 | 1786/1524/1397 | 1362 | 6 (0.44%) | 0 (0%) | 11 (0.62%) | 0 | 4 | 1 | 77 (4.31%) | 8517/20566/25288/46132 | 455.3 | 0 | 0% |
| `batch_04` | `strict_offline` | 51 | 255 | 0 | 0 | 2047/1783/1584 | 1536 | 5 (0.33%) | 0 (0%) | 32 (1.56%)† | 0 | 10 | 2 | 71 (3.47%) | 8752/18537/24416/60267 | 655.8 | 0 | 100% |
| `batch_05` | `live` | 51 | 255 | 0 | 0 | 1693/1412/1304 | 1247 | 5 (0.4%) | 0 (0%) | 12 (0.71%) | 0 | 15 | 3 | 85 (5.02%) | 5104/10727/12185/32046 | 374.5 | 0 | 0% |
| `batch_06` | `offline_prerender` | 51 | 255 | 0 | 0 | 2035/1738/1567 | 1514 | 6 (0.4%) | 0 (0%) | 11 (0.54%) | 0 | 6 | 0 | 67 (3.29%) | 9035/15576/17993/50390 | 622.4 | 0 | 100% |
| `batch_07` | `live` | 51 | 252 | 0 | 0 | 1897/1642/1520 | 1415 | 4 (0.28%) | 1 (0.07%) | 12 (0.63%) | 0 | 6 | 2 | 66 (3.48%) | 5427/10251/13419/70692 | 372.3 | 0 | 0% |
| `batch_08` | `strict_offline` | 51 | 253 | 0 | 0 | 1990/1744/1545 | 1515 | 4 (0.26%) | 0 (0%) | 23 (1.16%)† | 0 | 2 | 3 | 75 (3.77%) | 9204/19204/23616/36642 | 630.1 | 0 | 100% |
| `batch_09` | `live` | 51 | 255 | 0 | 0 | 2161/1901/1777 | 1704 | 2 (0.12%) | 0 (0%) | 5 (0.23%) | 0 | 1 | 2 | 73 (3.38%) | 5738/11744/13468/31703 | 373.4 | 0 | 0% |
| `batch_10` | `offline_prerender` | 51 | 255 | 0 | 0 | 1897/1588/1461 | 1412 | 5 (0.35%) | 0 (0%) | 23 (1.21%)† | 0 | 7 | 2 | 72 (3.8%) | 7763/13467/16028/30939 | 610.5 | 0 | 100% |
| `batch_11` | `live` | 51 | 255 | 0 | 0 | 2102/1836/1708 | 1620 | 7 (0.43%) | 0 (0%) | 8 (0.38%) | 0 | 5 | 5 | 87 (4.14%) | 5510/10606/11897/24197 | 359.1 | 0 | 0% |
| `batch_12` | `strict_offline` | 51 | 255 | 0 | 0 | 1993/1729/1497 | 1457 | 8 (0.55%) | 0 (0%) | 32 (1.61%)† | 0 | 4 | 2 | 76 (3.81%) | 8491/16859/22240/59511 | 702.4 | 0 | 100% |
| `batch_13` | `live` | 51 | 255 | 0 | 0 | 1897/1644/1508 | 1428 | 4 (0.28%) | 0 (0%) | 13 (0.69%) | 0 | 15 | 1 | 77 (4.06%) | 5257/11016/13423/27426 | 412.5 | 0 | 0% |
| `batch_14` | `offline_prerender` | 51 | 255 | 0 | 0 | 2069/1835/1682 | 1575 | 4 (0.25%) | 0 (0%) | 10 (0.48%) | 0 | 0 | 3 | 91 (4.4%) | 9010/16106/21000/43343 | 623.6 | 0 | 100% |
| `batch_15` | `live` | 51 | 255 | 0 | 0 | 2002/1758/1612 | 1531 | 11 (0.72%) | 0 (0%) | 13 (0.65%) | 0 | 5 | 1 | 95 (4.75%) | 5533/10323/11471/34562 | 367.7 | 0 | 0% |
| `batch_16` | `strict_offline` | 51 | 254 | 0 | 0 | 1930/1677/1465 | 1458 | 0 (0%) | 0 (0%) | 21 (1.09%)† | 0 | 2 | 2 | 91 (4.72%) | 8570/14360/18178/28114 | 641.3 | 0 | 100% |
| `batch_17` | `live` | 51 | 255 | 0 | 0 | 1924/1671/1554 | 1474 | 6 (0.41%) | 0 (0%) | 14 (0.73%) | 0 | 5 | 4 | 81 (4.21%) | 5723/11098/14645/23432 | 357.0 | 0 | 0% |
| `batch_18` | `offline_prerender` | 51 | 255 | 0 | 0 | 1998/1700/1578 | 1569 | 3 (0.19%) | 0 (0%) | 16 (0.8%) | 0 | 0 | 5 | 70 (3.5%) | 8730/14761/18464/46849 | 628.3 | 0 | 100% |
| `batch_19` | `live` | 51 | 254 | 0 | 0 | 2376/2019/1853 | 1673 | 7 (0.42%) | 0 (0%) | 10 (0.42%) | 0 | 23 | 0 | 110 (4.63%) | 6629/13964/17573/364217 | 620.4 | 0 | 0% |
| `batch_20` | `strict_offline` | 51 | 255 | 0 | 0 | 2091/1753/1525 | 1507 | 3 (0.2%) | 0 (0%) | 23 (1.1%)† | 0 | 2 | 1 | 116 (5.55%) | 10062/16743/20099/41958 | 610.2 | 0 | 100% |
| `batch_21` | `live` | 51 | 254 | 0 | 0 | 1964/1711/1595 | 1511 | 3 (0.2%) | 0 (0%) | 9 (0.46%) | 0 | 5 | 2 | 84 (4.28%) | 6385/10856/13047/36398 | 427.3 | 0 | 0% |
| `batch_22` | `offline_prerender` | 51 | 254 | 0 | 0 | 2008/1747/1594 | 1561 | 8 (0.51%) | 0 (0%) | 10 (0.5%) | 0 | 6 | 3 | 78 (3.88%) | 9307/16152/19103/223291 | 630.9 | 0 | 100% |
| `batch_23` | `live` | 51 | 255 | 0 | 0 | 2086/1836/1693 | 1603 | 3 (0.19%) | 0 (0%) | 18 (0.86%) | 0 | 5 | 2 | 97 (4.65%) | 5063/9166/10881/37964 | 400.0 | 0 | 0% |
| `batch_24` | `strict_offline` | 51 | 255 | 0 | 0 | 2019/1739/1489 | 1516 | 11 (0.73%) | 0 (0%) | 25 (1.24%)† | 0 | 10 | 1 | 75 (3.71%) | 7271/14665/17501/108678 | 689.3 | 0 | 100% |
| `batch_25` | `live` | 51 | 255 | 0 | 0 | 1792/1546/1412 | 1323 | 6 (0.45%) | 0 (0%) | 12 (0.67%) | 0 | 2 | 4 | 74 (4.13%) | 4774/9337/11775/17201 | 400.1 | 0 | 0% |
| `batch_26` | `offline_prerender` | 51 | 255 | 0 | 0 | 2061/1735/1576 | 1540 | 5 (0.32%) | 0 (0%) | 14 (0.68%) | 0 | 2 | 0 | 84 (4.08%) | 7102/13351/16048/50265 | 622.5 | 0 | 100% |
| `batch_27` | `live` | 51 | 255 | 0 | 0 | 1866/1617/1513 | 1465 | 4 (0.27%) | 0 (0%) | 7 (0.38%) | 0 | 1 | 1 | 76 (4.07%) | 4632/8985/11130/31791 | 378.1 | 0 | 0% |
| `batch_28` | `strict_offline` | 51 | 255 | 0 | 0 | 1924/1664/1486 | 1467 | 5 (0.34%) | 0 (0%) | 33 (1.72%)† | 0 | 3 | 1 | 79 (4.11%) | 7795/14371/18149/22848 | 612.5 | 0 | 100% |
| `batch_29` | `live` | 51 | 255 | 0 | 0 | 2018/1748/1639 | 1598 | 2 (0.13%) | 0 (0%) | 6 (0.3%) | 0 | 1 | 4 | 90 (4.46%) | 5106/10276/11805/19336 | 356.3 | 0 | 0% |
| `batch_30` | `offline_prerender` | 51 | 255 | 0 | 0 | 2034/1774/1619 | 1511 | 3 (0.2%) | 0 (0%) | 9 (0.44%) | 0 | 3 | 1 | 82 (4.03%) | 8153/13949/16237/27397 | 629.4 | 0 | 100% |
| `batch_31` | `live` | 51 | 255 | 0 | 0 | 1700/1484/1358 | 1258 | 5 (0.4%) | 0 (0%) | 10 (0.59%) | 0 | 5 | 0 | 61 (3.59%) | 5152/9221/11399/32403 | 377.5 | 0 | 0% |
| `batch_32` | `strict_offline` | 51 | 253 | 0 | 0 | 1947/1645/1447 | 1461 | 7 (0.48%) | 0 (0%) | 33 (1.69%)† | 0 | 6 | 5 | 75 (3.85%) | 8305/14903/19381/28906 | 598.6 | 0 | 100% |
| `batch_33` | `live` | 51 | 254 | 0 | 0 | 1671/1436/1331 | 1311 | 5 (0.38%) | 0 (0%) | 10 (0.6%) | 0 | 0 | 1 | 78 (4.67%) | 4922/9076/11284/18073 | 405.3 | 0 | 0% |
| `batch_34` | `offline_prerender` | 51 | 255 | 0 | 0 | 1899/1618/1503 | 1426 | 8 (0.56%) | 0 (0%) | 10 (0.53%) | 0 | 0 | 3 | 66 (3.48%) | 8402/14538/16385/41334 | 631.6 | 0 | 100% |
| `batch_35` | `live` | 51 | 255 | 0 | 0 | 2122/1842/1698 | 1584 | 9 (0.57%) | 0 (0%) | 10 (0.47%) | 0 | 8 | 1 | 111 (5.23%) | 5339/9049/10302/16698 | 400.1 | 0 | 0% |
| `batch_36` | `strict_offline` | 51 | 255 | 0 | 0 | 1942/1661/1481 | 1459 | 11 (0.75%) | 0 (0%) | 27 (1.39%)† | 0 | 2 | 3 | 91 (4.69%) | 7254/14918/17830/43421 | 633.1 | 0 | 100% |
| `batch_37` | `live` | 51 | 255 | 0 | 0 | 1864/1642/1511 | 1388 | 4 (0.29%) | 0 (0%) | 14 (0.75%) | 0 | 1 | 3 | 68 (3.65%) | 4753/10122/11901/44008 | 383.8 | 0 | 0% |
| `batch_38` | `offline_prerender` | 51 | 255 | 0 | 0 | 2415/1858/1573 | 1497 | 5 (0.33%) | 0 (0%) | 20 (0.83%) | 0 | 4 | 2 | 96 (3.98%) | 8289/15529/19276/47840 | 625.3 | 0 | 100% |
| `batch_39` | `live` | 51 | 255 | 0 | 0 | 1947/1698/1564 | 1491 | 1 (0.07%) | 0 (0%) | 7 (0.36%) | 0 | 5 | 1 | 95 (4.88%) | 4881/9351/11620/66218 | 414.1 | 0 | 0% |
| `batch_40` | `strict_offline` | 71 | 355 | 0 | 0 | 2625/2305/1999 | 1947 | 8 (0.41%) | 0 (0%) | 25 (0.95%) | 0 | 12 | 4 | 99 (3.77%) | 8281/15662/19285/80887 | 649.9 | 0 | 100% |
| **TOTAL** | **3 modos** | **2.060** | **10.288** | **0** | **0** | **79.861 / 68.733 / 62.407** | **59.895** | **214 (0,357%)** | **2 reais\* (0,00320%)** | **625 (0,783%)** | **0** | **210** | **86** | **3.306 (4,14%)** | — | **702,4 máx** | **0** | **100% offline** |

*\*Nota sobre `overlap_count` bruto:* a soma bruta dos JSONs de resumo é `35` apenas porque `batch_01` (`1` real + `9` artefato `ren<2`) e `batch_02` (`0` real + `24` artefato `ren<2`) rodaram antes do ajuste em `countRenderedOverlaps` para retornar `0` quando `rendered == null || rects.size < 2`. Somando exclusivamente overlaps reais renderizados (`ren >= 2`), temos **`2 / 62.407 = 0,00320%`** (`batch_01`: 1, `batch_07`: 1, e **33 lotes consecutivos `batch_08..batch_40` = `0,00%`**) — **`2.097×` melhor** que `05.9` (`6,71%`).
*†Os 10 lotes marcados com `†` dispararam `WARN:echo` (`1,0%–2,5%`) e têm 100% dos seus 272 `echoSamples` auditados na Seção 2.1 (`echo_real` `0,00%–0,31%`).*

---

## 4. MODELOS (`15/15` ONNX + `25/25` ML KIT) & NOVELS RPG E2E (`10/10`)

* **15/15 ONNX packs instalados** (`Rodada060ModelsAndNovelAndroidTest`, `MODELS_060_SUMMARY onnx=15/15`):
  * Já instalados: `comic_text_detector_rtdetr`, `bubble_pop_detector`, `yolo_bubble_segmentation`, `ppocr_english_v5`, `ppocr_latin_v5`, `ppocr_cyrillic_v5`, `ppocr_korean_v5`, `manga_ocr_mobile_jp`, `ppocr_medium_v6`, `ppocr_thai_v5`, `ppocr_greek_v5`.
  * Atualizados para os pacotes oficiais **`PaddlePaddle/*_PP-OCRv5_mobile_rec_onnx`** (`inference.yml`, altura `48`, 513–747 caracteres de dicionário, SHA-256 verificado): **`ppocr_arabic_v5`**, **`ppocr_hindi_v5`**, **`ppocr_tamil_v5`**, **`ppocr_telugu_v5`**.
* **25/25 modelos ML Kit offline instalados** (`unsupported=[]`): `en, pt, ja, ko, zh, es, fr, de, it, ru, ar, hi, th, el, ta, te, he, bn, mr, tr, vi, pl, nl, uk, id`.
* **10/10 Light Novels RPG reais (20 parágrafos cada, `20/20`, `break=true`):**

| Alvo | Código | Offline | Tempo | Amostra real traduzida |
|---|---|---|---:|---|
| `PORTUGUESE` | `pt` | `false` | `5.030ms` | `— Espere! Não entre aí sozinha — gritou Lyra, agarrando o cabo de sua lâmina de...` |
| `PORTUGUESE` | `pt` | `true` | `1.502ms` | `"Espere! Não vá lá sozinho", Lyra gritou, segurando o punho de sua lâmina de gel...` |
| `CHINESETRAD` | `zh-TW` | `false` | `4.615ms` | `「撐住！不要一個人進去。」萊拉喊道，她緊握著冰霜之刃的刀柄，直到指節發白。` |
| `HINDI` | `hi` | `false` | `3.156ms` | `"रुको! वहाँ अकेले मत जाओ," लायरा चिल्लाई, अपने फ्रॉस्ट ब्लेड की मूठ को तब तक पकड...` |
| `THAI` | `th` | `false` | `6.367ms` | `“เดี๋ยวก่อน! อย่าเข้าไปในนั้นโดยลำพัง” Lyra ตะโกน โดยจับด้ามดาบน้ำแข็งของเธอไว้จ...` |
| `GREEK_MODERN` | `el` | `false` | `2.780ms` | `"Κράτησέ! Μην πας εκεί μέσα μόνη σου", φώναξε η Λύρα, πιάνοντας τη λαβή της λεπί...` |
| `HEBREW` | `he` | `false` | `3.569ms` | `"תחזיק מעמד! אל תיכנס לשם לבד," צעקה ליירה, אוחזת בהיד של להב הכפור שלה עד שפרקי...` |
| `ARABIC` | `ar` | `false` | `3.850ms` | `"انتظر! لا تدخل إلى هناك بمفردك،" صرخت ليرا وهي تمسك بمقبض شفرة الصقيع حتى تحولت...` |
| `BENGALI` | `bn` | `false` | `2.399ms` | `"দাঁড়াও! ওখানে একা যেও না," লিরা চিৎকার করে বলল, তার হিম ব্লেডের টিপটি আঁকড়ে ধ...` |
| `TAMIL` | `ta` | `false` | `2.548ms` | `"பொறுங்கள்! அங்கே தனியாகச் செல்ல வேண்டாம்," லைரா கத்தினாள், அவளது மூட்டுகள் வெண்...` |

---

## 5. ALTERAÇÕES DE CÓDIGO (`ae48a7c`) & LOG FIX→DELETE→REDO

### 5.1. Resumo das 17 alterações (`13` modificados + `4` novos testes)
1. **`OcrModelManager.kt`**: upgrade dos pacotes `ARABIC`, `HINDI`, `TAMIL` e `TELUGU` dos antigos `monkt/paddleocr-onnx` v3 (height=32) para os oficiais **`PaddlePaddle/*_PP-OCRv5_mobile_rec_onnx`** (height=48, 513–747 chars).
2. **`TranslationLayoutCollisionResolver.kt`**: 4 passes + fallback de ponto médio + guarda de segurança anti-sobreposição (`real_ov=0,00320%`).
3. **`TranslatedPageRenderer.kt`**: `areaCeiling 0.72f→0.62f`, `maxFontPx 96f→92f`, checagem estrita de `Tilted` apenas fora de balão/HUD.
4. **`SpeechBubbleAnalyzer.kt`**: ampliação de `isSystemWindowPanel()` (painéis roxos/neon-verde/ciano/azul, colchetes e termos RPG).
5. **`TranslationRecoveryPolicy.kt`**: guarda de gibberish com onset impossível em inglês maiúsculo fora de balão (`!balloonDetected`).
6. **`MLKitTranslator.kt`**: `expandColloquialEnglishForOfflineMt` ativado no passe offline inicial (`i ain't → I am not`, `ain't` plural, contrações sem apóstrofo `cant`/`dont`/`theres`/`thats`/`whats`/`im`, normalização de alongamento vocálico `WHAAT→WHAT`, expansão de `COMIC_INTERJECTION_PT`).
7. **`MegaTranslator.kt`**: `isUntranslatedLatinLeakForNonLatinTarget()` universal + `expandColloquialEnglishForOfflineMt` no passe offline inicial.
8. **`BrazilianPortugueseMachinePostEditor.kt`**: +9 regras de pós-edição PT-BR natural (calques de scanlator).
9. **`LiveReaderTranslator.kt`**: ajuste `WEBTOON_TILE_MIN_HEIGHT=3600`, `MIN_ASPECT=3.2f`, `FIRST_TILE=2200` + yield em `partialTileEmitted` durante scroll ativo (`flowB` e `p99` reduzidos).
10. **`PreparedOverlayCache.kt` + `WebtoonPageHolder.kt`**: métrica `overlayCompositionsDuringScroll` (`AtomicLong`).
11. **Testes/Harnesses:** `Rodada057FlingAndZoomStressAndroidTest.kt` (caminho real WebP q=92 em disco), `Rodada060MarathonAndroidTest.kt`, `Rodada060ModelsAndNovelAndroidTest.kt`, `Rodada060SpeedBenchmarkAndroidTest.kt`, `Rodada059UltraOcrUnitTest.kt`, `Rodada060UltraDefinitivoUnitTest.kt`.

### 5.2. Log Fix→Delete→Redo
* `MLKitTranslator`: `"I AIN'T GONNA DO THAT"` gerava `"I is not going to do that"` → corrigido (`i ain't → I am not` + maiúscula inicial) → retestado e aprovado.
* `batch_01`: disparou `echo=4,92%` → guarda de gibberish + `expandColloquialEnglishForOfflineMt` + regex ISO + `echoSamples` honesto → `batch_01` limpo e reexecutado (**`echo=0,63%`**, `real_ov=1`).
* `batch_02`: falso positivo `ov=1,47%` (`24` contagens em páginas `ren<2`) → corrigido `countRenderedOverlaps` para retornar `0` quando `rendered == null || rects.size < 2` (`batch_08..40` todos `0,00%`).
* Packs legados `ta`/`te`/`hi`/`ar` (`monkt/v3`) → substituídos pelos oficiais `PaddlePaddle/PP-OCRv5` → `in_ta` saltou de `5` para `108` blocos.
* `batch_28`: interrompido por reinício do servidor → `batch_28` parcial apagado, `emulator-5556` reiniciado (`task-26245`), retomado de `batch_28` até `batch_40` sem perda.
* `task-25924`: Gradle sem `ANDROID_SERIAL` → fixado permanentemente em todos os comandos seguintes.

---

## 6. AUDITORIA VISUAL DIRETA (`315` PNGs ÚNICOS VIA `read_file`, ZERO DELEGAÇÃO)

* **302 PNGs de OCR / Maratona / Multi-idioma / Stage1:**
  * `critical_060` (7), `tamil_diag` (4), `batch_01..40` (samples + anomalies: ~200), anomalias e `05.8` outliers BEFORE (12), `in_*` nativos (26), `out_*` + `out_el_live` (45), `critical_fixtures` brutos (2), `Stage1 case_a/b/c` antes/depois (6).
  * **Achados visuais registrados honestamente:** `out_el_live` muito superior ao `out_el` offline (`Μια περίοδος καλοσύνης...` vs `A -e-teamness`); 2 falas brush-itálico finas puladas em `en_dense_18_mp_9829.png`; `in_th`/`in_el`/`in_id`/`in_nl`/`in_tr`/`in_uk` com tradução PT natural e limpa; `in_ne_md_0768ef59_p2` com tarjas pretas no balão esquerdo; `in_he`/`in_bn`/`in_ar`/`in_fa` com limitações conhecidas do OCR de entrada; `Stage1 case_a/b/c` limpos (`"PERCA-SE"` como literalidade menor do ML Kit no `case_a`).
* **13 Screenshots do Smoke Test `preview` (`v0.3.7-70`):** `onb_3.png` (Pop-up 1), `onb_4.png` (Pop-up 2), `03_home_library.png`, `04_more_screen.png`, `05_browse.png`, `06_settings.png`, `07_translations_settings.png`, `08_browse_extensions.png`, `09_ext_repos.png`, `10_manga_tr.png`, `11_lang_picker_manga.png`, `12_home_ar_rtl.png`, `13_more_ar_rtl.png`.

---

## 7. GATE DE TESTES UNITÁRIOS (5 MÓDULOS)

| Módulo | Suítes | Testes | Pass | Fail | Skip | Observação |
|---|---:|---:|---:|---:|---:|---|
| `:app:testDebugUnitTest` | 197 | 998 | 997 | 1* | 0 | *Única falha: `Phase3ProfileAndSiteAuthUnitTest > liveContractSiteLoginDoesNotReturn403OrigemInvalidaWhenCookieJarHasAuthCookie()` — drift externo HTTP (`expected: <403> but was: <410>` no endpoint remoto) |
| `:domain:testDebugUnitTest` | 8 | 75 | 75 | 0 | 0 | 100% verde |
| `:core:common:testDebugUnitTest` | 1 | 3 | 3 | 0 | 0 | 100% verde |
| `:data` | 0 | 0 | 0 | 0 | 0 | Sem arquivos de teste unitário |
| `:source-local` | 0 | 0 | 0 | 0 | 0 | Sem arquivos de teste unitário |
| **TOTAL** | **206** | **1.076** | **1.075** | **1*** | **0** | **Zero regressões internas** |

---

## 8. BUILD FINAL `preview` (5 APKs ENXUTOS) & `dexdump #78`

Comando: `./gradlew :app:assemblePreview --console=plain` (`BUILD SUCCESSFUL in 2m 46s`).
Todos os 5 APKs foram copiados para `/home/awerkori/Downloads/` acompanhados de `.sha256` individuais e `SHA256SUMS_rodada_06_0_preview.sha256`.

| APK | Tamanho | `.onnx` embutidos | SHA-256 |
|---|---:|---:|---|
| `app-arm64-v8a-preview.apk` | `110M` | **2** (`det/inference.onnx`, `rec/inference.onnx`) | `80b6d3ecfe1016a1788d82a084c92e416cc7d5ef794e24d6071bac49ffe87d51` |
| `app-armeabi-v7a-preview.apk` | `99M` | **2** (`det/inference.onnx`, `rec/inference.onnx`) | `5146f77481e55422cd6f845082dd80f8805e2b7d224800160ea24a11ae8db2d8` |
| `app-universal-preview.apk` | `286M` | **2** (`det/inference.onnx`, `rec/inference.onnx`) | `8acd9a8ecbd330d3a7f829033d53289d92d019cfffbb01998069b56a9357a107` |
| `app-x86_64-preview.apk` | `123M` | **2** (`det/inference.onnx`, `rec/inference.onnx`) | `ce169c291fc77df4751e99407a9a1407f0615f24ae7e42ab2ede3b5141fba202` |
| `app-x86-preview.apk` | `116M` | **2** (`det/inference.onnx`, `rec/inference.onnx`) | `7a0cb6c4fec33bacbbf57b334327323f84228caec0ebd038e079cb31a6933018` |

* **`dexdump #78` (`DEXDUMP_78_HIT=1`):** `eu/kanade/tachiyomi/network/HttpException.getCode:()I` confirmado em `classes2.dex` e `classes3.dex` (`app-arm64-v8a-preview.apk`, SDK build-tools `36.0.0`).

---

## 9. SMOKE TEST CLEAN-INSTALL `preview` (`emulator-5556`)

* **Pacote:** `org.projectnox.nox.debug` (`v0.3.7-70`), instalado via `adb -s emulator-5556 install -r -d`, seguido de `pm clear`.
* **Estabilidade:** **`PREVIEW_FATAL_EXCEPTIONS=0`** em todo o fluxo (onboarding → Pop-up 1 → Pop-up 2 → Library → More → Browse → Extensions → Extension stores → Settings → Translations → Manga Translation → `SearchableLanguagePickerDialog` → Árabe RTL → Seletor de Tradutor).
* **Checks visuais confirmados:**
  * **Pop-up 1 → Pop-up 2:** `"Use online translation?"` seguido de `"Download local OCR & translation models? (42 MB)"` exibidos na primeira abertura com CTAs amarelos.
  * **Tema AMOLED `#000000` + Roxo & Amarelo:** confirmado em todas as telas (barra inferior com pílula roxa + ícone/label ativos em amarelo, underline amarelo nas abas `Manga/Anime/Light Novel`, headers de seção amarelos, badges `v0.3.7-70` e banners de tradução).
  * **Logo oficial limpo em `MoreScreen.kt`:** sem borda amarela artificial.
  * **Zero repositórios pré-configurados:** `Extension stores` exibe `"You haven't added an extension store yet"`. (Os APKs `AllManga`/`OneReader` exibidos em `Installed` são APKs soltos pré-instalados no sistema do emulador por testes anteriores.)
  * **Defaults de fábrica em `Translations`:** `Active OCR: Ultra OCR • Translator: Ultra Translator`.
  * **`SearchableLanguagePickerDialog`:** funcional e pesquisável (`Translate To`, `Search language...`, `Popular languages`).
  * **Árabe RTL (`ar`):** layout espelhado com precisão (seta voltar à direita, banners/chips/radio buttons alinhados à direita, zero cortes ou sobreposições). *Nota cosmética menor:* no seletor de tradutor em árabe (`13_more_ar_rtl.png`), o badge de status do `Gemini AI` exibiu `"Not validated"` em inglês.

---

## 10. SEGURANÇA, LIMPEZA & ENCERRAMENTO

* `TOKEN_LEAKS_IN_DIFF=0`, `TOKEN_LEAKS_IN_NEW_FILES=0` → **`ZERO_TOKEN_LEAKS_CONFIRMED`**
* `SPLIT_REFS_IN_DIFF=0` → **`ZERO_SPLIT_REFS`**
* Temporários descartáveis removidos (`temporarios/rodada-06.0/`, `app/temporarios/`, `/sdcard/Download/nox_m060_batch`, `/sdcard/nox_ui.xml`). Daemon `emulator-5556` encerrado.
* Zero comandos remotos executados (`git push`, PR, tag, release, comentários GitHub).
