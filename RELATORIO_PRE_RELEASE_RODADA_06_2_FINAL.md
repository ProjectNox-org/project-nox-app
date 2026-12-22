# RELATÓRIO PRÉ-RELEASE FINAL — RODADA 06.2 (Fechamento Total Pré-Push)

- **Repositório / Worktree:** `/home/awerkori/.local/share/opencode/nox-workspace/laboratorios/antigravity/project-nox-rodada-05.0`
- **Branch local:** `feat/rodada-06.2-polimento-final`
- **Branch de backup obrigatório:** `backup/06.2-antes-fechamento-final` (`761ea77`)
- **Base `origin/main` sincronizada:** `9d12a3891a603bdf5783f8845cace84fd0569917` (`9d12a38`)
- **Commits locais da etapa de fechamento:**
  - `16c10ed`: `merge(06.2): sync origin/main and resolve all conflicts`
  - `812bc38`: `chore(06.2): bump versionCode to 28, align cosmic flakes to native VSync, and move stress500 metrics to build/tmp`
  - Commit final de documentação: criado imediatamente após este arquivo (**ZERO `git push`**, PR, tag ou release).
- **Versão dos APKs `preview`:** `versionCode = 28`, `versionName = "0.3.7"` (sufixo automático **`v0.3.7-109`** no build final pós-commit `812bc38`).
- **Travas finais cumpridas:** `ZERO_TOKEN_LEAKS_CONFIRMED` (únicos matches do scan são identificadores de strings i18n/enum `api_key`), `ZERO_SPLIT_REFS`, `git merge-tree --write-tree HEAD origin/main` = **`MERGE_TREE_RC=0` (0 conflitos)**, `app/temporarios/` extinto, **2 `.onnx` embutidos** em todos os 5 APKs, **`dexdump #78 PASS (classes2.dex)`** em todos os 5 APKs, **0 repositórios pré-configurados**, identidade **Project Nox** e **LivePix** exclusivo (`https://livepix.gg/projectnox`).

---

## 1. Tabela-Resumo dos 8 Pontos

