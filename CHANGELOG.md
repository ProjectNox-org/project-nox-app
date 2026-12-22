# Novidades do Project Nox App

Este arquivo documenta as mudanças relevantes de cada versão do **Project Nox App**.
O workflow oficial de lançamento utiliza automaticamente a seção da versão publicada.

## 0.4.0

> **🎉 Marco Histórico — Primeira Versão Estável (`0.4.0` — `versionCode 29`) / First Official Stable Release:**
> O **Project Nox** conclui oficialmente as fases **Alpha** e **Beta** e entra na era **Estável**! Esta é a maior atualização da história do aplicativo — consolidando dezenas de rodadas de engenharia em **Ultra OCR & Ultra Tradução (nível scanlator)**, **otimização extrema de desempenho (60/120 Hz)**, **Telegram Cloud & Extensão Plug & Play em arquivo único**, **todas as extensões privadas (zero Play Protect)**, **tema Cósmico AMOLED Roxo & Amarelo**, **interface 100% em Árabe (RTL)**, **18 idiomas completos**, **rastreadores de Light Novels** e **todas as correções das issues da comunidade**.
>
> **Atualização segura / Safe upgrade:** quem já utiliza qualquer `0.3.x BETA` oficial pode instalar o APK `0.4.0` diretamente por cima, sem desinstalar — sua biblioteca, categorias, histórico, downloads e configurações são preservados. *(Recomendamos sempre manter um backup local preventivo.)*

### 📥 Download Recomendado / Recommended Download
<!-- DOWNLOAD_ASSETS_TABLE -->
- **Qual escolher? / Which build to pick?**
  - **PT-BR:** Para celulares Android modernos (64 bits), recomendamos **`arm64-v8a`** (menor e mais rápido). Em caso de dúvida sobre a arquitetura do seu aparelho, baixe o **`universal`**. As variantes `armeabi-v7a`, `x86_64` e `x86` atendem aparelhos antigos e emuladores.
  - **EN:** For modern 64-bit Android phones, pick **`arm64-v8a`** (smaller and faster). If unsure about your CPU architecture, download **`universal`**. Use `armeabi-v7a`, `x86_64`, or `x86` for older devices and emulators.
- **Verificação de integridade (SHA-256):** confira os hashes oficiais em [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.4.0/SHA256SUMS.txt).

---

### 🇧🇷 Português (Brasil) — Changelog Completo

