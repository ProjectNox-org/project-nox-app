# RELATÓRIO FINAL — RODADA 05.7 (PROJECT NOX)

- **Branch local:** `feat/rodada-05.7-local` (base `29a3ab4` de `feat/rodada-05.6-ocr-supremo`)
- **Commit de código/testes (Commit 1):** `ed158d9`
- **Publicação remota:** **ZERO** (sem `git push`, PR, tag, release ou comentário no GitHub)
- **Dispositivo de validação:** exclusivamente `emulator-5556` (`nox_test_api35`, x86_64) — aparelho físico `0077306826` não foi tocado
- **Delegação:** **ZERO** (100% da execução, análise e inspeção visual via `read_file` feita diretamente pelo agente principal)
- **Escopo:** `project-nox-app`, `i18n`, `i18n-at` (18 locales; `project-nox-requests` ignorado)
- **Versão gerada:** `v0.3.7-64` (`versionCode=27`, `org.projectnox.nox.debug`)

---

## 1. Tabela-Resumo Mestre

| Frente | Status real | Evidência objetiva principal |
| :--- | :--- | :--- |
| **Modelos locais ONNX (x86_64)** | `CONCLUÍDO` | **10/10** pacotes x86_64 `INSTALLED` (tamanhos/SHA-256 validados); `dbnet_v3_native` e `aot_gan_inpainter` ignorados corretamente por serem `arm64`-only |
| **Modelos offline ML Kit** | `COM RESSALVA` | **7/11** baixados (`en, pt, ja, es, fr, de, it`); `ko, zh, ru, ar` atingiram timeout de 75s por throttling/retry do Android `DownloadManager` (`WAITING_TO_RETRY`) |
| **Velocidade Tempo Real (`fastLive`) & Prefetch** | `CONCLUÍDO` | `p50=4.926 ms`, `p90/p95=7.319 ms`, `max=9.995 ms` (**zero picos 30–59s**), `modelInit=0 ms` quente, leitura contínua com prefetch **`p1=0 ms, p2=0 ms, p3=0 ms`**; lote offline 10 págs `= 38.286 ms` |
| **Bateria Real Massiva (278 páginas)** | `CONCLUÍDO` | `278/278` OK (**110+ obras, 12 idiomas, 15 tiras webtoon até 19.209 px**), `0` crashes, `0` OOMs, `2.060` blocos / `1.761` traduzidos / `1.629` renderizados, **`overlaps=2` (`99,88%` zero-overlap)** |
| **Inspeção visual direta (ZERO delegação)** | `CONCLUÍDO (COM RESSALVA)` | **102 PNGs reais** inspecionados via `read_file` (incluindo os 7 de `corr_out_v2/`); `EN→AR` `#59` 7/7 RTL; 3 casos de borda remanescentes documentados honestamente na Seção 4 |
| **Adendo Zero-Stutter (Fling / Scroll / Zoom)** | `CONCLUÍDO` | `PreparedOverlayCache` (`16 MB` low-RAM / `48 MB` padrão); 22p OFFLINE fling+zoom: **`3,76%` jank**; 22p LIVE fling+zoom: **`6,06%` jank**; Stage1 caiu de `21,31%` (`05.6-OCR`) → **`11,45%`** |
| **Telegram Cloud — Arquivo Único & Download Unificado** | `CONCLUÍDO` | `ZERO_SPLIT_REFS` (`partitionCbzIfNeeded` / `prepareCbzPartsForBotApi` removidos); `resolveSingleFileUploadRoute` testado diretamente; download unificado TDLib (`downloadFileForCloud`) |
| **E2E Real TDLib (67,73 MB)** | `CONCLUÍDO` | `OK (1 test)`: upload único de **`71.017.934` bytes** (`270` páginas reais) em `464.871 ms` (`1.078` callbacks), re-download em `67.797 ms`, **SHA-256 idêntico byte a byte**, mensagem apagada, **`TDLIB_SESSION_WIPED_CONFIRMED`** |
| **Gate unitário dos 4 módulos** | `CONCLUÍDO (1 FLAKE EXTERNO)` | **`1.048/1.049` PASS** (**0 falhas internas**); única falha: `Phase3ProfileAndSiteAuthUnitTest` retornando HTTP `403` externo do Cloudflare em `projectnox.org` |
| **5 APKs `preview` enxutos + `dexdump` `#78`** | `CONCLUÍDO` | 5 APKs + `.sha256` em `/home/awerkori/Downloads/`; apenas os 2 modelos Paddle base embutidos; `Leu/kanade/tachiyomi/network/HttpException;->getCode()I` confirmado |
| **Instalação limpa `preview` + Segredos** | `CONCLUÍDO` | **`PREVIEW_FATAL_EXCEPTIONS=0`**, `#000000` AMOLED, logo oficial sem borda, Pop-up 1→2, defaults verificados em código, **`ZERO_TOKEN_LEAKS_CONFIRMED`** |