| Ponto | Status real | Evidência principal | Ressalva / Transparência |
|---|---|---|---|
| **Ponto 1 — Sync `origin/main` + 14 conflitos + `.github/`** | **CONCLUÍDO** | `git merge --no-ff origin/main` (`16c10ed`); 14/14 conflitos resolvidos hunk a hunk; 75 arquivos + `Stage3UiAndLocalExcellenceAndroidTest.kt` atualizados com imports `moko-resources 0.27.1`; `NetworkHelper.kt` adaptado ao OkHttp 5.5.1; 6 YAMLs de `.github/` validados (`YAML_OK`, 0 segredos); `:data:verifySqlDelightMigration` PASS; `:app:compileDebugAndroidTestSources` PASS; `merge-tree` = **`0` conflitos**. | `:app:spotlessKotlinCheck` manteve backlog histórico de **195 arquivos** (112 em `eu/kanade/translation/`), pois **não** rodamos `spotlessApply` global para respeitar a trava de zero diff em OCR/tradução (Seção 0.3). |
| **Ponto 2 — Remoção do `Profile / Showcase` duplicado na `MoreScreen`** | **CONCLUÍDO** | Removido em `761ea77` (+ 2 imports ociosos limpos em `812bc38`). `smoke_01_more_top.png` (EN) e `smoke_06_more_ar.png` (AR RTL) confirmam `Profile / Showcase` ausente na frente e `Support Us` (LivePix) visível sem rolagem. `smoke_03_settings.png` confirma `Profile / Showcase` intacto em `Settings`. | — |
| **Ponto 3 — Bump de `versionCode`** | **CONCLUÍDO** | `app/build.gradle.kts:47`: `versionCode = 27 → 28` (`versionName = "0.3.7"`, estritamente acima de `origin/main` `27` e tags `v0.3.3..v0.3.7`). | — |
| **Ponto 4 — Validação ao vivo Schicksal v2 (`v1.6.6`) no Edge 20** | **CONCLUÍDO** | Extensão `eu.kanade.tachiyomi.extension.pt.projectnox` `v1.6.6` (`versionCode=106006`) confiada no `.debug`; banner hidratou automaticamente (`Awerkori · Nv.18 · 17.960 XP #9`, `+18`, catálogo real, sem `Entrar` falso); `SourcePreferencesScreen` com conta unificada e switch binário `Exibir conteúdo adulto (+18)` validado ao vivo (`false → true → '+18 On' → restaurado false`). Prints temporários com dados da conta deletados imediatamente. | Zero testes de XP na VPS / PostgreSQL, conforme solicitado. |
| **Ponto 5 — `framestats` 120 Hz no Edge 20 (A vs B)** | **CONCLUÍDO** | Cenário B (`intervalMs = 0L`, cadência nativa VSync) adotado em `812bc38`: **Idle 3s** caiu de `100,00%` → **`33,52%` (-66,48 p.p.)**, `p50` `29 ms → 20 ms`, cold launch **`918 ms → 771 ms` (-147 ms)**, GPU `p50` = `4 ms` idle / `5 ms` ativo. | Em ativo 120 Hz (8 taps + scroll), `Number Slow UI thread` permaneceu presente (janky `93,72%`, `p50=36ms`, `gpu p50=5ms`). |
| **Ponto 6 — Extinção definitiva de `app/temporarios/`** | **CONCLUÍDO** | `OcrSupremo500ChaptersStressTest.kt:211` redirecionado para `build/tmp/rodada-05.6-ocr`. Após gate unitário completo (5 módulos), **`APP_TEMPORARIOS_ABSENT=TRUE`** e `app/build/tmp/rodada-05.6-ocr/stress500_metrics.json` gerado fora do Git. | — |
| **Ponto 7 — Benchmarks `Stage1` e `Fling057` (`emulator-5556`)** | **CONCLUÍDO** | `Stage1VisualAndJankAndroidTest` **`2/2 PASS`** (`28.865s`, `janky=15,20%`, `p50=32ms`, `liveCachedKeys=["0","1"]`, `flowBTotalMs=6748`). `Rodada057FlingAndZoomStressAndroidTest` **`1/1 PASS`** (`9.317s`, offline `janky=2,72%`, `openMs=0`, `liveCallsOnDownloaded=0`, `overlayCompositionsDuringScroll=0`; live `janky=9,52%`). | Gradle encerrado antes do teste, mas `qemu-system-x86` + apps desktop (`firefox`, `umbriel`, `mpvpaper`) mantiveram `loadavg` em **`5.67` (pré) → `8.37` (pós)**. |
| **Ponto 8 — Gate 5 módulos, 5 APKs `preview` (bytes/MiB/MB) & Smoke Test** | **CONCLUÍDO** | Gate unitário: **`1.094/1.094 PASS` (`FAIL=0, ERR=0, SKIP=0`)**. Todos os 5 APKs `preview` verificados (`onnx=2`, `dexdump #78 PASS (classes2.dex)`, `sha256sum -c` **5/5 OK**). Clean-install smoke test (`v0.3.7-109`): **`PREVIEW_FATAL_EXCEPTIONS=0`** em EN LTR e AR RTL. | Edge 20 (`0077306826`) foi desconectado logo antes da cópia final, mas já roda o build idêntico do Cenário B (`intervalMs=0L`, `versionCode=28`). Captura extra de `Extension stores` / catálogo EN (`task-27689`) foi cancelada após pedido para finalizar logo; `smoke_01/02/03/06/07` foram todos validados via `read_file`. |

---

## 2. Ponto 1 — Sincronização `origin/main` (14 Conflitos Resolvidos + `.github/`)

`origin/main` (`9d12a38`) trouxe 30 commits desde o merge-base, incluindo o bump **`moko-resources 0.26.4 → 0.27.1`** (`b23858f`), **`okhttp 5.4.0 → 5.5.1`** (`b943f93`) e workflows de CI (`bot-auto-merge.yml`, `codeql.yml`, `build.yml`, `release.yml`, `issue-triage.yml`, `dependabot.yml`).