#### 🧠 Ultra OCR, Ultra Tradução & Renderização de Quadrinhos (Nível Scanlator)
- **Pipeline de OCR/Tradução totalmente evoluído (Mega → Ultra):** paridade visual entre **Tempo Real (`live` / `fastLive`, pipeline v8)** e **Capítulo Baixado (`offline_prerender`, pipeline v7)**, reaproveitando automaticamente o cache da tradução ao vivo durante o download para evitar retrabalho.
- **Tradução automática ativa por padrão:** tanto a tradução em **Tempo Real** quanto no **Download** já vêm ativadas em instalações limpas (enquanto a opção avançada de gravar tradução diretamente na RAW/CBZ permanece **desativada por padrão** por segurança).
- **Expansão massiva de idiomas (47 × 59 bidirecional):** traduza livremente entre **47 idiomas de origem e 59 idiomas de saída** (incluindo seletor pesquisável), com suporte completo a **Light Novels** (incluindo textos longos de RPG), correção da auto-tradução **`PT ↔ EN`** em extensões em português/multi e **Árabe/Persa RTL** dentro dos balões (**#59**).
- **APK enxuto + modelos locais sob demanda:** apenas 2 modelos ONNX essenciais vêm embutidos no APK para manter o download leve. Na primeira abertura (pop-up único de exibição exclusiva após a escolha da tradução online), o usuário pode baixar sob demanda os **15 pacotes oficiais PP-OCR v5 / RT-DETR** e os modelos offline do **ML Kit Translate** — com cards de status claros em **Configurações**.
- **Provedores online gratuitos em lote & correção Grok (xAI):** cascata híbrida com `GoogleClients5BatchTranslator`, `GTX`, `GoogleAndroidAt` e `MyMemory`, além da correção do nome e endpoint do **Grok (xAI)** (antes exibido incorretamente como "Groq").
- **Separação cirúrgica de balões duplos, diagonais e conectados:** motor aprimorado (inspirado no Yōmotsu + proteções próprias) que divide balões em figura-8, colunas encostadas e balões sangrados nas bordas, preservando divisórias e contornos (`BalloonBorderProtector`).
- **Centralização e limpeza impecáveis:** centralização horizontal e vertical rigorosa em cada lóbulo/balão, limpeza sem borrão sobre rostos e arte (`OpenCvPageInpainter` / `AotPageInpainter`), suporte correto a balões escuros e cinzas (`#DEDFDE`), fundo preto sólido sem vazamento de texto original, supressão de runas fictícias/alucinações e ruído SFX (Hangul/TAT), correção de reticências (`WHAT..? -> O QUE...?`), preservação de til (`~`) e termos de RPG (`E-RANK -> NÍVEL E`).
- **Fontes adaptativas PT-BR (OFL) & ferramentas de edição:** tipografia automática conforme o estilo do balão (diálogo, grito/impacto, narração, sussurro), **Separar balões** finalizado de ponta a ponta e correção crítica no fluxo **Apagar tradução** (que agora preserva intactas a máscara e as coordenadas das falas).
- **Exportação de CBZ traduzido:** exporte capítulos traduzidos diretamente em `.cbz` íntegro pela tela de detalhes da obra (mantendo a segurança do arquivo RAW original).
- **Validação em escala real:** testado e auditado visualmente em **milhares de capítulos reais** cobrindo webtoons coloridos, mangás P&B, manhuas, obras escuras, tiras longas (`690×9740`) e múltiplos idiomas (incluindo o conjunto dourado `golden_063/` de 26 páginas e 1.126/1.126 testes unitários verdes).

#### ⚡ Desempenho Extremo, Fluidez 60/120 Hz & Memória
- **Zero stutter no scroll rápido (fling) e pinch-to-zoom:** desacoplamento total do overlay de tradução em capítulos offline baixados e ao vivo (`overlayCompositionsDuringScroll = 0`, `liveCallsOnDownloaded = 0`, `openMs = 0`, **`2,17%–3,24%` janky offline**, **`-33%` janky ao vivo**), carregamento *lazy* de `translations.json` e redução drástica de heap em webtoons longos (`ORV` `596 → 417 MB`, `Solo Leveling` `457 → 337 MB`, `Kagurabachi` `499 → 277 MB`, `Horimiya` `519 → 425 MB` com `-60%` no `analyzeMs`).
- **Cold Start, Compose, RAM, CPU e GPU otimizados:** inicialização preguiçosa (*lazy*) de dependências pesadas de download, `WidgetManager`, `DiscordRichPresenceManager` (quando desativado) e `cloudManager` na tela da obra; eliminação de lag na troca de abas (`p90 -8 ms`, `p95 -12 ms`); `NoxAppBackground` com backdrop e partículas alinhadas ao VSync nativo em cache (pausando automaticamente em telas cobertas); `MangaInfoHeader` otimizado (`320×480` + brushes `BlendMode.DstIn` em cache); `LanguageBadge` com *fast-path* em cache; `UpdatesViewModel` deduplicado.
- **Cold Start `preview` R8 mais rápido (`785 ms`)** e menor consumo de RAM/PSS/RSS em uso real (`TOTAL RSS -1.660 KB`).
- **Performance da biblioteca e downloads:** eliminação de recomposições redundantes ao rolar a biblioteca, otimização do cache de capas (Coil 3.7.0) e paralelismo padrão ajustado (**12 threads**) para downloads mais rápidos.

#### ☁️ Telegram Nuvem & Telegram Extensão (Plug & Play)
- **Sessão TDLib (MTProto) unificada e compartilhada:** entre com sua conta uma única vez (código ou QR Code) e use tanto o **Telegram Nuvem** quanto o **Telegram Extensão**, com experiência simplificada e sem burocracia.
- **Upload SEMPRE em arquivo único (até 2 GB / 4 GB Premium):** fim definitivo do fatiamento automático em partes de 18 MB! Capítulos pesados sobem como **1 único `.cbz` íntegro** via TDLib (no modo `BOTH`: 1 `[RAW]` + 1 `[Traduzido]`), com streaming e progresso real.
- **Sincronização sequencial com a tradução (#47):** ao ativar Tradução Automática + Nuvem Telegram + apagar após envio, o upload aguarda a conclusão total da tradução antes de enviar e limpar os arquivos locais — sem duplicatas e sem perder a tradução.
- **Telegram Extensão mais rápida e completa:** suporte real a grupos/canais com **tópicos de fórum**, paginação e cache local inteligente, extração automática de **capa, sinopse e tags** a partir da postagem inicial do tópico, e refresh individual por tópico.
- **Correção pós-limpeza de cache do Android (#90):** limpar o cache do app nas configurações do sistema não quebra mais a extensão do Telegram com *"Página não encontrada"*. O app agora reabre o `ChapterCache` automaticamente, aguarda a prontidão da sessão TDLib e recupera `fileId` expirados via `GetMessage`.

#### 🎨 Visual Cósmico AMOLED, Roxo & Amarelo e Personalização
- **Preto Absoluto AMOLED (`#000000`) por padrão** com identidade cromática **Roxo & Amarelo** equilibrada em todo o aplicativo (barra inferior com ícone e rótulo ativos em amarelo, indicador de aba amarelo, badges de contagem perfeitamente circulares para 1 dígito, switches, cabeçalhos e controles ativos), mantendo o **logo oficial limpo** em `MoreScreen` (sem borda amarela artificial).
- **Fundo animado cósmico e transições suaves:** flocos brancos pequenos e ultra-fluidos (0-alloc em VSync nativo), aba **GIF / Horizonte de Eventos** sem roubar `AudioFocus`, e `BlendMode.DstIn` no backdrop da capa e na sinopse (fim definitivo do corte seco horizontal e da tarja preta).
- **Personalização da navegação (#76):** permita **ocultar opções/abas não utilizadas** (como Novels ou Feed) e **transferir a aba Histórico para Mais**, mantendo o app mais limpo.
- **Perfil / Showcase 100% local:** removido o card de conta do site na tela de Perfil/Showcase (que passa a ser exclusivamente local: banner, avatar, bio, XP, sequência e estatísticas) e removido o atalho duplicado na aba `Mais` (permanecendo acessível em **Configurações**).
- **Seção "Apoiar o projeto" (padrão Mihon):** integração limpa e exclusiva com **LivePix** (`https://livepix.gg/projectnox`) na aba `Mais`, traduzida nos **18 idiomas** suportados (sem Patreon/Open Collective e sem segredos embutidos).

#### 📖 Leitor, Biblioteca, Light Novels & Recomendações
- **Níveis e Processamento de Imagem no Leitor (#77):** ajuste fino de níveis, brilho, contraste e processamento diretamente no leitor (portado do Tadami).
- **Detecção global de obras duplicadas (#57):** varredura em toda a biblioteca com normalização de títulos e agrupamento inteligente, além da opção de **auto-marcar capítulos duplicados como lidos** ativada por padrão.
- **Pasta Local Unificada:** suporte unificado para mangás, animes, **capas personalizadas locais** e **Light Novels locais (`.epub`)**.
- **Rastreadores dedicados de Light Novels (#74):** integração nativa de **RanobeDB**, **NovelList** e **NovelUpdates**, exibidos exclusivamente para Light Novels (sem poluir mangá/anime).
- **Filtros salvos nas extensões e no Feed (#60):** salve combinações de filtros (sozinhos ou com busca) nas extensões e utilize filtros ou filtros salvos diretamente na aba **Feed**.
- **Recomendações (paridade Komikku) & relacionados de anime (PR #91):** nova aba de recomendações com streaming progressivo e isolamento de mídia — e agora, em obras de **anime**, a seção de sugestões também exibe **temporadas e filmes relacionados informados diretamente pela extensão** (contribuição de `@animesfhd`).

#### 🧩 Extensões Privadas, Compatibilidade Upstream & Idiomas (18 Locales)
- **Sincronização 1-para-1 com o upstream Yōmotsu (até `v0.23.0`):** **todas as extensões agora funcionam em modo privado** (sem instalar APKs soltos no Android, **zero aviso do Google Play Protect**, **zero burocracia de "Confiar na extensão"**, instalação em 1 clique e botão **Baixar todas**).
- **Correções de extensões, busca e rede:**
  - Corrigido **`NoSuchMethodError: HttpException.getCode()I`** (**#78**) preservando compatibilidade de bytecode no APK release.
  - Corrigida colisão de extensões de Mangá e Anime com o mesmo nome (ex.: **Tomato**).
  - Corrigido recarregamento indevido na barra de busca em **Explorar → Fontes** ao tocar no botão **"X"**.
  - Padronizada a grade 2×2 de extensões e contida propagação de falhas de extensões (Komikku #2068).
- **Project Schicksal Protocolo v2 (`v1.6.6`):** compatibilidade completa com o novo protocolo da extensão e melhorias de WebView/Cloudflare e compatibilidade de backups cross-fork (Komikku, Yōmotsu, Tadami, Mihon, Aniyomi).
- **Discord Rich Presence renovado:** nome **`Project Nox`**, estados dinâmicos (*Lendo / Assistindo / Navegando*), suporte a capítulos/episódios/fontes com ícones e escudo NSFW.
- **Interface 100% em Árabe (`العربية`) + RTL (#75) e 18 locales completos:** auditoria integral de strings e layout **Right-to-Left** em todas as telas (incluindo Telegram Cloud, Tempo Real, Editor de OCR, Feed, Rastreadores de Novel e Pasta Local Unificada), além de tradução completa dos catálogos Ultra OCR/Tradutor e LivePix nos **18 idiomas** (`I18nCompletenessTest` 100% verde).
- **Atualizações de dependências e segurança:** OkHttp 5.5.1, Coil 3.7.0, kotlinx-serialization 1.13.0, Jsoup 1.24.1, MediaRouter 1.9.1, Material, AppCompat 1.8.0, redação de tokens em logs do TDLib/OkHttp e endurecimento de workflows de CI/Dependabot.

---

### 🇺🇸 English — Full Changelog

#### 🧠 Ultra OCR, Ultra Translation & Comic Rendering (Scanlator Grade)
- **Next-generation OCR & Translation pipeline (Mega → Ultra):** visual parity between **Live Translation (`live` / `fastLive`, pipeline v8)** and **Downloaded Chapters (`offline_prerender`, pipeline v7)**, reusing live-translation cache entries automatically when downloading chapters to avoid redundant processing.
- **Auto-translation enabled by default:** both **Live Translation** and **Auto-Translate on Download** now ship enabled on clean installs (while direct writing into RAW/CBZ files stays **disabled by default** for safety).
- **Massive language expansion (47 × 59 bidirectional):** translate freely across **47 source languages and 59 target languages** with a searchable picker, full **Light Novel** support (including long RPG paragraphs), fixed **`PT ↔ EN`** auto-translation on Portuguese/multi extensions, and **Arabic/Persian RTL** shaping inside speech bubbles (**#59**).
- **Slim APK + on-demand local models:** only 2 core ONNX models are bundled to keep the APK lightweight. On first launch (one-time prompt shown right after the online-translation opt-in), users can download **15 official PP-OCR v5 / RT-DETR packs** and **ML Kit Translate** offline models on demand, with clear status cards in **Settings**.
- **Free batched online providers & Grok (xAI) fix:** hybrid cascade featuring `GoogleClients5BatchTranslator`, `GTX`, `GoogleAndroidAt`, and `MyMemory`, plus fixed **Grok (xAI)** label and endpoint (previously mislabeled as "Groq").
- **Surgical double, diagonal, and connected bubble splitting:** upgraded splitter (Yōmotsu-inspired + custom safeguards) accurately splits figure-8 bubbles, touching columns, and page-edge open balloons while preserving borders and dividers (`BalloonBorderProtector`).
- **Precise centering & clean inpainting:** strict horizontal/vertical centering per lobe/bubble, blur-free cleanup over faces and art (`OpenCvPageInpainter` / `AotPageInpainter`), clean handling of dark and gray bubbles (`#DEDFDE`), solid black backgrounds without original text bleed, suppression of fictional runes/hallucinations and SFX noise (Hangul/TAT), ellipsis fixes (`WHAT..? -> O QUE...?`), tilde (`~`) preservation, and RPG rank normalization (`E-RANK -> NÍVEL E`).
- **Adaptive PT-BR fonts (OFL) & editing tools:** automatic font selection per bubble style (dialogue, shout/impact, narration, whisper), end-to-end **Split bubbles** completion, and critical fix for **Delete translation** so speech masks and coordinates remain intact.
- **Translated CBZ export:** export translated chapters directly as intact `.cbz` archives from the entry details screen while keeping original RAW archives safe.
- **Large-scale real-world validation:** tested and visually audited across **thousands of real chapters** covering color webtoons, B&W manga, manhua, dark scenes, tall strips (`690×9740`), and multiple scripts (including the 26-page `golden_063/` golden set and 1,126/1,126 passing unit tests).

#### ⚡ Extreme Performance, 60/120 Hz Fluidity & Memory
- **Zero stutter on fast fling and pinch-to-zoom:** fully decoupled translation overlays during scroll/zoom in both offline downloaded and live chapters (`overlayCompositionsDuringScroll = 0`, `liveCallsOnDownloaded = 0`, `openMs = 0`, **`2.17%–3.24%` offline jank**, **`-33%` live jank**), lazy `translations.json` loading, and sharp heap reductions on tall webtoons (`ORV` `596 → 417 MB`, `Solo Leveling` `457 → 337 MB`, `Kagurabachi` `499 → 277 MB`, `Horimiya` `519 → 425 MB` with `-60%` `analyzeMs`).
- **Optimized Cold Start, Compose, RAM, CPU, and GPU:** lazy initialization of heavy download cache dependencies, `WidgetManager`, disabled `DiscordRichPresenceManager`, and `cloudManager` on entry screens; reduced tab-switch lag (`p90 -8 ms`, `p95 -12 ms`); cached `NoxAppBackground` backdrop and native VSync-aligned particles (auto-paused when covered); optimized `MangaInfoHeader` (`320×480` + cached `BlendMode.DstIn` brushes); `LanguageBadge` cache fast-path; deduplicated `UpdatesViewModel` queue collectors.
- **Faster R8 `preview` Cold Start (`785 ms`)** and lower runtime memory footprint (`TOTAL RSS -1,660 KB`).
- **Library & download throughput:** eliminated redundant recompositions during library scrolling, tuned cover caching (Coil 3.7.0), and bumped default download parallelism (**12 threads**) for faster chapter downloads.

#### ☁️ Telegram Cloud & Telegram Extension (Plug & Play)
- **Unified shared TDLib (MTProto) session:** sign in once (code or QR code) to power both **Telegram Cloud** and **Telegram Extension** seamlessly.
- **Always single-file uploads (up to 2 GB / 4 GB Premium):** completely removed silent 18 MB chunk splitting! Large chapters now upload as **one intact `.cbz` file** via TDLib (`BOTH` mode: 1 `[RAW]` + 1 `[Translated]`), using streaming and real-time progress.
- **Sequential translation-then-upload sync (#47):** when Auto-Translate, Telegram Cloud, and Delete-after-upload are all enabled, uploads wait until translation finishes before sending and cleaning up local files — zero duplicates and zero lost translations.
- **Faster, richer Telegram Extension:** full **forum topic** support for channels/groups, pagination and smart local caching, automatic extraction of **cover, synopsis, and tags** from the topic header post, and per-topic refresh.
- **Fix after clearing Android app cache (#90):** clearing app cache in Android settings no longer breaks the Telegram extension with *"Page not found"*. The app now automatically reopens `ChapterCache`, awaits TDLib readiness, and self-heals expired `fileId` references via `GetMessage`.

#### 🎨 Cosmic AMOLED Theme, Purple & Yellow Palette & Customization
- **Pure Black AMOLED (`#000000`) by default** with balanced **Purple & Yellow** brand accents across the app (active bottom-bar icon and label in yellow, yellow tab indicator, perfectly circular single-digit count badges, switches, headers, and active controls) while keeping the **clean official logo** in `MoreScreen` (no artificial yellow border).
- **Cosmic animated background & smooth fades:** ultra-fluid fine white flakes (0-alloc on native VSync), **GIF / Event Horizon** tab without stealing `AudioFocus`, and `BlendMode.DstIn` fades on cover backdrops and synopsis (eliminating hard horizontal cuts and black bars).
- **Customizable navigation (#76):** hide unused sections/tabs (such as Novels or Feed) and move the **History** tab into **More** for a cleaner layout.
- **100% local Profile / Showcase:** removed the website account card from Profile/Showcase (now strictly local: banner, avatar, bio, XP, streak, and stats) and removed the duplicate shortcut from `More` (still available under **Settings**).
- **"Support us" section (Mihon pattern):** clean, exclusive **LivePix** integration (`https://livepix.gg/projectnox`) in `More`, localized across all **18 supported languages** (no Patreon/Open Collective, zero embedded secrets).

#### 📖 Reader, Library, Light Novels & Recommendations
- **Reader Levels & Image Processing (#77):** fine-grained levels, brightness, contrast, and image processing controls inside the reader (ported from Tadami).
- **Library-wide duplicate detection (#57):** normalized title matching and global grouping across the entire library, plus **auto-mark duplicate chapters as read** enabled by default.
- **Unified Local Folder:** unified storage supporting manga, anime, **custom local covers**, and **local Light Novels (`.epub`)**.
- **Dedicated Light Novel trackers (#74):** native **RanobeDB**, **NovelList**, and **NovelUpdates** integrations, filtered strictly to Light Novels (never cluttering manga/anime tracker lists).
- **Saved extension filters & Feed filters (#60):** save filter presets (alone or combined with search queries) in extensions and pick filters or saved filters directly inside the **Feed** tab.
- **Recommendations (Komikku parity) & related anime titles (PR #91):** progressive-streaming recommendations tab with media isolation — and for **anime**, suggestions now also display **related seasons and movies reported directly by the extension** (contributed by `@animesfhd`).

#### 🧩 Private Extensions, Upstream Compatibility & Languages (18 Locales)
- **1-to-1 sync with upstream Yōmotsu (through `v0.23.0`):** **all extensions now run in private mode** (no standalone system APKs, **zero Google Play Protect warnings**, **zero "Trust extension" friction**, 1-click install, and **Download all** action).
- **Extension, search & network fixes:**
  - Fixed **`NoSuchMethodError: HttpException.getCode()I`** (**#78**), preserving bytecode/API compatibility in release builds.
  - Fixed Manga/Anime extension name collisions (e.g., **Tomato**).
  - Fixed unnecessary reloads when tapping **"X"** to clear search in **Browse → Sources**.
  - Standardized 2×2 extension grid and contained extension `Throwable` crashes (Komikku #2068).
- **Project Schicksal Protocol v2 (`v1.6.6`):** full compatibility with the updated extension protocol, WebView/Cloudflare improvements, and cross-fork backup compatibility (Komikku, Yōmotsu, Tadami, Mihon, Aniyomi).
- **Redesigned Discord Rich Presence:** branded as **`Project Nox`**, with dynamic *Reading / Watching / Browsing* states, chapter/episode/source icons, and NSFW shield.
- **Full Arabic (`العربية`) UI + RTL (#75) and 18 complete locales:** end-to-end string and **Right-to-Left** layout audit across every screen (including Telegram Cloud, Live Translation, OCR Editor, Feed, Novel Trackers, and Unified Local Folder), plus complete Ultra OCR/Translator and LivePix catalogs across all **18 languages** (`I18nCompletenessTest` 100% green).
- **Dependency & security updates:** OkHttp 5.5.1, Coil 3.7.0, kotlinx-serialization 1.13.0, Jsoup 1.24.1, MediaRouter 1.9.1, Material, AppCompat 1.8.0, TDLib/OkHttp token redaction in logs, and hardened CI/Dependabot workflows.

---

### ❤️ Créditos & Agradecimentos / Credits & Acknowledgements
- **Contribuição de código / Code contribution:** obrigado especial a **`@animesfhd`** pelo **PR #91** (exibição de temporadas e filmes relacionados informados pelas extensões de anime nas sugestões — integrado com crédito `Co-authored-by`).
- **Comunidade / Community reporters:** agradecimento a todos que reportaram bugs e sugeriram melhorias incluídas nesta `0.4.0`: `@xLIVESEYx` (#47), `@Alex17273747576777` (#57), `@dibradouane` (#59), `@D4ryl11` (#60), `@felipebonfim2006` (#74), `@55fthy55-code` (#75), `@Sallfew` (#76), `@fakkingg` (#77), `@claudioriverajimenes-cyber` (#78) e `@digongas` (#90).
- **Upstream Open-Source:** Mihon, Yōmotsu, Komikku, Tadami, Aniyomi e demais projetos da comunidade que tornam o ecossistema possível.

## 0.3.7

### 🇧🇷 Português (Brasil)

> **BETA (`0.3.7` — `versionCode 27`):** atualização focada em **pesquisa instantânea de extensões**, **usabilidade no catálogo**, **painel recolhível do Project Nox**, **sincronização de preferências +18** e **integração completa de conquistas de leitura**. O aplicativo permanece oficialmente em fase **BETA** — faça sempre um **backup local antes de atualizar**.

#### Download recomendado
<!-- DOWNLOAD_ASSETS_TABLE -->
- **Qual escolher?** Se tiver dúvida sobre a arquitetura do seu aparelho, baixe o APK **Universal**; para celulares modernos de 64 bits com download menor, escolha **ARM64 (`arm64-v8a`)**.
- **Como atualizar:** caso já utilize uma versão `0.3.x BETA` oficial, basta instalar o novo APK por cima sem precisar desinstalar (seus dados, biblioteca, categorias, histórico e configurações são preservados).
- **Verificação de integridade (SHA-256):** confira os hashes em [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.7/SHA256SUMS.txt).

#### 🔎 Pesquisa instantânea de extensões e fontes
- **Filtragem automática em tempo real:** corrigida a pesquisa nas abas de extensões de **Mangá, Anime e Light Novel** (`ExtensionsViewModel`, `AnimeExtensionsViewModel`, `NovelsViewModel`, `BrowseTab`, `NovelsTab` e `AppBar`), filtrando os resultados automaticamente conforme você digita — sem exigir pressionar Enter.
- **Normalização de acentos e diacríticos:** buscas com ou sem acentuação (como `Mangá Livre` / `Manga Livre`) agora retornam os mesmos resultados de forma consistente (`ExtensionSearchHelper` e `SourceSearchMatcher`), com alternância limpa ao apagar ou trocar termos.

#### 🎨 Painel de perfil recolhível e layout do catálogo
- **Painel de perfil do Project Nox recolhido por padrão:** adicionado controle para recolher e expandir o cartão oficial no catálogo, com persistência da preferência do usuário e apresentação compacta e discreta quando recolhido, preservando integralmente o painel expandido com avatar/banner sincronizados (`avatar_crop`/`banner_crop`), XP, nível, títulos e ranking.
- **Botões do catálogo distribuídos por toda a largura:** reorganizados e alinhados proporcionalmente os botões **Popular**, **Recentes** e **Filtrar** (além de **Salvar busca** quando disponível) com áreas de toque confortáveis, melhor legibilidade em telas menores e aplicação uniforme para **todas as extensões**.

#### 🔞 Sincronização de preferências +18 e elegibilidade
- **Fonte única de verdade e atualização imediata:** unificada a sincronização entre o botão `+18` do painel do Project Nox e as configurações da extensão (**Exibir conteúdo adulto (+18)** e modo de catálogo), recarregando o catálogo instantaneamente ao alternar sem reiniciar o app.
- **Alinhamento de elegibilidade adulta:** corrigidos bloqueios indevidos em contas elegíveis logadas mantendo o conteúdo adulto oculto por padrão e preservando o bloqueio estrito para visitantes anônimos e contas `MINOR`.

#### 🏆 Conquistas de leitura e integração oficial Project Nox
- **Integração de conquistas com o site:** corrigido o disparo e a exibição de conquistas de leitura no leitor (`NoxReaderXpToastOverlay`), apresentando a recompensa e o bônus de XP mesmo quando o XP base do capítulo está em cooldown, limite diário/horário ou já contabilizado.
- **Refinamentos de integração e rede:** aprimorada a comunicação entre o aplicativo (`NoxSiteAccountManager`, `NetworkHelper`, sessão do host) e a extensão oficial Project Nox (`1.6.2`), garantindo estabilidade e compatibilidade com Mihon e forks.

---

### 🇺🇸 English

> **BETA (`0.3.7` — `versionCode 27`):** focused update bringing **instant extension search**, **catalog usability improvements**, **collapsible Project Nox profile panel**, **synced +18 preferences**, and **reading achievement integration**. The app remains officially in **BETA** — always keep a **local backup before updating**.

#### Recommended download
<!-- DOWNLOAD_ASSETS_TABLE -->
- **Which build to pick?** If you are unsure which CPU architecture your device uses, download the **Universal** APK; for modern 64-bit phones with a smaller download, choose **ARM64 (`arm64-v8a`)**.
- **How to update:** if you are already running an earlier official `0.3.x BETA` release, simply install the new APK over it without uninstalling (your library, categories, history, and settings remain intact).
- **Integrity verification (SHA-256):** verify checksums in [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.7/SHA256SUMS.txt).

#### 🔎 Instant extension and source search
- **Automatic real-time filtering:** fixed search across **Manga, Anime, and Light Novel** extension tabs (`ExtensionsViewModel`, `AnimeExtensionsViewModel`, `NovelsViewModel`, `BrowseTab`, `NovelsTab`, and `AppBar`) so results filter immediately while typing without requiring Enter.
- **Accent and diacritic normalization:** queries with or without accents (such as `Mangá Livre` / `Manga Livre`) match consistently (`ExtensionSearchHelper` and `SourceSearchMatcher`), switching cleanly as you edit or clear search terms.

#### 🎨 Collapsible profile panel and catalog layout
- **Project Nox profile panel collapsed by default:** added a collapse/expand toggle with saved user preference and a minimalist compact bar when collapsed, while preserving the full expanded card with synced avatar/banner framing (`avatar_crop`/`banner_crop`), XP, level, titles, and ranking.
- **Full-width catalog action buttons:** redistributed and aligned **Popular**, **Latest/Recentes**, and **Filter** buttons (plus **Save search** when applicable) proportionally across the screen with comfortable tap targets and clear readability across **all extensions**.

#### 🔞 +18 preference sync and eligibility alignment
- **Single source of truth & instant refresh:** unified synchronization between the Project Nox panel `+18` toggle and the extension preferences (**Show adult content (+18)** and default catalog mode), refreshing the catalog immediately on change without restarting the app.
- **Adult eligibility alignment:** fixed false blocks for eligible signed-in accounts while keeping +18 hidden by default and strictly enforcing anonymous and `MINOR` account restrictions.

#### 🏆 Reading achievements & official Project Nox integration
- **Website reading achievement integration:** fixed achievement triggering and reader overlay feedback (`NoxReaderXpToastOverlay`), surfacing unlocked reading achievements and reward XP even when chapter XP hits cooldown, hourly/daily limits, or prior award guards.
- **Extension integration & network refinements:** improved coordination between the app (`NoxSiteAccountManager`, `NetworkHelper`, host session state) and the official Project Nox extension (`1.6.2`), preserving full compatibility with Mihon and forks.

## 0.3.6

### 🇧🇷 Português (Brasil)

#### 🔗 Integração oficial com o site Project Nox
- **Conta e login direto na extensão Project Nox**: entre com e-mail/@usuário e senha diretamente no aplicativo, com suporte a 2FA, recuperação de senha e persistência segura em keystore.
- **Perfil, avatar e banner sincronizados**: exibição do cartão oficial no catálogo com o mesmo enquadramento de avatar e banner do site (`avatar_crop` e `banner_crop`), barra de XP, nível, títulos e ranking da temporada, além de abertura direta do perfil no site.
- **Sincronização de leitura e sistema oficial de XP**: envio de progresso e histórico bidirecional com o site e validação real de sessões de leitura no leitor para ganhar XP com proteção antifraude.
- **Catálogo +18 controlado pela conta**: alternância de catálogo normal/+18 respeitando as permissões etárias e preferências do servidor.

---

### 🇺🇸 English

#### 🔗 Official Project Nox site integration
- **Direct account sign-in inside the Project Nox extension**: sign in with email/username and password directly in the app, including 2FA support, password recovery, and encrypted token storage.
- **Synced profile, avatar and banner**: official catalog header featuring the same avatar/banner framing as the website (`avatar_crop` & `banner_crop`), XP bar, level, title, season rank badge, and direct web profile link.
- **Bidirectional reading progress & official XP engine**: synced reading history/progress and foreground reader session tracking to award verified reading XP with server-side antifraud protection.
- **Account-gated +18 catalog toggle**: switches normal/+18 catalog modes in full compliance with server-side age verification.

## 0.3.5

### 🇧🇷 Português (Brasil)

#### 🗂️ Categorias
- **Editar categorias agora separa por tipo**: use as abas **Todas / Mangás / Animes / Light Novels** no topo para ver e organizar só as categorias de cada tipo. Reordenar dentro de uma aba respeita a ordem geral, e "Todas" continua igual a antes. (#56)

#### 📱 Layout no celular e no tablet
- **A barra inferior flutuante não cobre mais o fim das listas** na Home do celular: os últimos itens ficam acima dela.
- **Detalhes da obra**: a lista de capítulos reserva espaço para o botão **Iniciar/Continuar**, e no tablet a descrição rola até ficar acima da barra de navegação do sistema.
- **Rótulos sem corte**: "Atualizações" na barra inferior e "Light Novels" nas abas de Atualizações, Histórico e Categorias aparecem inteiros no celular.

---

### 🇺🇸 English

#### 🗂️ Categories
- **Edit categories now separates by type**: use the **All / Manga / Anime / Light Novels** tabs at the top to see and organize only the categories of each type. Reordering inside a tab respects the global order, and "All" behaves as before. (#56)

#### 📱 Phone and tablet layout
- **The floating bottom bar no longer covers the end of lists** on the phone Home: the last items now sit above it.
- **Entry details**: the chapter list reserves room for the **Start/Resume** button, and on tablets the description scrolls up above the system navigation bar.
- **No more clipped labels**: "Updates" in the bottom bar and "Light Novels" in the Updates, History and Categories tabs now show in full on phones.

## 0.3.4

### 🇧🇷 Português (Brasil)

#### 📰 Feed
- **Cada cartão mostra um selo quando a obra já está na sua biblioteca**, com o mesmo tratamento de capa usado na Biblioteca e no Navegar. Nada é escondido: a obra continua no feed, só fica diferenciada.
- **Gerenciador de fontes mais visual**: cada fonte aparece com a **bandeira do idioma** e o **ícone da fonte**, para mangá, anime e novel.
- **Fim do "pulo" ao desmarcar uma fonte**: a lista era reordenada a cada toque (ligadas primeiro) e a tela descia até a nova posição. A ordem agora é fixada ao abrir a folha; as setas continuam reordenando e salvando.

---

### 🇺🇸 English

#### 📰 Feed
- **Every card shows a badge when the entry is already in your library**, with the same cover treatment used by the Library and Browse screens. Nothing is hidden: the entry stays in the feed, just marked.
- **More visual source manager**: each source shows its **language flag** and **source icon**, for manga, anime and novels.
- **No more jumping when unchecking a source**: the list re-sorted on every tap (enabled first) and the screen scrolled to the new position. The order is now captured when the sheet opens; the arrows still reorder and persist.

## 0.3.3

### 🇧🇷 Português (Brasil)

#### 🔄 Sincronização
- **Agora publica de verdade.** A checagem de "nada a enviar" comparava a mescla com a cópia **local**, então toda edição feita só neste aparelho era descartada antes do envio. Passa a comparar com a cópia remota.
- **ETag com aspas**: o validador era salvo sem as aspas e o servidor respondia `200` em vez de `304` em todo sync. Agora é guardado como o servidor manda, e um `304` publica a cópia local.
- Sync ocioso não restaura mais a biblioteca inteira (a comparação era por referência, não por conteúdo).
- Progresso de tracker do outro aparelho não é mais descartado no merge; categorias com a mesma posição em aparelhos diferentes não se perdem e as obras continuam apontando para a categoria certa.
- Sync automático ao marcar capítulo como lido vem **desligado** (cada leitura custava ~3,4 s de backup + ida ao servidor).

#### 📚 Biblioteca e feed
- Feed **desenha fonte por fonte** em vez de esperar a mais lenta; lote inicial de 8 fontes, 6 simultâneas, timeout de 8 s.
- Gerenciador de fontes do feed corrigido: abria e crashava com fonte tendo duas seções, os switches não refletiam o estado e cada toque recarregava tudo.
- Busca global não crasha mais com fonte duplicada (extensão + stub).

#### 📦 Backups
- Restaurar backup **sem** a lista de categorias não apaga mais a organização local.
- Página lida só avança no restore; backup antigo não rebobina progresso.
- Tipo de mídia do tracker (mangá/anime/novel) sobrevive ao backup e ao restore.

#### 🔒 Segurança
- Extensão privada vinda de backup passa por validação de assinatura/versão; antes era gravada em diretório confiável e executada.
- Extensão assinada não pode mais ser substituída por um APK não assinado.
- Ações de benchmark/diagnóstico ignoradas em builds de release (eram acionáveis por qualquer app).
- Aviso no build quando um release sairia assinado com a chave de debug.

#### ⚡ Desempenho e correções
- Marcar capítulos como lidos não carrega mais todas as associações de obras mescladas da biblioteca.
- Fila de downloads restaurada fora da thread principal; download de anime volta sozinho após queda de rede; episódios duplicados não entram duas vezes na fila; troca de pasta de armazenamento invalida a raiz de novels.
- Trocar categorias na biblioteca mostra o conteúdo correto; polling de progresso dos downloads 5× menor.

---

### 🇺🇸 English

#### 🔄 Sync
- **It publishes for real now.** The "nothing to push" check compared the merge with the *local* copy, so any edit made only on this device was discarded before upload. It now compares with the remote copy.
- **ETag quoting**: the validator was stored without its quotes, so the server answered `200` instead of `304` on every sync. It is stored verbatim now, and a `304` publishes the local copy.
- An idle sync no longer restores the whole library (the comparison was by reference, not by content).
- Tracker progress from the other device is no longer dropped by the merge; categories created at the same position on two devices survive, and entries keep pointing at the right one.
- The read-triggered sync is **off by default** (each read cost about 3.4s of backup plus a round trip).

#### 📚 Library and feed
- The feed **renders source by source** instead of waiting for the slowest one; first batch of 8 sources, 6 concurrent, 8s timeout.
- Feed source manager fixed: it crashed when a source owned two sections, the switches did not reflect state, and every tap reloaded the feed.
- Global search no longer crashes on a duplicated source (installed extension plus stub).

#### 📦 Backups
- Restoring a backup **without** its category list no longer wipes local organisation.
- Page read only moves forward on restore; an old backup cannot rewind progress.
- Tracker media type (manga/anime/novel) survives backup and restore.

#### 🔒 Security
- A private extension coming from a backup is validated (signature and version); it used to be written into the trusted directory and executed.
- A signed extension can no longer be replaced by an unsigned APK.
- Benchmark/diagnostic actions are ignored on release builds (any app could trigger them).
- The build warns when a release would be signed with the debug key.

#### ⚡ Performance and fixes
- Marking chapters read no longer loads every merged-entry membership in the library.
- The download queue is restored off the main thread; anime downloads resume after a network drop; duplicate episodes no longer enter the queue twice; changing the storage folder invalidates the novel root.
- Reordering library categories shows the right content; download progress polling is 5x lighter.

## 0.3.2

### 🇧🇷 Português (Brasil)

#### 🔄 Sincronização
- **WebDAV voltou a atualizar.** Depois do primeiro envio o app recebia `304` e parava de publicar as mudanças locais; agora ele publica quando o conteúdo local muda, sem repetir envio quando nada mudou.
- **Arquivo remoto vazio não é mais aceito como backup válido** — era o que fazia o sync "concluir" sem nada (e podia apagar o remoto).
- **Aparelho novo consegue baixar a biblioteca**: antes o sync abortava com "Nenhuma entrada na biblioteca para fazer backup" antes de qualquer download.
- A tela de sincronização mostra o **caminho remoto exato** que será lido/gravado, então uma pasta vazia apontando para o arquivo errado fica visível.
- Novos métodos: **S3 / R2** (AWS S3, Cloudflare R2, Backblaze B2, MinIO, com assinatura SigV4) e **SyncYomi**, com seletor na tela.

#### 📚 Biblioteca
- **Mangá, anime e novel com o mesmo nome não são mais duplicados.** Adicionar "Berserk" anime com "Berserk" mangá na biblioteca funciona; duplicata só é detectada dentro do mesmo tipo de mídia.
- **Feed com escolha de fontes**: a folha de configuração nunca abria (código inalcançável); agora lista todas as fontes da mídia atual com liga/desliga e ordem, para mangá, anime e novel.
- Histórico não duplica mais registros a cada restauração de backup.
- Sessão de leitura não conta o tempo duas vezes.
- Fonte stub não é mais reescrita a cada recarga.
- Data de início do tracker usa a leitura mais antiga válida.

#### 🔒 Privacidade e conteúdo
- **Preferências de conteúdo**: Seguro / Misto / 18+ no lugar do switch "mostrar NSFW", com migração automática do valor antigo.
- **Cabeçalhos sensíveis ocultos no log HTTP** por padrão (`Authorization`, `Cookie`, `X-API-Token`), para log compartilhado não vazar login.

#### 🛠️ Interno
- CI roda testes de **todos os módulos** com `--continue`, tem timeout de 60 min e cobra formatação dos arquivos alterados.
- `:core:archive` ganhou 9 testes cobrindo a proteção de Zip Slip.

---

### 🇺🇸 English

#### 🔄 Sync
- **WebDAV updates again.** After the first upload the app received `304` and stopped publishing local changes; it now publishes when local content changes and skips the request when nothing did.
- **A zero-byte remote file is no longer accepted as a valid backup**, which made sync "succeed" with nothing (and could wipe the remote).
- **A fresh device can download the library**: sync used to abort with "no library entries to back up" before any pull.
- The sync screen shows the **exact remote path** it reads and writes, so an empty folder pointing at a stale file is visible.
- New backends: **S3 / R2** (AWS S3, Cloudflare R2, Backblaze B2, MinIO, SigV4) and **SyncYomi**, with a provider selector.

#### 📚 Library
- **A manga, an anime and a novel with the same title are no longer duplicates.** Duplicate detection now stays inside one media type.
- **Feed source picker**: the configuration sheet never opened (unreachable code); it now lists every source for the current media with on/off and ordering, for manga, anime and novel.
- History no longer duplicates rows on every backup restore.
- Reading sessions no longer count time twice.
- Stub sources are no longer rewritten on every reload.
- Tracker start date uses the earliest valid read.

#### 🔒 Privacy and content
- **Content preferences**: Safe / Mixed / 18+ replacing the NSFW switch, migrating the previous value.
- **Sensitive headers are redacted from HTTP logs** by default (`Authorization`, `Cookie`, `X-API-Token`).

#### 🛠️ Internal
- CI runs **every module's** tests with `--continue`, has a 60 minute timeout and enforces formatting on changed files.
- `:core:archive` gained nine tests covering the Zip Slip guard.

## 0.3.1

### 🇧🇷 Português (Brasil)

> **BETA (`0.3.1` — `versionCode 21`):** consolidação de correções da comunidade após a estreia da BETA `0.3.0`, com foco prioritário em **desempenho e fluidez**, compatibilidade universal de backups, estabilidade de navegação (*Predictive Back*) e correções em rastreadores e planos de fundo animados. O aplicativo permanece oficialmente em fase **BETA** — faça sempre um **backup local antes de atualizar**.

#### Download recomendado
<!-- DOWNLOAD_ASSETS_TABLE -->
- **Qual escolher?** Se tiver dúvida sobre a arquitetura do seu aparelho, baixe o APK **Universal**.
- **Como atualizar:** caso já utilize a versão `0.3.0 BETA` oficial, basta instalar o novo APK por cima sem precisar desinstalar (seus dados, biblioteca, categorias, histórico e configurações são preservados).
- **Verificação de integridade (SHA-256):** confira os hashes em [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.1/SHA256SUMS.txt).

#### ⚡ Desempenho, fluidez e responsividade (Prioridade Suprema)
- **Otimização geral da interface e fluidez:** eliminação de trabalho bloqueante e leituras síncronas na thread principal durante a abertura e rolagem de telas, otimização do loop de desenho de partículas e fundos e remoção de atraso artificial de *splash* na inicialização.
- **Carregamento otimizado de extensões:** removida a decodificação síncrona imediata de ícones durante o scan de extensões, adicionada leitura paralela controlada para pacotes privados com cache em memória, remoção de `runBlocking` no fluxo de status/fontes e gravação em lote em transação única de fontes stub — melhorando a responsividade em instalações com bibliotecas grandes e dezenas ou centenas de extensões.
- **Banco de dados SQLite e memória:** habilitado modo **WAL** (`synchronous = NORMAL`), adicionados novos índices de consulta (`idx_mangas_source_url`, `idx_history_chapter_id`, `idx_excluded_scanlators_manga_scan`), otimizada a `libraryView` para agregar capítulos e categorias apenas de obras marcadas como favoritas, e ampliada a liberação proativa de caches em `onTrimMemory`.
- **Resultados medidos em ambiente controlado (emulador Android 15):**
  - **Jank durante a rolagem da biblioteca:** de `13,49%` para `1,34%` (redução relativa de aproximadamente **`90,1%`** nos frames com jank).
  - **P99 durante a rolagem:** de `113 ms` para `48 ms`.
  - **Consumo PSS de memória da biblioteca:** redução de aproximadamente **`26,3%`** em cenários comparados com quantidades diferentes de obras.
  - *Nota:* os números acima referem-se exclusivamente a medições controladas em emulador Android 15, podendo variar conforme aparelho e biblioteca, não constituindo garantia universal; as medições disponíveis não registraram redução de tempo de *cold start*.

#### 🎞️ Correção dos GIFs personalizados
- **Reprodução animada restaurada:** corrigido o comportamento que mantinha GIFs escolhidos pelo usuário congelados no primeiro frame sob perfis automáticos de desempenho (`AUTO`) ou de desempenho máximo (`MAX_PERFORMANCE`), bem como a sobrescrita de preferência que desligava animações de fundo ao trocar de perfil.
- **Decodificação eficiente e persistência:** adoção de `ImageDecoder` / `AnimatedImageDrawable` fora da thread principal com redimensionamento limitado por perfil, pausa automática em segundo plano, preservação da animação após reiniciar o app e respeito integral caso o usuário desative animações manualmente.

#### 📊 Monitoramentos, AniList e Shikimori
- **Correção do erro HTTP 400 ao vincular no AniList:** ajustada a query GraphQL `findLibManga` (declaração correta de `$type: MediaType!` e inclusão de `episodes`), permitindo vincular mangás, animes e novels sem rejeição da API.
- **Sessão, remoção e formatos de mídia:** corrigido tratamento de expiração de token (`AnilistInterceptor`), remoção correta de entradas usando `libraryId`, tolerância a `format` nulo e suporte a `TV-SHORT`, além de mensagens de erro da API mais claras com mascaramento de tokens em logs.
- **Correção adicional no Shikimori:** consulta de monitoramentos de animes corrigida para consultar `animes` em vez de `mangas`.
- *Observação:* as consultas/mutations foram validadas em testes automatizados e reprodução direta contra a API pública do AniList (`400 → 200`); testes completos com conta pessoal OAuth autenticada em aparelho não integraram a suíte automatizada local.

#### 🔄 Compatibilidade nativa de backups
- **Restauração nativa de backups do Tadami:** criado decodificador Protobuf tolerante em nível de *wire* (`TachibkWireDecoder`), resolvendo conflitos de tipo de campo (`f110`) e restaurando blocos de mangás, animes, light novels, categorias (com distinção por tipo de mídia), progresso e histórico sem exigir o modo de compatibilidade *Tachiyomi/Mihon* nos formatos nativos agora suportados.
- **Tratamento seguro de dados e fontes indisponíveis:** fontes externas ou não instaladas são preservadas como referências identificadas sem interromper a restauração; campos sem correspondência direta no aplicativo podem não ser preservados integralmente.

#### 🧩 Correção de extensões após restauração
- **Fim das falhas por metadados ausentes após restauração:** corrigida a `NullPointerException` que afetava determinadas obras e capítulos (como o conflito identificado na extensão *Leitor de Mangás*) quando restaurados a partir de backups de compatibilidade sem o mapa interno `memo`.
- **Recuperação automática generalizada:** ao atualizar a obra ou carregar páginas de capítulo, o aplicativo agora detecta a ausência de `memo`, busca e reidrata automaticamente os metadados diretamente da fonte e os persiste no banco mesmo em entradas já marcadas como favoritas — beneficiando também outras extensões que dependem desse mecanismo.

#### ✨ Novo sistema nativo de importação de outros formatos
- **Módulo offline local e modular:** agora é possível migrar bibliotecas diretamente pelo aplicativo, sem ferramentas externas ou envio de arquivos para servidores.
- **Diferença entre os fluxos em Configurações → Dados e armazenamento:**
  - **Restaurar backup:** destinado aos backups nativos e diretamente compatíveis (Project Nox, Mihon e demais forks compatíveis).
  - **Importar de outros formatos:** destinado a backups de outros aplicativos que passam por detecção e conversão local antes da importação.
- **Formatos e famílias validados nesta rodada:**
  - Tachiyomi, Mihon e forks compatíveis — `.tachibk`
  - Tachimanga — `.tmb`
  - Aidoku — `.aib`
  - Paperback — `.pas4`
  - Mangayomi — `.backup`
  - Kotatsu e Usagi — `.zip` / JSON
  - LNReader — `.zip` / JSON
- **Recursos incluídos:** detecção automática por assinatura do arquivo, prévia numérica antes de gravar, encaminhamento inteligente nos dois sentidos entre *Restaurar backup* e *Importar de outros formatos*, resolução aprimorada de fontes, prevenção de duplicatas e seleção manual de formato como alternativa em caso de dúvida. A compatibilidade cobre os formatos validados nesta rodada e não garante suporte irrestrito a todas as versões históricas de aplicativos terceiros.

#### 🛡️ Estabilidade, navegação e segurança
- **Correção de crash no *Predictive Back*:** atualizado e alinhado o conjunto `androidx.navigationevent` para a versão `1.2.0`, eliminando o erro fatal `IllegalStateException: This input is not added to any dispatcher.` em gestos de retorno.
- **Prevenção de colisão em transições rápidas:** isoladas as chaves de `SaveableStateHolder` durante transições sobrepostas de telas e abas (`Navigator.kt` e `HomeScreen.kt`), evitando colisões de chave ao alternar ou reabrir configurações rapidamente por gestos nos cinco layouts disponíveis (**Nox**, **Yōkai**, **Tadami**, **Komikku** e **Mihon**).
- **Validação em estresse controlado (emulador Android 15):** **600 ciclos de navegação** e **900 eventos *Predictive Back*** executados nos cinco layouts com **zero crashes** *(a validação específica em aparelhos físicos Android 16 depende de verificação direta em hardware real)*.
- **Proteções e qualidade:** limites rígidos contra bombas de descompressão (até 256 MB / 5.000 entradas por ZIP), bloqueio explícito a *ZIP Slip* e *path traversal*, tratamento seguro de arquivos corrompidos ou incompatíveis e **641 testes unitários aprovados** sem falhas ou testes ignorados.

#### Compatibilidade
- Mantidos `applicationId` oficial (`org.projectnox.nox`), certificado de distribuição oficial, R8, `shrinkResources` e fallbacks automáticos dos motores OCR (`libyomotsu_dbnet.so` exclusivo para `arm64-v8a`, alternando automaticamente para `ML_KIT` / `PADDLE_OCR` nas demais arquiteturas).

---

### 🇺🇸 English

> **BETA (`0.3.1` — `versionCode 21`):** community-reported fixes and major performance upgrades following `0.3.0 BETA`, focusing on **overall speed and responsiveness**, universal backup compatibility, navigation stability (*Predictive Back*), and tracker/background-GIF fixes. The app remains officially in **BETA** — always keep a **local backup before updating**.

#### Recommended download
<!-- DOWNLOAD_ASSETS_TABLE -->
- **Which build to pick?** If you are unsure which CPU architecture your device uses, download the **Universal** APK.
- **How to update:** if you are already running the official `0.3.0 BETA`, simply install this APK over your existing installation without uninstalling (your library, categories, history, and preferences remain intact).
- **Integrity verification (SHA-256):** verify checksums in [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.1/SHA256SUMS.txt).

#### ⚡ Performance, fluidity, and responsiveness (Top Priority)
- **General UI smoothness & startup cleanup:** eliminated blocking synchronous work on the main thread during navigation and scrolling, optimized per-particle background drawing calculations, and removed the artificial splash delay at launch.
- **Optimized extension loading:** stopped eager synchronous icon decoding while scanning installed extensions, added bounded parallel loading with in-memory archive caching for private `.ext` packages, removed `runBlocking` calls in extension/source lookup paths, and batched stub source persistence into single SQLite transactions — noticeably improving responsiveness with large libraries and 100+ extensions.
- **SQLite database & memory management:** enabled **WAL** journal mode (`synchronous = NORMAL`), added targeted lookup/join indexes (`idx_mangas_source_url`, `idx_history_chapter_id`, `idx_excluded_scanlators_manga_scan`), restricted `libraryView` chapter and category aggregations to favorited entries (`favorite = 1`), and expanded cache trimming under `onTrimMemory`.
- **Controlled test measurements (Android 15 emulator):**
  - **Library scroll jank:** reduced from `13.49%` to `1.34%` (roughly **`90.1%`** fewer janky frames).
  - **Scroll P99 frame time:** reduced from `113 ms` to `48 ms`.
  - **Library memory (PSS):** reduced by roughly **`26.3%`** across measured library workloads with different entry counts.
  - *Note:* measurements above were recorded in a controlled Android 15 emulator environment rather than across all hardware tiers and should not be read as universal device guarantees; available measurements did not show a reduction in cold-start time.

#### 🎞️ Custom GIF background fix
- **Animated playback restored:** fixed an issue that left user-selected GIF backgrounds frozen on the first frame under `AUTO` or `MAX_PERFORMANCE` performance profiles, as well as preference overwrites that disabled background animations when switching profiles.
- **Resource-aware decoding & persistence:** switched to off-main-thread `ImageDecoder` / `AnimatedImageDrawable` decoding with profile-scaled bounds, automatic pause when leaving screen/foreground, preserved animation after app restarts, and strict respect when users manually disable animations.

#### 📊 Trackers, AniList, and Shikimori
- **Fixed AniList HTTP 400 binding error:** updated the `findLibManga` GraphQL query to properly declare `$type: MediaType!` and select `episodes`, enabling manga, anime, and light novel tracking without API rejection.
- **Auth session, deletion & media types:** hardened token expiry handling in `AnilistInterceptor`, fixed tracking entry deletion (`libraryId`), added tolerance for `null` media `format` and `TV-SHORT` entries, and sanitized API error messages without leaking auth tokens.
- **Additional Shikimori fix:** anime tracking lookups now query `animes` rather than only `mangas`.
- *Note:* query fixes were verified in automated unit tests and direct public AniList GraphQL API checks (`400 → 200`); full end-to-end authenticated OAuth checks against personal user accounts were not part of automated local testing.

#### 🔄 Native backup compatibility
- **Native Tadami backup support:** implemented a wire-tolerant Protobuf decoder (`TachibkWireDecoder`), resolving field wire-type conflicts (`f110`) and restoring manga, anime, light novel, category (separated by media type), progress, and history blocks without requiring Tadami's *Tachiyomi/Mihon Compatibility* export toggle for newly supported native formats.
- **Unavailable sources & restored fields:** missing/uninstalled sources are preserved safely via stub resolution without aborting restore; fields without an equivalent in the app may not be preserved in full.

#### 🧩 Post-restore extension fix
- **Fixed NullPointerExceptions on restored entries:** resolved crashes affecting restored favorites and chapters (such as the conflict reported with the *Leitor de Mangás* extension) caused by empty `memo` metadata on compatibility backups.
- **Generalized automatic recovery:** during remote updates and chapter page loading, the app now detects empty `memo` metadata on affected sources, automatically searches and matches the entry/chapters from the source, and persists the recovered metadata even for already-favorited entries — protecting other extensions relying on similar metadata maps as well.

#### ✨ New native backup importer ("Import from other formats")
- **Modular offline converter built into the app:** migrate libraries directly offline without third-party conversion scripts or servers.
- **Clear separation under Settings → Data and storage:**
  - **Restore backup:** for native and directly compatible backups (Project Nox, Mihon, and compatible forks).
  - **Import from other formats:** for external app backups requiring detection and conversion prior to import.
- **Validated formats and families in this release:**
  - Tachiyomi, Mihon & compatible forks — `.tachibk`
  - Tachimanga — `.tmb`
  - Aidoku — `.aib`
  - Paperback — `.pas4`
  - Mangayomi — `.backup`
  - Kotatsu & Usagi — `.zip` / JSON
  - LNReader — `.zip` / JSON
- **Included capabilities:** binary-signature auto-detection, pre-import summary preview, smart two-way routing prompts between *Restore backup* and *Import from other formats*, deterministic source resolution, duplicate entry prevention, and manual format override chips. Support covers formats validated in this release and does not promise full compatibility with every historical version of every third-party app.

#### 🛡️ Stability, navigation, and security
- **Fixed *Predictive Back* dispatcher crash:** upgraded and aligned `androidx.navigationevent` dependencies to `1.2.0`, eliminating `IllegalStateException: This input is not added to any dispatcher.` during back gesture callbacks.
- **Prevented rapid-transition state key collisions:** isolated `SaveableStateHolder` keys across overlapping screen and tab transitions (`Navigator.kt` and `HomeScreen.kt`), preventing crashes when rapidly navigating or reopening settings via gesture back across all five layouts (**Nox**, **Yōkai**, **Tadami**, **Komikku**, and **Mihon**).
- **Controlled stress verification (Android 15 emulator):** **600 navigation cycles** and **900 *Predictive Back* events** passed across all five layouts with **zero crashes** *(physical Android 16 device verification requires real-hardware testing)*.
- **Security hardening & automated checks:** strict decompression-bomb limits (256 MB / 5,000 ZIP entries / 64 MB per entry), *ZIP Slip* and path traversal rejection, safe handling of corrupted or unknown inputs, and **641 passing unit tests** with zero failures or skipped tests.

#### Compatibility
- Preserves the official `applicationId` (`org.projectnox.nox`), official distribution signing certificate, R8 shrinking, resource shrinking, and existing OCR engine fallbacks (`libyomotsu_dbnet.so` packaged exclusively for `arm64-v8a`, automatically falling back to `ML_KIT` / `PADDLE_OCR` on other ABIs).

## 0.3.0

### 🇧🇷 Português (Brasil)

> **Primeira BETA pública (`Pre-release`):** marca o encerramento da fase ALFA (`0.2.x`), o rebranding para **Project Nox App** (`ProjectNox-org/project-nox-app`) e a consolidação acumulada entre **`v0.2.12 → v0.3.0`** (rodadas **03.0–03.4** sobre a base estrutural da `0.2.12`).

#### Download recomendado
<!-- DOWNLOAD_ASSETS_TABLE -->
- Verificação SHA-256 disponível em [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.0/SHA256SUMS.txt). Não sabe qual arquitetura escolher? Baixe o **Universal**.

#### Novidades e Reformulação visual
- **Consentimento e defaults sem fricção:** diálogo inicial transparente para tradução online (sem consentimento fictício prévio) e configuração automática dos melhores padrões iniciais.
- **Tradução automática de Novels (`NovelLanguageDetector`):** detecção automática do idioma de origem por capítulo, destino `AUTO` seguindo o idioma do aplicativo e alternância traduzido ↔ original no leitor.
- **Novo tradutor gratuito MyMemory:** adicionado suporte ao **MyMemory** com cache, chunks, e-mail opcional para ampliar cota e tratamento de limite HTTP 429.
- **Paralelismo adaptativo (`TranslationConcurrencyController`):** ajuste automático em `AUTO`, seleção manual de `AUTO` até `12` páginas e redução dinâmica por memória e estado térmico.
- **Suíte OCR e remoção avançada de textos:** integração de `:dbnet-native` (`arm64-v8a`) e `:ppocr-sdk` com fallback inteligente (`AUTO_SMART`, `ML_KIT`, `PADDLE_OCR`, `DBNET_HYBRID`), inpainting `AotInpaintClient` + OpenCV ativo por padrão e auditoria de centralização/fontes/quebras em `BalloonTextShaper` e `SmartTranslationBlock`.
- **Google Tradutor estabilizado:** uso de endpoint `client=at` em cliente isolado sem redirecionamento, serialização anti-429 (`GoogleTranslateRateLimiter`) e progresso interno monotônico por página.
- **Estilos de interface independentes (`AppLayoutStyle`), temas e planos de fundo:** 5 layouts (**Nox**, **Mihon**, **Komikku**, **Yōkai**, **Tadami**), paletas ampliadas (padrão **Nox Obsidian Purple** + Tadami + esquemas Linux), 19 estilos de plano de fundo (incluindo **PNG/GIF customizados**) e perfil de desempenho (`PerformanceProfile`) adaptativo para aparelhos de entrada.
- **Discord Rich Presence estilo Komikku:** título da obra em destaque, capítulos/episódios/progresso, pausa congelada em animes, enquadramento 1:1 de capas, ocultação +18/Incógnito, OAuth2 PKCE e suporte opcional a bridge RPC.
- **Telegram Cloud, Telegram Drive e Telegram Extension:** cliente único TDLib compartilhado, cache seguro por digest SHA-256 (`PAGE_DIR_SEGMENT_REGEX`), navegador de canais/tópicos como fonte e gerenciamento de backups no Telegram Drive.
- **Gamificação local e Nox Showcase:** sistema local de XP, níveis, streak e conquistas (`NoxGamificationManager`) com perfil personalizável e exportação em PNG (`NoxShowcaseScreen`, `NoxShowcasePngExporter`).
- **Leitura local PDF/EPUB, Feed unificado e Base `0.2.8`–`0.2.12`:** suporte ampliado a PDF/EPUB locais (`ExternalPdfActivity`, `LocalDocumentActivity`, `PdfCoverHelper`), bandeiras `:flagkit`, Feed paginado + seções fixáveis, Atualizações v2 com filtro por fonte/mídia e badge `NOVO`, armazenamento Android 11+ com teste real de escrita e **zero repositórios de extensões pré-configurados** (`RemoveDefaultNoxExtensionStoresMigration`).
- **Atualizador BETA (`ReleaseServiceImpl`):** suporte a canais `BETA`/`Pre-release` via `/releases?per_page=10` e filtro estrito para selecionar `.apk` sem confundir `SHA256SUMS.txt`.

---

### 🇺🇸 English

> **First public BETA (`Pre-release`):** marks the end of the ALPHA cycle (`0.2.x`), the rebranding to **Project Nox App** (`ProjectNox-org/project-nox-app`), and the full consolidation across **`v0.2.12 → v0.3.0`** (development rounds **03.0–03.4** merged with the `0.2.12` structural base).

#### Recommended download
<!-- DOWNLOAD_ASSETS_TABLE -->
- Verify checksums against [`SHA256SUMS.txt`](https://github.com/ProjectNox-org/project-nox-app/releases/download/v0.3.0/SHA256SUMS.txt). Unsure which build to pick? Download **Universal**.

#### Highlights & Redesign
- **Transparent consent & smart defaults:** first-run online translation consent prompt (without synthetic pre-consent) alongside sensible engine defaults for manga and light novels.
- **Automated Light Novel translation (`NovelLanguageDetector`):** automatic chapter language detection, `AUTO` target following the active app locale, and instant translated ↔ original toggling.
- **MyMemory free translator:** added **MyMemory** backend with chunking, caching, optional email quota expansion, and HTTP 429 handling.
- **Adaptive concurrency (`TranslationConcurrencyController`):** hardware-aware `AUTO` concurrency, manual limits up to `12`, and dynamic memory/thermal throttling.
- **OCR suite & advanced text removal:** integrated `:dbnet-native` (`arm64-v8a`) and `:ppocr-sdk` with `AUTO_SMART` / `ML_KIT` / `PADDLE_OCR` / `DBNET_HYBRID` fallbacks, default `AotInpaintClient` + OpenCV text cleanup, and `BalloonTextShaper` / `SmartTranslationBlock` centering & line-wrap refinements.
- **Google Translate reliability fix:** `client=at` on an isolated no-redirect client, serialized anti-429 limiting, checkpoint resume (`OcrChapterCheckpointStore`, `nox_novel_checkpoints`), and monotonic per-page progress.
- **Independent layouts (`AppLayoutStyle`), themes & backgrounds:** 5 decoupled UI layouts (**Nox**, **Mihon**, **Komikku**, **Yōkai**, **Tadami**), expanded themes (**Nox Obsidian Purple**, Tadami, Linux palettes), shader/static/**custom PNG & GIF backgrounds**, and entry-level `PerformanceProfile`.
- **Komikku-style Discord Rich Presence:** series title prominence, manga/anime/novel/navigation formats, frozen anime pause elapsed time, 1:1 non-cropped covers, +18/Incognito privacy suppression, OAuth2 PKCE, and optional RPC bridge support.
- **Telegram Cloud, Drive & Extension:** shared single TDLib client, traversal-hardened digest cache, channel/topic browsing source, and Telegram Drive backup storage.
- **Local Gamification & Nox Showcase:** local XP, levels, streaks, and achievements (`NoxGamificationManager`) paired with **Nox Showcase** profile customization and PNG export.
- **Local PDF/EPUB, Unified Feed & `0.2.8`–`0.2.12` Base:** local PDF/EPUB viewer & covers, `:flagkit` flags, paginated discovery Feed + pinned sections, Updates v2 with source/media filters & `NOVO` badge, Android 11+ storage write probe, and **no pre-configured default extension stores**.
- **BETA-aware updater (`ReleaseServiceImpl`):** detects `Pre-release` channels and strictly filters `.apk` assets over checksum files.

## 0.2.12

🇧🇷 **Português (Brasil)**

### 🛠️ Correções
- **Downloads voltaram a funcionar no Android 11+.** O app tinha perdido a permissão de acesso a todos os arquivos, então o sistema deixava criar a pasta do Nox mas recusava qualquer arquivo dentro dela. A permissão voltou (com atalho em Configurações > Dados), a verificação da pasta agora grava um arquivo de teste de verdade e, se a pasta escolhida não puder ser escrita, o app passa a usar o próprio diretório automaticamente.
- Trocar a pasta de armazenamento no meio do uso não deixa mais o app sem raiz até reiniciar.
- Corrigido travamento ao abrir a biblioteca quando ela carregava com muitas obras.
- Falha de download agora registra a causa real no log em vez de só "erro inesperado".

### 🔒 Privacidade
- Os repositórios de extensões não vêm mais ativados por padrão. Extensões já instaladas continuam funcionando; qualquer índice pode ser adicionado manualmente em Navegar > Extensões.

---

🇺🇸 **English**

### 🛠️ Fixes
- **Downloads work again on Android 11+.** The app had lost all-files access, so the system allowed creating the Nox folder but refused every file inside it. The permission is back (with a shortcut in Settings > Data), the folder check now writes a real test file, and an unusable folder falls back to the app directory automatically.
- Changing the storage folder while the app runs no longer leaves it without a root until restart.
- Fixed a crash when opening the library with a large collection.
- Download failures now log the real cause instead of only "unexpected error".

### 🔒 Privacy
- Extension repositories are no longer enabled by default. Installed extensions keep working; any index can still be added manually under Browse > Extensions.

## 0.2.11

🇧🇷 **Português (Brasil)**

### 🛠️ Correções
- Obras mescladas param de desaparecer: o tipo do grupo vem do registro persistido (não da fonte viva), o dedupe das Atualizações cobre mangá, anime e novel, e o refresh não sobrescreve mais o grupo com leitura antiga.
- Backups: o tipo de mídia por obra agora é salvo e restaurado, notas locais não são mais apagadas por valores vazios, categorias são reescritas por completo, tracks usam os dados do backup e o restore não dispara ping-pong de sincronização.
- Sync WebDAV: ETag só é gravado após um envio bem-sucedido, 404 republica o backup, 412 refaz o merge com retry, execuções simultâneas ficam serializadas e HTTP sem TLS é recusado.
- Downloads: anime não usa mais o mesmo ID de notificação do mangá, pausar uma fila pausa todas, capítulos de novel são enfileirados de forma única e cancelados de verdade, e a publicação do arquivo é atômica (sem `.tmp` órfão).
- Novel: plugin travado estoura timeout em vez de congelar a leitura, respostas grandes são limitadas, HTML passa por sanitização com allowlist de imagens, EPUB malformado não crasha e arquivos grandes deixam de estourar memória.
- Telegram: páginas só são lidas dentro da própria pasta do capítulo, downloads concorrentes são cancelados corretamente e o restore da nuvem pagina com cancelamento.
- Índices novos em `chapters(date_fetch)`, `read`, `bookmarks` e `merge_group(content_type)` para Atualizações e busca mais rápidas.

### ✨ Novidades
- Light novels agora podem ser buscadas e vinculadas em AniList, MAL, Kitsu, Shikimori e Bangumi; o tipo (mangá/novel/anime) fica gravado no track.
- **Telegram Drive**: use o chat já configurado como armazenamento de arquivos — envie backup, liste, baixe e apague em Configurações > Telegram Drive.
- Busca direta na aba Fontes do Browse.
- Layout de biblioteca no estilo Yōkai (grid denso, capa 2:3, badges compactos), selecionável nas configurações.
- Banner de progresso deixa de cobrir o fim das listas e o seletor Mangá/Anime/Novel recolhe com o scroll.

---

🇺🇸 **English**

### 🛠️ Fixes
- Merged entries stop disappearing: the group type comes from the persisted record (not the live source), Updates dedupe covers manga, anime and novel, and a refresh can no longer overwrite the group with a stale read.
- Backups: the per-entry media type is now saved and restored, local notes are no longer wiped by empty values, categories are rewritten completely, tracks use the backup data, and restore no longer causes sync ping-pong.
- WebDAV sync: the ETag is only stored after a successful upload, a 404 republishes the backup, a 412 re-merges with retry, concurrent runs are serialized, and plain HTTP is rejected.
- Downloads: anime no longer reuses the manga notification id, pausing one queue pauses all of them, novel chapters are enqueued uniquely and cancelled for real, and file publication is atomic (no orphan `.tmp`).
- Novels: a wedged plugin times out instead of freezing the reader, large responses are capped, HTML is sanitized with an image allowlist, malformed EPUBs no longer crash, and large archives stop exhausting memory.
- Telegram: pages are only read inside their own chapter folder, concurrent downloads are cancelled correctly, and cloud restore pages with cancellation.
- New indices on `chapters(date_fetch)`, `read`, `bookmarks` and `merge_group(content_type)` speed up Updates and search.

### ✨ Features
- Light novels can be searched and linked on AniList, MAL, Kitsu, Shikimori and Bangumi; the media type (manga/novel/anime) is stored on the track.
- **Telegram Drive**: use the configured chat as file storage — upload backups, list, download and delete under Settings > Telegram Drive.
- Direct search in the Browse Sources tab.
- Yōkai-style library layout (dense grid, 2:3 covers, compact badges), selectable in settings.
- The progress banner no longer covers the end of lists, and the Manga/Anime/Novel switcher collapses with the scroll.

## 0.2.10

🇧🇷 **Português (Brasil)**

### 🛠️ Correções
- Obras mescladas não somem mais: reparo de grupos não apaga grupo válido de 1 membro, capítulos fora do stitch são mantidos e o tipo do grupo vem do banco.
- Busca e dedupe de obras mescladas acontecem por grupo; filtro de tracker não esconde mais o grupo inteiro.
- Backups: restore de categorias antes das obras, poda de backups antigos só após validar e aviso de tracker desconhecido.
- AniList usa o tipo ANIME/MANGA correto no bind/refresh.
- Novels: download atômico em `.tmp` e fila persistente no WorkManager.
- Downloads de mangá limpam diretórios `_tmp` órfãos.
- Migração 15 com índices e queries SQL fora da thread de UI.
- Importação de backup JSON além de ProtoBuf.

### ✨ Novidades
- Tipo de mídia persistido por obra (migração 16): biblioteca e downloads continuam corretos após remover uma extensão.
- Atualizações v2: filtro por fonte, badge NOVO, marcar tudo lido, ação rápida, resumo com botão atualizar, skeleton e estado vazio com ação.
- Solverr: teste de conexão e opt-out por fonte.
- Biblioteca em lista única e agrupamento dinâmico.
- APK arm64 ~61 MB (módulos PaddleOCR/DBNet removidos).

---

🇺🇸 **English**

### 🛠️ Fixes
- Merged series no longer disappear: repair keeps valid one-member groups, chapters outside the stitch are kept, and the group type comes from the database.
- Search/dedupe now run per group; tracker filters no longer hide the whole group.
- Backups: categories restore before entries, old backups are pruned only after validation, unknown trackers are reported.
- AniList uses the correct ANIME/MANGA type on bind/refresh.
- Novels: atomic `.tmp` downloads and a persistent WorkManager queue.
- Manga downloads clean orphan `_tmp` directories.
- Migration 15 adds hot-path indices and SQL flows leave the UI thread.
- JSON backup import in addition to ProtoBuf.

### ✨ Features
- Per-entry media type persistence (migration 16): library and downloads stay correct after an extension is removed.
- Updates v2: source filter, NEW badge, mark all read, quick action, summary with refresh, skeleton and empty-state action.
- Solverr: connection test and per-source opt-out.
- Single-list library and dynamic grouping.
- arm64 APK ~61 MB (PaddleOCR/DBNet modules removed).

## 0.2.9

🇧🇷 **Português (Brasil)**

### ✨ Novidades
- Bypass Cloudflare via Solverr/Byparr/FlareSolverr (configurável em Avançado → Rede).
- Tela de erros de atualização com repetição individual.
- Abertura automática de webtoons/manhwas no leitor vertical.
- Categorias ocultas, biblioteca em lista única e agrupamento dinâmico por fonte, autor, status ou tag.
- Banner de progresso para atualização, sincronização e backup.
- Sugestões de outras fontes e perfil de gosto nas recomendações.
- Buscas salvas como chips na tela da fonte.
- Edição de informações da obra e preenchimento do título pelo tracker.

---

🇺🇸 **English**

### ✨ Features
- Cloudflare bypass through Solverr/Byparr/FlareSolverr (Advanced → Network).
- Update errors screen with per-entry retry.
- Automatic webtoon/manhwa vertical reader.
- Hidden library categories, single-list library and dynamic grouping by source, author, status or tag.
- Progress banner for updates, sync and backup.
- Cross-source suggestions and a taste profile for recommendations.
- Saved searches as chips on the source screen.
- Edit entry information and fill the title from a tracker.

## 0.2.8

🇧🇷 **Português (Brasil)**

### 🛠️ Correções
- Corrigida a falha do Telegram/TDLib que interrompia a descoberta de fontes e deixava a biblioteca vazia; a nuvem Telegram voltou a ser empacotada.
- Corrigido o crash de chave duplicada no Feed quando duas fontes tinham o mesmo nome.
- Grupos de obras mescladas agora são reparados automaticamente antes de montar a biblioteca.
- Notas de versão passam a ser lidas de `CHANGELOG.md` pelo workflow de release.

### ✨ Novidades
- Feed configurável: escolha fontes, Populares, Recentes e buscas salvas, com reordenação.
- Hub de visão geral ao abrir uma fonte, com busca, carrosséis e "Ver mais".
- Sugestões de obras semelhantes na tela de detalhes.
- Identidade Nox aplicada a textos, links e tags da nuvem (com leitura dos dados antigos).

---

🇺🇸 **English**

### 🛠️ Fixes
- Fixed the Telegram/TDLib failure that aborted source discovery and left the library empty; the Telegram cloud is bundled again.
- Fixed the duplicate-key crash in Feed when two sources shared a display name.
- Merged series groups are now repaired before the library snapshot is built.
- Release notes are now read from `CHANGELOG.md` by the release workflow.

### ✨ Features
- Configurable feed: pick sources, Popular, Latest and saved searches, with reordering.
- Source overview hub with search, carousels and "See more".
- Related-series suggestions on the details screen.
- Nox identity applied to copy, links and cloud tags (old cloud data stays readable).

## 0.22.4

🇧🇷 **Português (Brasil)**

### 🛠️ Correções
- Corrigido o proxy do Cast para reiniciar quando o endereço IP ou a porta mudam.
- Corrigido o tratamento de requisições por intervalo: se não for possível localizar o início solicitado, o servidor envia o conteúdo completo.
- Removidos cabeçalhos `Content-Length` duplicados das respostas do proxy.
- Tornada atômica a criação de entradas no cache de tradução e corrigida a remoção dos escopos da obra ao limpar o cache.
- Atualizado o protocolo de segurança do Edge TTS para restaurar a compatibilidade com as vozes neurais na leitura de novels.

---

🇺🇸 **English**

### 🛠️ Fixes
- Fixed the Cast proxy so it restarts when the IP address or port changes.
- Fixed range request handling: if the requested start position cannot be reached, the server sends the full content.
- Removed duplicate `Content-Length` headers from proxy responses.
- Made translation cache entry creation atomic and fixed removal of manga scopes when clearing the cache.
- Updated the Edge TTS security protocol to restore compatibility with neural voices in the novel reader.

---

## 0.22.3

🇧🇷 **Português (Brasil)**

### 🚀 Desempenho e Melhorias
- **Abertura instantânea e foco em celulares mais fracos:** A inicialização do aplicativo, o carregamento das extensões e a indexação de downloads agora rodam em segundo plano sem travar a tela inicial. Capas da biblioteca ganharam decodificação redimensionada (`RGB_565` em aparelhos com pouca RAM) e ordenação otimizada para bibliotecas grandes.
- **Leitor de Light Novels virtualizado e fluido:** Capítulos longos agora são renderizados parágrafo por parágrafo com rolagem infinita contínua, pré-tradução antecipada do próximo capítulo em segundo plano, suporte a imagens ilustradas inline, personalização tipográfica (fontes, margens, espaçamento, texto justificado e rolagem por botões de volume) e preservação de caixas `<...>` em obras LitRPG.

### 🛠️ Correções
- **Light Novels, Tradutor e Narrador (TTS):**
  - **Retomada exata da leitura:** Sair no meio de um capítulo (mesmo com tradução automática ativada) agora restaura exatamente o parágrafo e a posição onde você parou, sem voltar para o início.
  - **Progresso e histórico reais:** Corrigida a marcação automática de capítulos lidos na rolagem infinita, a sincronização com trackers (AniList/MAL), o tempo de leitura nas estatísticas e a limpeza automática de downloads conforme os slots configurados.
  - **Cache de tradução protegido:** Evitado o salvamento de textos não traduzidos em falhas de rede, separado o cache por idioma/motor/glossário e corrigido o corte de frases longas no Groq.
  - **Áudio e extensões JS:** Eliminada a sobreposição de vozes no narrador TTS, aprimorado o suporte a plugins modernos (`async`/`await` nativo no QuickJS) e aplicados os filtros de idioma na Pesquisa Global de Novels.
- **Tradução de Mangás e Webtoons:**
  - **Toque e zoom suaves no leitor:** Toque simples nos balões não abre mais o editor por acidente (mantido no toque longo) e o gesto de pinça ganhou fluidez sem recalcular textos a cada quadro.
  - **Falas curtas e glossário CJK:** Impedido o apagamento indevido de nomes próprios/interjeições curtas, corrigido o casamento de termos do glossário em japonês/coreano/chinês e bloqueado o vazamento de raciocínio interno (`thought`) no Gemini.
  - **Estabilidade em lotes e tiras longas:** Isolado o contexto entre capítulos traduzidos em paralelo, habilitada a tradução em fontes locais (`LocalSource`) e corrigido o consumo de memória/detecção em Webtoons longos e páginas AVIF (`PaddleOCR`, `ML Kit` e `DBNet`).
- **Player de Anime, Downloads e Chromecast:**
  - **Episódios e estabilidade:** Decodificação correta do formato `temporada.milésimos` (ex.: `1.007` → `Ep. 7`) no AniSkip, trackers e player; corrigido o fechamento inesperado no seletor de episódios e reduzida a escrita excessiva no banco durante a reprodução.
  - **Downloads FFmpeg e Cast:** Cancelamento individual por episódio sem interromper outros downloads ativos, seleção da variante correta em streams HLS multi-resolução e suporte aprimorado a playlists HLS (`fMP4`/redirecionamentos) no Chromecast.
- **Nuvem Telegram, Perfil, Mesclagem e Segurança:**
  - **Nuvem Telegram:** Sincronização resiliente do índice em novas instalações (com backup automático no `.tachibk`), distinção entre Mangás e Novels na nuvem e verificação completa de integridade antes de remover arquivos locais.
  - **Perfil e Conquistas:** Corrigida a contabilização de biblioteca, leitura e downloads nas **30 conquistas de Light Novel**, além do armazenamento otimizado de avatares e banners animados.
  - **Mesclagem de Obras e Extensões:** Unificação precisa de episódios e especiais entre fontes mescladas, sem duplicatas na aba de Atualizações, e avisos claros para extensões Torrent.
  - **Segurança e Privacidade:** Servidor local do Chromecast protegido por sessão na rede local, chaves de API e tokens marcados como dados sensíveis nos backups (com isolamento entre provedores Gemini e Groq) e compatibilidade reforçada de serviços em segundo plano no Android 14–16.

---

🇺🇸 **English**

### 🚀 Performance & Improvements
- **Faster Cold Start & Low-End Device Optimization:** App startup, extension loading, and download cache indexing now run asynchronously off the main thread. Library covers use downsampled decoding (`RGB_565` on low-RAM devices) with cached sorting keys for large libraries.
- **Virtualized Light Novel Reader:** Long chapters now render paragraph-by-paragraph with seamless infinite scroll, background lookahead translation for upcoming chapters, inline illustration rendering, typography controls (fonts, margins, spacing, justified alignment, and volume-key scrolling), and preserved `<...>` system boxes in LitRPG titles.

### 🛠️ Fixes
- **Light Novels, Translator & Narrator (TTS):**
  - **Exact Mid-Chapter Scroll Restore:** Leaving a chapter mid-read (including with auto-translation enabled) now restores the exact paragraph and scroll offset instead of resetting to the top.
  - **Accurate Progress & History:** Fixed read-status tracking across infinite scroll, tracker syncing (AniList/MAL), reading duration stats, and `removeAfterReadSlots` cleanup.
  - **Protected Translation Cache:** Prevented caching untranslated fallbacks on network errors, scoped caches by target language/engine/glossary, and fixed Groq chunk truncation.
  - **TTS & JS Plugins:** Fixed overlapping narrator voices, improved native `async`/`await` support in QuickJS novel plugins, and respected language filters in Global Novel Search.
- **Manga & Webtoon Translation:**
  - **Smooth Reader Touch & Zoom:** Single taps on speech bubbles now pass through for page navigation (long-press to edit), and pinch-to-zoom scales smoothly without per-frame text re-layout.
  - **Short Dialogues & CJK Glossary:** Prevented short proper nouns/interjections from being blanked out, fixed CJK particle matching in glossary terms, and blocked Gemini internal `thought` leakage.
  - **Batch & Long-Strip Stability:** Isolated context across parallel chapter jobs, enabled `LocalSource` translation, and fixed memory spikes and tall-strip detection on AVIF/Webtoon pages (`PaddleOCR`, `ML Kit`, and `DBNet`).
- **Anime Player, Downloads & Chromecast:**
  - **Episode Formatting & Stability:** Applied `season.thousandths` decoding (`1.007` → `Ep. 7`) to AniSkip, trackers, and player UI; fixed the episode list dialog crash; and throttled playback database writes.
  - **FFmpeg Downloads & Cast:** Scoped download cancellation per session, prevented downloading all HLS quality variants at once, and improved HLS (`fMP4`/redirect) handling on Chromecast.
- **Telegram Cloud, Profile, Merging & Security:**
  - **Telegram Cloud:** Added resilient cloud index recovery on fresh installs (plus `.tachibk` backup support), separated Manga vs. Novel cloud entries, and verified remote uploads before deleting local files.
  - **Profile & Achievements:** Fixed library, read, and download counters across all **30 Light Novel achievements**, and moved large profile banners/avatars out of `SharedPreferences`.
  - **Series Merging & Extensions:** Improved episode matching across merged sources without duplicate Update entries, and added clear indicators for Torrent extensions.
  - **Security & Privacy:** Secured the local Chromecast proxy with session tokens, excluded sensitive API keys/tokens from public backups (preventing Gemini/Groq key cross-contamination), and hardened Android 14–16 foreground service timeouts.

## 0.22.2

🇧🇷 **Português (Brasil)**

### 🚀 Melhorias
- **Suporte ao formato `index.pb` do Aniyomi:** Adicionada compatibilidade completa com repositórios de extensões de anime em Protobuf no esquema do Aniyomi (incluindo campo `isTorrent`, mensagens de fonte, valores padrão proto3 e listas externas via `extensionListUrl`), mantendo a compatibilidade com repositórios do Mihon.
- **Lista de extensões mais limpa:** Removido o rótulo `Private` do subtítulo das extensões instaladas.

### 🛠️ Correções
- **Instalação e carregamento de extensões de anime:**
  - A instalação privada agora carrega e registra a extensão de forma síncrona antes de concluir a etapa na interface, evitando o problema de girar e voltar para o botão de download sem instalar (e exibindo erro caso o carregamento falhe).
  - Corrigida a classificação de conteúdo (`tachiyomix.contentWarning`), que tratava extensões seguras (`SAFE = 1`) como NSFW quando a opção de conteúdo adulto estava desativada, além de passar a ler a preferência dinamicamente.
  - Garantida a marcação somente leitura após o fechamento dos arquivos `.ext` (compatibilidade com Android 14+), detecção de extensões de anime pelos metadados do manifesto e separação dos filtros de broadcast do sistema e internos.
- **Fim do loop falso de atualizações:** Adicionada verificação em `ExtensionManager` e `ExtensionApi` para evitar falsos avisos de atualização quando o `index.pb` do repositório usa `versionCode` composto (`extensionLib * 100000 + code`) para o mesmo `versionName` do APK instalado.

---

🇺🇸 **English**

### 🚀 Improvements
- **Aniyomi `index.pb` Protobuf Support:** Added full support for anime extension repositories using Aniyomi's Protobuf schema (including the `isTorrent` field offset, source notices, proto3 defaults, and `extensionListUrl` lists) alongside Mihon repositories.
- **Cleaner Extension List:** Removed the `Private` label from the subtitle of installed extensions.

### 🛠️ Fixes
- **Anime Extension Installation & Loading:**
  - Private extension installation now loads and registers the extension synchronously before reporting completion, fixing the loop where the spinner reverted back to the download button without installing (and surfacing errors if loading fails).
  - Fixed `tachiyomix.contentWarning` handling so safe extensions (`SAFE = 1`) are no longer misclassified as NSFW when NSFW sources are disabled, and switched the preference check to read dynamically.
  - Applied read-only permissions after closing copied `.ext` streams (for Android 14+ dynamic code loading), added anime metadata detection, and split system vs. internal broadcast receiver filters.
- **No More False Update Loops:** Added composite `versionCode` comparison (`extensionLib * 100000 + code` matching the installed `versionName`) across extension lists and background update checks to prevent perpetual update prompts caused by mismatched repository indexes.

## 0.22.1

🇧🇷 **Português (Brasil)**

### ✨ Novidades
- **Integração com Groq no lugar do OpenRouter:** Suporte completo à API do **Groq** para tradução de quadrinhos, novels e glossário por IA, com seletor ao vivo de modelos (destaque para modelos gratuitos e recomendados).
- **Seletor de modelos do Gemini ao vivo:** Novo diálogo para consultar e selecionar diretamente os modelos ativos da sua chave Gemini, já atualizado com `gemini-3.8-flash`, `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, `gemini-3.6-flash`, `gemini-4-hydrogen` e `gemini-3.1-pro-preview`.
- **Progresso detalhado na notificação de tradução:** A notificação passa a atualizar em tempo real com a contagem de lotes e páginas concluídas (`Traduzindo textos: X/Y lotes (A/B págs)`) em vez de parecer parada até o fim do capítulo.

### 🚀 Melhorias
- **Gemini muito mais rápido:**
  - Controle inteligente de raciocínio (`thinkingConfig`): aplica nível `"minimal"` nos modelos `3.5-flash-lite` / `3.1-flash-lite` / `3.6-flash` e `"low"` em `3.8-flash` / `gemini-4-*` / `-pro`, além de filtrar partes internas de raciocínio (`thought`).
  - Lotes maiores e paralelos em quadrinhos (até **16 páginas / 75 balões** por lote, com **2 lotes simultâneos**) e até **3 chunks paralelos** em novels.
  - Prompt enxuto sem dupla passagem desnecessária e resposta estruturada em JSON (`application/json`).
- **Streaming SSE no Gemini:** Tradução de quadrinhos, novels e geração de glossário passam a usar streaming (`streamGenerateContent?alt=sse`) com fallback automático caso o modelo não suporte.
- **Encaixe de texto e contraste em balões/webtoons:** Melhor aproveitamento do espaço interno nos balões sem alterar layouts normais e contraste aprimorado na reconstrução de fundo por IA (`AOT-GAN`).
- **Pipeline simplificada:** Removida a opção experimental de envio de recortes visuais de balões (*AI Vision bubble montage*), mantendo o fluxo mais leve e focado nos seletores de modelo.

### 🛠️ Correções
- **Fim dos timeouts no Gemini:** Removido o limite global de 2 minutos que interrompia capítulos longos, ajustados os timeouts dedicados de rede (leitura de até 5 min) inclusive no tradutor de novels, e adicionada retentativa automática em falhas transitórias (`408`, timeouts e quedas de socket).
- **Notificações e UI de episódios de anime:** Corrigida a decodificação de episódios no formato `temporada.milésimos` que apareciam como milhares (ex.: `1.007` → `7`, `2.018` → `18 (S2)`) nas notificações, atualizações, histórico e player.
- **Balões complexos e OCR em webtoons:** Corrigida a amostragem de cor em balões pontiagudos/de grito, a separação de balões duplos desalinhados e o escalonamento de área do PaddleOCR em páginas longas.
- **Estabilidade do Groq:** Corrigido mapeamento de blocos não cacheados, sanitização de chaves/respostas, preferência duplicada, diagnóstico de erros e saída JSON estruturada.

---

🇺🇸 **English**

### ✨ New
- **Groq Integration Replacing OpenRouter:** Full **Groq** API support across comic translation, light novels, and AI glossary generation, featuring a live model picker with free-tier and recommended badges.
- **Live Gemini Model Picker:** New in-app browser to fetch and pick active models directly from your Gemini API key, updated with `gemini-3.8-flash`, `gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, `gemini-3.6-flash`, `gemini-4-hydrogen`, and `gemini-3.1-pro-preview`.
- **Live Batch & Page Progress Notifications:** Translation notifications now update in real time with completed batches and pages (`Translating text: X/Y batches (A/B pages)`) instead of appearing stuck until the chapter finishes.

### 🚀 Improvements
- **Much Faster Gemini Latency:**
  - Model-aware `thinkingConfig`: sets `"minimal"` on `3.5-flash-lite` / `3.1-flash-lite` / `3.6-flash` and `"low"` on `3.8-flash` / `gemini-4-*` / `-pro`, while filtering out internal `thought` parts.
  - Larger parallel batches for comics (up to **16 pages / 75 blocks**, **2 concurrent batches**) and up to **3 concurrent chunks** for novels.
  - Streamlined prompt without slow double-pass revision and enforced structured JSON mode (`application/json`).
- **Gemini SSE Streaming:** Comic, novel, and AI glossary requests now stream over SSE (`streamGenerateContent?alt=sse`) with automatic fallback to standard endpoints when needed.
- **Speech Bubble Fit & AOT Contrast:** Better text fitting inside bubbles without altering normal layouts, plus improved contrast on masked pixels in `AOT-GAN` neural background removal.
- **Streamlined Pipeline:** Removed the experimental AI Vision bubble montage feature while keeping the dedicated Gemini and Groq model pickers.

### 🛠️ Fixes
- **Eliminated Gemini Timeouts:** Removed the inherited 2-minute global call timeout, configured dedicated network timeouts (up to 5 min read timeout) including in `NovelTranslator`, and added automatic retries on transient IO errors (`408`, socket resets, and timeouts).
- **Anime Episode Numbers in Notifications & UI:** Fixed `season.thousandths` episode encoding displaying as thousands (e.g. `1.007` → `7`, `2.018` → `18 (S2)`) across notifications, updates, history, and player.
- **Complex Balloons & Webtoon OCR:** Fixed background sampling on spiky shout balloons, staggered double-lobe grouping, and PaddleOCR area scaling on tall webtoon strips.
- **Groq Stability:** Fixed uncached block mapping, key/response sanitization, duplicate settings entries, error diagnostics, and strict JSON output parsing.

## 0.22.0

🇧🇷 **Português (Brasil)**

### ✨ Novidades
- **Modelos gratuitos do OpenRouter ao vivo:** Seletor em tempo real direto no campo **Modelo de LLM** (botão **Grátis**, em Quadrinhos e Novels), com padrão atualizado para `openrouter/free`.
- **Visão de balões para IA:** Opção para Gemini e OpenRouter enviarem recortes dos balões junto ao texto para melhorar o contexto e o encaixe das falas, com fallback automático para modo texto.
- **Retentativa na Pesquisa Global:** Toque no card de erro (ou busque novamente) para reprocessar só as extensões que falharam, mantendo os resultados já carregados.

### 🚀 Melhorias
- **Detecção e OCR em Webtoons:** Análise fatiada para páginas longas, agrupamento de linhas mais preciso, melhor leitura de balões verticais e prompt refinado.
- **Tradutor DeepL:** Contexto contínuo dos diálogos anteriores sem custo extra de caracteres, tom mais natural (`prefer_less`, inclusive em `PT-BR`), preservação de formatação em novels e proteção contra cache de marcas d'água.
- **Pesquisa Global mais resiliente:** Retentativa automática em falhas passageiras (rede, `408`/`429`/`5xx` e Cloudflare) sem encerrar extensões lentas antes da hora.

### 🛠️ Correções
- **Pesquisa Global:** Eliminado o carregamento infinito causado por perda de atualizações concorrentes e o travamento entre buscas seguidas por esgotamento do pool de threads.
- **Balões e edição manual:** Melhor separação de balões duplos, contenção de texto em margens brancas, ancoragem correta da limpeza e preservação de ajustes manuais.
- **Estabilidade:** Correção de leitura simultânea em arquivos compactados, estabilidade no fim de capítulo (Visão/AOT) e novos testes unitários.

---

🇺🇸 **English**

### ✨ New
- **Live OpenRouter Free Models:** Real-time free model picker directly inside the **LLM Model** dialog (**Free** button, for Comics and Novels), with `openrouter/free` as the new default.
- **AI Balloon Vision Context:** Opt-in support for Gemini and OpenRouter to inspect balloon crops alongside text for better speaker context and spatial fit, with automatic text-only fallback.
- **Global Search Retry:** Tap any failed source card (or re-submit the query) to retry only failed sources while keeping loaded results.

### 🚀 Improvements
- **Webtoon Detection & OCR:** Overlapping strip analysis for tall pages, cleaner line clustering, improved vertical balloon handling, and refined translation prompts.
- **DeepL Translation:** Sliding context window with zero extra billed characters, more natural dialogue tone (`prefer_less`, including `PT-BR`), preserved formatting for novels, and watermark cache protection.
- **More Resilient Global Search:** Automatic background retries on transient errors (network drops, `408`/`429`/`5xx`, and Cloudflare contention) without cutting off slow extensions prematurely.

### 🛠️ Fixes
- **Global Search:** Fixed infinite loading from concurrent lost updates and repeat-search stalls caused by thread-pool exhaustion.
- **Balloons & Manual Edits:** Better double-balloon splitting, gutter containment for oval layouts, anchored cleanup regions, and protection against overriding manual edits.
- **Stability:** Fixed concurrent archive stream reads, end-of-chapter Vision/AOT stability, and expanded unit test coverage.

## 0.21.8

🇧🇷 **Português (Brasil)**

### 🛠️ Correções Finais de Mesclagem, Trackers, Tradução e Identidade
- **Mesclagem na Biblioteca, Atualizações, Histórico e Migração:**
  - **Atualização da Biblioteca (`LibraryUpdateJob`):** Passa a atualizar também as demais fontes vinculadas aos grupos mesclados e reconciliar corretamente os capítulos após a busca.
  - **Aba de Atualizações (`UpdatesViewModel` / `UpdatesTab`):** Ações de marcar como lido e favoritar agora se aplicam aos capítulos equivalentes do grupo mesclado; downloads e cancelamentos passam a responder em tempo real também para animes e novels, e a abertura de itens ocorre fora da thread principal.
  - **Histórico (`HistoryViewModel`) e Migração (`MigrateMangaUseCase`):** O botão de continuar leitura no histórico agora resolve o próximo item em grupos mesclados, e a migração de séries preserva/atualiza corretamente os vínculos de mesclagem.
- **Sincronização de Trackers e Leitor de Novels:**
  - **Trackers Unificados:** Filtro de trackers na biblioteca (`LibraryViewModel`) e envio automático de progresso em lote, leitor de mangá, leitor de novel e player (`MangaViewModel`, `ReaderViewModel`, `NovelReaderActivity` e `PlayerViewModel`) passam a considerar todos os trackers vinculados aos membros do grupo mesclado.
  - **Leitor de Light Novels (`NovelReaderActivity`):** Adicionado suporte a download antecipado (download-ahead), verificação de conquistas e remoção pós-leitura respeitando a fonte de origem no grupo mesclado.
- **Tradução, Identidade Visual e Estabilidade:**
  - **Tradução (`TranslationNetworkHelper` / tradutores / `Inpainter`):** Retry com intervalo de espera interrompido imediatamente ao cancelar a requisição, inicialização sob demanda do cliente HTTP/backend e ajuste de margem na região de layout (`TranslationGeometry`).
  - **Identidade do Yomotsu:** Padronização dos identificadores de backup, notificações, canais e arquivo de logs (`yomotsu_crash_logs.txt`) para o Yomotsu.
  - **Qualidade e CI:** Todos os testes unitários do módulo `:app` corrigidos e reativados no pipeline de validação contínua.

---

🇺🇸 **English**

### 🛠️ Final Fixes for Series Merging, Trackers, Translation & Branding
- **Merging in Library, Updates, History & Migration:**
  - **Library Updates (`LibraryUpdateJob`):** Now updates all member sources in merged groups and reconciles chapters after fetching.
  - **Updates Tab (`UpdatesViewModel` / `UpdatesTab`):** Mark-as-read and bookmark actions expand across equivalent merged units; anime and novel download states/actions update reactively, and opening entries runs off the main thread.
  - **History (`HistoryViewModel`) & Migration (`MigrateMangaUseCase`):** History resume/next-chapter playback resolves across merged groups, and migrating entries properly preserves/updates merge memberships.
- **Unified Tracker Sync & Novel Reader:**
  - **Merged Tracking:** Library tracking filters (`LibraryViewModel`) and automatic progress sync (`MangaViewModel`, `ReaderViewModel`, `NovelReaderActivity`, and `PlayerViewModel`) now account for trackers across all members of a merged group.
  - **Light Novel Reader (`NovelReaderActivity`):** Added merged-group-aware download-ahead, achievement checks, and delete-after-read handling.
- **Translation, Branding & Stability:**
  - **Translation (`TranslationNetworkHelper` / translators / `Inpainter`):** Retry backoff now exits promptly when requests are canceled, HTTP clients and native backends initialize lazily, and layout region geometry was refined (`TranslationGeometry`).
  - **Yomotsu Branding:** Standardized remaining backup, notification, channel, and crash log (`yomotsu_crash_logs.txt`) identifiers to Yomotsu.
  - **Quality & CI:** Fixed and re-enabled the full `:app` unit test suite in CI.

## 0.21.7

🇧🇷 **Português (Brasil)**

### 🛠️ Correções e Estabilidade na Mesclagem de Séries (Mangá, Novel e Anime)
- **Gerenciamento de Grupos e Remoção Segura:**
  - Adicionada a opção de remover o grupo mesclado completo no diálogo de exclusão, garantindo limpeza correta de vínculos, capas e downloads.
  - Corrigida a exibição e recomposição do estado de prioridade personalizada de fontes (`ManageMergeSourcesDialog`) e o ranking por tipo de conteúdo (`MangaGroupStitcher` / `EntryMergeManager`).
  - Melhorada a resposta de atualização em lote das fontes do grupo (`fetchAllFromSource` em I/O) e o acompanhamento de trackers, scanlators e marcação de capítulos lidos conforme a fonte selecionada.
- **Leitor, Light Novel, EPUB e Player de Anime:**
  - **Download Antecipado no Leitor e Player:** `ReaderViewModel` (`downloadNextChapters`) e `PlayerViewModel` (`downloadNextEpisodes`) agora filtram corretamente itens lidos/duplicados/em fila/baixados em grupos mesclados e enfileiram cada item na sua fonte de origem.
  - **Light Novels e EPUB:** Corrigida a resolução de fonte e obra por capítulo na tradução do leitor de novels (`NovelReaderActivity`) e na exportação EPUB (`NovelEpubExporter`).
  - **Player de Anime (`PlayerViewModel`):** Preservada a obra âncora durante a reprodução de playlists mescladas, garantindo carregamento de hosters, AniSkip e sincronização de trackers com fallback para os membros do grupo.
- **Biblioteca e Backup:**
  - Corrigidos os contadores e badges em grupos mesclados, o atalho "Continuar lendo" por fonte de origem e as ações em lote na seleção da biblioteca (marcar como lido, baixar e remover).
  - **Backup e Restauração:** `BackupCreator` agora exporta grupos de todos os tipos de conteúdo (mangá, anime e novel), e `BackupRestorer` invalida corretamente o `AnimeDownloadCache`, registra eventuais falhas de restauração de grupos e reconcilia capítulos mesclados automaticamente após restaurar.

---

🇺🇸 **English**

### 🛠️ Series Merging Fixes & Stability (Manga, Light Novel & Anime)
- **Group Management & Safe Removal:**
  - Added a whole-group confirmation option to the removal dialog, ensuring proper cleanup of merge links, covers, and downloads.
  - Fixed source-priority override state and recomposition keys (`ManageMergeSourcesDialog`) as well as content-type-scoped ranking (`MangaGroupStitcher` / `EntryMergeManager`).
  - Moved batch `fetchAllFromSource` updates to `withIOContext` and aligned tracker, scanlator, and mark-chapters-read observers with the selected merge source.
- **Reader, Light Novel, EPUB & Anime Player:**
  - **Read-Ahead / Download-Ahead:** `ReaderViewModel` (`downloadNextChapters`) and `PlayerViewModel` (`downloadNextEpisodes`) now properly filter read, duplicate, queued, and downloaded items across merged groups and enqueue downloads per member source.
  - **Light Novels & EPUB:** Fixed per-chapter `Manga` and `NovelSourceWrapper` resolution in `NovelReaderActivity` translation and `NovelEpubExporter`.
  - **Anime Player (`PlayerViewModel`):** Preserved the anchor anime across playback transitions in merged playlists while resolving episode hosters, AniSkip, and tracker sync with group member fallbacks.
- **Library & Backup:**
  - Fixed merged group badge counts, per-chapter source resolution in "Continue Reading", and group expansion/deduplication for bulk library selection actions (mark read, download, remove).
  - **Backup & Restore:** `BackupCreator` now exports merge groups across all content types (manga, anime, and novel), while `BackupRestorer` invalidates `AnimeDownloadCache`, logs unresolved/failed merge groups, and runs `ReconcileMergedChapters` after restoring groups.

## 0.21.6

🇧🇷 **Português (Brasil)**

### ✨ Evolução Completa da Mesclagem de Séries (Mangá, Novel e Anime)
- **Transição Contínua entre Fontes na Leitura e Reprodução:**
  - **Leitor de Mangá (`MergedChapterLoader`):** Conectado o carregamento dinâmico por fonte em grupos mesclados, permitindo avançar ou retroceder capítulos continuamente mesmo quando o capítulo seguinte pertence a outra extensão/fonte.
  - **Leitor de Light Novel & Player de Anime:** O scroll infinito de Novels e a playlist do Player de Animes agora carregam a lista unificada do grupo mesclado, trocando automaticamente para a fonte correspondente de cada capítulo/episódio.
- **Sincronização Inteligente entre Fontes do Grupo:**
  - **Progresso de Leitura e Favoritos Unificados:** Ler ou marcar um capítulo/episódio como lido ou favoritado (bookmark) propaga e reflete o estado automaticamente entre cópias equivalentes do mesmo capítulo nas demais fontes do grupo (`GroupMarks` / `expandToUnits`).
  - **Categorias e Filtros Sincronizados:** Alterar categorias, ordenação ou filtros de capítulos de uma obra mesclada mantém todos os membros do grupo alinhados (`MangaGroupCategories` e `MangaChapterSettings`).
  - **Botão "Continuar Lendo" na Biblioteca:** O atalho rápido nos cards da Biblioteca agora consulta a lista unificada do grupo mesclado.
- **Backup e Restauração de Grupos Mesclados:**
  - Os arquivos de backup (`.tachibk`) agora salvam e restauram automaticamente todos os grupos mesclados, preservando a ordem de prioridade das fontes configurada pelo usuário (`BackupMergeGroup`).

### 🛠️ Correções de Bugs & Biblioteca
- **Downloads, Exclusões, Qualidades e Tradução por Fonte Membro:**
  - Corrigido o gerenciamento de capítulos em obras mescladas no `MangaViewModel`: downloads, exclusão de arquivos, seletor de qualidade de vídeo em animes (`ShowQualities`), tradução de capítulos e *pull-to-refresh* agora operam diretamente na fonte dona de cada capítulo/episódio.
- **Contadores e Badges em Tempo Real na Biblioteca:**
  - Os cards de obras mescladas na Biblioteca agora agregam corretamente o total de capítulos não lidos, baixados, categorias e histórico entre as fontes do grupo.
  - Adicionada escuta reativa ao `AnimeDownloadCache` na Biblioteca para atualizar o selo (badge) de episódios baixados instantaneamente após concluir ou remover downloads.
- **Limpeza de Resquícios Legados:**
  - Removido recurso órfão de splash legado e padronizados os templates do repositório para a identidade oficial do Yomotsu (`app.yomotsu`).

---

🇺🇸 **English**

### ✨ Full Series Merging Evolution (Manga, Light Novel & Anime)
- **Seamless Cross-Source Reading & Playback:**
  - **Manga Reader (`MergedChapterLoader`):** Wired per-member source loading so transitioning to the next or previous chapter works seamlessly across different sources in a merged group.
  - **Light Novel Reader & Anime Player:** Infinite scroll in `NovelReaderActivity` and the playlist in `PlayerViewModel` now load the unified merged chapter/episode list and resolve each item's source automatically.
- **Smart Group Synchronization:**
  - **Unified Read & Bookmark Status:** Reading or bookmarking a chapter/episode automatically syncs across equivalent stitched copies from other sources in the merge group (`GroupMarks` / `expandToUnits`).
  - **Synced Categories & Chapter Filters:** Updating categories, sorting, or chapter filters on a merged entry keeps all group members synchronized (`MangaGroupCategories` & `MangaChapterSettings`).
  - **Library "Continue Reading" Shortcut:** The quick-resume button on Library cards now resolves the next unread chapter/episode from the unified merge group.
- **Backup & Restore Support for Merge Groups:**
  - `.tachibk` backups now export and restore merged series groups along with their custom source priority order (`BackupMergeGroup`).

### 🛠️ Bug Fixes & Library Improvements
- **Per-Source Downloads, Deletions, Video Qualities & Translations:**
  - Fixed `MangaViewModel` actions on merged entries so downloading, deleting files, selecting anime video qualities (`ShowQualities`), translating chapters, and pull-to-refresh target the exact member source that owns each chapter/episode.
- **Real-Time Library Badges & Aggregated Counts:**
  - Merged cards in the Library now aggregate unread counts, download counts, categories, and timestamps across all group members.
  - Subscribed `LibraryViewModel` to `AnimeDownloadCache.changes` so anime download badges update immediately when episodes are downloaded or deleted.
- **Legacy Cleanup:**
  - Removed unused legacy splash drawable and updated repository issue templates to Yomotsu (`app.yomotsu`).

## 0.21.5

🇧🇷 **Português (Brasil)**

⚠️ **AVISO IMPORTANTE — MIGRAÇÃO PARA O NOVO YOMOTSU (LEIA ANTES DE INSTALAR):**
Como esta versão migra oficialmente para o identificador definitivo **`app.yomotsu`**, o Android a reconhece como um aplicativo novo e independente. Para manter todos os seus mangás, animes, light novels e conquistas do Perfil Yomotsu 100% intactos, siga estes 4 passos simples:
1. **Crie um Backup no App Atual:** No seu Yomotsu atual, vá em *Mais > Dados e Armazenamento > Criar Backup* e salve o arquivo gerado em uma pasta segura (ex.: pasta Downloads ou Google Drive).
2. **Instale o Yomotsu v0.21.5:** Baixe o arquivo `Yomotsu-0.21.5.apk` desta Release e realize a instalação no seu aparelho.
3. **Restaure seus Dados:** Abra o novo Yomotsu v0.21.5, vá em *Mais > Dados e Armazenamento > Restaurar Backup* e selecione o arquivo salvo no passo 1. Toda a sua biblioteca, histórico de leitura/reprodução e configurações serão restaurados instantaneamente!
4. **Desinstale a Versão Antiga:** Após conferir que sua biblioteca está restaurada com sucesso, você já pode desinstalar o aplicativo antigo para liberar espaço na memória do celular.

---

### 🚀 Otimizações de Desempenho
- **Fim do Engasgo e Travamento na Inicialização:**
  - **Indexação Diferida de Armazenamento:** Adiado de forma não-bloqueante o escaneamento pesado inicial dos discos em `DownloadCache` e `AnimeDownloadCache` durante a abertura a frio do aplicativo. A interface agora carrega de forma instantânea, permitindo interação imediata sem congelamentos.
  - **Cálculo Sob Demanda na Biblioteca:** A checagem de contagem de downloads de mídias no `LibraryViewModel` agora ocorre exclusivamente se selos de download ou filtros ativos exigirem esse dado, eliminando centenas de chamadas desnecessárias a disco no primeiro segundo de uso.

### ✨ Identidade Própria & Novo Application ID
- **Migração Oficial para `app.yomotsu`:**
  - O aplicativo agora adota oficialmente o identificador definitivo `app.yomotsu` no Android, separando-se completamente de pacotes legados e permitindo coexistência limpa e isolada no sistema.
- **Deep Links Nativos do Ecossistema:**
  - Suporte completo aos esquemas de deep link `yomotsu://` e `yomotsu://extension-store` para importação direta de repositórios e repositórios de extensões com um único toque, mantendo compatibilidade com links antigos.
  - Autenticação e redirecionamentos externos atualizados para esquemas nativos `app.yomotsu://`.
- **Limpeza Visual e Rastreamento:**
  - Atualizados os User-Agents dos 9 rastreadores integrados (AniList, Shikimori, Bangumi, Kitsu, Comick, Kavita, Komga, MangaBaka, MangaUpdates) para a assinatura oficial do Yomotsu.
  - Telas de suporte, doações e créditos em *Configurações > Sobre* limpas e alinhadas 100% à identidade do Yomotsu.

### 🛠️ Correções no Sistema de Notificações
- **Silhueta Vetorial Nativa do Yomotsu nas Notificações:**
  - Adicionado o vetor oficial [`ic_yomotsu.xml`](file:///home/antigravity/kiritsuguxs/yomotsu/app/src/main/res/drawable/ic_yomotsu.xml) em alta resolução e fundo 100% transparente com a silhueta do Torii Gate + Livro.
  - Corrigido o bug onde notificações de restauração, backup e atualizações exibiam círculos sólidos ou formas opacas em sistemas Xiaomi (HyperOS / MIUI) e Android 13+.
- **Camada Monocromática e Ícone Adaptativo Transparentes:**
  - A camada `<monochrome>` de todos os ícones adaptativos do aplicativo (`ic_launcher.xml` e `ic_launcher_round.xml`) agora aponta diretamente para o vetor oficial do Yomotsu.
  - Convertidas todas as densidades de `ic_launcher_foreground.png` para utilizarem canal alfa transparente real, corrigindo de vez o ícone de aplicativo nos cabeçalhos de grupos de notificações.

---

🇺🇸 **English**

> [!IMPORTANT]
> **IMPORTANT NOTICE — MIGRATION TO NEW YOMOTSU (READ BEFORE INSTALLING):**
> Because this release officially transitions to the standalone package ID **`app.yomotsu`**, Android recognizes it as a new, standalone application. To preserve all your manga, anime, light novels, and Yomotsu Profile achievements 100% intact, follow these 4 simple steps:
> 1. **Create a Backup in Current App:** In your current Yomotsu app, navigate to *More > Data and storage > Create backup* and save the generated backup file safely (e.g. Downloads folder or Google Drive).
> 2. **Install Yomotsu v0.21.5:** Download and install `Yomotsu-0.21.5.apk` from this official Release page.
> 3. **Restore Your Data:** Open the new Yomotsu v0.21.5, go to *More > Data and storage > Restore backup*, and pick the file created in Step 1. All your library, progress, and settings will be restored instantly!
> 4. **Uninstall the Old Version:** After verifying that your library is restored, you can safely uninstall the previous app to free up device storage.

---

### 🚀 Performance Boost & Instant Startup
- **Eliminated Cold-Start Lag & UI Freezing:**
  - **Deferred Disk Indexing:** Postponed heavy initial storage scanning in `DownloadCache` and `AnimeDownloadCache` on cold app launch by 2.5 seconds, ensuring the Compose UI renders immediately with instant touch responsiveness.
  - **On-Demand Library Calculations:** Optimized `LibraryViewModel` favorites flow to only query media download counts if active filters or cover badges explicitly require them, saving hundreds of redundant I/O disk queries during launch.

### ✨ New Identity & Official Application ID
- **Transition to `app.yomotsu`:**
  - The application officially transitions to the standalone package ID `app.yomotsu`, completely separating it from legacy packages and enabling clean side-by-side installations.
- **Native Ecosystem Deep Links:**
  - Full support for `yomotsu://` and `yomotsu://extension-store` deep link schemes for one-click repository adding, while retaining backward compatibility with legacy intents.
  - Updated tracker callbacks and third-party authentication to `app.yomotsu://`.
- **Branding & Tracker Cleanup:**
  - Standardized User-Agent headers across all 9 built-in tracking services (AniList, Shikimori, Bangumi, Kitsu, Comick, Kavita, Komga, MangaBaka, MangaUpdates) to Yomotsu.
  - Overhauled donation and support strings under *Settings > About* to reflect Yomotsu.

### 🛠️ Notification System Bug Fixes
- **Official Yomotsu Vector Silhouette in Notifications:**
  - Introduced high-resolution vector drawable [`ic_yomotsu.xml`](file:///home/antigravity/kiritsuguxs/yomotsu/app/src/main/res/drawable/ic_yomotsu.xml) with 100% transparent background for clean status bar rendering.
  - Resolved the issue where backup, restore, and library notifications displayed hollow blue disks or solid shapes on Xiaomi (HyperOS / MIUI) and Android 13+ devices.
- **Transparent Adaptive Icon Foreground & Monochrome Layer:**
  - Linked `<monochrome>` in all adaptive launcher icon configurations directly to `@drawable/ic_yomotsu`.
  - Re-encoded all `ic_launcher_foreground.png` densities with true alpha transparency, permanently fixing app header icons in grouped notification cards.

---

## 0.21.4-Y12

🇧🇷 **Português (Brasil)**

⚠️ **AVISO IMPORTANTE (USUÁRIOS NA Y10 E Y11):**
Como o conserto do atualizador está embutido **no código da versão Y12**, quem está na Y10 ou Y11 e tiver o download interrompido por timeout (aos 75%) ou o botão resetando deve **baixar e instalar o APK da Y12 manualmente** pelo link desta Release. A partir da Y12 instalada, o atualizador interno volta a funcionar 100% liso!

---

### 🛠️ Correções & Melhorias
- **Correção Crítica no Atualizador Interno do Aplicativo:**
  - **Prevenção de Reset Instantâneo:** Corrigida a condição de corrida no `NewUpdateScreenModel` onde emissões preliminares do WorkManager sem URL mapeavam indevidamente o estado para `Stage.Available`, fazendo o botão de download piscar ou voltar imediatamente para "Atualizar" logo após o clique.
  - **Persistência de Download em Segundo Plano:** Removido o cancelamento forçado do download em `onCleared()` ao navegar para fora da tela de atualização ou alternar de aplicativo, permitindo que a atualização continue baixando normalmente em segundo plano via serviço em primeiro plano com notificação.
  - **Extensão de Timeout para Arquivos Grandes:** Removido o limite rígido de 2 minutos (`callTimeout`) na requisição de download do APK, permitindo que conexões mais lentas ou downloads de pacotes completos sejam concluídos com sucesso e sem interrupção de timeout do OkHttp.
  - **Tratamento Resiliente de Falhas:** O job de atualização agora propaga metadados de saída mesmo em caso de erro, garantindo que falhas sejam exibidas com a opção de tentar novamente em vez de reiniciar silenciosamente.
  - **Compatibilidade Aprimorada de Arquitetura (ABI):** No serviço de consulta de versões (`ReleaseServiceImpl`), adicionada resolução inteligente de fallback para arquiteturas compatíveis (`arm64-v8a`) e variantes universais de APK, assegurando que o link de download direto correto seja sempre selecionado para o dispositivo.

🇺🇸 **English**

> [!IMPORTANT]
> **Important Notice for Users on Y10 or Y11:**
> Since the updater fix is compiled **inside Y12**, users currently on Y10 or Y11 experiencing a 2-minute timeout cut-off or reset when updating inside the app should **download and install the Y12 APK directly from the official GitHub Release page**.
> Once Y12 is installed, all future updates (from Y12 onwards) will download smoothly and seamlessly directly inside the application!

### 🛠️ Bug Fixes & Improvements
- **Critical Fix for In-App Application Updater:**
  - **Prevent Instant Download Reset:** Fixed a race condition in `NewUpdateScreenModel` where initial WorkManager emissions with unpopulated progress metadata prematurely mapped state back to `Stage.Available`, causing the download button to flicker or immediately revert to "Update".
  - **Background Download Persistence:** Removed the aggressive job cancellation in `onCleared()` triggered when navigating away from the update screen or switching apps, ensuring APK downloads continue uninterrupted in the background via foreground notifications.
  - **Extended Timeout for Large APK Downloads:** Removed the hard 2-minute `callTimeout` cutoff in OkHttp for update downloads, allowing users on slower networks or mobile data to finish complete package downloads without socket timeout interruptions.
  - **Resilient Error Reporting:** The download worker now propagates output metadata on failures, properly transitioning the UI to a retry state instead of silently swallowing exceptions.
  - **Enhanced ABI Architecture Resolution:** Added intelligent fallback resolution in `ReleaseServiceImpl` for compatible device architectures (`arm64-v8a`) and universal APK assets, ensuring the appropriate binary is reliably chosen for each device.

## 0.21.4-Y11

🇧🇷 **Português (Brasil)**

### ✨ Novidades & Melhorias
- **Arquitetura Relacional de Mesclagem de Séries (3 em 1: Mangá, Novel e Anime):**
  - **Como Mesclar na Prática (Dica Rápida):** Basta ter duas ou mais versões da mesma obra na sua biblioteca. Toque e segure sobre a primeira capa para ativar a seleção múltipla, marque as outras versões e toque no ícone de **Mesclar** (duas setas convergentes) na barra inferior. As obras serão unificadas imediatamente em uma única entrada com capítulos combinados!
  - **Suporte Multimídia Completo:** O sistema de mesclagem de séries agora abrange todas as três mídias do Yomotsu (**Mangás/Manhwas**, **Light Novels** e **Animes**), permitindo unificar múltiplas fontes da mesma obra em uma única entrada na biblioteca.
  - **Motor Relacional SQLDelight (`14.sqm`):** Implementada a arquitetura relacional de grupos de mesclagem (`merge_group` e `merged_chapter_unit`) com suporte nativo a triggers de integridade referencial. O desmembramento (*Split*) ou remoção é instantâneo e não afeta o progresso ou o banco de dados.
  - **Costura Inteligente de Capítulos (Stitching Engine):** Sistema inteligente de agrupamento e ordenação prioritária que preenche automaticamente lacunas de capítulos ou episódios ausentes utilizando fontes alternativas.
  - **Navegação Dinâmica por Chips:** Introduzidos chips interativos na tela de detalhes para alternar instantaneamente entre a visualização mesclada unificada (`[Todas]`) ou focar em uma fonte individual (`[ManGeek]`, `[MangaFlix]`, etc.).
  - **Gerenciador de Fontes Mescladas:** Novo diálogo com ordenação por arrastar e soltar para definir a hierarquia de prioridade entre as fontes, além de opções para separar extensões específicas ou desvincular em massa.
  - **Configurações da Biblioteca:** Adicionada opção em *Mais > Configurações > Biblioteca* para habilitar ou desabilitar a mesclagem de séries.
- **Refinamento Visual dos Selos de Capa na Biblioteca (`LibraryBadges`):**
  - Removido o container de fundo escuro/cinza e preenchimentos opacos atrás do ícone da extensão e da bandeira de idioma.
  - Os selos agora flutuam de forma 100% transparente diretamente sobre a arte da capa, proporcionando um acabamento muito mais limpo e integrado.

### 🛠️ Correções
- **Reatividade do Cabeçalho da Obra ao Alternar Fontes Mescladas:**
  - Corrigido o problema em que o nome e status da extensão no cabeçalho permaneciam fixados na fonte inicial mesmo após selecionar outro chip de extensão, adicionando observação reativa de estado (`remember(state.source)` e propagação do `source` no fluxo de dados).
- **Identificação da Extensão na Lista Mesclada:**
  - Na visualização combinada (`[Todas]`), os capítulos e episódios agora exibem a extensão de procedência no subtítulo (ex.: `02/11/2026 • ManGeek`), permitindo identificar com clareza a origem de cada item.
- **Roteamento Unificado de Leitura e Reprodução:**
  - Integração do `MergedChapterLoader` com os players internos (leitor de mangás, leitor de novels e player de vídeo MPV), garantindo que cada capítulo ou episódio mesclado seja carregado a partir de sua fonte original correta.

🇺🇸 **English**

### ✨ New Features & Improvements
- **Relational Series Merging Architecture (3-in-1: Manga, Novel & Anime):**
  - **Quick How-To (Merge Tip):** Make sure you have two or more versions of the same title added to your library. Long-press the first cover to enter multi-selection mode, select the other version(s), and tap the **Merge** icon (converging arrows) on the bottom action bar. They will instantly unite into a single entry with combined chapters/episodes!
  - **Unified Multi-Media Support:** Series merging now extends across all three Yomotsu media types (**Manga/Manhwa**, **Light Novels**, and **Anime**), letting you combine multiple providers of the same title into a single cohesive library entry.
  - **SQLDelight Relational Engine (`14.sqm`):** Implemented relational merge tables (`merge_group` and `merged_chapter_unit`) backed by cascade integrity triggers. Splitting or removing merged sources is non-destructive and preserves reading history.
  - **Smart Chapter Stitching Engine:** Intelligent chapter/episode aggregation and priority pooling that automatically fills in gaps from alternative providers when chapters are missing or delayed.
  - **Dynamic Source Filter Chips:** Detail screens now feature filter chips to seamlessly toggle between the unified overview (`[All]`) and provider-specific chapter lists (`[Source A]`, `[Source B]`).
  - **Merge Sources Management Dialog:** Added drag-and-drop reordering to customize provider priority, with granular actions to split individual sources or detach all merged entries.
  - **Library Preference Toggle:** Added a setting under *More > Settings > Library* to enable or disable series merging globally.
- **Library Cover Badges Visual Refinement (`LibraryBadges`):**
  - Removed the opaque dark/grey background container and padding behind provider icons and language flags.
  - Badges now float completely transparently over the cover art, delivering a sleeker, unobstructed library grid view.

### 🛠️ Bug Fixes
- **Detail Header Reactivity Across Merge Source Chips:**
  - Fixed an issue where the provider title and status in the header remained frozen on the initial source after tapping another source chip, resolved via reactive cache keys (`remember(state.source)` and proper `source` propagation in the view model).
- **Source Origin Attribution in Merged Chapter Lists:**
  - In the unified view (`[All]`), chapter and episode subtitles now indicate their originating provider (e.g., `02/11/2026 • ManGeek`), providing clear visibility into which source serves each release.
- **Unified Reader & Player Routing:**
  - Integrated `MergedChapterLoader` across manga reader, novel reader, and MPV video player engines to ensure every merged chapter/episode correctly delegates to its underlying source.

## 0.21.4-Y10

🇧🇷 **Português (Brasil)**

### ✨ Novidades & Melhorias
- **Arquitetura de Armazenamento Dedicada (`animes/` e `novels/`):**
  - Episódios de **Animes** baixados agora são armazenados diretamente em `<Yomotsu>/animes/` (com índice de cache exclusivo `anime_dl_index_cache_v3` e proteção `.nomedia`), eliminando o aninhamento dentro da pasta de mangás.
  - Capítulos de **Light Novels** (`.txt`) e livros exportados (`.epub`) agora contam com o diretório dedicado `<Yomotsu>/novels/`.
  - **Retrocompatibilidade Transparente:** Arquivos baixados anteriormente nas pastas antigas continuam sendo reconhecidos, reproduzidos, lidos e gerenciados normalmente sem necessidade de intervenção manual.
- **Padronização e Limpeza Automática do Diretório Raiz (`mpv/`):**
  - As pastas técnicas de customização do reprodutor de vídeo (`fonts`, `scripts`, `script-opts` e `shaders`) agora ficam centralizadas dentro de `<Yomotsu>/mpv/`.
  - **Migração Automática:** Ao iniciar o aplicativo, o `StorageManager` transfere automaticamente eventuais arquivos existentes nas pastas antigas da raiz para `<Yomotsu>/mpv/` e remove os diretórios vazios excedentes, mantendo a pasta principal do Yomotsu limpa e organizada.
- **Suporte Completo a Capas Animadas (`.gif`) em Todas as Fontes e Perfis:**
  - Adicionado suporte nativo a capas e avatares animados em obras fora da biblioteca, fontes locais (`LocalSource` e `LocalAnimeSource`, preservando a animação sem conversão estática para `.jpg`) e nos backups completos de perfil de usuário (`ProfilePreferences`).

### 🛠️ Correções
- **Roteamento Inteligente entre Reprodutor Interno (MPV) e Player Externo:**
  - Corrigido o comportamento em que o reprodutor externo continuava sendo acionado após desativar a opção *"Sempre usar reprodutor externo"*, exigindo que o usuário redefinisse manualmente o aplicativo externo para *"Nenhum"*.
  - Corrigido o botão **"Player Interno"** no diálogo de seleção de qualidade do episódio para que sempre force a abertura no reprodutor nativo MPV, respeitando a escolha imediata do usuário.
- **Renderização e Encaixe de Capas Animadas (`.gif`) no Modo Panorâmico e Visualizador:**
  - Corrigido o corte vertical (topo/base) e as bordas vazias laterais em capas `.gif` personalizadas no modo **Capa Panorâmica (`16:9`)** através de escalonamento vetorial direto em Canvas (`drawWithContent`), garantindo preenchimento completo de ponta a ponta sem perda de enquadramento.
  - Corrigido o congelamento de capas `.gif` ao abrir o visualizador de capa em tela cheia (`MangaCoverDialog`), substituindo a decodificação estática por renderização animada contínua no `ReaderPageImageView`.
- **Estabilidade na Ordenação de Capítulos:**
  - Substituída a última exceção herdada (`NotImplementedError`) no ordenador padrão de capítulos (`ChapterSort.kt`) por um fallback seguro baseado na ordem da fonte (`sourceOrder`).

🇺🇸 **English**

### ✨ New Features & Improvements
- **Dedicated Media Storage Architecture (`animes/` & `novels/`):**
  - Downloaded **Anime** episodes are now stored directly under `<Yomotsu>/animes/` (backed by a dedicated `anime_dl_index_cache_v3` disk index and `.nomedia` protection), removing redundant nesting inside the manga downloads folder.
  - Downloaded **Light Novel** chapters (`.txt`) and exported books (`.epub`) now reside in their own dedicated `<Yomotsu>/novels/` directory.
  - **Seamless Backward Compatibility:** Previously downloaded files in legacy directories remain fully indexed, playable, readable, and manageable without manual file migration.
- **Root Directory Standardization & Automated Cleanup (`mpv/`):**
  - Technical video player customization folders (`fonts`, `scripts`, `script-opts`, and `shaders`) are now consolidated under `<Yomotsu>/mpv/`.
  - **Automated Migration:** On startup, `StorageManager` automatically migrates any user files from legacy root folders into `<Yomotsu>/mpv/` and removes leftover empty directories, keeping the root Yomotsu directory clean and structured.
- **End-to-End Animated Cover (`.gif`) Support Across Sources & Profiles:**
  - Added full animated `.gif` persistence and rendering for non-favorite entries, local sources (`LocalSource` and `LocalAnimeSource`, bypassing lossy `.jpg` re-encoding), and user profile backups (`ProfilePreferences`).

### 🛠️ Bug Fixes
- **Smart Internal (MPV) vs. External Player Routing:**
  - Fixed an issue where the external video player continued to launch after disabling *"Always use external player"* unless the external player app preference was manually reset to *"None"*.
  - Fixed the **"Internal Player"** action in the episode quality dialog so it strictly forces playback in the built-in MPV player.
- **Animated Cover (`.gif`) Aspect Ratio & Fullscreen Viewer Rendering:**
  - Fixed top/bottom cropping and horizontal pillarboxing on custom `.gif` covers in **Panorama Cover (`16:9`)** mode using direct Canvas matrix scaling (`drawWithContent`), ensuring full edge-to-edge coverage while preserving the complete animation frame.
  - Fixed animated `.gif` covers freezing into static bitmaps when opened in the fullscreen cover dialog (`MangaCoverDialog`) by routing animated drawables directly through `ReaderPageImageView`.
- **Chapter Sorting Resilience:**
  - Replaced the last remaining `NotImplementedError` in `ChapterSort.kt` with a safe `sourceOrder` fallback.

## 0.21.4-Y9

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Limpeza e estabilidade do código:**
  - Revisão geral do código para remover pendências herdadas (`TODO` e `NotImplementedError`), trocando falhas inesperadas por tratamento de erro seguro.
  - Alguns pontos agora usam um valor padrão seguro em vez de interromper o app. Em recursos ainda não suportados, a função retorna vazio.
- **Mais resiliência nos rastreadores:**
  - 9 serviços de rastreamento (AniList, Bangumi, Comick, Hikka, MangaBaka, Shikimori, entre outros) agora lidam melhor com status novos, formatos não documentados ou dados incompletos, sem derrubar o rastreador.
- **Leitor de mangá mais estável:**
  - O adaptador de páginas (`PagerViewerAdapter`) agora trata transições inesperadas sem fechar o leitor.
- **Buscas em servidores próprios:**
  - Kavita, Komga e Suwayomi retornam lista vazia em buscas não suportadas, sem gerar exceção.
- **Manutenção interna:**
  - 35 arquivos revisados para remover avisos antigos do compilador.

🇺🇸 **News, Improvements & Fixes (English):**
- **Code cleanup and stability:**
  - General code review removing inherited pending items (`TODO` and `NotImplementedError`), replacing unexpected failures with safe error handling.
  - Some places now use a safe default instead of stopping the app. For features that are not supported yet, the function returns empty.
- **More resilient trackers:**
  - 9 tracking services (AniList, Bangumi, Comick, Hikka, MangaBaka, Shikimori, and more) now handle new statuses, undocumented formats or incomplete data without breaking the tracker.
- **More stable manga reader:**
  - The page adapter (`PagerViewerAdapter`) now handles unexpected transitions without closing the reader.
- **Self-hosted server searches:**
  - Kavita, Komga and Suwayomi return an empty list on unsupported searches, without throwing exceptions.
- **Internal maintenance:**
  - 35 files reviewed to remove old compiler warnings.

## 0.21.4-Y8

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Ocultação Dinâmica do Floating Dock ao Rolar (Hide-on-Scroll):**
  - A barra inferior flutuante (*Floating Glass Dock*) agora se recolhe automaticamente ao rolar para baixo nas telas de **Navegar/Explorar**, liberando área útil de visualização para as listas.
  - Ao rolar para cima ou alternar entre abas e mídias, a doca reaparece instantaneamente de forma suave, no mesmo padrão consagrado da Biblioteca.
- **Seletor Superior de Mídias Retrátil:**
  - O seletor de mídias do topo (**Mangás**, **Animes**, **Light Novels**) na tela de Navegação agora conta com animação fluida de recolhimento e expansão sincronizada com o movimento de rolagem.
- **Acesso Total às Extensões e Fontes no Fim da Lista (+84dp):**
  - Implementada compensação de espaçamento inferior (`+84dp`) em todas as telas de extensões, fontes e migração. Os itens no final da lista nunca mais ficam encobertos ou inacessíveis atrás da barra flutuante, mesmo quando ela estiver visível.
- **Experiência Unificada nos 3 Universos:**
  - Comportamento idêntico, consistente e polido aplicado simultaneamente para **Mangás**, **Animes** e **Light Novels**.

🇺🇸 **News, Improvements & Fixes (English):**
- **Dynamic Floating Dock Auto-Hide on Scroll:**
  - The bottom *Floating Glass Dock* now smoothly hides when scrolling down across the **Browse** screen, freeing up maximum screen real estate for lists.
  - Scrolling up or switching tabs and media immediately brings the dock back into view, matching the refined Library interaction pattern.
- **Collapsible Top Media Selector:**
  - The top media selector (**Manga**, **Anime**, **Light Novels**) in the Browse section now features seamless expand/collapse animations synced with list scrolling.
- **Unobstructed Bottom Extensions & Sources Access (+84dp Offset):**
  - Added smart bottom padding (+84dp) to all extension, source, and migration lists. Items at the bottom of the feed are no longer blocked or unclickable behind the floating dock.
- **Unified Experience Across all 3 Media Types:**
  - Consistent, identical scroll interaction and layout protection delivered across **Manga**, **Anime**, and **Light Novels**.

## 0.21.4-Y7

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Navegação em Floating Glass Dock:**
  - Barra inferior transformada em uma doca flutuante com cantos suaves de 32dp, acabamento translúcido premium (94% de opacidade) e contorno neon sutil que harmoniza com a paleta do tema.
  - Rolagem contínua na Biblioteca por trás da doca com compensação inteligente (+84dp) para nunca cobrir as capas.
- **Capas Modernizadas com Curvatura de 12dp:**
  - Curvatura refinada de 12dp aplicada de forma global e uniforme na Biblioteca, Explorar, Histórico, Atualizações e Detalhes.
- **Badges Translúcidos Minimalistas:**
  - Indicadores de capítulos/episódios não lidos e downloads com cantos de 6dp e 90% de opacidade.
- **Micro-cápsulas Neon na Tela de Detalhes:**
  - Botões de ação rápida (*Na biblioteca, Intervalo, Monitorar e WebView*) redesenhados em cápsulas independentes com cantos de 12dp, fundo translúcido e bordas neon quando ativos, compartilhado universalmente por Mangás, Animes e Novels.
- **Leitor de Mangá Modernizado (Glass Bars):**
  - Barras superior e inferior flutuantes com efeito vidro translúcido (cantos de 28dp) e contorno neon.
  - Seletores de capítulos do *ChapterNavigator* envolvidos em pílulas flutuantes com elevação e contorno luminoso.
- **Reprodutor MPV OSD & Glass Sheets:**
  - Folhas inferiores do reprodutor (Episódios, Qualidade, Legendas, Áudio e Anime4K) com cantos arredondados de 28dp e visual translúcido.
  - Botão *Pular Abertura* (AniSkip) redesenhado em pílula de 20dp com realce neon dinâmico.
- **Performance & Smart Prefetch (Leitura Instantânea):**
  - O `HttpPageLoader` agora mantém até 10 páginas à frente pré-carregadas em blocos paralelos (4 a 8 páginas por requisição), eliminando esperas ao folhear rapidamente.
  - Modos Webtoon e Pager pré-carregam o próximo capítulo em segundo plano ao atingir as últimas 8 páginas.
  - Cache de disco expandido de 100 MB para 350 MB com limpeza LRU automática.
  - Paralelismo do pipeline de decodificação Coil 3 aumentado para 4 threads dedicadas.
- **Correções & Estabilidade:**
  - Correção de conflitos de preenchimento (`padding`) no Compose para barras de gestos e botões de navegação virtuais.
  - Preservação total de proporção para capas panorâmicas sem distorção.

🇺🇸 **News, Improvements & Fixes (English):**
- **Floating Glass Dock Navigation:**
  - Redesigned bottom navigation bar into a modern floating dock featuring 32dp rounded corners, frosted glass translucency (94% opacity), and subtle neon theme accents.
  - Continuous library scrolling behind the dock with smart bottom padding offset (+84dp) preventing any cover clipping.
- **Modernized 12dp Cover Rounding:**
  - Refined 12dp corner radiuses applied uniformly across Library, Browse, History, Updates, and Details.
- **Translucent Minimalist Badges:**
  - Chapter/episode count and download badges with 6dp rounded corners and 90% opacity.
- **Neon Micro-Capsules on Details Screen:**
  - Quick-action buttons (*In library, Fetch interval, Tracking, and WebView*) styled as independent micro-capsules with 12dp corners, translucent fill, and neon borders when active across Manga, Anime, and Novels.
- **Modernized Manga Reader (Glass Bars):**
  - Floating translucent top and bottom toolbars with 28dp rounded curves and neon contours.
  - Chapter navigator slider indicators wrapped in floating pills with elevation shadows.
- **MPV Player OSD & Glass Sheets:**
  - All player bottom sheets (Episodes, Quality, Subtitles, Audio, Anime4K) updated with 28dp rounded corners and frosted glass aesthetic.
  - Redesigned *Skip Opening* (AniSkip) button into a 20dp neon pill.
- **Performance & Smart Prefetch (Instant Reading):**
  - Page prefetch buffer expanded to keep up to 10 pages ahead in memory via parallel request chunks (4-8 pages per batch).
  - Seamless background downloading of the next chapter within the last 8 pages in Webtoon and Pager viewers.
  - Disk LRU cache expanded from 100 MB to 350 MB with automatic rotation.
  - Image decoding concurrency boosted to 4 parallel threads in Coil 3.
- **Fixes & Stability:**
  - Resolved Compose window insets padding ambiguities on gesture and 3-button navigation devices.
  - Preserved full aspect-ratio integrity for custom and wide covers without distortion.

## 0.21.4-Y6

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Tema Dinâmico Baseado na Capa:**
  - O motor de temas analisa a arte da capa em tempo de execução e projeta a paleta cromática na tela de detalhes (botões de ação, chips de gênero e destaques visuais).
  - Suporte universal e consistente nos 3 mundos: Mangás, Animes e Light Novels.
  - Total aderência ao modo de alto contraste para telas AMOLED (Preto Absoluto).
  - Controle em: Configurações > Aparência > Tema baseado na capa.
- **Agrupamento de Atualizações por Obra:**
  - Múltiplos capítulos ou episódios de um mesmo título lançados na mesma data são agrupados sob um único card mestre no feed de Atualizações.
  - Inclusão de chip interativo (`+N`) para expansão e recolhimento instantâneo em tempo de execução.
  - Controle em: Configurações > Aparência > Agrupar atualizações por título.
- **Ciclo de Auto-Exclusão de Armazenamento para Animes e Novels:**
  - Nova categoria dedicada "Excluir episódios" integrada em Configurações > Downloads.
  - Remoção automática programada de episódios após a reprodução (com limites configuráveis por janelas de retenção) e ao marcar manualmente como visto.
  - Exclusão automática de capítulos lidos integrada ao leitor nativo de Light Novels.
- **Pós-Processamento Neural Anime4K v4.0.1 (libmpv):**
  - Integração de 39 shaders GLSL oficiais executados diretamente na GPU através do MPV.
  - Perfis selecionáveis: Modo A (Restauração CNN), Modo B (Suavização CNN) e Modo C (Fidelidade / Denoise) na folha de opções avançadas do reprodutor com aviso em tela (OSD).
- **Correção no AniList e Shikimori (GraphQL):**
  - Solucionada a falha de comunicação com as APIs do AniList e Shikimori que impedia a busca e vinculação de obras com erro de sintaxe HTTP 400.
- **Refinamentos Visuais e Fidelidade Cromática:**
  - Esquema de cores atualizado para Material Design 3 Fidelity, preservando saturação e cores vivas reais das capas sem achatamento pastel.
  - Extração ponderada por densidade e vivacidade (`População × Saturação²`), preservando tons dourados e iluminados.
  - Mini card do perfil na aba Mais agora reflete o gradiente multicolorido do título equipado (ex: Rei Demônio).
  - Botão de rastreamento padronizado para "Monitorar" em linha única, tags translúcidas e desfoque aprimorado na capa panorâmica.
- **Estabilidade Técnica:**
  - Correção na injeção de shaders GLSL no MPV e conversão segura de buffers de hardware no Coil 3.

🇺🇸 **News, Improvements & Fixes (English):**
- **High-Fidelity Dynamic Cover Theming:**
  - Real-time cover palette extraction engine that dynamically styles action controls, category chips, and visual accents on the details screen.
  - Universal, consistent support across all 3 media types: Manga, Anime, and Light Novels.
  - Native compatibility with Pure black (AMOLED) high-contrast rendering.
  - User toggle under: Settings > Appearance > Theme based on cover.
- **Consolidated Updates Feed Grouping:**
  - Multiple chapters or episodes released for the same title on the same date are grouped under a single master card with an expandable badge (`+N`).
  - User toggle under: Settings > Appearance > Group updates by title.
- **Automated Storage & Cache Lifecycle for Anime & Novels:**
  - Added dedicated "Delete episodes" configuration group under Settings > Downloads.
  - Automatic purge of watched local files and upon manual view state changes, extended to the Light Novel reader.
- **Anime4K v4.0.1 Neural Post-Processing (libmpv):**
  - Integrated 39 official GLSL shaders running directly on the GPU via MPV (Modes A, B, and C) with real-time OSD notifications.
- **Resolved HTTP 400 Bad Request on AniList & Shikimori:**
  - Fixed multi-dollar GraphQL raw string interpolation under Kotlin 2.0.
- **UI & Architectural Polish:**
  - Material Design 3 Fidelity color specification preserving authentic hues.
  - Weighted color extraction algorithm (`Population × Saturation²`) protecting high-luminance tones.
  - Profile summary card username dynamically renders the equipped title's linear color gradient.
  - Standardized single-line tracking button ("Monitorar"), translucent chips, and enhanced backdrop blur.
- **Technical Stability:**
  - Fixed GLSL shader path dispatch in libmpv and added hardware bitmap conversion safeguards in Coil 3.

## 0.21.4-Y5

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Modo Imersivo na Biblioteca (Scroll to Hide):**
  - Ao rolar a biblioteca para baixo, o seletor superior de mídia e a barra de navegação inferior recolhem suavemente, liberando a tela inteira para exibição das capas.
  - Ao rolar para cima ou alternar de categoria, as barras reaparecem instantaneamente.
- **Seletor de Mídia e Filtros Rápidos Segmentados:**
  - Substituição dos botões antigos por botões segmentados simétricos e com largura total (`[ 📖 Mangás | 🎬 Animes | 📚 Light Novels ]`) no padrão oficial Material 3.
  - Linhas de filtros proporcionais e alinhadas em Pesquisar, Atualizações e Histórico (`[ Todos | Mangás | Animes | Novels ]`).
- **Novo Balanceamento de XP e Níveis (1 ao 1000):**
  - Progressão justa e satisfatória: 10 XP por capítulo lido ou baixado, 36 XP por episódio assistido e 15 XP por episódio baixado.
  - Nível 10 (*Desperto*) conquistado com ~75 a 100 capítulos (~1.000 XP).
  - Nível 501 (*Lendário - Soberano do Tempo*) desbloqueado exatamente com 30.000 capítulos lidos (300.000 XP).
  - Nível 1000 (*Deus Supremo do Yomotsu*) cravado em ~110.000 capítulos ou ~30.500 episódios.
- **Reformulação das Conquistas:**
  - Metas justas de longo prazo em 10 níveis balanceados (Bronze 1–4, Prata 5–7, Ouro 8–9 e Rubi 10), com tetos em 5.000 capítulos e 1.500 episódios.
- **Estabilidade e Desempenho:**
  - Otimizações no consumo de memória durante a rolagem de grades longas e transições suaves entre abas.

🇺🇸 **News, Improvements & Fixes (English):**
- **Immersive Library Mode (Scroll to Hide):**
  - Scrolling down the library grid smoothly collapses both the top media selector and the bottom navigation bar, offering an edge-to-edge view with an extra row of covers.
  - Scrolling slightly upward or switching categories restores all bars immediately.
- **Full-Width Segmented Media Selector & Quick Filters:**
  - Replaced older chips with official Material 3 segmented buttons (`[ 📖 Manga | 🎬 Anime | 📚 Light Novels ]`) with equal width distribution.
  - Symmetrical quick filter rows across Search, Updates, and History (`[ All | Manga | Anime | Novels ]`).
- **Rebalanced XP Math & 1000-Level Progression:**
  - Fair, rewarding progression curve: 10 XP per chapter read or downloaded, 36 XP per anime episode watched, 15 XP per episode downloaded.
  - Level 10 (*Awakened*) reached around ~75 to 100 chapters (~1,000 XP).
  - Level 501 (*Legendary Tier - Time Sovereign*) unlocked at exactly 30,000 chapters read (300,000 XP).
  - Level 1000 (*Supreme God of Yomotsu*) milestone reached at ~110,000 chapters or ~30,500 anime episodes.
- **Balanced Achievements Overhaul:**
  - Replaced unreachable 30,000-chapter targets with 10 balanced milestone tiers (Bronze, Silver, Gold, Ruby), capping at 5,000 chapters and 1,500 episodes.
- **Stability & Performance:**
  - Optimized memory consumption during grid scrolling and stutter-free tab transitions.

## 0.21.4-Y4

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Monitoramento de Animes Completo (Trackers):**
  - Suporte completo a AniList, MyAnimeList, Kitsu, Shikimori e Bangumi ao visualizar animes.
  - As buscas e sincronizações agora consultam os catálogos oficiais de animes de cada plataforma (em vez de mangás), salvando contagem de episódios e status adequados (*Assistindo*, *Pretendo assistir*, *Repetindo*).
  - Filtro inteligente que oculta rastreadores exclusivos de mangá na aba de animes.
  - Compatibilidade e preservação total do **Perfil Yomotsu** (XP, títulos e insígnias).
- **Suporte Nativo a Animes Locais:**
  - Nova fonte dedicada para animes armazenados na pasta `localanime` do dispositivo.
  - Geração automática de miniaturas para episódios de vídeo locais e suporte à edição de capa personalizada da obra.
- **Refinamento da Transmissão Google Cast (Chromecast):**
  - Streaming aprimorado tanto para animes da web quanto arquivos locais pelo servidor proxy NanoHTTPD (suporte a HTTP Range Requests e rotação de portas sem conflito).
  - Seleção otimizada de faixas de áudio e legendas compatíveis com receptores Cast padrão.
- **Downloads de Novels:**
  - Espelhamento de capítulos baixados em texto limpo (`chapter.txt`) na pasta de downloads do Yomotsu.

🇺🇸 **News, Improvements & Fixes (English):**
- **Full Anime Tracking Support:**
  - Added native anime tracking for AniList, MyAnimeList, Kitsu, Shikimori, and Bangumi.
  - Searches and list updates now target anime entries, tracking episode progress and anime-specific statuses (*Watching*, *Plan to watch*, *Rewatching*).
  - Automatically hides manga-only trackers when inspecting anime entries.
  - Full compatibility and seamless synchronization with the **Yomotsu Profile**.
- **Local Anime Source:**
  - Dedicated source for local video series placed in the `localanime` directory.
  - Automatic episode thumbnail generation and support for custom series cover art.
- **Google Cast Improvements:**
  - Polished local and web media casting via internal NanoHTTPD proxy server.
  - Improved subtitle and audio track handling for standard Google Cast receivers.
- **Novel Downloads:**
  - Mirroring downloaded novel chapters into clean UTF-8 `chapter.txt` in the Yomotsu downloads directory.

## 0.21.4-Y3

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Transmissão Nativa via Google Cast (Chromecast):** Assista aos seus animes favoritos diretamente na Smart TV, Android TV ou Chromecast, sem necessidade de apps externos ou configurações complexas.
- **Servidor Proxy Local Anti-Bloqueio (`NanoHTTPD`):** Sistema inteligente em segundo plano que injeta automaticamente cabeçalhos restritivos (`Referer` e `User-Agent`) e reescreve segmentos HLS (m3u8), contornando erros como `403 Forbidden` nas extensões de vídeo.
- **Transmissão de Arquivos Locais:** Suporte completo à transmissão de episódios baixados na memória interna do aparelho com aceleração por *HTTP Range Requests*.
- **Painel de Controle Remoto Dedicado (`CastScreen`):** Interface moderna com controles de reprodução (Play, Pause, +/-10s), seleção de faixas de legendas e áudio, alternância de qualidade e visualização da capa do anime.
- **Fila Contínua de Episódios:** Transição automática para o próximo episódio diretamente na TV quando o atual chega ao fim, mantendo o player móvel pausado.
- **Sincronização de Minutagem:** Continuidade perfeita ao desconectar; o player do celular retoma a reprodução exatamente no segundo em que a TV parou.
- **Interface Polida:** Corrigido o indicador de carregamento persistente no botão de Cast, exibindo agora o glifo estático oficial do Chromecast.

🇺🇸 **News, Improvements & Fixes (English):**
- **Native Google Cast (Chromecast) Support:** Stream your favorite anime directly to any Smart TV, Android TV, or Chromecast device without requiring external media players or complex setup.
- **Built-in Anti-Hotlink Local Proxy Server (`NanoHTTPD`):** Seamless background proxying that injects required anti-leech headers (`Referer`, `User-Agent`) and rewrites HLS (m3u8) manifests on the fly, preventing `403 Forbidden` errors from online sources.
- **Local Storage Streaming:** Full support for casting downloaded episodes stored on your device via internal HTTP streaming with *Range Requests* support.
- **Dedicated Remote Control UI (`CastScreen`):** Clean and responsive interface featuring playback controls (Play, Pause, +/-10s seek), audio & subtitle track pickers, quality selector, and media artwork preview.
- **Seamless Playlist & Autoplay:** Automatically queues and streams the next episode directly to the remote receiver without audio/video playback bleeding onto the mobile device.
- **Playback Position Continuity:** Zero-loss progress synchronization; disconnecting the Cast session automatically resumes local playback on your phone at the exact second where the TV stopped.
- **Visual Polish:** Fixed an issue where the Cast button displayed an infinite purple spinner, now correctly showing the official static Chromecast icon.

## 0.21.4-Y2

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Remoção de Texto por IA (AOT-GAN):** Com a opção ativada, o texto original sobre a arte é apagado por uma rede neural que reconstrói o fundo, em vez de pintar uma caixa de cor chapada. Roda em processo isolado (`:inpaint`), baixa o modelo (~11 MB) na primeira vez com aviso e mostra o progresso na notificação. Se o modelo não estiver disponível, o aparelho não for compatível ou houver falhas seguidas, o app mantém a limpeza rápida por cor.
- **Qualidade do AOT-GAN:** Balões brancos fechados ficam de fora, linhas vizinhas ainda não traduzidas são protegidas, a máscara segue o contorno das letras e texto sobre fundo liso não passa pela rede. A tradução sobre a área reconstruída ganha contorno para continuar legível.
- **Correção de Lentidão:** Removida uma otimização de afinidade de CPU que prendia o processamento em um único núcleo em aparelhos com 1 núcleo prime. O serviço de remoção de texto agora roda com prioridade alta.
- **PaddleOCR em Tiras Longas de Webtoon:** Tiras compridas são fatiadas em janelas com sobreposição, em vez de espremidas num detector de 960 px. Linhas de balões que antes eram ignoradas agora são lidas. Confiança mínima ajustada de 0,50 para 0,40.
- **Balões Mais Bem Agrupados:** Linhas do mesmo balão são unidas mesmo perto do rabicho, a busca pelas paredes laterais é mais ampla e o tamanho da letra no ML Kit usa a mediana dos símbolos.
- **Falas Sem Sobreposição:** Traduções no mesmo balão ou muito próximas não se sobrepõem mais, e uma tradução não cobre o texto vizinho ainda não traduzido.
- **Balões com Degradê ou Aura:** Balões de habilidade e efeitos não recebem mais retângulo chapado, e a limpeza respeita melhor as bordas ovais.
- **Tradução Mais Confiável (Gemini/OpenRouter):** Proteção contra deslocamento de falas quando a IA funde duas linhas num único item; essas linhas são refeitas em vez de bagunçar o restante da página.
- **Glossário Inteligente por Obra (IA + Filtro Automático por Gênero + 529 Termos):** **✨ Gerar com IA** cria personagens protegidos, títulos, técnicas e lugares exclusivos da obra com Gemini/OpenRouter, e **🎯 Termos da Obra** filtra offline, pelo título, gêneros e sinopse, apenas os pacotes compatíveis. Também há as predefinições **Termos Manhwa** (293 termos) e **Termos Mangá** (236 termos), aplicadas com um toque no leitor.
- **Filtro Anti-Marcas d'Água e Créditos de Scanlation:** Bloqueio automático de links, créditos de staff e marcas de fim de capítulo, preservando a arte original.
- **Hifenização Automática em Balões Estreitos:** Quebra silábica em português no leitor, mantendo a fonte legível em balões verticais.
- **PaddleOCR Multilíngue:** Preparação para reconhecimento em coreano, japonês e outros idiomas com modelos carregados sob demanda.
- **Gemini 1.5 Flash como Modelo Inicial:** Qualquer modelo que você já tenha configurado continua sendo respeitado.
- **Identidade Visual:** Ícone oficial e adaptativo do Yomotsu em todas as densidades, e o título "Detector DBNet" perdeu o sufixo "(experimental)".

🇺🇸 **News, Improvements & Fixes (English):**
- **AI Text Removal (AOT-GAN):** When enabled, source text over artwork is erased by a neural network that reconstructs the background instead of painting a flat-color box. It runs in an isolated `:inpaint` process, downloads its model (~11 MB) on first use with a notice, and reports progress in the notification. If the model is unavailable, the device is unsupported, or pages fail repeatedly, the app keeps the fast color-based cleanup.
- **AOT-GAN Quality:** Closed white balloons are skipped, untranslated neighboring lines are protected, masks follow glyph outlines, and text on flat backgrounds bypasses the network. Translations drawn over a reconstructed area get an outline to stay legible.
- **Slowdown Fixed:** Removed a CPU-affinity optimization that pinned processing to a single core on SoCs with one prime core. The text-removal service now runs with high priority.
- **PaddleOCR on Tall Webtoon Strips:** Long strips are sliced into overlapping tiles instead of being squeezed through a 960 px detector input. Balloon lines that were previously missed are now read. Minimum confidence lowered from 0.50 to 0.40.
- **Better Balloon Grouping:** Lines of the same balloon are merged even near the tail, balloon-edge scanning reaches farther, and ML Kit glyph size now uses the median symbol.
- **No More Overlapping Dialogue:** Translations in the same or adjacent balloons no longer overlap, and a translation no longer covers neighboring untranslated text.
- **Gradient and Aura Balloons:** Skill bubbles and effect balloons no longer receive flat opaque fills, and cleanup follows rounded balloon contours more closely.
- **More Reliable Translation (Gemini/OpenRouter):** Protection against dialogue index shifting when the model merges two lines into one item; those lines are retried instead of misaligning the rest of the page.
- **Smart Per-Series Glossary (AI + Genre Filter + 529 Terms):** **✨ Generate with AI** creates protected character names, titles, techniques and places unique to the series using Gemini/OpenRouter, and **🎯 Work Terms** filters offline, by title, genres and synopsis, only the matching packs. **Manhwa Terms** (293) and **Manga Terms** (236) presets are available with one tap in the reader.
- **Anti-Watermark and Scanlation Credit Filter:** Automatically skips links, staff credits and chapter-end markers while preserving the original art.
- **Automatic Hyphenation for Narrow Bubbles:** Native Portuguese word hyphenation in the reader keeps fonts legible in tall balloons.
- **Multilingual PaddleOCR:** Groundwork for Korean, Japanese and other languages with on-demand model loading.
- **Gemini 1.5 Flash as Initial Model:** Any model you have already configured is still respected.
- **Branding:** Official adaptive Yomotsu icon at all densities, and the "DBNet Detector" title no longer carries the "(experimental)" suffix.

## 0.21.3-Y1

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Backup e Restauração de Extensões Privadas e Plugins:** O sistema de backup (.tachibk) agora empacota e restaura automaticamente todas as extensões privadas de anime (.ext) e plugins de light novel (.js/.json), sem necessidade de reinstalação manual.
- **Suporte Oficial e Completo a Players Externos (VLC, MPV, MX Player):** Roteamento nativo e inteligente da reprodução de vídeos para reprodutores externos com sincronização bidirecional de posição assistida, progresso e conclusão no histórico do Yomotsu.
- **Detecção Robusta de Players no Android 11+:** Adicionadas regras explícitas de visibilidade de pacotes (<queries>) e resolução direta de aplicativos de mídia instalados, além de contingência (fallback) automática para o seletor nativo do Android.
- **50 Molduras de Avatar por Nível de Perfil:** Sistema de customização de avatar expandido para 50 níveis progressivos de molduras (do Nível 1 ao 1000) com distinções visuais graduais por raridade.
- **Suporte Completo a Formato de Horário (12h / 24h):** Configuração dedicada em Aparência para alternar a exibição de horários nos modos 12 horas (AM/PM), 24 horas ou alinhados ao padrão do sistema.
- **Estabilidade no Carregamento de Capas e Manhwas:** Restauração do motor base estável de carregamento de imagens e interceptadores de rede, sanando a lentidão e travamentos na exibição de capas e páginas.
- **Aprimoramentos no Leitor de Novels:** Estabilização do mecanismo de Leitura em Voz Alta (TTS) e otimização na troca contínua de capítulos.
- **Fila de Downloads e Extensões:** Correção de inconsistências na fila de downloads em segundo plano e validação segura de repositórios.

🇺🇸 **News, Improvements & Fixes (English):**
- **Automated Backup & Restore for Private Extensions and Plugins:** The backup system (.tachibk) now natively packages and restores installed private anime extensions (.ext) and novel plugins (.js/.json), eliminating manual reinstalls.
- **Full External Video Player Integration (VLC, MPV, MX Player):** Seamlessly route video playback to external players with full bi-directional progress and watch history synchronization.
- **Android 11+ Media Player Discovery & Fallback:** Declared explicit package visibility queries (<queries>) to reliably detect third-party players, paired with an automatic fallback to the native system app chooser.
- **50 Avatar Border Progression Tiers:** Expanded profile avatar customization with 50 progressive border tiers (scaling from Level 1 to 1000) reflecting user milestones.
- **Configurable 12h / 24h Time Format:** Added appearance preference to customize timestamps in 12-hour (AM/PM), 24-hour, or system-aligned display.
- **Cover Art & Manhwa Reader Loading Stability:** Restored the core stable baseline for image decoders and network interceptors, resolving slow cover loading and reader stuttering.
- **Novel Reader Engine Polish:** Enhanced Text-to-Speech (TTS) lifecycle stability and seamless chapter transition performance.
- **Download Queue & Extension Fixes:** Fixed background download queue stalling and stabilized repository synchronizations.

## 0.21.0-Y4

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Exportador de Light Novels para EPUB (.epub):** Exporte qualquer Light Novel baixada diretamente para um arquivo `.epub` padronizado e já traduzido em Português (compatível com ReadEra, Google Play Livros, Kindle e Moon+ Reader) pelo menu da obra ou dentro das configurações do leitor.
- **Downloads de Novels na Pasta Oficial do Yomotsu:** Os capítulos baixados e os livros `.epub` exportados de Novels agora são salvos diretamente dentro da pasta oficial `downloads/` do Yomotsu (organizados por Fonte > Obra > Capítulo), mantendo apenas a versão traduzida de forma limpa e compacta.
- **Motores e Modelos de Tradução Independentes (Mangá vs. Novel):** Adicionada configuração de modelo de IA (`Gemini` / `OpenRouter`) exclusiva para Novels, permitindo usar modelos diferentes no Mangá e na Novel sem que um altere o outro, além de suporte ao motor **DeepL** e aplicação automática do **Glossário da Obra** nas traduções de Novels.
- **Tipografia Avançada e Novos Controles no Leitor de Novels:** Adicionados controles de família de fonte (Sem Serifa, Serifa e Monoespaçada), espaçamento de linha, margens laterais, texto justificado, rolagem pelos botões de volume, renderização de ilustrações inline nos capítulos, Timer de Sono e avanço automático de capítulos na narração.
- **Compatibilidade Expandida de Plugins de Novel (LNReader):** Motor QuickJS aprimorado com suporte completo a seletores DOM (`cheerio`), criptografia `CryptoJS` AES-GCM/CBC, `urlencode` e cookies de WebView/Cloudflare.
- **Player de Anime Turbinado (AniSkip, Segurar para 2x e Capítulos):** Integração nativa com **AniSkip** (botões para pular Abertura/Encerramento), gesto de segurar na tela para velocidade **2x**, barra de progresso com capítulos do vídeo e indicador de buffer, botão de **Pular Introdução (+85s)**, lista rápida de episódios dentro do player e seletor de qualidade ao baixar ou assistir.
- **Miniaturas, Sinopses e Selo Filler nos Episódios de Anime:** A lista de episódios agora exibe a miniatura (thumbnail 16:9), o selo **FILLER** e a sinopse expansível de cada episódio quando fornecidos pela extensão.
- **Capa Panorâmica na Tela da Obra:** Toque e segure sobre a capa da obra (ou ative nas configurações de Aparência) para alternar para o modo **Capa Panorâmica**, que preenche todo o quadro superior de ponta a ponta sem cortar a arte.
- **Melhorias no Leitor e Tradutor de Mangás:** Divisão automática de páginas duplas largas (Double-Page Split), toque duplo com zoom focado no ponto tocado, pré-carregamento inteligente de páginas no modo Pager e limpeza das bordas do Inpainter para eliminar linhas brancas em fundos escuros.

🇺🇸 **News, Improvements & Fixes (English):**
- **Light Novel EPUB Exporter (.epub):** Export any downloaded Light Novel directly into a standardized, translated `.epub` book (compatible with ReadEra, Google Play Books, Kindle, and Moon+ Reader) from the series toolbar or reader settings.
- **Novel Downloads in Official Yomotsu Folder:** Downloaded novel chapters and exported `.epub` books are now saved directly inside Yomotsu's official `downloads/` directory (`Source > Series > Chapter`), keeping only the translated version in a clean, compact structure.
- **Independent Translation Engines & AI Models (Manga vs. Novel):** Added a dedicated LLM model setting (`Gemini` / `OpenRouter`) specifically for Novels so Manga and Novel models never overwrite each other, alongside **DeepL** engine support and automatic **Series Glossary** enforcement in Novel translations.
- **Advanced Typography & Controls in Novel Reader:** Added custom font family selection (Sans-Serif, Serif, Monospace), line height, side margins, text justification, volume-button scrolling, inline chapter illustrations, Sleep Timer, and automatic chapter advance during narration.
- **Expanded Novel Plugin Compatibility (LNReader):** Upgraded QuickJS runtime with full DOM traversal (`cheerio`), `CryptoJS` AES-GCM/CBC decryption, `urlencode`, and WebView/Cloudflare cookie synchronization.
- **Upgraded Anime Player (AniSkip, Hold-for-2x & Video Chapters):** Native **AniSkip** integration (Skip OP/ED buttons), long-press gesture for **2x speed** boost, seekbar with video chapter markers and buffer progress, **+85s Intro Skip**, in-player episode switcher dialog, and stream quality selector for both streaming and downloads.
- **Anime Episode Thumbnails, Summaries & Filler Badges:** Episode lists now render 16:9 episode preview thumbnails, **FILLER** badges, and expandable episode summaries when provided by the source.
- **Panorama Cover Mode:** Long-press the series cover in the details screen (or toggle in Appearance settings) to switch to **Panorama Cover** mode, stretching edge-to-edge without cropping top or bottom artwork.
- **Manga Reader & Translator Enhancements:** Added automatic double-page split for wide scans, focal-point double-tap zoom, smart 3-page preloading in Pager mode, and Inpainter edge clamping to eliminate white border artifacts on dark pages.

## 0.21.0-Y3

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Novo Editor Manual de Balões & Toque Direto:** Toque simples sobre qualquer balão traduzido no leitor para abrir o editor e ajustar o texto na hora.
- **Redimensionamento Fino do Balão:** Adicionados controles de `+` e `-` para expandir ou encolher a largura e altura do balão, garantindo encaixe perfeito do texto.
- **Cor de Fundo Personalizável:** Escolha entre fundo Branco, Preto ou Transparente para cobrir 100% o texto original em qualquer cena.
- **Exclusão Rápida de Balões:** Botão de lixeira no editor para remover facilmente qualquer detecção desnecessária.
- **Visualização do Texto Original:** Exibição do texto original em inglês detectado pelo OCR no topo do diálogo para referência durante a edição.
- **Suporte Aprimorado para Webtoon/Manhwa:** Coordenadas de toque perfeitamente calibradas para leitura contínua vertical e modo página.
- **Prevenção de Cortes por Limite de Tokens:** O envio de páginas para a IA agora é fatiado em lotes otimizados, evitando que capítulos longos fiquem cortados pela metade ou com balões sem traduzir.
- **Filtro de Idiomas das Extensões:** Corrigida a duplicidade na lista de idiomas, separando claramente Português (Brasil) de Português (Portugal).
- **Armazenamento Seguro de Traduções:** Corrigido erro de parsing JSON ao salvar balões manuais em capítulos recém-baixados.

🇺🇸 **News, Improvements & Fixes (English):**
- **Complete Manual Balloon Editor & Tap-to-Edit:** Tap directly on any translated speech bubble in the reader to open the editor dialog immediately.
- **Fine-Grained Balloon Resizing:** Added `+` and `-` controls to adjust balloon width and height for a perfect text fit.
- **Custom Background Colors:** Select between White, Black, or Transparent backgrounds to cleanly mask original text in any scene.
- **Delete Unwanted Balloons:** Dedicated trash bin action in the editor to quickly remove misplaced detections.
- **Original Text Preview:** Displays OCR-detected original text at the top of the editor dialog for quick reference.
- **Full Webtoon/Manhwa Viewer Support:** Touch coordinates and hitboxes are now precisely mapped across both vertical strip and paged reader modes.
- **Token Truncation Prevention:** Comic pages are now processed in optimized batches to prevent long chapters from hitting LLM token limits and cutting off translations.
- **Language Filter Localization:** Fixed duplicate language entries in extension filters, correctly distinguishing Portuguese (Brazil) from Portuguese (Portugal).
- **Translation Storage Fix:** Resolved JSON parsing error when saving manual translations on newly downloaded chapters.


## 0.21.0-Y2

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Prompt de IA Abrasileirado para Quadrinhos:** Novo sistema de tradução com IA adaptado especificamente para português brasileiro (pt-BR). O prompt sintetiza e condensa diálogos usando linguagem coloquial, contrações e expressões naturais de quadrinhos e mangás brasileiros (como *tá*, *pra*, *cara*, *bora*), garantindo que as falas caibam perfeitamente dentro dos balões de fala sem transbordar.
- **Preservação de Arte e Contornos de Balões:** Refinamento completo da geometria de limpeza do leitor. O apagador atua exclusivamente linha por linha com bordas arredondadas e suaves, eliminando qualquer risco de caixas brancas cobrirem o desenho, o cabelo dos personagens ou os contornos dos balões.
- **Detecção de Balões de Grito e Formatos Irregulares:** O analisador de balões agora conta com amostragem direta de luminância interna, identificando com precisão balões pontiagudos de ação/grito que antes eram ignorados pelo OCR.
- **Recuperação Precisa de Diálogos:** Ajustadas as regras de validação para recuperar frases curtas, diálogos pontuados e balões próximos, evitando que falas legítimas sejam descartadas como onomatopeias ou ruídos.

🇺🇸 **News, Improvements & Fixes (English):**
- **Brazilian Portuguese Comic AI Prompt:** Introduced a specialized colloquial pt-BR translation prompt for LLM translators. Condenses dialogues using natural Brazilian phrasing, idioms, and contractions to ensure translated text fits comfortably inside manga and comic speech bubbles.
- **Art & Balloon Contour Preservation:** Complete overhaul of reader text cleanup geometry. The eraser operates strictly on a line-by-line basis with soft rounded corners matching balloon curvature, preventing white rectangular patches from erasing character art, hair, or balloon borders.
- **Shout & Jagged Bubble Detection:** Speech bubble analyzer upgraded with interior luminance sampling, reliably recognizing jagged, spiky shout bubbles that previously failed detection.
- **Enhanced Dialogue Recovery:** Fine-tuned heuristic gates to capture short sentences, punctuated lines, and tightly grouped speech blocks, preventing valid dialogue from being misidentified as sound effects.


## 0.21.0-Y1

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Migração Completa para Novels:** O sistema de migração agora detecta, lista e permite buscar diretamente em todas as fontes e extensões de Novels instaladas, incluindo a exibição correta dos seus ícones.
- **Sistema de Raridades de Títulos RPG:** Os títulos de perfil agora possuem categorias de raridade (*Comum*, *Raro*, *Épico*, *Lendário*, *Mítico* e *Divino*) com filtros dinâmicos e cores temáticas.
- **Novo Diálogo Compacto de Títulos:** Interface de seleção de títulos redesenhada, compacta e quadrada, com filtros diretos por raridade e prévia de títulos bloqueados exibindo o nível necessário para desbloquear.
- **Internacionalização Bilíngue (PT-BR / EN):** Todos os 101 títulos RPG e suas raridades possuem tradução oficial para inglês e português.
- **Novo Rastreador Comick:** Suporte nativo ao rastreador Comick integrado ao ecossistema de rastreamento de obras.
- **Confirmação ao Desfavoritar:** Nova opção de confirmação ao remover obras dos favoritos para evitar remoções acidentais da biblioteca.
- **Novo Indicador Wavy de Downloads:** Indicador moderno com barra ondulada do Material 3 nos downloads em andamento.
- **Otimizações no Leitor e Downloader:** Cache de páginas aprimorado para carregamento mais ágil, menor uso de memória RAM e melhor gestão de disco.
- **Novas Opções de Controle:** Opção para economizar dados móveis no leitor e controle de hash de capítulos em disco.
- 💡 **Dica de Configurações:**
  - Em **Mais > Configurações > Leitor**, ative *"Carregar com antecedência apenas por Wi-Fi"* para economizar seus dados móveis.
  - Em **Mais > Configurações > Avançado**, você pode alternar *"Ativar hash do nome do capítulo"* para acelerar a indexação de downloads.

🇺🇸 **News, Improvements & Fixes (English):**
- **Full Novel Migration Support:** Migration system now discovers and allows searching across all installed novel extensions and sources, with accurate plugin icon rendering.
- **RPG Title Rarity System:** Profile titles now feature distinct rarity tiers (*Common*, *Rare*, *Epic*, *Legendary*, *Mythic*, and *Divine*) with dynamic filter chips.
- **Compact Titles Modal:** Redesigned square modal with clean layout, quick rarity navigation, and locked titles preview displaying required unlock levels.
- **Bilingual Localization (PT-BR / EN):** All 101 RPG titles and their rarities fully translated to English and Portuguese.
- **New Comick Tracker:** Native Comick tracker integration into the app tracking ecosystem.
- **Confirm Unfavorite:** Added confirmation prompt when removing entries from library favorites.
- **Material 3 Wavy Download Indicator:** Modern wavy progress indicator for active downloads.
- **Reader & Downloader Optimizations:** Enhanced page cache for faster loading, lower memory overhead, and improved disk performance.
- **New Control Settings:** Option to save mobile data while reading and storage chapter hash toggling.
- 💡 **Settings Tip:**
  - Under **More > Settings > Reader**, toggle *"Load ahead only over Wi-Fi"* to save cellular mobile data.
  - Under **More > Settings > Advanced**, you can toggle *"Enable chapter name hash"* for faster download indexing.


## 0.20.4-Y43.1

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Sistema de RPG Rebalanceado:** O Nível Máximo foi elevado de 500 para **1000**! Mais de 50 novos Títulos Épicos e Celestiais foram adicionados (incluindo *Leitor Onisciente*, *Aquele que Tudo Controla*, *Deus Supremo*). O ganho de XP foi ajustado: Ler (150 XP), Assistir (200 XP) e Baixar (50 XP)! *(💡 Dica: Ler/Assistir algo que já está baixado acumula os bônus!)*
- **Perfil Estiloso:** O seu nome de usuário na tela de perfil agora adota automaticamente as cores do título de RPG que você estiver usando!
- **Recompensa do Nível 1000:** Adicionado o gradiente definitivo em Preto e Branco para a verdadeira divindade que atingir o inalcançável Nível 1000.
- **Melhorias nas Novels:** As abas de estatísticas e o filtro de conquistas para Novels, bem como as categorias na Biblioteca, agora ficam fixas e sempre visíveis, mesmo que a sua biblioteca de Novels ainda esteja vazia.

🇺🇸 **News, Improvements & Fixes (English):**
- **RPG System Rebalanced:** Max Level has been raised from 500 to **1000**! Over 50 new Epic and Celestial Titles have been added (including *Omniscient Reader*, *Supreme God*). Base XP adjusted: Read (150 XP), Watch (200 XP), Download (50 XP)! *(💡 Tip: Reading/Watching downloaded content stacks the bonuses!)*
- **Stylish Profile:** Your username on the profile screen now automatically matches the gradient colors of your currently equipped RPG Title!
- **Level 1000 Reward:** Added the ultimate Black and White gradient for the true deity who reaches the unreachable Level 1000.
- **Novel UI Improvements:** Novel stats and achievement filters, as well as Library categories, are now permanently visible, even if your Novel library is empty.


##


## 0.20.4-Y43

🇧🇷 **Novidades, Melhorias e Correções (Português):**
- **Separação Nativa de Extensões:** Todo o sistema de extensões foi reescrito. Agora extensões de Animes, Mangás e Novels não entram mais em conflito de atualizações e possuem identificações separadas.
- **Opção de Qualidade Melhorada no Player:** O reprodutor de animes agora exibe as faixas de resoluções nativas (como 1080p, 720p) contidas no vídeo original. Elas aparecem perfeitamente integradas no visual oficial, no formato curto, na tela de Qualidades do Player.
- **Preparação para Filtro de Categorias:** Começamos a preparar as telas do aplicativo para filtrar corretamente as opções dependendo se a obra é anime, mangá ou novel, garantindo que tudo fique organizado na sua respectiva categoria.
- **Correções do Sistema:** Código limpo, erros de formatação de ações automáticas corrigidos, e melhor compatibilidade com as extensões originais do Aniyomi para que tudo rode de maneira mais leve e estável.

🇺🇸 **News, Improvements & Fixes (English):**
- **Native Extension Separation:** The entire extension system has been rewritten. Anime, Manga, and Novel extensions no longer conflict during updates and have properly separated identities.
- **Improved Player Quality Selection:** The anime player now reads and displays native video resolution tracks (such as 1080p, 720p) directly from the stream. These are perfectly integrated into the official UI with simplified names in the Quality Sheet.
- **Smart Categorization UI (WIP):** We've started laying the groundwork for library dialogs to properly filter categories depending on the media type (anime, manga, or novel) so things stay organized in their respective boundaries.
- **System Fixes:** Cleaned up code formatting, fixed automated action build errors, and improved compatibility with original Aniyomi extensions for a smoother and more stable experience.

## 0.20.4-Y42

🇧🇷 **Novidades e Correções (Português):**
- **Migração de Animes e Novels Independente:** Corrigido o erro crítico onde a tela de migração misturava as extensões. Agora o aplicativo filtra corretamente e exibe apenas extensões de animes na migração de animes, e extensões de mangás na migração de mangás (tanto na tela de seleção inicial quanto na tela de destino).
- **Navegação Inteligente no Explorar:** A aba "Explorar" agora altera seu título de forma dinâmica (ex: "Explorar Animes" ou "Explorar Mangás") dependendo da mídia selecionada no menu principal. As sub-abas também foram renomeadas e padronizadas para melhor usabilidade.
- **Correção no Carregamento de Fontes de Anime:** Ajuste no motor interno que impedia o reconhecimento de fontes de animes e novels como fontes online nativas. Isso resolve listas vazias e estabiliza o cache de downloads e migração.
- 💡 **Dica:** Para alternar entre as telas de Mangás, Animes e Novels, basta tocar no símbolo/ícone localizado no canto superior esquerdo do aplicativo!

🇺🇸 **Highlights & Fixes (English):**
- **Independent Anime & Novel Migration:** Fixed a critical bug where the migration screen mixed extensions. The app now correctly filters and displays only anime extensions for anime migration, and manga extensions for manga migration (both in the source selection and target selection screens).
- **Smart Explore Navigation:** The "Explore" tab now dynamically updates its title (e.g., "Explore Anime" or "Explore Manga") based on the media selected in the main menu. Sub-tabs were also unified and standardized for a smoother experience.
- **Anime Source Loading Fix:** Fixed an internal engine issue that prevented anime and novel sources from being recognized as native online sources. This resolves empty lists and stabilizes the download cache and migration target features.
- 💡 **Tip:** To switch between Manga, Anime, and Novel screens, simply tap the symbol/icon located in the top-left corner of the app!

## 0.20.4-Y41

🇧🇷 **Novidades e Aprimoramentos (Português):**
- **Suporte Nativo a Animes (Player MPV Integrado):** O Yomotsu agora é uma central completa de mangás, novels e animes! Assista a episódios com o reprodutor nativo MPV de alto desempenho com aceleração por hardware, suporte a múltiplas qualidades de vídeo, faixas de áudio e legendas.
- **Gerenciador de Downloads de Animes:** Baixe episódios completos diretamente pelo aplicativo para assistir offline onde estiver, com controle dedicado de fila e notificações de progresso.
- **Extensões de Animes Privadas:** Aba exclusiva de Fontes e Extensões para Animes no Explorar (base Anikku/Aniyomi), com instalação interna e privada sem necessidade de permissões perigosas no Android.
- **Perfil Yomotsu Repaginado e Melhorado:**
  - **20 Novos Avatares de Personagens de Animes:** Galeria de fotos de perfil com retratos oficiais em alta resolução (512x512) perfeitamente enquadrados para círculos (Sung Jin-woo, Gojo, Sukuna, Luffy, Zoro, Tanjiro, Nezuko, Naruto, Ichigo, Saitama, Eren, Levi, Frieren, Anya, Killua, Goku, Guts, Rimuru, Megumin, Alucard e Yomotsu Original).
  - **20 Banners Exclusivos (12 Cenários Autênticos + 8 Gradientes):** 12 paisagens cinematográficas de anime fiéis e de tirar o fôlego (Santuário Malevolente de Sukuna, Castelo Infinito de Demon Slayer, Thousand Sunny em mar aberto, Vale do Fim com as estátuas colossais, Vila da Folha com os rostos dos Hokages, Cometa Tiamat de Your Name, Céu de Tóquio, Portão das Sombras de Solo Leveling, Colina das Flores de Frieren, Muralha de Shinganshina, Trilhos no Mar de Chihiro e Jardim Secreto de Howl), além de 8 gradientes abstratos minimalistas.
  - **Bordas Dinâmicas de Rank:** Molduras de avatar exclusivas, incluindo o Rank Dinâmico que evolui e reflete a cor da sua patente e nível de leitura no Yomotsu.
  - **Métricas Completas de Leitura e Trackers:** Painel com estatísticas de capítulos lidos, episódios assistidos, tempo total dedicado (lendo e assistindo), mangás e animes salvos offline, obras concluídas e integração com serviços de rastreamento (AniList, MyAnimeList, Kitsu, etc.) exibindo itens monitorados e nota média universal (0-10 estrelas).
  - **42 Conquistas de Anime:** Desafios e conquistas temáticas exclusivas para desbloquear enquanto você consome seus mangás, novels e animes favoritos.
- **Internacionalização e Estabilidade:** Localização completa em Português do Brasil, Inglês e Espanhol, total compatibilidade com Android 15 e correções de inicialização e bibliotecas nativas C++.

🇺🇸 **Highlights & Improvements (English):**
- **Native Anime Support (Integrated MPV Player):** Yomotsu is now an all-in-one hub for manga, light novels, and anime! Watch episodes with high-performance MPV hardware acceleration, video quality selectors, multiple audio tracks, and subtitles.
- **Anime Download Manager:** Download full episodes directly within the app for offline viewing anywhere, featuring dedicated queue controls and background progress notifications.
- **Private Anime Extensions:** Dedicated Anime Sources and Extensions tab in Explore (powered by Anikku/Aniyomi ecosystem), featuring private internal installation without requiring invasive Android package installer permissions.
- **Revamped & Enhanced Yomotsu Profile:**
  - **20 New Anime Character Avatars:** High-definition character portraits (512x512) framed perfectly for circular profile pictures (Sung Jin-woo, Gojo, Sukuna, Luffy, Zoro, Tanjiro, Nezuko, Naruto, Ichigo, Saitama, Eren, Levi, Frieren, Anya, Killua, Goku, Guts, Rimuru, Megumin, Alucard, and Yomotsu Original).
  - **20 Exclusive Banners (12 Authentic Anime Landscapes + 8 Gradients):** 12 breathtaking widescreen anime landscapes (Sukuna's Malevolent Shrine, Demon Slayer's Infinity Castle, Thousand Sunny sailing the grand ocean, Valley of the End monumental statues, Hidden Leaf Village Hokage rock, Your Name's Tiamat Comet, Tokyo Sky, Solo Leveling's Shadow Gate, Frieren's Flower Hill, Wall Maria Shinganshina, Spirited Away Sea Train, and Howl's Secret Garden), alongside 8 minimalist high-contrast gradients.
  - **Dynamic Rank Borders:** Exclusive avatar borders, including a Dynamic Rank border that automatically shifts colors reflecting your current reading rank and progression in Yomotsu.
  - **Full Reading Metrics & Tracker Integration:** Comprehensive profile dashboard showing chapters read, episodes watched, total time spent reading & watching, offline downloaded titles, completed library entries, and full tracker sync (AniList, MyAnimeList, Kitsu, etc.) with tracked title counts and universal average score (0-10 stars).
  - **42 Anime Achievements:** Themed challenges and achievements to unlock as you read manga/novels and watch anime.
- **Localization & Stability:** Full multilingual localization across Brazilian Portuguese, English, and Spanish, Android 15 compatibility enhancements, and native C++ runtime fixes.

## 0.20.4-Y40

🇧🇷 **Novidades e Aprimoramentos (Português):**
- **Narração Neural de Novels (Edge TTS Instantâneo):** Adicionada narração com vozes neurais ultra-realistas (Francisca, Thalita e Antonio). Inclui inicialização instantânea da fala em menos de meio segundo, reprodução contínua em segundo plano (com tela apagada) e seletor rápido de voz e velocidade diretamente no leitor.
- **Limpeza Inteligente de Narração:** O sanitizador de texto remove automaticamente notas de tradução (`[NT: ...]`), divisores decorativos e símbolos repetidos para uma leitura fluida e natural.
- **Inpainting Neural de Alta Precisão (AOT-GAN):** Integração do motor AOT-GAN com aceleração nativa via NCNN C++, permitindo reconstrução de fundo sem rebarbas ou borrões em páginas de mangás e manhwas.
- **Tradução Mais Rápida e Resiliente:** Processamento assíncrono em pipeline para capítulos longos, reparo automático de respostas JSON de LLMs e correção pós-edição para português do Brasil em traduções via Gemini e OpenRouter.

🇺🇸 **Highlights & Improvements (English):**
- **Neural Novel Narration (Instant Edge TTS):** Added ultra-realistic studio voices (Francisca, Thalita, and Antonio) with sub-second instant speech start, seamless background playback with screen off, and a quick voice/speed selector in the novel reader bar.
- **Smart Speech Sanitizer:** Automatically filters translator notes (`[NT: ...]`), decorative dividers, and repeated punctuation marks for an uninterrupted storytelling experience.
- **High-Precision Neural Inpainting (AOT-GAN):** Integrated offline AOT-GAN neural reconstruction powered by native NCNN C++, delivering clean background restores behind erased speech bubbles without artifacts.
- **Faster, Resilient Translation:** Async pipeline dispatch for long chapters, automated LLM JSON syntax repair, and natural Brazilian Portuguese post-editing for Gemini and OpenRouter engines.

## 0.20.4-Y39

🇧🇷 **Novidades e Correções (Português):**
- **Tradução em Lotes Inteligentes (OpenRouter):** Para evitar congelamentos e erros de tempo limite (timeout) em capítulos gigantes, o OpenRouter agora processa o capítulo traduzindo em lotes rápidos de 10 páginas.
- **Encaixe Perfeito de Texto:** A hifenização automática (quebra de sílabas) foi ativada e a IA recebeu regras rígidas de concisão. Textos longos agora cabem melhor nos balões e usam fontes muito maiores e agradáveis de ler.
- **Limpeza de Balões Definitiva:** Aumentamos milimetricamente a margem da borracha de limpeza. Agora o aplicativo engole as últimas sombras do inglês sem morder as bordas dos balões.
- **Fim da Mescla de Balões Separados:** O agrupador do PaddleOCR foi ajustado para parar de "colar" textos de balões diferentes. As frases não vão mais aparecer vazando no espaço vazio entre dois balões.
- **Leitor de Novels Turbo & Cache:** A tradução das Novels (via Google Translate) agora agrupa blocos de 3.000 letras por vez (eliminando lentidão) e salva offline no celular! Fechar e abrir o app depois terá carregamento instantâneo.
- **Novels agora geram Histórico e Tracking:** O Leitor de Novels agora salva a leitura no "Continuar Lendo" e sincroniza o seu progresso automaticamente com o MyAnimeList/Anilist!
- **Leitor de Novel Preciso:** Corrigido o bug do Scroll Infinito. O capítulo seguinte só será marcado como lido quando seu título realmente chegar no topo da tela.

🇺🇸 **New Features & Fixes (English):**
- **Smart Batch Translation (OpenRouter):** To prevent freezing and timeout errors on massive chapters, OpenRouter now translates chapters in lightning-fast 10-page batches.
- **Perfect Text Fitting:** Auto-hyphenation is now enabled, and the AI was strictly prompted for conciseness. Long translated texts now fit beautifully into speech bubbles using much larger, readable fonts.
- **Definitive Bubble Cleanup:** We slightly increased the eraser's padding margin. The app now swallows those last lingering shadows of original English text without chewing into the bubble borders.
- **No More Merged Bubbles:** The PaddleOCR grouper was tweaked so it no longer wrongly glues text from separate bubbles. Translated dialogue will no longer float weirdly in the empty space between bubbles.
- **Turbo Novel Reader & Offline Caching:** Novel translation (via Google Translate) now processes massive 3,000-character chunks at once (fixing sluggishness) and saves them to local storage! Reopening the app later will load the novel instantly offline.
- **Novel History & Tracking Integration:** The Novel Reader finally registers read chapters in your History tab and automatically syncs your progress with MyAnimeList/Anilist!
- **Precise Mark-as-Read for Novels:** Fixed the Infinite Scroll bug. The next chapter will only be marked as read when its title actually touches the top of the screen.

## 0.20.4-Y36
**🚀 Mega Atualização de Performance e Tradução:**
- **PaddleOCR Turbinado e Sem Fechamentos (Otimização de RAM):** O motor de leitura agora consome METADE da memória RAM! Ler páginas longas de Webtoons não vai mais fazer o aplicativo fechar sozinho "do nada". O PaddleOCR é oficialmente o Leitor definitivo do app.
- **Leitura Lisa como Manteiga (Otimização de Zoom):** Transferimos a renderização dos balões traduzidos para a Placa de Vídeo (GPU) do celular. Agora você pode dar zoom-in, rolar e navegar nas páginas sem o aplicativo dar aquelas engasgadas chatas.
- **Fim das Rebarbas em Inglês:** A máscara (borracha) de limpeza do app ficou mais inteligente. Ela agora usa dilatação dinâmica para "engolir" completamente as sujeirinhas e bordas do texto original que antes ficavam vazando por trás da tradução.
- **Diagnóstico Transparente:** Antes, se a IA se recusasse a traduzir por causa de linguagem pesada, o app apenas dizia "Resposta Inválida". Agora nós escancaramos o erro mostrando o texto exato do bloqueio, revelando a verdadeira causa da falha.
- **Reconexão Automática Blindada:** A internet oscilou ou o servidor engasgou? O Yomotsu agora possui um sistema de *Retrys* que tenta reconectar sozinho, garantindo que nenhum balão fique para trás.

**💡 Dica da Comunidade:**
- Para aproveitar o PaddleOCR ao máximo e ler conteúdos com ação pesada ou conteúdo sensível (+18) sem tomar bloqueio do Google, recomendamos alterar o Motor de Tradução para o **OpenRouter** e usar IAs sem filtros (como Llama 3.3 ou Qwen 2.5)!

## 0.20.4-Y35
**✨ Novos Recursos:**
- **Sistema de Insígnias Transparente:** Substituição dos antigos rótulos de texto opacos por insígnias minimalistas com fundo transparente. O design foi redesenhado para garantir total destaque às capas dos mangás.
- **Identificação Gráfica Inteligente:** Implementação de um novo sistema automático que exibe o ícone nativo da extensão em alta resolução, acompanhado dinamicamente da bandeira do idioma correspondente em Emoji. (Ativado por padrão para todos os usuários).
- **Expansão do Catálogo de Temas:** Lançamento de 5 novos perfis de cores exclusivos e minimalistas para a interface do aplicativo (Onyx, Neon, Twilight, Orchid, Autumn).

**🛠️ Correções e Aprimoramentos:**
- **Refinamento Visual:** Ajuste na tabela de cores e contraste dos temas clássicos do aplicativo, alinhando-os perfeitamente com a nova diretriz de design.
- **Preto AMOLED:** Fundo da tela de carregamento (Splash Screen) em modo noturno agora utiliza a cor preta absoluta (pixels desligados) para telas OLED.
- **Estabilidade:** Aprimoramento no carregamento da interface da biblioteca e correções relacionadas à busca de metadados de fontes.

## 0.20.4-Y34
- **Repaginada Minimalista:** Atualização visual completa focada em leveza e imersão.
- **Lineless UI:** Remoção das linhas separadoras (dividers) nos menus, painéis e configurações, oferecendo uma rolagem contínua e imersiva para o tema escuro.
- **Abas "Pílula":** As abas tradicionais da biblioteca e de categorias foram substituídas por um indicador oval moderno no estilo Material You, removendo as linhas sublinhadas.
- **Grid Otimizado:** Capas na biblioteca agora possuem bordas arredondadas (12.dp) e os crachás de capítulos novos ganharam formato suave, com maior respiro entre as obras.
- **Navegação Premium:** Remoção dos textos de categorias inativas na barra de navegação inferior.
- **Ícone Adaptável:** Fim do fundo branco no ícone do aplicativo! O ícone agora é 100% nativo e se adapta à tela inicial preenchendo a forma com o fundo escuro do próprio logo.

## 0.20.4-Y29
- Correção definitiva do backup manual gerando arquivo vazio (0B): o botão "Criar" agora salva o backup compactado (.tachibk completo) diretamente na pasta padrão do aplicativo (/Yomotsu/autobackup/), usando a mesma rota confiável do backup automático.
- Adicionado botão de pasta no topo para exportação opcional com suporte unificado a diretórios e documentos SAF.
- Validação tolerante a falhas que previne exclusão indevida de backups já gravados.

## 0.20.4-Y28
- Adicionada barra de busca e pesquisa por título no Gerenciador da Nuvem Telegram para localizar obras rapidamente.
- Corrigido o erro na criação de backup manual que gerava arquivos zerados (0B) em aparelhos Samsung e outras marcas devido a restrições de permissão do sistema (SAF).
- Gravação direta e descarga forçada de dados no armazenamento ao gerar backups.

## 0.20.4-Y27
- Sincronização inteligente não destrutiva da Nuvem do Telegram, removendo apenas capítulos efetivamente apagados no grupo.
- Eliminação de deadlock de índice e prevenção de vazamento de arquivos temporários de cache.

## 0.20.4-Y23
- Suporte oficial completo a Light Novels com motor QuickJS e plugins LNReader.
- Nova aba "Fontes LN" na tela Explorar para navegar, instalar e atualizar extensões de novel.
- Leitor exclusivo de novels com rolagem infinita contínua (estilo manhwa) e leitura imersiva.
- Temas de leitura personalizados para novels: Sistema, Claro, Sépia e Preto Puro (AMOLED), além de ajuste de tamanho de fonte e formatação limpa de texto.
- Tradução de capítulos de novel em tempo real com o motor Google Tradutor, totalmente independente da tradução de mangás e manhwas.
- Download de capítulos de novel para leitura offline integrado diretamente à tela de detalhes da obra.
- Retomada inteligente de leitura da novel exatamente no primeiro capítulo não lido e marcação de leitura automática conforme a rolagem.
- Interface limpa e refinada: as ferramentas de OCR e tradução de balões de imagens foram restritas exclusivamente a mangás e manhwas, deixando a experiência de leitura de novels fluida e natural.

## 0.20.4-Y19
- Adicionado o detector experimental DBNet como opção desativada por padrão para aparelhos ARM64 e textos em inglês.
- O fluxo híbrido usa o DBNet para detectar e agrupar linhas, o ML Kit para reconhecer a página inteira uma vez e a associação geométrica para formar regiões coerentes antes da tradução.
- A máscara DBNet limpa somente as regiões associadas e traduzidas, com recorte e refinamento para remover melhor o texto sem preencher áreas sólidas indevidas.
- Falhas, resultados inválidos ou associações ambíguas retornam a página inteira com segurança ao OCR selecionado, sem misturar resultados parciais.
- O detector roda em processo separado para proteger o leitor contra falhas nativas.
- O modelo DBNet de aproximadamente 153 MB permanece fora do APK, é validado por SHA-256 e só exibe o aviso de download quando algum arquivo realmente precisa ser baixado.

## 0.20.4-Y17
- Melhorado o encaixe das traduções dentro da região segura dos balões, incluindo formatos ovais e arredondados.
- Melhorada a separação entre balões vizinhos para evitar a união indevida e a sobreposição de falas.
- Corrigido o agrupamento de parágrafos com várias linhas e fragmentos curtos da mesma fala.
- Melhorada a limpeza do texto original, preservando os contornos dos balões e os desenhos ao redor.
- Corrigida a escolha da cor de limpeza que podia criar faixas pretas dentro de balões claros em páginas escuras.
- Ajuste automático do tamanho da fonte mais consistente, aproveitando o espaço útil de cada balão.
- Gemini com comunicação REST, limite de 30 segundos e mensagens de erro HTTP mais claras, sem repetição automática de requisições.

## 0.20.4-Y16
- Renovadas as opções de fonte da tradução, mantendo Anime Ace como padrão e com migração automática da opção antiga.
- Adicionado auto-scroll ajustável nos modos Webtoon e Vertical contínuo.
- Ao ativar o auto-scroll, os controles do leitor são ocultados automaticamente; ao tocar na tela, a rolagem é pausada e os controles podem voltar a aparecer normalmente.

## 0.20.4-Y16-test1
- Renovadas as opções de fonte da tradução, com Anime Ace como padrão e migração automática da opção antiga.
- Adicionado auto-scroll ajustável nos modos Webtoon e Vertical contínuo, pausado ao primeiro toque.
- A tela do mangá e as barras do leitor agora usam uma cor de destaque extraída da capa, sem alterar as páginas ou os balões traduzidos.

## 0.20.4-Y15
- Adicionada tradução automática configurável individualmente em cada obra.
- Adicionado botão para traduzir manualmente os capítulos já baixados.
- Adicionado motor de tradução reserva quando o principal não consegue concluir a tradução.
- Downloads e arquivos temporários da tradução não aparecem mais na Galeria do celular.

## 0.20.4-Y14
- Corrigidos espaços invisíveis que permaneciam entre trechos traduzidos pelo PaddleOCR.
- Frases completas separadas pelo OCR agora podem compartilhar o mesmo balão quando a geometria da imagem confirma que pertencem à mesma fala.
- Balões próximos continuam separados para evitar a união indevida de diálogos diferentes.

## 0.20.4-Y13.1
- PaddleOCR usa o modelo oficial inglês PP-OCRv5 mobile e agora limita o detector a uma resolução adequada para celular, acelerando bastante a tradução de capítulos.
- Falas de larguras parecidas continuam agrupadas internamente, com a ordem original restaurada antes da tradução.
- ML Kit, limpeza de balões, agrupamento, renderização, memória, cache, glossário e Google Tradutor permanecem iguais à Y13.

## 0.20.4-Y13
- Adicionado o PaddleOCR como alternativa ao ML Kit, mantendo o Google Tradutor, o cache, a memória e as opções existentes.
- Melhorado o agrupamento de linhas próximas de uma mesma fala no PaddleOCR.
- Removida a hifenização automática: as linhas agora quebram apenas entre palavras.
- A limpeza dos balões usa cantos arredondados para evitar abas brancas laterais.
- Corrigida a detecção de balões circulares grandes com pouco texto, comum em pensamentos e narrações; painéis largos continuam excluídos.

## 0.20.4-Y13-test8
- Corrigida a detecção de balões circulares grandes com pouco texto, comum em pensamentos e narrações.
- Painéis largos continuam fora da detecção para não receber tradução como se fossem balões.

## 0.20.4-Y13-test3
- PaddleOCR volta a reunir linhas próximas da mesma fala quando a primeira linha ainda não terminou a frase.
- O texto traduzido não recebe mais hifenização automática dentro dos balões.
- A limpeza de balões detectados usa cantos arredondados para evitar abas brancas laterais.

## 0.20.4-Y12
- O glossário agora aceita vários termos de uma vez e diferencia termos, nomes, títulos e técnicas.
- Nomes e outros itens protegidos são preservados também no ML Kit e no Google Tradutor.
- Correções manuais passam a ser aprendidas por obra e reaproveitadas nos capítulos seguintes.
- Glossário, memória e cache usam uma estrutura versionada, preparada para futura importação, exportação e backup.
- A tradução funciona em primeiro plano e mostra capítulo, página e etapa atual na notificação.
- Filas grandes continuam capítulo a capítulo, inclusive quando muitos downloads são solicitados de uma vez.
- A exportação experimental de CBZ traduzido foi removida; a tradução no leitor e o JSON editável continuam disponíveis.

## 0.20.4-Y11
- Reforçada a segurança da atualização por cima da Y10.1, preservando pacote e assinatura do aplicativo.
- Removido o último funding herdado do Mihon e isolado o atualizador nos canais do Yomotsu.
- Adicionados testes obrigatórios de regressão e validação da assinatura antes de disponibilizar novos APKs.
- Falas que claramente continuarem em inglês recebem uma segunda tentativa automática; se ainda falharem, o original permanece visível para correção manual.
- Traduções longas passam a usar um modo de encaixe seguro, com mais espaço útil e redução adicional da fonte somente quando necessário.

## 0.20.4-Y10
- Melhorada a detecção e a organização das falas para traduzir mais textos sem separar frases relacionadas.
- Ajustados o tamanho das páginas, o encaixe, a centralização e o tamanho das traduções nos balões.
- Adicionada edição por toque longo: traduções prontas podem ser corrigidas e textos restantes em inglês podem ser traduzidos manualmente.
- O texto original em inglês só é coberto depois que a tradução manual é salva.
- Corrigidos os botões Salvar e Retraduzir do editor e publicados os links de ajuda e privacidade.

## 0.20.4-Y9.1
- Adicionada uma margem interna segura para manter a tradução dentro dos balões arredondados.
- Reduzido o tamanho do texto quando necessário, sem cortar linhas que não cabem.
- Removida a hifenização automática que separava palavras no meio.
- Capítulos já traduzidos pela primeira Y9 recebem o encaixe seguro sem apagar a tradução.

## 0.20.4-Y9
- Limpeza ampliada e sem rotação para apagar melhor o texto original dos balões.
- Detecção do espaço claro ao redor do texto para aproveitar melhor o interior do balão.
- Tamanho, quebra de linha, alinhamento e centralização da tradução ajustados automaticamente.
- Compatibilidade mantida com capítulos traduzidos em versões anteriores.

## 0.20.4-Y8
- Adicionada continuidade entre os diálogos durante a tradução.
- Gemini e OpenRouter agora consideram o contexto das falas anteriores.
- Melhorada a consistência de nomes, termos e pronomes ao longo do capítulo.
- Cache e glossário continuam sendo respeitados durante a tradução contextual.

## 0.20.4-Y7
- Adicionado cache inteligente e persistente de traduções por obra e idioma.
- Traduções já conhecidas podem ser reutilizadas sem traduzir novamente.
- Cache integrado ao DeepL, Google Translate, ML Kit e Gemini com preservação de contexto.
- Melhorada a prioridade do glossário para respeitar termos salvos mesmo com diferenças de maiúsculas e pontuação.
- Mantida a tradução contextual quando há conteúdo novo para evitar perda de qualidade.

## 0.20.4-Y6
- Adicionada memória de tradução persistente.
- Adicionado glossário de tradução por obra.
- Glossário integrado aos tradutores disponíveis no Yomotsu.
- Melhorada a consistência das traduções de nomes e termos recorrentes.

## 0.20.4-Y5
- Adicionado o DeepL como opção de tradução.
- Incluído suporte às APIs Free e Pro por chave configurada pelo usuário.

<!-- Adicione novas versões acima desta linha no formato:
## 0.20.4-Y10
- Primeira novidade.
- Segunda novidade.
-->

## 0.20.4-Y33
- **Novo Domínio Oficial:** Todos os links internos do aplicativo (Ajuda, Privacidade, Guias) foram atualizados para apontar para o novo site profissional: yomotsu-app.github.io.

## 0.20.4-Y32
- **Correção de Links:** Corrigido o erro 404 ao tentar abrir a Política de Privacidade e a Ajuda de dentro do aplicativo (links agora apontam para o novo repositório Yomotsu-Oficial).
- **Sistema de Progressão:** (Herdado da Y31) Adicionado Perfil interativo com Sistema de Níveis, XP (ganho ao ler e baixar capítulos), 100 conquistas únicas, títulos equipáveis e cache permanente para Avatares e Banners.

## 0.20.4-Y31
- **Sistema de Progressão:** Adicionado um Perfil interativo com Sistema de Níveis e XP (ganho ao ler e baixar capítulos).
- **Conquistas e Troféus:** 100 conquistas únicas categorizadas em Bronze, Prata, Ouro e Rubi baseadas no histórico do leitor.
- **Títulos Equipáveis:** Desbloqueie títulos sombrios e equipe-os no seu perfil conforme sobe de nível.
- **Identidade e Imagens:** Troque seu Nickname, escolha um Avatar e edite o Banner do perfil com cache permanente no app.
- **Notificações:** Alertas e notificações nativas do Android ao desbloquear conquistas durante leituras ou em segundo plano.

## 0.20.4-Y30
- **Nova Funcionalidade:** Introdução da **Biblioteca Telegram**, permitindo que o Yomotsu use a Nuvem do Telegram como fonte ilimitada, privada e gratuita para armazenamento e leitura de obras, integrando com o Leitor Contínuo.
- **Melhoria:** Correção da navegação inter-capítulos da Nuvem Telegram, separando o cache de descompressão utilizando hashes individuais, resolvendo bugs de mesclagem de páginas e imagens.
- **Integração:** Adicionado botão de Sincronização na interface que varre o canal automaticamente detectando exclusões feitas fora do Yomotsu.
- **Fix:** Oculta nome de pacotes (`eu.kanade...`) na tela de detalhes da Biblioteca Telegram tornando a apresentação idêntica às Extensões Nativas.