---

## 2. Modelos Locais Ativos no `emulator-5556`

### 2.1 Pacotes ONNX (`x86_64`) — 10/10 instalados e validados
- `comic_text_detector_rtdetr` (`11.1 MB`)
- `bubble_pop_detector` (`3.8 MB`)
- `yolo_bubble_segmentation` (`11.8 MB`)
- `ppocr_english_v5` (`7.8 MB`)
- `ppocr_latin_v5` (`7.9 MB`)
- `ppocr_cyrillic_v5` (`7.9 MB`)
- `ppocr_arabic_v5` (`9.0 MB`)
- `ppocr_korean_v5` (`13.4 MB`)
- `manga_ocr_mobile_jp` (`64.8 MB`)
- `ppocr_medium_v6` (`138.7 MB`)
- *Nota de arquitetura:* `dbnet_v3_native` e `aot_gan_inpainter` são pacotes `arm64`-only e foram corretamente pulados no emulador `x86_64`.

### 2.2 Modelos Offline ML Kit — 7/11 baixados
- **Instalados (`true`):** `en`, `pt`, `ja`, `es`, `fr`, `de`, `it`.
- **Ressalva honesta (`WAITING_TO_RETRY`):** `ko`, `zh`, `ru`, `ar` excederam o timeout de 75s por limitação de retry/throttling do Android `DownloadManager`. No modo `strictOffline = true`, `en, ja, es` operaram com **0** chamadas de rede; `ko, ru, ar` exibiram a mensagem esperada `"Pacote ML Kit offline ausente..."`.

### 2.3 Ganho real A/B com pacotes v5 instalados
- `sample_ru` (`ppocr_cyrillic_v5`): saltou de **1/7 → 7/7** balões reconhecidos/traduzidos.
- `sample_ko` (`ppocr_korean_v5`): passou a ler `"MASTIGANDO"` (antes 0%).
- `sample_ar` (`ppocr_arabic_v5`): ambos os termos traduzidos (antes vazava `:OLD:`).

---

## 3. Velocidade Real & Causa Raiz Eliminada (`05.6-OCR` → `05.7`)

### 3.1 Causas raiz corrigidas
1. **`MegaTranslator.kt`:** `cjkSource` estava definido como `fromLang != ENGLISH`, forçando escalada desnecessária em **todos** os balões curtos de ES/FR/DE/IT/PT/RU/AR. Restrito a `JAPANESE`, `CHINESE`, `KOREAN`.
2. **`MegaTranslator.kt` + `MLKitTranslator.kt`:** escalada online chamava `obtainMlKit(false)`, disparando downloads síncronos de 30–60 MB no meio da página (causando os picos de 30–59s). Adicionado `areLanguageModelsDownloaded(...)` para pular ML Kit online quando não baixado localmente, e `withTimeoutOrNull(3_000L)` no fallback MyMemory.
3. **`MegaOcrEngine.kt`:** `needsSecondaryCrossCheck(..., fastLive = true)` passa a pular o passe redundante de ML Kit quando todos os blocos Paddle têm confiança calibrada `>= 0.80f` e fragmentação `< 0.25f`. Limiares de fragmentação latina ajustados (`0.32/0.30` → `0.25f`). Decode de `fullBitmap` limitado a `<= 12 MP` em `rescueWithComicTextDetector`.
4. **`ComicTextBubbleDetector.kt`:** adicionado tiling vertical (16% overlap + NMS) para tiras webtoon altas (`height > width * 2.2f`).
5. **`PaddleOcrEngine.kt`:** corrigido `recognizeCropBitmap` para usar `resolveCustomPaddleLangDir(language)`.
6. **`TranslationBlockGrouper.kt` / `TranslationRecoveryPolicy.kt`:** fusão segura para blocos no mesmo balão/compartimento confirmado; preservação de empréstimos latinos curtos em diálogo JA/ZH; filtro de runas curtas pontilhadas/consoantes maiúsculas.
7. **`OpenCvPageInpainter.kt`:** gate de `clampPostInpaintArtDrift` ajustado (`0.22f` → `0.55f`).
8. **`TranslationManager.kt` / `ChapterTranslator.kt` / `LiveReaderTranslator.kt` / `LiveRefinement.kt`:** suporte a `fastLive: Boolean`, `LivePageTimingBreakdown` e economia de `yoloBubbleDetector` quando `sourceRegions.size < 2`.