### 1 linha por arquivo conflitante resolvido (`16c10ed`)
1. `app/src/main/java/eu/kanade/presentation/manga/components/MangaRecommendations.kt` — mantido `ExternalRecommendationCard` da `HEAD`.
2. `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt` — mantida ação de upload ao Telegram Cloud quando callback está presente (`HEAD`).
3. `app/src/main/java/eu/kanade/presentation/more/onboarding/PermissionStep.kt` — combinados `noxSwitchColors` (`HEAD`) + imports `moko-resources 0.27.1` (`origin/main`).
4. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDiscordScreen.kt` — mantidas strings i18n da `HEAD` (sem PT hardcoded de `origin/main`).
5. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsMangaTranslationScreen.kt` — mantido `consentGranted`/`MEGA` e imports da `HEAD`; alias duplicado `PreferenceData` removido.
6. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTelegramCloudScreen.kt` — mantida UX simplificada de arquivo único (`HEAD` / `ZERO_SPLIT_REFS`).
7. `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTranslationDialogs.kt` — mantidas chaves i18n dos 18 locales, `translation_status_not_validated`, `localizedOcrCategoryLabel` e `localizedTranslatorPricingSummary`.
8. `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/DebugInfoScreen.kt` — combinados `stringResource` (`HEAD`) + import `pref_debug_info` (`origin/main`).
9. `app/src/main/java/eu/kanade/presentation/more/settings/screen/player/PlayerSettingsDecoderScreen.kt` — combinados `MR` (`HEAD`) + imports `tachiyomi.i18n.aniyomi.*` (`origin/main`).
10. `app/src/main/java/eu/kanade/presentation/reader/appbars/ReaderTopBar.kt` — combinados `ATMR` (`HEAD`) + imports `tachiyomi.i18n.*` (`origin/main`).
11. `app/src/main/java/eu/kanade/presentation/updates/UpdatesScreen.kt` — combinados `nestedScroll` (`HEAD`) + `clip` (`origin/main`).
12. `app/src/main/java/eu/kanade/tachiyomi/ui/library/LibraryTab.kt` — mantidos `selectedMedia`, `onSelectMedia` e `isMediaSelectorVisibleState` (`HEAD`).
13. `app/src/main/java/eu/kanade/tachiyomi/ui/profile/NoxShowcaseScreen.kt` — combinados `pluralStringResource` (`HEAD`) + imports `moko-resources 0.27.1` (`origin/main`), preservando perfil local limpo.
14. `app/src/main/java/mihon/feature/support/SupportUsScreen.kt` — mantido LivePix exclusivo (`URL_DONATE_LIVEPIX`, zero Patreon/OpenCollective) + imports `moko-resources 0.27.1` apenas das chaves LivePix.

### Ajustes mecânicos pós-merge (compatibilidade `origin/main`)
- `core/common/src/main/kotlin/eu/kanade/tachiyomi/network/NetworkHelper.kt:78`: substituído `okhttp3.internal.platform.Platform.get().log(safe)` (API interna bloqueada no OkHttp 5.5.1) por `HttpLoggingInterceptor.Logger.DEFAULT.log(safe)`.
- `source-local/src/main/kotlin/tachiyomi/source/local/LocalAnimeSource.kt`: adicionado `import tachiyomi.i18n.local_source`.
- **75 arquivos** em `app/src/main/` (incluindo apenas imports mecânicos em 5 arquivos de `eu/kanade/translation/`: `ChapterTranslator.kt`, `TranslationNotifier.kt`, `data/TranslationProvider.kt`, `presentation/SmartTranslationBlock.kt`, `presentation/TranslationBlockEditorDialog.kt`) + `Stage3UiAndLocalExcellenceAndroidTest.kt`: adicionados exclusivamente `import`s `moko-resources 0.27.1` (`UNKNOWN=0`, zero mudança de lógica).

### Auditoria `.github/` e checks locais de CI
- `YAML_OK` e zero segredos nos 6 arquivos: `.github/dependabot.yml`, `bot-auto-merge.yml`, `build.yml`, `codeql.yml`, `issue-triage.yml`, `release.yml`.
- `:data:verifyDebugDatabaseMigration`, `:data:verifyReleaseDatabaseMigration`, `:data:verifySqlDelightMigration`, `:build-logic:spotlessCheck`, `:spotlessCheck` (raiz) e `:app:compileDebugAndroidTestSources`: **PASS**.
- `:app:spotlessKotlinCheck`: **backlog histórico de 195 arquivos** (ratchet vs `origin/main`, sendo 112 em `eu/kanade/translation/`). Mantido intocado para respeitar a regra de zero diff em OCR/tradução; se desejado para CI verde no PR, pode-se rodar `./gradlew spotlessApply` em um commit separado de formatação antes do push.
- `git merge-tree --write-tree HEAD origin/main`: **`MERGE_TREE_RC=0`** (zero conflitos).

---

## 3. Pontos 2, 3, 4, 5 e 6 — Resumo Técnico

- **Ponto 2 (`MoreScreen.kt`):** item duplicado `Profile / Showcase` removido em `761ea77` e 2 imports ociosos (`label_showcase`, `showcase_summary`) limpos em `812bc38`. `Support Us` (LivePix) permanece entre `Settings` e `About` e agora aparece **sem rolagem** no topo da aba `More` (`smoke_01_more_top.png`, `smoke_06_more_ar.png`). `SettingsMainScreen.kt` mantém `Profile / Showcase` intacto (`smoke_03_settings.png`).
- **Ponto 3 (`versionCode`):** elevado de **`27` → `28`** em `app/build.gradle.kts:47` (`versionName = "0.3.7"`, build `preview` final **`v0.3.7-109`**).
- **Ponto 4 (`Project Schicksal` `v1.6.6` no Edge 20):** testado em `org.projectnox.nox.debug` (zero `pm clear`, zero VPS/XP). Extensão `v1.6.6` (`versionCode=106006`) confiada no `.debug`, banner hidratou automaticamente (`Awerkori · Nv.18 · 17.960 XP #9`, `+18`, catálogo ao vivo sem botão `Entrar` falso), `SourcePreferencesScreen` validou conta unificada e switch binário `Exibir conteúdo adulto (+18)` (`false → true → '+18 On' → restaurado false`). Prints com dados de conta apagados em seguida.
- **Ponto 5 (`framestats` 120 Hz no Edge 20 — `mActiveModeId=3` no toque):**

