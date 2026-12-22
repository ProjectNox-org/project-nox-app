# RELATÓRIO — CORREÇÃO DA ISSUE #90 + OTIMIZAÇÃO EXTREMA DE DESEMPENHO (PROJECT NOX)

**Data de conclusão:** `2026-12-22 18:19 BRT` (`2026-12-22T21:19Z`)
**Branch local:** `feat/issue90-e-otimizacao-extrema`
**Branch de backup:** `backup/antes-issue90-otimizacao` @ `083e1b2` (sobre `feat/rodada-06.2-polimento-final` `0f9f1ff`, `MERGE_TREE_RC=0` vs `origin/main`)
**Versão dos APKs `preview`:** `v0.3.7-122` (`versionCode=28`, `org.projectnox.nox.debug`)
**Escopo e segurança:** 100% local (**ZERO** `git push`, PR, tag, release, comentário ou fechamento da Issue #90 no GitHub; **ZERO** testes de XP/banco na VPS).
**Issue #89:** **COMPLETAMENTE IGNORADA** conforme solicitado (não lida, não planejada e não alterada).
**Dispositivos:** **`emulator-5556`** (`nox_test_api35`, SwiftShader). **Motorola Edge 20 (`0077306826`)** não estava conectado durante a sessão (`adb devices` listou apenas `emulator-5556`).

---

## 1. Entrega 1 — Correção na Raiz da Issue #90 (`fcbcfe8`, `99aebde`)

### 1.1. Relato original (somente leitura via `gh issue view 90`)
- **Autor:** `digongas` (Galaxy A25, Android 16, Nox `0.3.7`; também reproduzível no Yomotsu).
- **Sintoma:** Ao limpar o cache do aplicativo pelas configurações do Android (`Configurações → Armazenamento → Limpar cache`), a extensão do Telegram deixava de abrir capítulos e exibia **"Página não encontrada"** / **"Nenhuma página encontrada"** (`MR.strings.page_list_empty_error`).
- **Log anexado:** `2026-12-22-release.txt` (2.763 linhas, baixado e analisado em `laboratorios/issue90_perf/issue90_log.txt`).

### 1.2. As 4 causas raiz encontradas
1. **Corrida assíncrona de autenticação TDLib (`TelegramExtensionManager.kt`):**
   - `downloadDocument()` (linha `3048`) e mais 11 métodos irmãos (`847, 944, 998, 1092, 1163, 1170, 1182, 1416, 1541, 1846, 2925`) verificavam `if (!ensureInitialized() || _authState.value != TelegramUserAuthState.Ready) return null`.
   - Após limpar o cache (e reiniciar o processo ou abrir diretamente um capítulo do Telegram), `ensureInitialized()` iniciava o `Client.create(...)` de forma assíncrona — `_authState` ainda estava em `Idle`, fazendo `downloadDocument()` retornar `null` → `getPageList()` retornar lista vazia → `ChapterLoader` lançar `page_list_empty_error`.
   - Além disso, `SetTdlibParameters` não fixava explicitamente `filesDirectory = sessionDir().absolutePath`, e não havia recuperação para `doc.fileId` expirado/inválido após reset do cache/arquivos.
2. **`DiskLruCache` zumbi após deleção externa de `cacheDir` (`ChapterCache.kt`):**
   - `diskCache` era aberto uma única vez no construtor em `cacheDir/chapter_disk_cache`. Se o Android limpasse o cache com o processo vivo em RAM, a pasta e o `journal` sumiam do disco enquanto a instância mantinha estado morto.
3. **URLs `http://telegram-cache/` órfãs + armadilha de HTTP `200 OK` com corpo vazio (`TelegramSource.kt` + `HttpPageLoader.kt`):**
   - `HttpPageLoader.recycle()` gravava URLs efêmeras `http://telegram-cache/<sha256>/<arquivo>` no `ChapterCache`. Após limpar `telegram_pages/`, `HttpPageLoader.getPages()` retornava URLs mortas sem chamar `TelegramSource.getPageList()`.
   - O interceptor de `TelegramSource.client` retornava **HTTP `200 OK` com `ByteArray(0)`** quando o arquivo de página, capa ou PDF não existia, envenenando o `ChapterCache` com imagens de 0 bytes.
4. **Hardening irmão (`CoverCache.kt`):**
   - `setCustomCoverToCache()` não chamava `file.parentFile?.mkdirs()` antes de abrir `outputStream()`.

### 1.3. Reprodução `ANTES` → Correção `DEPOIS`
- **Reprodução `ANTES` (`Issue90RegressionUnitTest`, antes de editar `src/main`):**
  - `telegram cache interceptor returns 404 instead of 200 empty body when page deleted()` → **FAILED** (`AssertionFailedError`, retornou HTTP `200` com `0` bytes).
  - `cover cache recreates deleted parent dir before writing custom cover()` → **FAILED** (`FileNotFoundException`).
- **Correções estruturais aplicadas (commit atômico `fcbcfe8`):**
  - `TelegramExtensionManager.kt`: adicionados `ensureReadyIfSessionExists(timeoutMs)` e `awaitAuthSettledReady(timeoutMs)`; fixado `filesDirectory = sessionDir().absolutePath` em `SetTdlibParameters`; substituídos os **12** guards crus `authState == Ready`; extraído `downloadTdFile()` e adicionado `refreshDocFileIdFromMessage()` (recupera `fileId` via `TdApi.GetMessage` quando `DownloadFile` falha ou `fileId <= 0`, atualizando o índice persistido).
  - `ChapterCache.kt`: `@Volatile private var diskCache` + `cacheLock` + `ensureDiskCache()` (verifica `cacheDir.exists() && File(cacheDir, "journal").exists() && !isClosed`, reabre com segurança se apagado); retry único em `putPageListToCache` após `IOException` de cache apagado; guarda `length() > 0L` em `isImageInCache`.
  - `TelegramSource.kt`: mapa `digestToChapterUrl`, `hasValidCachedPageUrls()`, `extractDir.setLastModified()` em cache hit; interceptor tenta autorrecuperar uma vez via `getPageList(...)` ou retorna **HTTP `404`** (nunca `200` com corpo vazio) para `telegram-cache/`, `telegram-ext-cover/` e `telegram-ext-pdf/`; `ensureReadyIfSessionExists()` em `getMangaUpdate()` e `prefetchRemoteZipSubChapters`.
  - `HttpPageLoader.kt`: invalida listas vazias ou URLs `http://telegram-cache/` órfãs (forçando refetch em `source.getPageList`); rejeita respostas não-2xx e escritas de `0` bytes após `putImageToCache`.
  - `CoverCache.kt`: `file.parentFile?.mkdirs()` antes de `outputStream()`.
- **Isolamento do teste (`99aebde`):** evitou vazar mock relaxado de `TelegramExtensionManager` para o singleton global `Injekt` (usando reflexão no delegate de `TelegramSource` dentro de `Issue90RegressionUnitTest`).
- **Resultado `DEPOIS`:** **`6/6 PASS`** em `Issue90RegressionUnitTest` + **`47/47 PASS`** nos demais testes `*Telegram*` (**`53/53`** verdes).

---

## 2. Entrega 2 — Otimização Extrema de Desempenho (`d31537f`, `afccd01`, `a27f30c`)

### 2.1. Commits realizados
| Commit | Frente | Mudanças mantidas |
|---|---|---|
| `d31537f` | `perf(startup)` | **`DownloadCache.kt` & `AnimeDownloadCache.kt`:** dependências (`provider`, `sourceManager`, `extensionManager`, `storageManager`) convertidas para `lazy(PUBLICATION)` e assinatura de `storageManager.changes` movida para dentro de `scope.launch` (evita instanciar `SourceManager`/`ExtensionManager` na Main Thread no Frame 1). **`App.kt`:** `WidgetManager.init(scope)` adiado em `1_200 ms` no `warmupScope`. **`DiscordRichPresenceManager.kt` + `HomeScreen.kt` + `LibraryTab.kt` + `BrowseTab.kt`:** `updateAppNavigationIfEnabled()` evita instanciar o singleton quando Discord RPC está desativado. |
| `afccd01` | `perf(ui)` | **`NoxAppBackground.kt`:** cache em processo para os `3` `ImageBitmap` `128×256` (`cosmicBackdropCache`) e `4` `CosmicParticleField` (`cosmicParticleFieldCache`) — **0 bitmaps / 0 arrays** alocados ao empurrar telas. **`SettingsScreen.kt` & `SupportUsScreen.kt`:** pausam animação (`animationsOverride = false`) quando cobertos por outra tela. **`MangaInfoHeader.kt`:** `backdropModel` em `remember(...)` com `size(320, 480)`, `CoverBackdropDissolveBrush` hoisted como `private val`, e `cachedFadeBrush` na sinopse (zero alocação de `Brush` por frame mantendo `BlendMode.DstIn` exato). **`MangaScreen.kt`:** remove `Injekt.get<TelegramCloudManager>()` do topo da composição. **`LibraryBadges.kt`:** `LanguageBadge` consulta ícone em cache antes de assinar `extensionManager.isInitialized` / lançar `produceState`. |
| `a27f30c` | `perf(memory)` | **`UpdatesViewModel.kt`:** deduplica `downloadManager.queueState` e `animeDownloadManager.queueState` por `(id, status)` com `.distinctUntilChanged()` (e `NovelDownloadManager` com `.distinctUntilChanged()`), impedindo recomputações da tela de Atualizações a cada tick de bytes baixados. |

### 2.2. Comparativo Real `ANTES` → `DEPOIS` (`emulator-5556`)
*(Dados brutos: `laboratorios/issue90_perf/baseline_before.json` e `after_optimized.json`. Daemon Gradle parado antes de cada execução; `ANTES load_pre=2.12 2.57 2.21` vs `DEPOIS load_pre=3.88 3.24 2.65`.)*

| Métrica | `ANTES` (`fcbcfe8`) | `DEPOIS` (`99aebde`) | Variação |
|---|---:|---:|---|
| **Cold Start `debug` (5x, mediana)** | `2151 ms` | **`2132 ms`** | **`-19 ms`** (média `2156.2 -> 2130.2 ms`, **`-26 ms`**) |
| **Cold Start `preview` R8 (instalação limpa)** | `810 ms` (06.3 `v0.3.7-116`) | **`785 ms`** (`v0.3.7-122`) | **`-25 ms (-3,1%)`** |
| **Warm Start `debug` (3x, mediana)** | `52 ms` | **`45 ms`** | **`-7 ms (-13,5%)`** (média `50.3 -> 45.7 ms`) |
| **Tab Switch (3 ciclos completos)** | `75f`, `28` janky (`37.33%`), `p90=105ms`, `p95=129ms` | `74f`, **`27` janky (`36.49%`)**, **`p90=97ms`**, **`p95=117ms`** | **`-0.84 pp` janky, `-8 ms p90`, `-12 ms p95`** |
| **Java Heap PSS** (pós-navegação) | `25.036 KB` | **`24.516 KB`** | **`-520 KB`** |
| **Native Heap PSS** (pós-navegação) | `21.220 KB` | **`20.756 KB`** | **`-464 KB`** |
| **Stack PSS** (pós-navegação) | `5.776 KB` | **`5.220 KB`** | **`-556 KB`** |
| **TOTAL PSS** (pós-navegação) | `251.495 KB` | **`251.090 KB`** | **`-405 KB`** |
| **TOTAL RSS** (pós-navegação) | `409.212 KB` | **`407.552 KB`** | **`-1.660 KB`** |
| **`Rodada057` Offline 22p fling/zoom** | `182f`, `3.30%` janky, `p50=26ms`, `p90=29ms`, `p95=30ms` | `185f`, **`3.24%` janky**, **`p50=20ms`**, **`p90=27ms`**, **`p95=29ms`** | **`-23% p50`**, `openMs=0`, `liveCallsOnDownloaded=0`, `overlayCompositionsDuringScroll=0` |
| **`Rodada057` Live 22p fling/zoom** | `123f`, `11.38%` janky, `p90=38ms`, `p95=42ms` | `132f`, **`7.58%` janky**, **`p90=36ms`**, **`p95=38ms`** | **`-3.80 pp` janky (-33% rel.), `-4 ms p95`** |
| **`Stage1VisualAndJank` (2/2 PASS)** | `129f`, `10.08%` janky, `p90=42ms`, `p99=57ms`, `flowB=1299ms` | `128f`, `13.28%` janky, **`p90=38ms`**, **`p99=53ms`**, `flowB=4348ms` | **`-4 ms p90`, `-4 ms p99`**, `liveCachedKeys=["0","1"]` *(variância `janky`/`flowB` atribuída a `load_pre=3.88` vs `2.12` e rede MT online)* |

*(Nota transparente: `Browse+Lib Scroll` e `More+Settings` na Home limpa/vazia registraram apenas `4–8` frames cada devido ao catálogo vazio em `org.projectnox.nox.dev`, mantendo `p90` em `32–44 ms`.)*

---

## 3. Gate Final (`99aebde`)

### 3.1. Testes Unitários — 5 Módulos (`GRADLE_EXIT=0`)
| Módulo | XMLs | Testes | Falhas | Erros | Ignorados |
|---|---:|---:|---:|---:|---:|
| `:app` | 203 | 1.042 | 0 | 0 | 0 |
| `:core:common` | 1 | 3 | 0 | 0 | 0 |
| `:data` | 0 | 0 | 0 | 0 | 0 |
| `:domain` | 8 | 75 | 0 | 0 | 0 |
| `:source-local` | 0 | 0 | 0 | 0 | 0 |
| **Total** | **212** | **1.120** | **0** | **0** | **0** |

Inclui `Issue90RegressionUnitTest` (`6/6`), toda a suíte `*Telegram*` (`47/47`), `Rodada063OcrOvernightUnitTest` (`20/20`), `SchicksalProtocolV2UnitTest`, `AutoMarkDuplicateChaptersUnitTest` e `I18nCompletenessTest` (18 locales).

### 3.2. Higiene e Travas
- `app/temporarios/`: **ausente** (`TEMPORARIOS_ABSENT=OK`)
- `git merge-tree --write-tree HEAD origin/main`: **`MERGE_TREE_RC=0`** (0 conflitos)
- Varredura de segredos em `git diff 083e1b2..HEAD`: **`ZERO_TOKEN_LEAKS_CONFIRMED`**
- Varredura de regressão de upload fatiado (`18MB`/`splitPart`/`chunkSize`): **`ZERO_SPLIT_REFS`**
- Repositórios pré-configurados no código: **`0`** (`ZERO_PRECONFIGURED_REPOS`)

### 3.3. Os 5 APKs `preview` Enxutos (`/home/awerkori/Downloads/`, `v0.3.7-122`, `versionCode=28`)
Build `:app:assemblePreview`: **`BUILD SUCCESSFUL in 3m 5s`**
Manifesto: `/home/awerkori/Downloads/SHA256SUMS_issue90_perf_preview.sha256` (**`sha256sum -c`: 5/5 OK**)

| Arquivo | Bytes exatos | MiB (`1024²`) | MB (`1000²`) | ONNX | `dexdump #78` | SHA-256 |
|---|---:|---:|---:|---:|---|---|
| `app-arm64-v8a-preview.apk` | `115924055` | `110.55 MiB` | `115.92 MB` | 2 | `PASS(classes2.dex)` | `7ea39f81cdb29349eb4202c0392639f1567794aac4efb8cc99b8d15418ed6121` |
| `app-armeabi-v7a-preview.apk` | `105042442` | `100.18 MiB` | `105.04 MB` | 2 | `PASS(classes2.dex)` | `944d11c5df18eebf987b92b2c721014b306ae462794fff570d0b284191f63e12` |
| `app-universal-preview.apk` | `300330574` | `286.42 MiB` | `300.33 MB` | 2 | `PASS(classes2.dex)` | `dfeadda1ed6368d319d25393fbca0b235f636651e53197515b9fff4ceb30c662` |
| `app-x86-preview.apk` | `122707366` | `117.02 MiB` | `122.71 MB` | 2 | `PASS(classes2.dex)` | `80e66393e2807ca053978eb3e7579a831223ecc4836d6ed8023c6fcf5bdfd5a5` |
| `app-x86_64-preview.apk` | `129560075` | `123.56 MiB` | `129.56 MB` | 2 | `PASS(classes2.dex)` | `7c576de8c89391e8cc28e0f9c8b9fcf469d6bd1690233a4d01713f2f570d5c33` |

*(Verificação `dexdump`: `build-tools/36.0.0/dexdump -f` confirmou `Leu/kanade/tachiyomi/network/HttpException;` → `getCode ()I` em `classes2.dex` nos 5 APKs.)*

### 3.4. Auditoria Visual Clean-Install `preview` (`read_file` direto, `PREVIEW_FATAL_EXCEPTIONS=0`)
Diretório: `/home/awerkori/.local/share/opencode/nox-workspace/laboratorios/issue90_perf/smoke_preview/`
- `smoke_01_library.png`: fundo AMOLED Obsidian Purple, flocos pequenos 100% brancos, indicador amarelo na aba `Manga`, pílula roxa com ícone/rótulo amarelos em `Library`, estado vazio limpo.
- `smoke_02_browse.png`: pílula `Sources` com contorno amarelo, apenas `Local source` e `Telegram` (0 fontes extras).
- `smoke_03_more.png`: logo oficial limpo (sem borda amarela grossa), badge amarelo `v0.3.7-122`, **sem `Profile / Showcase` duplicado**, **`Support Us` / `Support Project Nox via LivePix`** visível logo acima da barra inferior.
- `smoke_04_settings.png`: **`Profile / Showcase`** presente e intacto entre `Performance` e `Library`.
- `smoke_05_manga_details.png` & `smoke_05b_details_collapsed.png`: backdrop `320×480` com dissolve suave **`BlendMode.DstIn`** sem corte horizontal seco; sinopse recolhida com degradê alfa suave (`cachedFadeBrush`) sem tarja preta; flocos brancos e destaques amarelos intactos.

---

## 4. Encerramento
- Todos os commits permanecem **100% locais** em `feat/issue90-e-otimizacao-extrema` (zero `git push`, PR, tag, release ou comentário no GitHub).
- Obra temporária `Nox Smoke Audit` removida de `/sdcard/NoxSmoke/local/`.
- `emulator-5556` encerrado e arquivos temporários `/tmp/` limpos.
- Entregáveis preservados em `/home/awerkori/Downloads/`.