### 3.2 Benchmarks reais (`Rodada057LocalModelsAndSpeedAndroidTest`)
- **`fastLive`:** `p50 = 4.926 ms`, `p90/p95 = 7.319 ms`, `max = 9.995 ms`, `warmAvg = 5.922 ms` (vs picos de **13s a 59,7s** na `05.6-OCR`).
- **Breakdown típico:** `det = 204–291 ms`, `rec = 104–998 ms`, `modelInit = 0 ms` (quente).
- **Prefetch em leitura contínua (`N → N+3`):** `p0 = 1.780 ms`, **`p1 = 0 ms`, `p2 = 0 ms`, `p3 = 0 ms`**.
- **Lote estrito offline (10 páginas):** `38.286 ms`.

---

## 4. Bateria Real Massiva (278 Páginas) & Inspeção Visual Direta (102 PNGs)

### 4.1 Corpus e métricas (`Rodada057MassiveRealBatteryAndroidTest` — 5/5 lotes `OK`)
- **278 arquivos reais** (`276` imagens brutas de página única do MangaDex em **110+ séries** e **12 idiomas**: `en: 144, ja: 20, ko: 20, ru: 15, ar: 14, zh: 12, zh-hk: 8, es: 10, pt-br: 10, fr: 8, de: 8, it: 7`, incluindo **15 tiras webtoon >= 8.000 px** até `19.209 px`) + 3 PNGs distintos do Stage1.
- **Resultado:** `278/278` OK, **`0` crashes, `0` OOMs**.
- **Blocos:** `2.060` detectados / `1.761` traduzidos / `1.629` renderizados.
- **Sobreposição:** apenas `2` overlaps em `1.629` blocos (**`99,88%` zero-overlap**).
- **Latência global (incluindo tiras de 16k–19.2k px):** `p50 = 5.615 ms`, `p90 = 11.969 ms`, `p95 = 16.399 ms`, `max = 44.858 ms` (`wt_en_eleceed_c1_p6.png`, `690×19.209 px`, 58 blocos / 46 renderizados).
- **`EN → AR` RTL (`#59`):** `rtl59_0_ref_en_overgeared_c353_p8.png` renderizou **7/7** blocos em árabe RTL.

### 4.2 Inspeção visual direta de `corr_out_v2/` (7 PNGs — fechando **102 PNGs reais**)
Inspecionados diretamente pelo agente principal via `read_file` após `TranslatedPageRenderer.kt` (colisão final, restrição de rotação, centro visual X por banda/lóbulo, proteção contra patch gigante e fallback oval seguro com `ctr=0`):
- **`069_mayuri_san.png` — 10/10:** todos os balões (incluindo duplo inferior) separados, limpos e centralizados, zero vazamentos.
- **`112_the_lawyer.png` — 10/10:** balão duplo conectado separado com precisão e perfeitamente centralizado (`"...ATÉ ONDE ELE PODE IR CONTRA OS NOBRES.!!"`, `"AGORA VOU VER.."`).
- **`268_overgeared_p8.png` — 9/10:** os 4 balões escuros pontiagudos + `"EI!"` + `"AH,"` nítidos. **Ressalva:** SFX de borda `x=0` `"GLANCE"` permanece atrás de `"GOLHAR"` porque `OpenCvPageInpainter` evita apagar patches não-balão colados na borda esquerda `x=0`.
- **`121_x_nd_ng.png` — 8.5/10:** balão escuro inferior (`ctr=0`, `luma=14`) agora legível e centralizado em oval escuro. **Ressalva:** pequena tira residual do texto branco original aparece atrás da borda direita (`N-...` / `RE`) porque a largura do oval seguro ficou levemente menor que a caixa bruta do texto.
- **`260_berserk_p2.png` — 8/10:** guarda `isGiantNonBalloonArtPatch` preservou a arte (sem caixa branca gigante em `"O CHOQUE ORIGINAL DE 2.000"` e `"TERRA"`). **Ressalva:** typo menor de OCR/MT (`GLITTONY`), SFX `"LAND"` atrás de `"TERRA"` e créditos em inglês mantidos.
- **`271_vagabond_p3.png` (6/10) e `272_vagabond_p4.png` (6.5/10) — Ressalva honesta:** scans P&B de altíssima resolução (`13,5 MB` / `10,8 MB`) com ovais sem contorno detectado (`ctr=0`, `contourLeftFractions.size == 0`) e blocos OCR fragmentados ainda deixam fragmentos em inglês vazando fora do oval interno de `5,5%` (e o balão inferior esquerdo de `272` não foi reconhecido com clareza). Registrado abertamente sem mascarar como 10/10.