| Cenário | Cold Launch | Idle 3s Frames | Idle 3s Janky | Idle `p50` | Idle GPU `p50` | Ativo Frames | Ativo Janky | Ativo `p50 / p90 / p95 / p99` | Ativo GPU `p50` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **A (`intervalMs = 16L`)** | 918 ms | 184 | 184 (**100,00%**) | 29 ms | 3 ms | 371 | 346 (93,26%) | 34 / 48 / 57 / 97 ms | 5 ms |
| **B (`intervalMs = 0L`, VSync nativo — ADOTADO)** | **771 ms** (-147 ms) | 182 | 61 (**33,52%**, -66,48 p.p.) | **20 ms** | 4 ms | 366 | 343 (93,72%) | 36 / 48 / 61 / 97 ms | 5 ms |

- **Ponto 6 (`app/temporarios/`):** `OcrSupremo500ChaptersStressTest.kt:211` alterado exclusivamente de `File("temporarios/rodada-05.6-ocr")` para `File("build/tmp/rodada-05.6-ocr")`. Após o gate unitário de 5 módulos: `APP_TEMPORARIOS_ABSENT=TRUE` e `app/build/tmp/rodada-05.6-ocr/stress500_metrics.json` gravado em diretório ignorado pelo Git.

---

## 4. Ponto 7 — Benchmarks (`emulator-5556`, Gradle parado)

- **Carga do host (`/proc/loadavg`):** pré **`5.67, 6.87, 5.98`** → pós **`8.37, 7.44, 6.22`** (processos top: `qemu-system-x86` 193%, `firefox`/`Isolated Web Co`, `umbriel`, `agy`, `mpvpaper`; daemon Gradle parado).
- **`Stage1VisualAndJankAndroidTest` (`STAGE1_RC=0`, `OK (2 tests)`, `28.865s`):**
  - `caseA_blocks=2`, `caseB_blocks=1`, `caseC_blocks=6` (todos traduzidos PT-BR).
  - `performanceMode="AUTO"`, `totalFrames=125`, `janky=19 (15,20%)`, `p50=32ms`, `p90=46ms`, `p95=53ms`, `p99=69ms`, **`liveCachedKeys=["0","1"]`**, `flowBTotalMs=6748`.