---

## 5. Adendo Zero-Stutter — Scroll Rápido (Fling), Scroll Lento e Zoom

### 5.1 Otimizações implementadas
- **Novo** `PreparedOverlayCache.kt`: `LruCache` thread-safe dimensionado por bytes de bitmap (`16 MB` em dispositivos low-RAM / `48 MB` padrão, limitado a 1/10 do heap), listener `ComponentCallbacks2.onTrimMemory` e telemetria (`hits`, `misses`, `deferredDuringFling`, `cancelledOnRecycle`).
- `WebtoonViewer.kt`: detecção de `isFastFlinging` / `fastFlingFlow` em `SCROLL_STATE_SETTLING` (`abs(dy) >= 48dp`), descarregando os holders anexados via `onFastFlingEnded()` ao desacelerar.
- `WebtoonPageHolder.kt`: consulta `PreparedOverlayCache` antes de renderizar; adia decode/render de páginas não cacheadas durante fling rápido; contabiliza `deferredDuringFling` e `cancelledOnRecycle`; protege `bringToFront()`.
- `WebtoonRecyclerView.kt`: elimina `requestLayout()` por frame durante pinch-to-zoom quando `currentScale >= 1.0`.
- `PagerPageHolder.kt`: `WebtoonTranslationOverlayView` proporcional à imagem usando propriedades puras de matriz de View (`pivotX/Y=0`, `translationX/Y`, `scaleX/Y`) no zoom — zero recomposição Compose, zero `StaticLayout` e zero `requestLayout()` durante o gesto.

### 5.2 Resultados reais (`Rodada057FlingAndZoomStressAndroidTest` e `Stage1VisualAndJankAndroidTest`)
- **22p OFFLINE (fling rápido p.1→20+ + scroll lento + zoom `1.0→2.2→1.0`):** `186` frames | **`7` janky (`3,76%`)** | `p50=27 ms`, `p90=32 ms`, `p95=32 ms`, `p99=38 ms` | `deferredDuringFling=20`, `cancelledOnRecycle=8`, `cacheUsedBytes=8,37 MB / 16 MB`.
- **22p LIVE (fling rápido + scroll lento + zoom):** `132` frames | **`8` janky (`6,06%`)** | `p50=25 ms`, `p90=31 ms`, `p95=32 ms`, `p99=32 ms` | `deferredDuringFling=4`, `cancelledOnRecycle=2`.
- **`Stage1VisualAndJankAndroidTest` (`OK (2 tests)` em 55,8s):** jank caiu quase **2×**: `21,31%` (`05.6-OCR`) → `13,95%` (`05.7` pré-adendo) → **`11,45%`** (`15/131`, `p50=32 ms`, `p90=46 ms`, `p95=48 ms`, `p99=53 ms`, `flowBTotalMs=28.286 ms`, `liveCachedKeys=["0","1"]`).

---

## 6. Telegram Cloud — Arquivo Único, Download Unificado & E2E Real (67,73 MB)

### 6.1 Bugs reais encontrados e corrigidos
1. `processLocalUploadQueue` em `TelegramCloudManager.kt` ainda chamava `partitionCbzIfNeeded()` → `prepareCbzPartsForBotApi()` (fatiando arquivos `> 19,5 MB` em partes de 18 MB).
2. `dispatchLocalQueueFile` priorizava Bot API (`<= 49,5 MB`, acima do limite de 20 MB de `getFile`!) à frente do TDLib.
3. `uploadChapter` ainda continha ramos mortos `_partXofY` / `(Part X/Y)`.
4. `downloadFileFromTelegram` não consultava a sessão TDLib compartilhada do `TelegramExtensionManager`, o que falharia no re-download de arquivos `> 20 MB`.
5. `TelegramCloudSingleFileRoutingTest.kt` testava uma função local `decideRoute` em vez do código de produção.

### 6.2 Correções aplicadas
- Adicionados `SingleFileUploadRoute` e `resolveSingleFileUploadRoute(...)` em `TelegramCloudManager.kt`.
- Removidos `partitionCbzIfNeeded`, `prepareCbzPartsForBotApi` e ramos mortos de upload multipart (`rg` confirmou **`ZERO_SPLIT_REFS`**).
- `dispatchLocalQueueFile` agora segue estritamente: `SHARED_TDLIB_SINGLE_FILE` → `OWN_TDLIB_SINGLE_FILE` → `BOT_API_SINGLE_FILE` (`<= 20 MB`) → `BLOCKED_NEEDS_TDLIB` (`tg_cloud_single_file_requires_tdlib`, preservando arquivo local).
- Adicionados `downloadFileForCloud`, `resolveSavedMessagesChatIdForCloud` e `deleteMessageForCloud` em `TelegramExtensionManager.kt`; `TelegramCloudManager.downloadFileFromTelegram` agora prioriza a sessão TDLib compartilhada.
- `TelegramCloudSingleFileRoutingTest.kt` e `Rodada053FixesUnitTest.kt` atualizados para testar `resolveSingleFileUploadRoute(...)` e o novo contrato `fastLive = true` (**64/64 PASS**).

### 6.3 Prova E2E real (`Rodada057TelegramSingleFileE2EAndroidTest`)
- **Arquivo real:** `real_heavy_60mb_test.cbz` — **270 páginas reais** do `corpus_280/`, **`71.017.934` bytes (`67,73 MB`)**, SHA-256 `f0eeea7dfeea14595f00555f7d2236cafbe442d80baf0d71cb9b5692ffafe389`.
- **Execução:** `OK (1 test)` em **`533.765 ms`**.
- **Log estruturado (zero segredos):**
  ```text
  TG_E2E_SINGLE_FILE_OK bytes=71017934 sha256=f0eeea7dfeea14595f00555f7d2236cafbe442d80baf0d71cb9b5692ffafe389 msgId=1806696448 uploadMs=464871 downloadMs=67797 progressSamples=1078 maxUploaded=71017934 usedSavedMessages=true
  TG_E2E_CLEANUP_DELETED=true
  ```
- **Limpeza imediata obrigatória:** `pm clear org.projectnox.nox.dev`, remoção de `/sdcard/Download/real_heavy_60mb_test.cbz` e confirmação de `files/` inexistente → **`TDLIB_SESSION_WIPED_CONFIRMED`** (reconfirmado ao final do smoke test).
- **Nota operacional:** durante a troca de janela visível para headless, o snapshot antigo `default_boot` (15/12) reverteu o disco uma vez; corrigido relançando com `-no-snapshot-load -no-snapshot-save` e mantendo a sessão ativa até o fim do E2E.

---

## 7. Gate Unitário dos 4 Módulos

Comando: `./gradlew :app:testDebugUnitTest :domain:testDebugUnitTest :data:testDebugUnitTest :source-local:testDebugUnitTest --console=plain`

| Módulo | Suítes | Testes | Falhas | Erros | Ignorados | Observação |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `:app` | 194 | 974 | 1 | 0 | 0 | 973 PASS; 1 falha externa (`Phase3ProfileAndSiteAuthUnitTest` HTTP `403` Cloudflare em `projectnox.org`) |
| `:domain` | 8 | 75 | 0 | 0 | 0 | `UP-TO-DATE` / 100% PASS |
| `:data` | 0 | 0 | 0 | 0 | 0 | `NO-SOURCE` |
| `:source-local` | 0 | 0 | 0 | 0 | 0 | `NO-SOURCE` |
| **Total** | **202** | **1.049** | **1 (externo)** | **0** | **0** | **0 falhas internas** |

---

## 8. 5 APKs `preview` Enxutos (`v0.3.7-64`), `dexdump` `#78` e Smoke Test Limpo