- **`Rodada057FlingAndZoomStressAndroidTest` (`FLING057_RC=0`, `OK (1 test)`, `9.317s`):**
  - **Offline (22p):** `totalFrames=184`, **`janky=5 (2,72%)`**, `p50=24ms`, `p90=29ms`, `p95=30ms`, `p99=32ms`, **`openMs=0`**, **`liveCallsOnDownloaded=0`**, **`overlayCompositionsDuringScroll=0`**, `deferredDuringFling=10`, `cancelledOnRecycle=8`.
  - **Live (22p):** `totalFrames=126`, **`janky=12 (9,52%)`**, `p50=32ms`, `p90=38ms`, `p95=40ms`, `p99=44ms`, `deferredDuringFling=4`, `cancelledOnRecycle=2`.

---

## 5. Ponto 8 — Gate Unitário, APKs `preview` Finais (bytes / MiB / MB) & Smoke Test

### 5.1. Gate unitário (5 módulos — `FINAL_UNIT_RC=0`)
| Módulo | Testes | Falhas | Erros | Ignorados |
|---|---:|---:|---:|---:|
| `:app` | 1.016 | 0 | 0 | 0 |
| `:domain` | 75 | 0 | 0 | 0 |
| `:data` | 0 | 0 | 0 | 0 |
| `:core:common` | 3 | 0 | 0 | 0 |
| `:source-local` | 0 | 0 | 0 | 0 |
| **Total** | **1.094** | **0** | **0** | **0** |

### 5.2. Os 5 APKs `preview` finais (`/home/awerkori/Downloads/`, `v0.3.7-109`, `versionCode=28`)
Manifesto: `/home/awerkori/Downloads/SHA256SUMS_rodada_06_2_final_preview.sha256` (**`sha256sum -c`: 5/5 OK**).

| Arquivo | Bytes exatos | MiB (`1024²`) | MB (`1000²`) | ONNX | `dexdump #78` | SHA-256 |
|---|---:|---:|---:|---:|---|---|
| `app-arm64-v8a-preview.apk` | `115903023` | `110.53 MiB` | `115.90 MB` | 2 | `PASS(classes2.dex)` | `1abb26f3620494186a04346b64d9872a863450cce386faed267ff2ec154bab21` |
| `app-armeabi-v7a-preview.apk` | `105021414` | `100.16 MiB` | `105.02 MB` | 2 | `PASS(classes2.dex)` | `fa86286638951fee7cfb4410c23f0be9269707ac54e264e57ae22bd2ac8c8e4e` |
| `app-universal-preview.apk` | `300309546` | `286.40 MiB` | `300.31 MB` | 2 | `PASS(classes2.dex)` | `1ada02f7c5489c8c36e37da7d00b54883540154ff136e3d3e067c2ed4356534f` |
| `app-x86-preview.apk` | `122686334` | `117.00 MiB` | `122.69 MB` | 2 | `PASS(classes2.dex)` | `282bd8e8e63bf6b8929d2eebf4c464c791859b6087ee31d8cc4d6033c83270cb` |
| `app-x86_64-preview.apk` | `129539043` | `123.54 MiB` | `129.54 MB` | 2 | `PASS(classes2.dex)` | `938c81836257f54d35cd74da08bc35dfbc1b0a6f4eca526b157ef53476b39c2c` |

### 5.3. Clean-install smoke test (`emulator-5556`, `v0.3.7-109`, `PREVIEW_FATAL_EXCEPTIONS=0`)
- Onboarding (`Balanced`) + Pop-ups 1 e 2 concluídos (`cold launch = 865 ms`).
- **Inspeção visual direta (`read_file`):**
  - `smoke_01_more_top.png` (EN LTR): `Profile / Showcase` ausente na lista principal; `Support Us` (`Support Project Nox via LivePix`) visível logo ao abrir, sem rolagem; logo oficial limpo; badge `v0.3.7-109` amarelo.
  - `smoke_02_support_us.png` (EN LTR): exclusivamente LivePix, zero Patreon/OpenCollective, fundo AMOLED roxo profundo + flocos brancos delicados.
  - `smoke_03_settings.png` (EN LTR): `Profile / Showcase` intacto entre `Performance` e `Library`.
  - `smoke_06_more_ar.png` & `smoke_07_support_ar.png` (AR RTL): 100% Árabe RTL, layout espelhado limpo, exclusivamente LivePix.
- **Limpeza:** `emulator-5556` encerrado, temporários (`temporarios/rodada-06.2-smoke/`, `temporarios/rodada-06.2-final/`, `/tmp/nox062_*`, `app/temporarios/`) removidos. Entregáveis em `/home/awerkori/Downloads/` preservados.