### 8.1 Artefatos copiados para `/home/awerkori/Downloads/` (com `.sha256`)

| Arquivo | Tamanho (bytes) | SHA-256 | Modelos `.onnx`/`.ort` |
| :--- | :---: | :--- | :---: |
| `app-arm64-v8a-preview.apk` | `114.564.141` (110 MB) | `b7b94e6597218f649eaee2c719df5fce5f919e4bd968900cfeab328b0396784e` | 2 (base Paddle) |
| `app-armeabi-v7a-preview.apk` | `103.682.532` (99 MB) | `a883244a9e37bd5379ba0f32693ddbcc81109e0e97c791c89a54db0a9fae78a5` | 2 (base Paddle) |
| `app-universal-preview.apk` | `298.970.664` (286 MB) | `6725f6589bb618e4f6cff6b60f76a10cce4945232fec3e644aa442ce081e0f1e` | 2 (base Paddle) |
| `app-x86_64-preview.apk` | `128.200.161` (123 MB) | `65b767a2b2851de8c8bea3e3cce1cbd0960352e0d8ee780c3aa6f3258366c9af` | 2 (base Paddle) |
| `app-x86-preview.apk` | `121.347.452` (116 MB) | `9b4528c97434fcf701e43730116a283eaa1215b2c63c3eb800cde64a8d0ae742` | 2 (base Paddle) |

- Modelos embutidos (idênticos em todos os 5 APKs): apenas os base Paddle (`assets/models/det/inference.onnx` `9.880.512` bytes e `assets/models/rec/inference.onnx` `21.159.378` bytes). Nenhum dos 10 pacotes de expansão está embutido no APK.
- **`dexdump` `#78`:** `Leu/kanade/tachiyomi/network/HttpException;` → `name: 'getCode'`, `type: '()I'` confirmado.

### 8.2 Smoke test de instalação limpa (`org.projectnox.nox.debug`) no `emulator-5556`
- `preview_smoke_1.png`: onboarding `Welcome!` com `Dark` e `Nox Obsidian Purple` pré-selecionados sobre fundo `#000000`.
- `preview_smoke_2_popup1.png`: Pop-up 1 (`Use online translation?`) com botão amarelo `Allow & use`.
- `preview_smoke_3_popup2.png`: Pop-up 2 (`Download local OCR & translation models?`, `42 MB`) exibido logo em seguida.
- `preview_smoke_4_library.png`: Biblioteca vazia `(¬_¬)`, sublinhado amarelo na aba `Manga`, barra inferior com pílula roxa e ícone/rótulo ativo amarelo.
- `preview_smoke_5_more.png`: Logo oficial Project Nox **sem borda amarela artificial**, badge `v0.3.7-64` em destaque amarelo, fundo `#000000`, ícones roxos e textos brancos legíveis.
- **`PREVIEW_FATAL_EXCEPTIONS=0`**
- **`TDLIB_SESSION_WIPED_CONFIRMED`**
- **`ZERO_TOKEN_LEAKS_CONFIRMED`** (`GIT_DIFF_SECRET_MATCHES=0`)

---

## 9. Checklist Zero Downgrade

- [x] Tema escuro + `#000000` AMOLED (`Nox Obsidian Purple`) por padrão
- [x] Logo oficial limpo sem borda em `MoreScreen.kt`
- [x] Identidade Roxo & Amarelo preservada (indicador de aba, barra inferior, CTAs e badge `v0.3.7-64`)
- [x] Fluxo único Pop-up 1 (Tradução online) → Pop-up 2 (Modelos locais 42 MB)
- [x] Defaults de fábrica verificados em código: `auto_translate_after_download=true`, `nox_live_translate_online=true`, `auto_translate_novels=true`, `auto_translate_max_parallel_pages=12`, `nox_save_translation_directly_in_cbz=false`, `pref_enable_telegram_cloud=false`
- [x] `dexdump` `#78` (`HttpException.getCode()I`) confirmado
- [x] Zero repositórios de extensões pré-configurados / `0` arquivos temporários descartáveis no repo
- [x] Zero `git push`, PR, tag, release ou comentário remoto
- [x] Sessão TDLib removida (`TDLIB_SESSION_WIPED_CONFIRMED`) e zero vazamento de tokens (`ZERO_TOKEN_LEAKS_CONFIRMED`)
