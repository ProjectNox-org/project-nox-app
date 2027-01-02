import type { LocaleCode } from './types';

export interface Strings {
  dir: 'ltr' | 'rtl';
  library: string;
  updates: string;
  history: string;
  browse: string;
  more: string;
  mainNav?: string;
  moreQuickModes?: string;
  moreManagement?: string;
  moreSettingsInfo?: string;
  recents: string;
  manga: string;
  anime: string;
  novel: string;
  streaming: string;
  sources: string;
  extensions: string;
  addons: string;
  migrate: string;
  feed: string;
  search: string;
  searchSources: string;
  searchExtensions: string;
  filter: string;
  manageRepos: string;
  extensionStore: string;
  addRepo: string;
  batchInstall: string;
  batchUninstall: string;
  batchInstallTitle: string;
  batchInstallConfirm: string;
  installed: string;
  available: string;
  install: string;
  uninstall: string;
  update: string;
  refresh: string;
  cancel: string;
  save: string;
  close: string;
  remove: string;
  allEnabledLangs: string;
  showNsfw: string;
  noReposTitle: string;
  noReposDesc: string;
  noLibraryTitle: string;
  noLibraryDesc: string;
  noHistoryTitle: string;
  noUpdatesTitle: string;
  noSourcesTitle: string;
  noSourcesDesc: string;
  continueReading: string;
  favorite: string;
  inLibrary: string;
  chapters: string;
  episodes: string;
  synopsis: string;
  showMore: string;
  showLess: string;
  syncTitle: string;
  syncSubtitle: string;
  downloads: string;
  categories: string;
  stats: string;
  localFolder: string;
  telegram: string;
  translation: string;
  backup: string;
  settings: string;
  support: string;
  supportSubtitle: string;
  about: string;
  appearance: string;
  theme: string;
  layout: string;
  language: string;
  obsidianPurple: string;
  amoledBlack: string;
  lightTheme: string;
  hideDuplicates: string;
  diagnostics: string;
  checkUpdates: string;
  pairCode: string;
  renewCode: string;
  scanLan: string;
  pairedDevices: string;
  noPairedDevices: string;
  revoke: string;
  smartLangTitle: string;
  smartLangCheck: string;
  skippedSameLang: string;
  shouldTranslate: string;
  externalReposTitle: string;
  externalReposHint: string;
  playerTitle: string;
  playerEmpty: string;
  playerOpen: string;
  audioTrack: string;
  subtitleTrack: string;
  speed: string;
  volume: string;
  fullscreen: string;
  nsfwShield: string;
  allLanguages: string;
  allLanguagesBadge: string;
  selectedLanguages: string;
  groupByRepo: string;
  reposShort: string;
  allLabel: string;
  localMangaDesc: string;
  localAnimeDesc: string;
  localNovelDesc: string;
  connectAccount: string;
  cloudFilesSaved: string;
  noOnlineExtTitle: string;
  noOnlineExtDesc: string;
  extensionsCount: string;
  loading: string;
  emptyExtensionsMatch: string;
  // R19-C02 Appearance localization
  apLayoutStyle: string;
  apThemeMode: string;
  apThemeModeSub: string;
  apDark: string;
  apPureBlack: string;
  apPureBlackSub: string;
  apThemePalettes: string;
  apFilterPalette: string;
  apColorCustomization: string;
  apColorIndependent: string;
  apColorIndependentSub: string;
  apRestoreColors: string;
  apPrimaryColor: string;
  apSecondaryColor: string;
  apApply: string;
  apThemeDefault: string;
  apPreview: string;
  apBgAnimated: string;
  apBgStatic: string;
  apCustomBgAndImage: string;
  apCustomBg: string;
  apCustomBgActive: string;
  apCustomBgHint: string;
  apChooseImageGif: string;
  apReplaceImage: string;
  apUseSavedGif: string;
  apUseSavedImage: string;
  apRestoreDefault: string;
  apBgOverlayOpacity: string;
  apBgOverlayOpacitySub: string;
  apBgBlur: string;
  apBgBlurSub: string;
  apBgAnimations: string;
  apBgAnimationsSub: string;
  apBgAnimMode: string;
  apBgEffects: string;
  apEffectIntensity: string;
  apEffectOff: string;
  apEffectSnow: string;
  apEffectSakura: string;
  apEffectAurora: string;
  apEffectFireflies: string;
  apEffectRain: string;
  apEffectShootingStars: string;
  apEffectEmbers: string;
  apEffectFireworks: string;
  apLevelLow: string;
  apLevelMedium: string;
  apLevelHigh: string;
  apModeDisabled: string;
  apModeReduced: string;
  apModeFull: string;
  apDisplaySection: string;
  apAppLanguage: string;
  apUiScale: string;
  apRestoreNoxDefaults: string;
  apRestore: string;
  apDetailAndAmbient: string;
  apLayoutDescNox: string;
  apLayoutDescYokai: string;
  apLayoutDescTadami: string;
  apLayoutDescKomikku: string;
  apLayoutDescMihon: string;
  apBgNameCosmic: string;
  apBgNameAmoledStars: string;
  apBgNameAurora: string;
  apBgNamePetalStorm: string;
  apBgNameNeonOrbit: string;
  apBgNameTrinity: string;
  apBgNameDeepSpace: string;
  apBgNameShadowRealm: string;
  apBgNameEventHorizon: string;
  apBgNameVoidRed: string;
  apBgNameInkWater: string;
  apBgNameSolid: string;
  apBgNameLattice: string;
  apBgNameNebula: string;
  apBgNameGoldEclipse: string;
  apBgNameAmethyst: string;
  apBgNameMidnightPrism: string;
  apPrimaryDesc: string;
  apSecondaryDesc: string;
  apDefaultSuffix: string;
  apActiveBgLabel: string;
  apPvBtnPrimary: string;
  apPvBtnSecondary: string;
  apPvChip: string;
  apPvSection: string;
  apWcagPrimaryBg: string;
  apWcagSecondaryBg: string;
  apWcagPrimaryBtn: string;
  apWcagSecondaryBtn: string;
  apWcagAlert: string;
  apInvalidHex: string;
  apColorsRestored: string;
  apSavedBgNotFound: string;
  apCustomBgApplied: string;
  apCustomGifApplied: string;
  apCustomBgRemoved: string;
  apSavedGifMeta: string;
  apSavedStaticMeta: string;
  apConfigured: string;
  apNone: string;
  apGifScrollNote: string;
  apEffectPauseNote: string;
  apPerfSection: string;
  apNavVisSection: string;
  apRestoreNoxSub: string;
  setAllCategories: string;
  setSearchPlaceholder: string;
  setNoResults: string;
  setGrpPersonalization: string;
  setGrpContent: string;
  setGrpServices: string;
  setGrpSystem: string;
  setCatAppearance: string;
  setCatAppearanceSub: string;
  setCatPerformance: string;
  setCatPerformanceSub: string;
  setCatProfile: string;
  setCatProfileSub: string;
  setCatLibrary: string;
  setCatLibrarySub: string;
  setCatReader: string;
  setCatReaderSub: string;
  setCatPlayer: string;
  setCatPlayerSub: string;
  setCatDownloads: string;
  setCatDownloadsSub: string;
  setCatBrowse: string;
  setCatBrowseSub: string;
  setCatTelegram: string;
  setCatTelegramSub: string;
  setCatTranslation: string;
  setCatTranslationSub: string;
  setCatTracking: string;
  setCatTrackingSub: string;
  setCatDiscord: string;
  setCatDiscordSub: string;
  setCatDebrid: string;
  setCatDebridSub: string;
  setCatData: string;
  setCatDataSub: string;
  setCatSync: string;
  setCatSyncSub: string;
  setCatSecurity: string;
  setCatSecuritySub: string;
  setCatAdvanced: string;
  setCatAdvancedSub: string;
  apPerfTitle: string;
  apPerfSub: string;
  apCoverDynamicColor: string;
  apCoverDynamicColorSub: string;
  apLiquidGlass: string;
  apLiquidGlassSub: string;
  apProfileEffects: string;
  apProfileEffectsSub: string;
  apNavPosition: string;
  apNavPositionSub: string;
  apNavBottomFloating: string;
  apNavTop: string;
  apNavLeft: string;
  apNavRight: string;
  apNavAutoHide: string;
  apHideMangas: string;
  apHideMangasSub: string;
  apHideAnimes: string;
  apHideAnimesSub: string;
  apHideNovels: string;
  apHideNovelsSub: string;
  apHideStreaming: string;
  apHideStreamingSub: string;
  apMinOneCategory: string;
  apHideFeedTab: string;
  apHideFeedTabSub: string;
  apShowSavedSearches: string;
  apShowSavedSearchesSub: string;
  apFeedTimeout: string;
  apFeedTimeoutSub: string;
  apSecondsUnit: string;
  apDefaultBadge: string;
  apMoveHistoryToMore: string;
  apLanguagesCountSub: string;
  apAutoRecommended: string;
  apDisplayProfile: string;
  apDisplayProfileSub: string;
  apProfileDefault: string;
  apProfileCompact: string;
  apProfileComfortable: string;
  apProfileWide: string;
  apDateFormat: string;
  apSystemDefault: string;
  apTimeFormat: string;
  apFollowLanguage: string;
  apFollowSystem: string;
  apHours24: string;
  apHours12: string;
  apRelativeTime: string;
  apRelativeTimeSub: string;
  apRenderDescImages: string;
  apPanoramaCover: string;
  apGroupUpdates: string;
  apDetailStyle: string;
  apDetailStyleSub: string;
  apStyleNox: string;
  apStyleCinematic: string;
  apStyleCentered: string;
  apStyleCompact: string;
  apNoxAmbient: string;
  apNoxAmbientSub: string;
  apNoxAmbientIntensity: string;
  apBigPicture: string;
  apBigPictureSub: string;
  apDefaultLibMedia: string;
  apDefaultLibMediaSub: string;
  apDefaultBrowseMedia: string;
  apDefaultBrowseMediaSub: string;
  setCatAbout: string;
}

const ptBR: Strings = {
  dir: 'ltr',
  library: 'Biblioteca',
  updates: 'Atualizações',
  history: 'Histórico',
  browse: 'Navegar',
  more: 'Mais',
  recents: 'Recentes',
  manga: 'Mangá',
  anime: 'Anime',
  novel: 'Light Novel',
  streaming: 'Streaming',
  sources: 'Fontes',
  extensions: 'Extensões',
  addons: 'Extensões',
  migrate: 'Migrar',
  feed: 'Feed',
  search: 'Pesquisar...',
  searchSources: 'Pesquisar fontes',
  searchExtensions: 'Pesquisar extensões',
  filter: 'Filtrar',
  manageRepos: 'Gerenciar repositórios',
  extensionStore: 'Loja de extensões',
  addRepo: 'Adicionar repositório',
  batchInstall: 'Instalar todas',
  batchUninstall: 'Desinstalar todas',
  batchInstallTitle: 'Instalar extensões por idioma',
  batchInstallConfirm: 'Instalar selecionadas',
  installed: 'Instaladas',
  available: 'Disponíveis',
  install: 'Instalar',
  uninstall: 'Remover',
  update: 'Atualizar',
  refresh: 'Atualizar lista',
  cancel: 'Cancelar',
  save: 'Salvar',
  close: 'Fechar',
  remove: 'Excluir',
  allEnabledLangs: 'Todos os idiomas habilitados',
  showNsfw: 'Exibir conteúdo adulto (+18)',
  noReposTitle: 'Nenhum repositório adicionado',
  noReposDesc: 'Adicione um repositório de extensões compatível para visualizar e instalar fontes.',
  noLibraryTitle: 'Sua biblioteca está vazia',
  noLibraryDesc: 'Explore fontes ou abra sua pasta local para adicionar obras.',
  noHistoryTitle: 'Sem histórico recente',
  noUpdatesTitle: 'Nenhuma atualização pendente',
  noSourcesTitle: 'Nenhuma fonte instalada',
  noSourcesDesc: 'Instale uma extensão na aba Extensões para começar a ler ou assistir.',
  continueReading: 'Continuar',
  favorite: 'Adicionar à biblioteca',
  inLibrary: 'Na biblioteca',
  chapters: 'Capítulos',
  episodes: 'Episódios',
  synopsis: 'Sinopse',
  showMore: 'Ver mais',
  showLess: 'Ver menos',
  syncTitle: 'Sincronização',
  syncSubtitle: 'Sincronização local automática na sua rede',
  downloads: 'Fila de downloads',
  categories: 'Categorias',
  stats: 'Estatísticas',
  localFolder: 'Pasta local',
  telegram: 'Telegram Nuvem',
  translation: 'Ultra OCR e Tradução',
  backup: 'Backup e restauração',
  settings: 'Configurações',
  support: 'Apoiar o projeto',
  supportSubtitle: 'Contribua via LivePix oficial do Project Nox',
  about: 'Sobre',
  appearance: 'Aparência',
  theme: 'Tema',
  layout: 'Layout da interface',
  language: 'Idioma',
  obsidianPurple: 'Roxo Obsidiana',
  amoledBlack: 'Preto AMOLED',
  lightTheme: 'Claro',
  hideDuplicates: 'Ignorar obras duplicadas ao adicionar',
  diagnostics: 'Avançado e Diagnóstico',
  checkUpdates: 'Verificar atualizações',
  pairCode: 'Código de pareamento',
  renewCode: 'Gerar novo código',
  scanLan: 'Buscar na rede',
  pairedDevices: 'Dispositivos pareados',
  noPairedDevices: 'Nenhum dispositivo pareado ainda.',
  revoke: 'Revogar',
  smartLangTitle: 'Detecção inteligente de idioma',
  smartLangCheck: 'Analisar amostra',
  skippedSameLang: 'Já está no idioma de destino (tradução dispensada)',
  shouldTranslate: 'Idioma diferente detectado (tradução necessária)',
  externalReposTitle: 'Repositórios audiovisuais (Stremio, Nuvio, CloudStream)',
  externalReposHint: 'Cole a URL de um manifesto Stremio, repositório Nuvio JS ou CloudStream.',
  playerTitle: 'Player de vídeo',
  playerEmpty: 'Selecione um episódio ou abra um arquivo/link de vídeo',
  playerOpen: 'Reproduzir',
  audioTrack: 'Áudio',
  subtitleTrack: 'Legendas',
  speed: 'Velocidade',
  volume: 'Volume',
  fullscreen: 'Tela cheia',
  nsfwShield: 'Ocultar títulos sensíveis no Discord',
  allLanguages: 'Todos os idiomas',
  allLanguagesBadge: 'TODOS',
  selectedLanguages: 'Idiomas ativos',
  groupByRepo: 'Agrupar por repositório',
  reposShort: 'Repositórios',
  allLabel: 'Todos',
  localMangaDesc: 'Mangás locais offline',
  localAnimeDesc: 'Animes locais offline',
  localNovelDesc: 'Light Novels locais (.epub, .mobi, .azw3, .pdf)',
  connectAccount: 'Conectar conta',
  cloudFilesSaved: 'Arquivos salvos na nuvem',
  noOnlineExtTitle: 'Nenhuma extensão online instalada',
  noOnlineExtDesc: 'Use a Pasta local ou o Telegram Cloud acima, ou instale fontes na aba Extensões.',
  extensionsCount: 'extensões',
  loading: 'Carregando...',
  emptyExtensionsMatch: 'Nenhuma extensão encontrada para os filtros atuais.',
  apLayoutStyle: 'Estilo de layout',
  apThemeMode: 'Modo do tema',
  apThemeModeSub: 'Claro, escuro ou preto puro AMOLED',
  apDark: 'Escuro',
  apPureBlack: 'Preto puro no modo escuro',
  apPureBlackSub: 'Fundo totalmente preto para máximo contraste',
  apThemePalettes: 'Paletas de tema',
  apFilterPalette: 'Filtrar paleta...',
  apColorCustomization: 'Personalização de cores',
  apColorIndependent: 'Cores independentes da interface',
  apColorIndependentSub: 'Escolha a cor principal e a cor secundária separadamente, com validação hexadecimal e contraste WCAG em tempo real.',
  apRestoreColors: 'Restaurar cores padrão',
  apPrimaryColor: 'COR PRINCIPAL',
  apSecondaryColor: 'COR SECUNDÁRIA',
  apApply: 'Aplicar',
  apThemeDefault: 'Padrão do tema',
  apPreview: 'PRÉ-VISUALIZAÇÃO',
  apBgAnimated: 'Fundo do aplicativo — Animados',
  apBgStatic: 'Fundo do aplicativo — Estáticos',
  apCustomBgAndImage: 'Fundo personalizado e configurações da imagem',
  apCustomBg: 'Fundo personalizado',
  apCustomBgActive: 'Imagem personalizada ativa',
  apCustomBgHint: 'Escolha uma imagem PNG, JPEG, WebP ou GIF (máx. 24 MB)',
  apChooseImageGif: 'Escolher imagem / GIF',
  apReplaceImage: 'Substituir',
  apUseSavedGif: 'Usar GIF salvo',
  apUseSavedImage: 'Usar imagem salva',
  apRestoreDefault: 'Restaurar padrão',
  apBgOverlayOpacity: 'Opacidade da camada do fundo',
  apBgOverlayOpacitySub: 'Véu escuro no tema escuro/AMOLED e claro no tema claro (0% = sem camada)',
  apBgBlur: 'Desfoque da imagem de fundo',
  apBgBlurSub: 'Suaviza detalhes da imagem personalizada (0 = nítido)',
  apBgAnimations: 'Animações e partículas do fundo',
  apBgAnimationsSub: 'Pequenos flocos brancos com pausa automática quando oculto',
  apBgAnimMode: 'Modo de animação de fundo',
  apBgEffects: 'Efeitos de fundo',
  apEffectIntensity: 'Intensidade do efeito',
  apEffectOff: 'Desativado',
  apEffectSnow: 'Neve',
  apEffectSakura: 'Sakura',
  apEffectAurora: 'Aurora',
  apEffectFireflies: 'Vagalumes',
  apEffectRain: 'Chuva',
  apEffectShootingStars: 'Estrelas cadentes',
  apEffectEmbers: 'Brasas',
  apEffectFireworks: 'Fogos',
  apLevelLow: 'Baixa',
  apLevelMedium: 'Média',
  apLevelHigh: 'Alta',
  apModeDisabled: 'Desativado',
  apModeReduced: 'Reduzido',
  apModeFull: 'Completo',
  apDisplaySection: 'Exibição',
  apAppLanguage: 'Idioma do aplicativo',
  apUiScale: 'Escala da interface',
  apRestoreNoxDefaults: 'Restaurar padrões Nox',
  apRestore: 'Restaurar',
  apDetailAndAmbient: 'Página de detalhes e Nox Ambient',
  apLayoutDescNox: 'Identidade Obsidian com barra flutuante e destaque editorial',
  apLayoutDescYokai: 'Compacto e direto, histórico integrado',
  apLayoutDescTadami: 'Clássico multi-mídia com capa lateral na obra',
  apLayoutDescKomikku: 'Cabeçalho editorial e badges visuais ampliados',
  apLayoutDescMihon: 'Minimalista fiel ao Material 3 original',
  apBgNameCosmic: 'Nox Cósmico',
  apBgNameAmoledStars: 'Estrelas AMOLED',
  apBgNameAurora: 'Aurora',
  apBgNamePetalStorm: 'Tempestade de Pétalas',
  apBgNameNeonOrbit: 'Órbita Neon',
  apBgNameTrinity: 'Constelação da Trindade',
  apBgNameDeepSpace: 'Arquivo do Espaço Profundo',
  apBgNameShadowRealm: 'Reino das Sombras',
  apBgNameEventHorizon: 'Horizonte de Eventos',
  apBgNameVoidRed: 'Void Red',
  apBgNameInkWater: 'Tinta e Água',
  apBgNameSolid: 'Sólido (padrão do tema)',
  apBgNameLattice: 'Cidadela em Grade',
  apBgNameNebula: 'Nebulosa Obsidiana',
  apBgNameGoldEclipse: 'Eclipse Dourado',
  apBgNameAmethyst: 'Horizonte Ametista',
  apBgNameMidnightPrism: 'Prisma da Meia-Noite',
  apPrimaryDesc: 'Botões principais, seleções, switches ativos e contornos estruturais',
  apSecondaryDesc: 'Badges, indicadores ativos, títulos de seção e realces de foco',
  apDefaultSuffix: 'Padrão',
  apActiveBgLabel: 'Fundo ativo',
  apPvBtnPrimary: 'Botão principal',
  apPvBtnSecondary: 'Destaque secundário',
  apPvChip: 'Aba ativa',
  apPvSection: 'SEÇÃO EXEMPLO',
  apWcagPrimaryBg: 'Principal vs fundo',
  apWcagSecondaryBg: 'Secundária vs fundo',
  apWcagPrimaryBtn: 'Texto botão principal',
  apWcagSecondaryBtn: 'Texto destaque',
  apWcagAlert: 'Atenção: uma ou mais cores escolhidas têm contraste abaixo de 3.0:1 em relação ao fundo atual.',
  apInvalidHex: 'Informe um código hexadecimal válido (#RRGGBB ou #RGB).',
  apColorsRestored: 'Cores padrão restauradas.',
  apSavedBgNotFound: 'Arquivo de fundo salvo não encontrado.',
  apCustomBgApplied: 'Imagem de fundo personalizada aplicada.',
  apCustomGifApplied: 'GIF personalizado aplicado (animação mantida durante rolagem).',
  apCustomBgRemoved: 'Fundo personalizado removido. Restaurado Nox Cósmico.',
  apSavedGifMeta: 'GIF salvo',
  apSavedStaticMeta: 'Imagem estática salva',
  apConfigured: 'configurado',
  apNone: 'nenhum',
  apGifScrollNote: 'GIFs personalizados permanecem animados suavemente durante rolagem',
  apEffectPauseNote: 'Pausa automaticamente em leitores, player, janela oculta e movimento reduzido',
  apPerfSection: 'Aparência e desempenho',
  apNavVisSection: 'Navegação e visibilidade',
  apRestoreNoxSub: 'Volta para Obsidian Purple + AMOLED #000000 + Nox Cósmico',
  setAllCategories: 'Todas as categorias',
  setSearchPlaceholder: 'Pesquisar nas configurações...',
  setNoResults: 'Nenhuma configuração encontrada.',
  setGrpPersonalization: 'Personalização',
  setGrpContent: 'Conteúdo',
  setGrpServices: 'Serviços',
  setGrpSystem: 'Sistema',
  setCatAppearance: 'Aparência',
  setCatAppearanceSub: 'Tema AMOLED, Liquid Glass, efeitos, layout e escala',
  setCatPerformance: 'Desempenho',
  setCatPerformanceSub: 'Escala automática, animações e aceleração gráfica',
  setCatProfile: 'Perfil',
  setCatProfileSub: 'Personalize seu perfil, nível e conquistas',
  setCatLibrary: 'Biblioteca',
  setCatLibrarySub: 'Duplicatas, categorias e atualização',
  setCatReader: 'Leitor',
  setCatReaderSub: 'Modos de leitura, direção e ajuste de página',
  setCatPlayer: 'Player',
  setCatPlayerSub: 'Preferências de vídeo, legendas, áudio e atalhos',
  setCatDownloads: 'Downloads',
  setCatDownloadsSub: 'Formato CBZ, filas e organização de arquivos',
  setCatBrowse: 'Navegar',
  setCatBrowseSub: 'Fontes, extensões, filtro +18 e atualizações automáticas',
  setCatTelegram: 'Telegram',
  setCatTelegramSub: 'Backup em nuvem e fontes Telegram',
  setCatTranslation: 'Traduções e OCR',
  setCatTranslationSub: 'OCR local, provedores IA, glossário e detecção de idioma',
  setCatTracking: 'Rastreamento',
  setCatTrackingSub: 'AniList, MyAnimeList, Kitsu e mais 12 serviços',
  setCatDiscord: 'Discord',
  setCatDiscordSub: 'Rich Presence e escudo de privacidade +18',
  setCatDebrid: 'Serviços Debrid',
  setCatDebridSub: 'TorBox, Real-Debrid, AllDebrid, Premiumize e Debrid-Link (opcional)',
  setCatData: 'Dados e armazenamento',
  setCatDataSub: 'Pastas, cache, migração e backups',
  setCatSync: 'Sincronização',
  setCatSyncSub: 'Sincronize biblioteca, histórico e progresso na rede local',
  setCatSecurity: 'Segurança e privacidade',
  setCatSecuritySub: 'Cofre local, modo anônimo e isolamento',
  setCatAdvanced: 'Avançado',
  setCatAdvancedSub: 'Atualizações do aplicativo e atalhos de teclado',
  apPerfTitle: 'Desempenho e otimização',
  apPerfSub: 'Perfis ({profile}), animações, cache de imagens e diagnóstico',
  apCoverDynamicColor: 'Cor dinâmica baseada na capa',
  apCoverDynamicColorSub: 'Adapta o destaque na página de detalhes da obra',
  apLiquidGlass: 'Efeito Liquid Glass',
  apLiquidGlassSub: 'Cabeçalhos, navegação e botões translúcidos com desfoque suave',
  apProfileEffects: 'Animações do perfil e vitrine',
  apProfileEffectsSub: 'Aura, anel do avatar, brilho de XP, parallax e cartões de troféus',
  apNavPosition: 'Posição da barra de navegação',
  apNavPositionSub: 'Preferência local deste computador',
  apNavBottomFloating: 'Inferior flutuante',
  apNavTop: 'Superior',
  apNavLeft: 'Esquerda',
  apNavRight: 'Direita',
  apNavAutoHide: 'Ocultar barra automaticamente ao rolar',
  apHideMangas: 'Ocultar mangás',
  apHideMangasSub: 'Esconde Mangás em todas as telas sem apagar seus dados',
  apHideAnimes: 'Ocultar animes',
  apHideAnimesSub: 'Esconde Animes em todas as telas sem apagar seus dados',
  apHideNovels: 'Ocultar light novels',
  apHideNovelsSub: 'Esconde Light Novels em todas as telas sem apagar seus dados',
  apHideStreaming: 'Ocultar streaming',
  apHideStreamingSub: 'Esconde Streaming em todas as telas sem apagar dados; animes seguem em Animes',
  apMinOneCategory: 'Pelo menos uma categoria deve permanecer visível.',
  apHideFeedTab: 'Ocultar aba Feed',
  apHideFeedTabSub: 'Remove a aba Feed da tela Navegar',
  apShowSavedSearches: 'Exibir pesquisas anteriores no Feed',
  apShowSavedSearchesSub: 'Mantém os dados salvos mesmo quando desativado',
  apFeedTimeout: 'Tempo limite de carregamento do Feed',
  apFeedTimeoutSub: 'Tempo máximo de espera por linha do Feed antes de expirar ({seconds}s)',
  apSecondsUnit: 'segundos',
  apDefaultBadge: 'padrão',
  apMoveHistoryToMore: 'Mover Histórico para Mais',
  apLanguagesCountSub: '18 idiomas suportados incluindo RTL',
  apAutoRecommended: 'Automático (recomendado)',
  apDisplayProfile: 'Perfil de exibição',
  apDisplayProfileSub: 'Ajusta densidade e espaçamento global do aplicativo',
  apProfileDefault: 'Padrão',
  apProfileCompact: 'Compacto',
  apProfileComfortable: 'Confortável',
  apProfileWide: 'Amplo (Desktop)',
  apDateFormat: 'Formato de data',
  apSystemDefault: 'Padrão do sistema',
  apTimeFormat: 'Formato de hora',
  apFollowLanguage: 'Seguir idioma',
  apFollowSystem: 'Seguir sistema',
  apHours24: '24 horas',
  apHours12: '12 horas',
  apRelativeTime: 'Tempo relativo',
  apRelativeTimeSub: 'Exibe "Hoje", "Ontem" e "Há 2 dias"',
  apRenderDescImages: 'Renderizar imagens na descrição',
  apPanoramaCover: 'Capa panorâmica na obra',
  apGroupUpdates: 'Agrupar atualizações por título',
  apDetailStyle: 'Estilo da página da obra',
  apDetailStyleSub: 'Independente do tema geral do aplicativo',
  apStyleNox: 'Nox Original',
  apStyleCinematic: 'Cinematográfico',
  apStyleCentered: 'Centralizado',
  apStyleCompact: 'Compacto',
  apNoxAmbient: 'Nox Ambient',
  apNoxAmbientSub: 'Extrai a paleta da capa com cache local e ilumina discretamente os detalhes',
  apNoxAmbientIntensity: 'Intensidade do Nox Ambient',
  apBigPicture: 'Modo Big Picture (TV / Controle)',
  apBigPictureSub: 'Cards maiores e navegação espacial por gamepad (atalho Shift+F11)',
  apDefaultLibMedia: 'Mídia padrão da Biblioteca',
  apDefaultLibMediaSub: 'Define a aba inicial ao abrir o aplicativo',
  apDefaultBrowseMedia: 'Mídia padrão de Navegar',
  apDefaultBrowseMediaSub: 'Define a mídia inicial quando a aba Navegar é aberta',
  setCatAbout: 'Sobre',
};

const en: Strings = {
  dir: 'ltr',
  library: 'Library',
  updates: 'Updates',
  history: 'History',
  browse: 'Browse',
  more: 'More',
  recents: 'Recents',
  manga: 'Manga',
  anime: 'Anime',
  novel: 'Light Novel',
  streaming: 'Streaming',
  sources: 'Sources',
  extensions: 'Extensions',
  addons: 'Addons & Plugins',
  migrate: 'Migrate',
  feed: 'Feed',
  search: 'Search...',
  searchSources: 'Search sources',
  searchExtensions: 'Search extensions',
  filter: 'Filter',
  manageRepos: 'Manage repositories',
  extensionStore: 'Extension store',
  addRepo: 'Add repository',
  batchInstall: 'Install all',
  batchUninstall: 'Uninstall all',
  batchInstallTitle: 'Install extensions by language',
  batchInstallConfirm: 'Install selected',
  installed: 'Installed',
  available: 'Available',
  install: 'Install',
  uninstall: 'Remove',
  update: 'Update',
  refresh: 'Refresh',
  cancel: 'Cancel',
  save: 'Save',
  close: 'Close',
  remove: 'Delete',
  allEnabledLangs: 'All enabled languages',
  showNsfw: 'Show adult content (+18)',
  noReposTitle: 'No repositories added',
  noReposDesc: 'Add a compatible extension repository to browse and install sources.',
  noLibraryTitle: 'Your library is empty',
  noLibraryDesc: 'Browse sources or open your local folder to add entries.',
  noHistoryTitle: 'No recent history',
  noUpdatesTitle: 'No pending updates',
  noSourcesTitle: 'No sources installed',
  noSourcesDesc: 'Install an extension in the Extensions tab to start reading or watching.',
  continueReading: 'Continue',
  favorite: 'Add to library',
  inLibrary: 'In library',
  chapters: 'Chapters',
  episodes: 'Episodes',
  synopsis: 'Synopsis',
  showMore: 'Show more',
  showLess: 'Show less',
  syncTitle: 'Synchronization',
  syncSubtitle: 'Automatic local network sync',
  downloads: 'Download queue',
  categories: 'Categories',
  stats: 'Statistics',
  localFolder: 'Local folder',
  telegram: 'Telegram Cloud',
  translation: 'Ultra OCR & Translation',
  backup: 'Backup & restore',
  settings: 'Settings',
  support: 'Support the project',
  supportSubtitle: 'Contribute via official Project Nox LivePix',
  about: 'About',
  appearance: 'Appearance',
  theme: 'Theme',
  layout: 'Interface layout',
  language: 'Language',
  obsidianPurple: 'Obsidian Purple',
  amoledBlack: 'AMOLED Black',
  lightTheme: 'Light',
  hideDuplicates: 'Skip duplicate entries when adding',
  diagnostics: 'Advanced & Diagnostics',
  checkUpdates: 'Check for updates',
  pairCode: 'Pairing code',
  renewCode: 'New code',
  scanLan: 'Scan network',
  pairedDevices: 'Paired devices',
  noPairedDevices: 'No paired devices yet.',
  revoke: 'Revoke',
  smartLangTitle: 'Smart language detection',
  smartLangCheck: 'Analyze sample',
  skippedSameLang: 'Already in target language (skipped)',
  shouldTranslate: 'Different language detected (translation needed)',
  externalReposTitle: 'Video add-ons (Stremio, Nuvio, CloudStream)',
  externalReposHint: 'Paste a Stremio manifest URL, Nuvio JS repo, or CloudStream repo.',
  playerTitle: 'Video player',
  playerEmpty: 'Select an episode or open a video file/stream URL',
  playerOpen: 'Play',
  audioTrack: 'Audio',
  subtitleTrack: 'Subtitles',
  speed: 'Speed',
  volume: 'Volume',
  fullscreen: 'Fullscreen',
  nsfwShield: 'Hide sensitive titles on Discord',
  allLanguages: 'All languages',
  allLanguagesBadge: 'ALL',
  selectedLanguages: 'Active languages',
  groupByRepo: 'Group by repository',
  reposShort: 'Repositories',
  allLabel: 'All',
  localMangaDesc: 'Local offline manga',
  localAnimeDesc: 'Local offline anime',
  localNovelDesc: 'Local light novels (.epub, .mobi, .azw3, .pdf)',
  connectAccount: 'Connect account',
  cloudFilesSaved: 'Files saved in the cloud',
  noOnlineExtTitle: 'No online extensions installed',
  noOnlineExtDesc: 'Use Local folder or Telegram Cloud above, or install sources from the Extensions tab.',
  extensionsCount: 'extensions',
  loading: 'Loading...',
  emptyExtensionsMatch: 'No extensions match the current filters.',
  apLayoutStyle: 'Layout style',
  apThemeMode: 'Theme mode',
  apThemeModeSub: 'Light, dark, or pure AMOLED black',
  apDark: 'Dark',
  apPureBlack: 'Pure black in dark mode',
  apPureBlackSub: 'True black background for maximum contrast',
  apThemePalettes: 'Theme palettes',
  apFilterPalette: 'Filter palette...',
  apColorCustomization: 'Color customization',
  apColorIndependent: 'Independent interface colors',
  apColorIndependentSub: 'Pick primary and secondary colors separately with hex validation and live WCAG contrast.',
  apRestoreColors: 'Restore default colors',
  apPrimaryColor: 'PRIMARY COLOR',
  apSecondaryColor: 'SECONDARY COLOR',
  apApply: 'Apply',
  apThemeDefault: 'Theme default',
  apPreview: 'PREVIEW',
  apBgAnimated: 'App background — Animated',
  apBgStatic: 'App background — Static',
  apCustomBgAndImage: 'Custom background & image settings',
  apCustomBg: 'Custom background',
  apCustomBgActive: 'Custom image active',
  apCustomBgHint: 'Choose a PNG, JPEG, WebP, or GIF image (max 24 MB)',
  apChooseImageGif: 'Choose image / GIF',
  apReplaceImage: 'Replace',
  apUseSavedGif: 'Use saved GIF',
  apUseSavedImage: 'Use saved image',
  apRestoreDefault: 'Restore default',
  apBgOverlayOpacity: 'Background overlay opacity',
  apBgOverlayOpacitySub: 'Dark veil in dark/AMOLED themes, light veil in light theme (0% = no overlay)',
  apBgBlur: 'Background image blur',
  apBgBlurSub: 'Soften custom image details (0 = sharp)',
  apBgAnimations: 'Background animations & particles',
  apBgAnimationsSub: 'Subtle white flakes with automatic pause when hidden',
  apBgAnimMode: 'Background animation mode',
  apBgEffects: 'Background effects',
  apEffectIntensity: 'Effect intensity',
  apEffectOff: 'Off',
  apEffectSnow: 'Snow',
  apEffectSakura: 'Sakura',
  apEffectAurora: 'Aurora',
  apEffectFireflies: 'Fireflies',
  apEffectRain: 'Rain',
  apEffectShootingStars: 'Shooting stars',
  apEffectEmbers: 'Embers',
  apEffectFireworks: 'Fireworks',
  apLevelLow: 'Low',
  apLevelMedium: 'Medium',
  apLevelHigh: 'High',
  apModeDisabled: 'Disabled',
  apModeReduced: 'Reduced',
  apModeFull: 'Full',
  apDisplaySection: 'Display',
  apAppLanguage: 'App language',
  apUiScale: 'Interface scale',
  apRestoreNoxDefaults: 'Restore Nox defaults',
  apRestore: 'Restore',
  apDetailAndAmbient: 'Work details page & Nox Ambient',
  apLayoutDescNox: 'Obsidian identity with floating bar and editorial highlights',
  apLayoutDescYokai: 'Compact and direct, with integrated history',
  apLayoutDescTadami: 'Classic multi-media with side cover on details',
  apLayoutDescKomikku: 'Editorial header and expanded visual badges',
  apLayoutDescMihon: 'Minimalist faithful to original Material 3',
  apBgNameCosmic: 'Nox Cosmic',
  apBgNameAmoledStars: 'AMOLED Stars',
  apBgNameAurora: 'Aurora',
  apBgNamePetalStorm: 'Petal Storm',
  apBgNameNeonOrbit: 'Neon Orbit',
  apBgNameTrinity: 'Trinity Constellation',
  apBgNameDeepSpace: 'Deep Space Archive',
  apBgNameShadowRealm: 'Shadow Realm',
  apBgNameEventHorizon: 'Event Horizon',
  apBgNameVoidRed: 'Void Red',
  apBgNameInkWater: 'Ink & Water',
  apBgNameSolid: 'Solid (theme default)',
  apBgNameLattice: 'Lattice Citadel',
  apBgNameNebula: 'Obsidian Nebula',
  apBgNameGoldEclipse: 'Gold Eclipse',
  apBgNameAmethyst: 'Amethyst Horizon',
  apBgNameMidnightPrism: 'Midnight Prism',
  apPrimaryDesc: 'Primary buttons, selections, active switches, and structural outlines',
  apSecondaryDesc: 'Badges, active indicators, section titles, and focus highlights',
  apDefaultSuffix: 'Default',
  apActiveBgLabel: 'Active background',
  apPvBtnPrimary: 'Primary button',
  apPvBtnSecondary: 'Secondary accent',
  apPvChip: 'Active tab',
  apPvSection: 'SAMPLE SECTION',
  apWcagPrimaryBg: 'Primary vs bg',
  apWcagSecondaryBg: 'Secondary vs bg',
  apWcagPrimaryBtn: 'Primary button text',
  apWcagSecondaryBtn: 'Accent text',
  apWcagAlert: 'Warning: one or more selected colors have contrast below 3.0:1 against the current background.',
  apInvalidHex: 'Enter a valid hex color (#RRGGBB or #RGB).',
  apColorsRestored: 'Default colors restored.',
  apSavedBgNotFound: 'Saved background file not found.',
  apCustomBgApplied: 'Custom background image applied.',
  apCustomGifApplied: 'Custom GIF applied (animation kept smooth while scrolling).',
  apCustomBgRemoved: 'Custom background removed. Nox Cosmic restored.',
  apSavedGifMeta: 'Saved GIF',
  apSavedStaticMeta: 'Saved static image',
  apConfigured: 'configured',
  apNone: 'none',
  apGifScrollNote: 'Custom GIFs stay smoothly animated while scrolling',
  apEffectPauseNote: 'Pauses automatically in readers, player, hidden window, and reduced motion',
  apPerfSection: 'Appearance & performance',
  apNavVisSection: 'Navigation & visibility',
  apRestoreNoxSub: 'Resets to Obsidian Purple + AMOLED #000000 + Nox Cosmic',
  setAllCategories: 'All categories',
  setSearchPlaceholder: 'Search settings...',
  setNoResults: 'No settings found.',
  setGrpPersonalization: 'Personalization',
  setGrpContent: 'Content',
  setGrpServices: 'Services',
  setGrpSystem: 'System',
  setCatAppearance: 'Appearance',
  setCatAppearanceSub: 'AMOLED theme, Liquid Glass, effects, layout, and scale',
  setCatPerformance: 'Performance',
  setCatPerformanceSub: 'Auto scale, animations, and hardware acceleration',
  setCatProfile: 'Profile',
  setCatProfileSub: 'Customize your profile, level, and achievements',
  setCatLibrary: 'Library',
  setCatLibrarySub: 'Duplicates, categories, and updates',
  setCatReader: 'Reader',
  setCatReaderSub: 'Reading modes, direction, and page scaling',
  setCatPlayer: 'Player',
  setCatPlayerSub: 'Video, subtitle, audio, and shortcut preferences',
  setCatDownloads: 'Downloads',
  setCatDownloadsSub: 'CBZ format, queues, and file organization',
  setCatBrowse: 'Browse',
  setCatBrowseSub: 'Sources, extensions, +18 filter, and auto-updates',
  setCatTelegram: 'Telegram',
  setCatTelegramSub: 'Cloud backup and Telegram sources',
  setCatTranslation: 'Translations & OCR',
  setCatTranslationSub: 'Local OCR, AI providers, glossary, and language detection',
  setCatTracking: 'Tracking',
  setCatTrackingSub: 'AniList, MyAnimeList, Kitsu, and 12 more services',
  setCatDiscord: 'Discord',
  setCatDiscordSub: 'Rich Presence and +18 privacy shield',
  setCatDebrid: 'Debrid Services',
  setCatDebridSub: 'TorBox, Real-Debrid, AllDebrid, Premiumize, and Debrid-Link (optional)',
  setCatData: 'Data & storage',
  setCatDataSub: 'Folders, cache, migration, and backups',
  setCatSync: 'Sync',
  setCatSyncSub: 'Sync library, history, and progress over LAN',
  setCatSecurity: 'Security & privacy',
  setCatSecuritySub: 'Local vault, incognito mode, and isolation',
  setCatAdvanced: 'Advanced',
  setCatAdvancedSub: 'App updates and keyboard shortcuts',
  apPerfTitle: 'Performance & optimization',
  apPerfSub: 'Profiles ({profile}), animations, image cache, and diagnostics',
  apCoverDynamicColor: 'Dynamic color from cover',
  apCoverDynamicColorSub: 'Adapts the accent on the work details page',
  apLiquidGlass: 'Liquid Glass effect',
  apLiquidGlassSub: 'Translucent headers, navigation, and buttons with soft blur',
  apProfileEffects: 'Profile & showcase animations',
  apProfileEffectsSub: 'Aura, avatar ring, XP glow, parallax, and trophy cards',
  apNavPosition: 'Navigation bar position',
  apNavPositionSub: 'Local preference for this computer',
  apNavBottomFloating: 'Bottom floating',
  apNavTop: 'Top',
  apNavLeft: 'Left',
  apNavRight: 'Right',
  apNavAutoHide: 'Auto-hide bar when scrolling',
  apHideMangas: 'Hide manga',
  apHideMangasSub: 'Hides Manga across all screens without deleting data',
  apHideAnimes: 'Hide anime',
  apHideAnimesSub: 'Hides Anime across all screens without deleting data',
  apHideNovels: 'Hide light novels',
  apHideNovelsSub: 'Hides Light Novels across all screens without deleting data',
  apHideStreaming: 'Hide streaming',
  apHideStreamingSub: 'Hides Streaming across all screens without deleting data; anime stays in Anime',
  apMinOneCategory: 'At least one category must remain visible.',
  apHideFeedTab: 'Hide Feed tab',
  apHideFeedTabSub: 'Removes the Feed tab from the Browse screen',
  apShowSavedSearches: 'Show previous searches in Feed',
  apShowSavedSearchesSub: 'Keeps saved data even when disabled',
  apFeedTimeout: 'Feed loading timeout',
  apFeedTimeoutSub: 'Max wait time per Feed row before timing out ({seconds}s)',
  apSecondsUnit: 'seconds',
  apDefaultBadge: 'default',
  apMoveHistoryToMore: 'Move History to More',
  apLanguagesCountSub: '18 supported languages including RTL',
  apAutoRecommended: 'Auto (recommended)',
  apDisplayProfile: 'Display profile',
  apDisplayProfileSub: 'Adjusts global density and spacing across the app',
  apProfileDefault: 'Default',
  apProfileCompact: 'Compact',
  apProfileComfortable: 'Comfortable',
  apProfileWide: 'Wide (Desktop)',
  apDateFormat: 'Date format',
  apSystemDefault: 'System default',
  apTimeFormat: 'Time format',
  apFollowLanguage: 'Follow language',
  apFollowSystem: 'Follow system',
  apHours24: '24-hour',
  apHours12: '12-hour',
  apRelativeTime: 'Relative time',
  apRelativeTimeSub: 'Shows "Today", "Yesterday", and "2 days ago"',
  apRenderDescImages: 'Render images in description',
  apPanoramaCover: 'Panoramic cover on work page',
  apGroupUpdates: 'Group updates by title',
  apDetailStyle: 'Work details style',
  apDetailStyleSub: 'Independent from the global app theme',
  apStyleNox: 'Nox Original',
  apStyleCinematic: 'Cinematic',
  apStyleCentered: 'Centered',
  apStyleCompact: 'Compact',
  apNoxAmbient: 'Nox Ambient',
  apNoxAmbientSub: 'Extracts cover palette with local cache and softly lights details',
  apNoxAmbientIntensity: 'Nox Ambient intensity',
  apBigPicture: 'Big Picture mode (TV / Controller)',
  apBigPictureSub: 'Larger cards and gamepad spatial navigation (shortcut Shift+F11)',
  apDefaultLibMedia: 'Default Library media',
  apDefaultLibMediaSub: 'Sets the initial tab when opening the app',
  apDefaultBrowseMedia: 'Default Browse media',
  apDefaultBrowseMediaSub: 'Sets the initial media when opening the Browse tab',
  setCatAbout: 'About',
};

export const LOCALES: Record<LocaleCode, Strings> = {
  'pt-BR': ptBR,
  en,
  pt: { ...ptBR, checkUpdates: 'Procurar atualizações', scanLan: 'Procurar na rede' },
  ar: {
    ...en,
    dir: 'rtl',
    library: 'المكتبة',
    updates: 'التحديثات',
    history: 'السجل',
    browse: 'استكشاف',
    more: 'المزيد',
    recents: 'الأخيرة',
    manga: 'مانغا',
    anime: 'أنمي',
    novel: 'رواية خفيفة',
    streaming: 'البث',
    sources: 'المصادر',
    extensions: 'الإضافات',
    addons: 'الإضافات والملحقات',
    migrate: 'نقل',
    feed: 'الخلاصة',
    search: 'بحث...',
    searchSources: 'البحث في المصادر',
    searchExtensions: 'البحث في الإضافات',
    manageRepos: 'إدارة المستودعات',
    extensionStore: 'متجر الإضافات',
    addRepo: 'إضافة مستودع',
    batchInstall: 'تثبيت الكل',
    batchUninstall: 'إزالة الكل',
    installed: 'مثبتة',
    available: 'متاحة',
    install: 'تثبيت',
    uninstall: 'إزالة',
    syncTitle: 'المزامنة',
    syncSubtitle: 'مزامنة محلية تلقائية عبر الشبكة',
    downloads: 'قائمة التنزيلات',
    categories: 'التصنيفات',
    stats: 'الإحصائيات',
    localFolder: 'المجلد المحلي',
    translation: 'الترجمة وOCR',
    settings: 'الإعدادات',
    support: 'ادعم المشروع',
    about: 'حول',
    theme: 'المظهر',
    layout: 'التخطيط',
    language: 'اللغة',
    noLibraryTitle: 'مكتبتك فارغة',
    noLibraryDesc: 'تصفح المصادر أو افتح المجلد المحلي لإضافة أعمال جديدة.',
    noHistoryTitle: 'لا يوجد سجل حديث',
    noUpdatesTitle: 'لا توجد تحديثات معلّقة',
    noSourcesTitle: 'لا توجد مصادر مثبتة',
    noSourcesDesc: 'ثبّت إضافة من تبويب الإضافات لبدء القراءة أو المشاهدة.',
    noReposTitle: 'لم تتم إضافة مستودعات',
    noReposDesc: 'أضف مستودع إضافات متوافقاً لعرض المصادر وتثبيتها.',
    emptyExtensionsMatch: 'لا توجد إضافات تطابق الفلاتر الحالية.',
    allLanguagesBadge: 'الكل',
    groupByRepo: 'تجميع حسب المستودع',
    reposShort: 'المستودعات',
    allLabel: 'الكل',
    localMangaDesc: 'مانغا محلية بدون اتصال',
    localAnimeDesc: 'أنمي محلي بدون اتصال',
    localNovelDesc: 'روايات خفيفة محلية (.epub, .mobi, .azw3, .pdf)',
    connectAccount: 'ربط الحساب',
    cloudFilesSaved: 'ملفات محفوظة على السحابة',
    noOnlineExtTitle: 'لا توجد إضافات متصلة مثبتة',
    noOnlineExtDesc: 'استخدم المجلد المحلي أو Telegram Cloud أعلاه، أو ثبّت مصادر من تبويب الإضافات.',
    continueReading: 'متابعة',
    favorite: 'إضافة إلى المكتبة',
    inLibrary: 'في المكتبة',
    apLayoutStyle: 'نمط التخطيط', lightTheme: 'فاتح', apThemeModeSub: 'فاتح أو داكن أو أسود نقي AMOLED', apPureBlackSub: 'خلفية سوداء نقية لأقصى تباين', apColorIndependent: 'ألوان واجهة مستقلة', apColorIndependentSub: 'اختر اللون الأساسي والثانوي بشكل منفصل مع تحقق HEX وتباين WCAG مباشر.', apRestoreColors: 'استعادة الألوان الافتراضية', apThemeDefault: 'افتراضي السمة', apCustomBgHint: 'اختر صورة PNG أو JPEG أو WebP أو GIF (بحد أقصى 24 ميجابايت)', apUseSavedGif: 'استخدام GIF المحفوظ', apUseSavedImage: 'استخدام الصورة المحفوظة', apBgBlurSub: 'تنعيم تفاصيل الصورة المخصصة (0 = حادة)', apBgAnimationsSub: 'رقائق بيضاء خفيفة مع إيقاف تلقائي عند الإخفاء', apModeDisabled: 'معطّل', apModeReduced: 'مخفّض', apModeFull: 'كامل', apRestoreNoxDefaults: 'استعادة افتراضيات Nox', apLayoutDescNox: 'هوية Obsidian مع شريط عائم وإبرازات تحريرية', apLayoutDescYokai: 'مضغوط ومباشر مع سجل مدمج', apLayoutDescTadami: 'كلاسيكي متعدد الوسائط مع غلاف جانبي', apLayoutDescKomikku: 'ترويسة تحريرية وشارات مرئية موسعة', apLayoutDescMihon: 'بسيط ومطابق لـ Material 3 الأصلي', setAllCategories: 'جميع الفئات', setCatAppearance: 'المظهر', setSearchPlaceholder: 'البحث في الإعدادات...', setNoResults: 'لم يتم العثور على إعدادات.', setGrpPersonalization: 'التخصيص', setGrpContent: 'المحتوى', setGrpServices: 'الخدمات', setGrpSystem: 'النظام', apThemeMode: 'وضع السمة', apDark: 'داكن', apPureBlack: 'أسود نقي في الوضع الداكن', apThemePalettes: 'لوحات السمات', apFilterPalette: 'تصفية اللوحة...', apColorCustomization: 'تخصيص الألوان', apPerfSection: 'المظهر والأداء', apNavVisSection: 'التنقل والظهور', apPrimaryColor: 'اللون الأساسي', apSecondaryColor: 'اللون الثانوي', apApply: 'تطبيق', apPreview: 'معاينة', apBgAnimated: 'خلفية التطبيق — متحركة', apBgStatic: 'خلفية التطبيق — ثابتة', apCustomBgAndImage: 'الخلفية المخصصة وإعدادات الصورة', apCustomBg: 'خلفية مخصصة', apCustomBgActive: 'صورة مخصصة نشطة', apChooseImageGif: 'اختر صورة / GIF', apReplaceImage: 'استبدال', apRestoreDefault: 'استعادة الافتراضي', apBgOverlayOpacity: 'عتامة طبقة الخلفية', apBgOverlayOpacitySub: 'طبقة داكنة في الوضع الداكن/AMOLED وفاتحة في الوضع الفاتح (0% = بلا طبقة)', apBgBlur: 'ضبابية صورة الخلفية', apBgAnimations: 'حركات وجسيمات الخلفية', apBgAnimMode: 'وضع حركة الخلفية', apBgEffects: 'تأثيرات الخلفية', apEffectIntensity: 'شدة التأثير', apEffectOff: 'متوقف', apEffectSnow: 'ثلج', apEffectSakura: 'ساكورا', apEffectAurora: 'شفق قطبي', apEffectFireflies: 'يراعات', apEffectRain: 'مطر', apEffectShootingStars: 'شهب', apEffectEmbers: 'جمر', apEffectFireworks: 'ألعاب نارية', apLevelLow: 'منخفضة', apLevelMedium: 'متوسطة', apLevelHigh: 'عالية', apDisplaySection: 'العرض', apAppLanguage: 'لغة التطبيق', apUiScale: 'مقياس الواجهة', apRestore: 'استعادة', apDetailAndAmbient: 'صفحة التفاصيل و Nox Ambient',
    chapters: 'الفصول',
    episodes: 'الحلقات',
    apPerfTitle: 'الأداء والتحسين',
    apPerfSub: 'الملفات ({profile})، الحركات، ذاكرة الصور والتشخيص',
    apCoverDynamicColor: 'لون ديناميكي من الغلاف',
    apCoverDynamicColorSub: 'يكيّف لون الإبراز في صفحة تفاصيل العمل',
    apLiquidGlass: 'تأثير الزجاج السائل Liquid Glass',
    apLiquidGlassSub: 'ترويسات وشريط تنقل وأزرار شفافة مع ضبابية ناعمة',
    apProfileEffects: 'حركات الملف الشخصي والواجهة',
    apProfileEffectsSub: 'الهالة، حلقة الصورة الرمزية، توهج XP، التوازي وبطاقات الجوائز',
    apNavPosition: 'موضع شريط التنقل',
    apNavPositionSub: 'تفضيل محلي لهذا الحاسوب',
    apNavBottomFloating: 'سفلي عائم',
    apNavTop: 'علوي',
    apNavLeft: 'يسار',
    apNavRight: 'يمين',
    apNavAutoHide: 'إخفاء الشريط تلقائياً عند التمرير',
    apHideMangas: 'إخفاء المانغا',
    apHideMangasSub: 'يخفي المانغا في جميع الشاشات دون حذف البيانات',
    apHideAnimes: 'إخفاء الأنمي',
    apHideAnimesSub: 'يخفي الأنمي في جميع الشاشات دون حذف البيانات',
    apHideNovels: 'إخفاء الروايات الخفيفة',
    apHideNovelsSub: 'يخفي الروايات الخفيفة في جميع الشاشات دون حذف البيانات',
    apHideStreaming: 'إخفاء البث',
    apHideStreamingSub: 'يخفي البث في جميع الشاشات دون حذف البيانات؛ يبقى الأنمي في الأنمي',
    apMinOneCategory: 'يجب إبقاء فئة واحدة مرئية على الأقل.',
    apHideFeedTab: 'إخفاء تبويب الخلاصة',
    apHideFeedTabSub: 'يزيل تبويب الخلاصة من شاشة الاستكشاف',
    apShowSavedSearches: 'إظهار عمليات البحث السابقة في الخلاصة',
    apShowSavedSearchesSub: 'يحتفظ بالبيانات المحفوظة حتى عند التعطيل',
    apFeedTimeout: 'مهلة تحميل الخلاصة',
    apFeedTimeoutSub: 'أقصى وقت انتظار لكل صف في الخلاصة قبل انتهاء المهلة ({seconds} ث)',
    apSecondsUnit: 'ثانية',
    apDefaultBadge: 'افتراضي',
    apMoveHistoryToMore: 'نقل السجل إلى المزيد',
    apLanguagesCountSub: '18 لغة مدعومة بما في ذلك RTL',
    apAutoRecommended: 'تلقائي (موصى به)',
    apDisplayProfile: 'ملف العرض',
    apDisplayProfileSub: 'يضبط الكثافة والتباعد العام للتطبيق',
    apProfileDefault: 'افتراضي',
    apProfileCompact: 'مضغوط',
    apProfileComfortable: 'مريح',
    apProfileWide: 'واسع (سطح المكتب)',
    apDateFormat: 'تنسيق التاريخ',
    apSystemDefault: 'افتراضي النظام',
    apTimeFormat: 'تنسيق الوقت',
    apFollowLanguage: 'اتباع اللغة',
    apFollowSystem: 'اتباع النظام',
    apHours24: '24 ساعة',
    apHours12: '12 ساعة',
    apRelativeTime: 'الوقت النسبي',
    apRelativeTimeSub: 'يعرض «اليوم» و«أمس» و«منذ يومين»',
    apRenderDescImages: 'عرض الصور في الوصف',
    apPanoramaCover: 'غلاف بانورامي في صفحة العمل',
    apGroupUpdates: 'تجميع التحديثات حسب العنوان',
    apDetailStyle: 'نمط صفحة تفاصيل العمل',
    apDetailStyleSub: 'مستقل عن السمة العامة للتطبيق',
    apStyleNox: 'Nox الأصلي',
    apStyleCinematic: 'سينمائي',
    apStyleCentered: 'موسّط',
    apStyleCompact: 'مضغوط',
    apNoxAmbient: 'Nox Ambient',
    apNoxAmbientSub: 'يستخرج ألوان الغلاف محلياً ويضيء التفاصيل بلطف',
    apNoxAmbientIntensity: 'شدة Nox Ambient',
    apBigPicture: 'وضع الشاشة الكبيرة (تلفاز / يد تحكم)',
    apBigPictureSub: 'بطاقات أكبر وتنقل مكاني بيد التحكم (Shift+F11)',
    apDefaultLibMedia: 'الوسائط الافتراضية للمكتبة',
    apDefaultLibMediaSub: 'يحدد التبويب الأول عند فتح التطبيق',
    apDefaultBrowseMedia: 'الوسائط الافتراضية للاستكشاف',
    apDefaultBrowseMediaSub: 'يحدد الوسائط الأولية عند فتح تبويب الاستكشاف',
  },
  de: { ...en, apColorCustomization: 'Farbanpassung', apPerfSection: 'Darstellung & Leistung', apNavVisSection: 'Navigation & Sichtbarkeit', apBgAnimated: 'App-Hintergrund — Animiert', apBgStatic: 'App-Hintergrund — Statisch', library: 'Bibliothek', updates: 'Updates', history: 'Verlauf', browse: 'Durchsuchen', more: 'Mehr', sources: 'Quellen', extensions: 'Erweiterungen', migrate: 'Migrieren', syncTitle: 'Synchronisierung', settings: 'Einstellungen', support: 'Projekt unterstützen', about: 'Über', search: 'Suchen...', language: 'Sprache', setAllCategories: 'Alle Kategorien', setCatAppearance: 'Darstellung', setSearchPlaceholder: 'Einstellungen durchsuchen...', setNoResults: 'Keine Einstellungen gefunden.', setGrpPersonalization: 'Personalisierung', setGrpContent: 'Inhalte', setGrpServices: 'Dienste', setGrpSystem: 'System', lightTheme: 'Hell', apThemeModeSub: 'Hell, Dunkel oder reines Schwarz AMOLED', apPureBlack: 'Reines Schwarz im Dunkelmodus', apPureBlackSub: 'Tiefschwarzer Hintergrund für maximalen Kontrast', apColorIndependent: 'Unabhängige UI-Farben', apRestoreColors: 'Standardfarben wiederherstellen', apRestoreNoxDefaults: 'Nox-Standards wiederherstellen', apRestore: 'Wiederherstellen', apDetailAndAmbient: 'Werkdetails & Nox Ambient', apPerfTitle: 'Leistung & Optimierung', apPerfSub: 'Profile ({profile}), Animationen, Bildcache & Diagnose', apCoverDynamicColor: 'Dynamische Farbe aus dem Cover', apCoverDynamicColorSub: 'Passt den Akzent auf der Werkdetailseite an', apLiquidGlass: 'Liquid-Glass-Effekt', apLiquidGlassSub: 'Durchscheinende Kopfzeilen, Navigation & Buttons mit sanfter Unschärfe', apProfileEffects: 'Profil- & Vitrinen-Animationen', apProfileEffectsSub: 'Aura, Avatar-Ring, XP-Leuchten, Parallaxe & Trophäenkarten', apNavPosition: 'Position der Navigationsleiste', apNavPositionSub: 'Lokale Einstellung für diesen Computer', apNavBottomFloating: 'Unten schwebend', apNavTop: 'Oben', apNavLeft: 'Links', apNavRight: 'Rechts', apNavAutoHide: 'Leiste beim Scrollen automatisch ausblenden', apHideMangas: 'Manga ausblenden', apHideMangasSub: 'Blendet Manga überall aus, ohne Daten zu löschen', apHideAnimes: 'Anime ausblenden', apHideAnimesSub: 'Blendet Anime überall aus, ohne Daten zu löschen', apHideNovels: 'Light Novels ausblenden', apHideNovelsSub: 'Blendet Light Novels überall aus, ohne Daten zu löschen', apHideStreaming: 'Streaming ausblenden', apHideStreamingSub: 'Blendet Streaming überall aus, ohne Daten zu löschen', apMinOneCategory: 'Mindestens eine Kategorie muss sichtbar bleiben.', apHideFeedTab: 'Feed-Tab ausblenden', apHideFeedTabSub: 'Entfernt den Feed-Tab aus Durchsuchen', apShowSavedSearches: 'Frühere Suchen im Feed anzeigen', apShowSavedSearchesSub: 'Gespeicherte Daten bleiben auch deaktiviert erhalten', apFeedTimeout: 'Feed-Lade-Zeitlimit', apFeedTimeoutSub: 'Maximale Wartezeit pro Feed-Zeile ({seconds}s)', apSecondsUnit: 'Sekunden', apDefaultBadge: 'Standard', apMoveHistoryToMore: 'Verlauf nach Mehr verschieben', apLanguagesCountSub: '18 unterstützte Sprachen inkl. RTL', apAutoRecommended: 'Automatisch (empfohlen)', apDisplayProfile: 'Anzeigeprofil', apDisplayProfileSub: 'Passt Dichte und Abstände global an', apProfileDefault: 'Standard', apProfileCompact: 'Kompakt', apProfileComfortable: 'Komfortabel', apProfileWide: 'Breit (Desktop)', apDateFormat: 'Datumsformat', apSystemDefault: 'Systemstandard', apTimeFormat: 'Zeitformat', apFollowLanguage: 'Sprache folgen', apFollowSystem: 'System folgen', apHours24: '24 Stunden', apHours12: '12 Stunden', apRelativeTime: 'Relative Zeit', apRelativeTimeSub: 'Zeigt „Heute“, „Gestern“ und „Vor 2 Tagen“', apRenderDescImages: 'Bilder in Beschreibung anzeigen', apPanoramaCover: 'Panoramacover auf Werkseite', apGroupUpdates: 'Updates nach Titel gruppieren', apDetailStyle: 'Werkdetail-Stil', apDetailStyleSub: 'Unabhängig vom globalen App-Design', apStyleNox: 'Nox Original', apStyleCinematic: 'Kinoreif', apStyleCentered: 'Zentriert', apStyleCompact: 'Kompakt', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: 'Extrahiert Coverfarben lokal und beleuchtet Details dezent', apNoxAmbientIntensity: 'Nox-Ambient-Intensität', apBigPicture: 'Big-Picture-Modus (TV / Controller)', apBigPictureSub: 'Größere Karten und Gamepad-Navigation (Shift+F11)', apDefaultLibMedia: 'Standardmedium Bibliothek', apDefaultLibMediaSub: 'Legt den Start-Tab beim Öffnen der App fest', apDefaultBrowseMedia: 'Standardmedium Durchsuchen', apDefaultBrowseMediaSub: 'Legt das Startmedium beim Öffnen von Durchsuchen fest'},
  es: { ...en, apColorCustomization: 'Personalización de colores', apPerfSection: 'Apariencia y rendimiento', apNavVisSection: 'Navegación y visibilidad', apBgAnimated: 'Fondo de la app — Animados', apBgStatic: 'Fondo de la app — Estáticos', apLayoutStyle: 'Estilo de diseño', apThemeMode: 'Modo de tema', apDark: 'Oscuro', apThemePalettes: 'Paletas de tema', apFilterPalette: 'Filtrar paleta...', apCustomBg: 'Fondo personalizado', apBgOverlayOpacity: 'Opacidad de la capa del fondo', apBgBlur: 'Desenfoque de imagen de fondo', apBgEffects: 'Efectos de fondo', apEffectIntensity: 'Intensidad del efecto', apEffectOff: 'Desactivado', apEffectRain: 'Lluvia', apLevelLow: 'Baja', apLevelMedium: 'Media', apLevelHigh: 'Alta', apDisplaySection: 'Pantalla', apAppLanguage: 'Idioma de la app', apUiScale: 'Escala de interfaz', library: 'Biblioteca', updates: 'Actualizaciones', history: 'Historial', browse: 'Explorar', more: 'Más', sources: 'Fuentes', extensions: 'Extensiones', migrate: 'Migrar', syncTitle: 'Sincronización', settings: 'Ajustes', support: 'Apoyar el proyecto', about: 'Acerca de', search: 'Buscar...', language: 'Idioma', apPerfTitle: 'Rendimiento y optimización', apPerfSub: 'Perfiles ({profile}), animaciones, caché de imágenes y diagnóstico', apCoverDynamicColor: 'Color dinámico según portada', apCoverDynamicColorSub: 'Adapta el acento en la página de detalles', apLiquidGlass: 'Efecto Liquid Glass', apLiquidGlassSub: 'Cabeceras, navegación y botones translúcidos con desenfoque suave', apProfileEffects: 'Animaciones de perfil y vitrina', apProfileEffectsSub: 'Aura, anillo de avatar, brillo XP, paralaje y trofeos', apNavPosition: 'Posición de la barra de navegación', apNavPositionSub: 'Preferencia local de este equipo', apNavBottomFloating: 'Inferior flotante', apNavTop: 'Superior', apNavLeft: 'Izquierda', apNavRight: 'Derecha', apNavAutoHide: 'Ocultar barra automáticamente al desplazar', apHideMangas: 'Ocultar manga', apHideMangasSub: 'Oculta Manga en todas las pantallas sin borrar datos', apHideAnimes: 'Ocultar anime', apHideAnimesSub: 'Oculta Anime en todas las pantallas sin borrar datos', apHideNovels: 'Ocultar novelas ligeras', apHideNovelsSub: 'Oculta Novelas Ligeras en todas las pantallas sin borrar datos', apHideStreaming: 'Ocultar streaming', apHideStreamingSub: 'Oculta Streaming en todas las pantallas sin borrar datos', apMinOneCategory: 'Al menos una categoría debe permanecer visible.', apHideFeedTab: 'Ocultar pestaña Feed', apHideFeedTabSub: 'Elimina la pestaña Feed de Explorar', apShowSavedSearches: 'Mostrar búsquedas anteriores en Feed', apShowSavedSearchesSub: 'Mantiene los datos guardados incluso desactivado', apFeedTimeout: 'Tiempo límite de carga del Feed', apFeedTimeoutSub: 'Espera máxima por fila del Feed ({seconds}s)', apSecondsUnit: 'segundos', apDefaultBadge: 'predeterminado', apMoveHistoryToMore: 'Mover Historial a Más', apLanguagesCountSub: '18 idiomas compatibles incluyendo RTL', apAutoRecommended: 'Automático (recomendado)', apDisplayProfile: 'Perfil de visualización', apDisplayProfileSub: 'Ajusta densidad y espaciado global', apProfileDefault: 'Predeterminado', apProfileCompact: 'Compacto', apProfileComfortable: 'Cómodo', apProfileWide: 'Amplio (Escritorio)', apDateFormat: 'Formato de fecha', apSystemDefault: 'Predeterminado del sistema', apTimeFormat: 'Formato de hora', apFollowLanguage: 'Seguir idioma', apFollowSystem: 'Seguir sistema', apHours24: '24 horas', apHours12: '12 horas', apRelativeTime: 'Tiempo relativo', apRelativeTimeSub: 'Muestra "Hoy", "Ayer" y "Hace 2 días"', apRenderDescImages: 'Mostrar imágenes en la descripción', apPanoramaCover: 'Portada panorámica en la obra', apGroupUpdates: 'Agrupar actualizaciones por título', apDetailStyle: 'Estilo de detalles de obra', apDetailStyleSub: 'Independiente del tema global', apStyleNox: 'Nox Original', apStyleCinematic: 'Cinematográfico', apStyleCentered: 'Centrado', apStyleCompact: 'Compacto', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: 'Extrae colores de la portada localmente e ilumina los detalles', apNoxAmbientIntensity: 'Intensidad de Nox Ambient', apBigPicture: 'Modo Big Picture (TV / Mando)', apBigPictureSub: 'Tarjetas grandes y navegación por mando (Shift+F11)', apDefaultLibMedia: 'Medio predeterminado de Biblioteca', apDefaultLibMediaSub: 'Define la pestaña inicial al abrir la app', apDefaultBrowseMedia: 'Medio predeterminado de Explorar', apDefaultBrowseMediaSub: 'Define el medio inicial al abrir Explorar'},
  fr: { ...en, apColorCustomization: 'Personnalisation des couleurs', apPerfSection: 'Apparence et performances', apNavVisSection: 'Navigation et visibilité', apBgAnimated: 'Arrière-plan — Animés', apBgStatic: 'Arrière-plan — Statiques', library: 'Bibliothèque', updates: 'Mises à jour', history: 'Historique', browse: 'Parcourir', more: 'Plus', sources: 'Sources', extensions: 'Extensions', migrate: 'Migrer', syncTitle: 'Synchronisation', settings: 'Paramètres', support: 'Soutenir le projet', about: 'À propos', search: 'Rechercher...', language: 'Langue' },
  id: { ...en, apColorCustomization: 'Kustomisasi warna', apPerfSection: 'Tampilan & performa', apNavVisSection: 'Navigasi & visibilitas', apBgAnimated: 'Latar aplikasi — Animasi', apBgStatic: 'Latar aplikasi — Statis', library: 'Perpustakaan', updates: 'Pembaruan', history: 'Riwayat', browse: 'Jelajahi', more: 'Lainnya', sources: 'Sumber', extensions: 'Ekstensi', syncTitle: 'Sinkronisasi', settings: 'Setelan', support: 'Dukung proyek', about: 'Tentang', search: 'Cari...', language: 'Bahasa' },
  it: { ...en, apColorCustomization: 'Personalizzazione colori', apPerfSection: 'Aspetto e prestazioni', apNavVisSection: 'Navigazione e visibilità', apBgAnimated: 'Sfondo app — Animati', apBgStatic: 'Sfondo app — Statici', library: 'Libreria', updates: 'Aggiornamenti', history: 'Cronologia', browse: 'Sfoglia', more: 'Altro', sources: 'Fonti', extensions: 'Estensioni', migrate: 'Migra', syncTitle: 'Sincronizzazione', settings: 'Impostazioni', support: 'Supporta il progetto', about: 'Info', search: 'Cerca...', language: 'Lingua' },
  ja: { ...en, manga: 'マンガ', anime: 'アニメ', novel: 'ライトノベル', streaming: 'ストリーミング', apColorCustomization: '色のカスタマイズ', apPerfSection: '外観とパフォーマンス', apNavVisSection: 'ナビゲーションと表示', theme: 'テーマ', apLayoutStyle: 'レイアウトスタイル', lightTheme: 'ライト', apThemeModeSub: 'ライト、ダーク、または純黒AMOLED', apPureBlack: 'ダークモードで純黒を使用', apPureBlackSub: '最大コントラストのための完全な黒背景', apColorIndependent: '独立したUIカラー', apColorIndependentSub: 'HEX検証とリアルタイムWCAGコントラストでメインとサブの色を個別に選択できます。', apRestoreColors: 'デフォルト色に戻す', apPrimaryColor: 'メインカラー', apSecondaryColor: 'サブカラー', apApply: '適用', apThemeDefault: 'テーマ標準', apPreview: 'プレビュー', apBgAnimated: 'アプリ背景 — アニメーション', apBgStatic: 'アプリ背景 — 静止画', apCustomBgAndImage: 'カスタム背景と画像設定', apCustomBgActive: 'カスタム画像が有効', apCustomBgHint: 'PNG、JPEG、WebP、またはGIF画像を選択（最大24 MB）', apChooseImageGif: '画像 / GIFを選択', apReplaceImage: '置き換え', apUseSavedGif: '保存済みGIFを使用', apUseSavedImage: '保存済み画像を使用', apRestoreDefault: 'デフォルトに戻す', apBgBlurSub: 'カスタム画像のディテールをぼかす（0 = シャープ）', apBgAnimations: '背景アニメーションと粒子', apBgAnimationsSub: '非表示時に自動停止する繊細な白い粒子', apBgAnimMode: '背景アニメーションモード', apModeDisabled: '無効', apModeReduced: '軽減', apModeFull: 'フル', apRestoreNoxDefaults: 'Noxデフォルトに戻す', apRestore: '復元', apDetailAndAmbient: '作品詳細ページとNox Ambient', apLayoutDescNox: 'フローティングバーを備えたObsidianデザイン', apLayoutDescYokai: 'コンパクトで履歴を統合したレイアウト', apLayoutDescTadami: '作品詳細にサイドカバーを備えたクラシック構成', apLayoutDescKomikku: '見やすいヘッダーと拡大バッジ構成', apLayoutDescMihon: 'オリジナルMaterial 3に忠実なミニマル構成', setAllCategories: 'すべてのカテゴリ', setCatAppearance: '外観', setSearchPlaceholder: '設定を検索...', setNoResults: '一致する設定はありません。', setGrpPersonalization: 'パーソナライズ', setGrpContent: 'コンテンツ', setGrpServices: 'サービス', setGrpSystem: 'システム', apThemeMode: 'テーマモード', apDark: 'ダーク', apThemePalettes: 'テーマパレット', apFilterPalette: 'パレットを検索...', apCustomBg: 'カスタム背景', apBgOverlayOpacity: '背景オーバーレイの不透明度', apBgOverlayOpacitySub: 'ダーク/AMOLEDでは暗く、ライトでは明るいベール (0% = なし)', apBgBlur: '背景画像のぼかし', apBgEffects: '背景エフェクト', apEffectIntensity: 'エフェクトの強度', apEffectOff: 'オフ', apEffectSnow: '雪', apEffectSakura: '桜', apEffectAurora: 'オーロラ', apEffectFireflies: 'ホタル', apEffectRain: '雨', apEffectShootingStars: '流れ星', apEffectEmbers: '火の粉', apEffectFireworks: '花火', apLevelLow: '低', apLevelMedium: '中', apLevelHigh: '高', apDisplaySection: '表示', apAppLanguage: 'アプリ言語', apUiScale: 'UIスケール', library: 'ライブラリ', updates: '更新', history: '履歴', browse: '探す', more: 'その他', sources: 'ソース', extensions: '拡張機能', syncTitle: '同期', settings: '設定', support: 'プロジェクトを支援', about: '情報', search: '検索...', language: '言語', apPerfTitle: 'パフォーマンスと最適化', apPerfSub: 'プロファイル ({profile})、アニメーション、画像キャッシュ、診断', apCoverDynamicColor: 'カバー画像に基づく動的カラー', apCoverDynamicColorSub: '作品詳細ページのアクセントカラーを自動調整します', apLiquidGlass: 'Liquid Glass エフェクト', apLiquidGlassSub: '柔らかなぼかしを備えた半透明のヘッダー・ナビ・ボタン', apProfileEffects: 'プロフィールとショーケースのアニメーション', apProfileEffectsSub: 'オーラ、アバターリング、XPの輝き、パララックス、トロフィーカード', apNavPosition: 'ナビゲーションバーの位置', apNavPositionSub: 'このコンピュータ固有のローカル設定', apNavBottomFloating: '下部フローティング', apNavTop: '上部', apNavLeft: '左', apNavRight: '右', apNavAutoHide: 'スクロール時にバーを自動的に隠す', apHideMangas: 'マンガを非表示', apHideMangasSub: 'データを削除せずにすべての画面からマンガを非表示にします', apHideAnimes: 'アニメを非表示', apHideAnimesSub: 'データを削除せずにすべての画面からアニメを非表示にします', apHideNovels: 'ライトノベルを非表示', apHideNovelsSub: 'データを削除せずにすべての画面からライトノベルを非表示にします', apHideStreaming: 'ストリーミングを非表示', apHideStreamingSub: 'データを削除せずにストリーミングを非表示にします（アニメはアニメに残ります）', apMinOneCategory: '少なくとも1つのカテゴリを表示する必要があります。', apHideFeedTab: 'フィードタブを非表示', apHideFeedTabSub: '「探す」画面からフィードタブを取り除きます', apShowSavedSearches: 'フィードに以前の検索を表示', apShowSavedSearchesSub: 'オフにしても保存されたデータは保持されます', apFeedTimeout: 'フィード読み込みタイムアウト', apFeedTimeoutSub: 'タイムアウトまでの各行の最大待機時間 ({seconds}秒)', apSecondsUnit: '秒', apDefaultBadge: '標準', apMoveHistoryToMore: '履歴を「その他」に移動', apLanguagesCountSub: 'RTLを含む18言語に対応', apAutoRecommended: '自動（推奨）', apDisplayProfile: '表示プロファイル', apDisplayProfileSub: 'アプリ全体の密度と余白を調整します', apProfileDefault: '標準', apProfileCompact: 'コンパクト', apProfileComfortable: 'ゆったり', apProfileWide: 'ワイド（デスクトップ）', apDateFormat: '日付形式', apSystemDefault: 'システム既定', apTimeFormat: '時刻形式', apFollowLanguage: '言語に従う', apFollowSystem: 'システムに従う', apHours24: '24時間制', apHours12: '12時間制', apRelativeTime: '相対時間', apRelativeTimeSub: '「今日」「昨日」「2日前」と表示します', apRenderDescImages: '説明内の画像を表示', apPanoramaCover: '作品ページのパノラマカバー', apGroupUpdates: 'タイトルごとに更新をグループ化', apDetailStyle: '作品詳細ページのスタイル', apDetailStyleSub: 'アプリ全体のテーマとは独立して設定できます', apStyleNox: 'Nox オリジナル', apStyleCinematic: 'シネマティック', apStyleCentered: '中央揃え', apStyleCompact: 'コンパクト', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: 'カバーの配色をローカルキャッシュで抽出し、詳細画面をほのかに照らします', apNoxAmbientIntensity: 'Nox Ambient の強度', apBigPicture: 'ビッグピクチャーモード（TV / コントローラー）', apBigPictureSub: '大きなカードとゲームパッド操作（ショートカット Shift+F11）', apDefaultLibMedia: 'ライブラリの既定メディア', apDefaultLibMediaSub: 'アプリ起動時に開く初期タブを設定します', apDefaultBrowseMedia: '探すの既定メディア', apDefaultBrowseMediaSub: '「探す」タブを開いた時の初期メディアを設定します'},
  ko: { ...en, manga: '만화', anime: '애니메이션', novel: '라이트 노벨', streaming: '스트리밍', apColorCustomization: '색상 사용자 지정', apPerfSection: '외관 및 성능', apNavVisSection: '탐색 및 표시', apBgAnimated: '앱 배경 — 애니메이션', apBgStatic: '앱 배경 — 정적', theme: '테마', apLayoutStyle: '레이아웃 스타일', apThemeMode: '테마 모드', apDark: '다크', apThemePalettes: '테마 팔레트', apFilterPalette: '팔레트 필터...', apCustomBg: '사용자 지정 배경', apBgOverlayOpacity: '배경 오버레이 불투명도', apBgBlur: '배경 이미지 흐림', apBgEffects: '배경 효과', apEffectIntensity: '효과 강도', apEffectOff: '끄기', apEffectSnow: '눈', apEffectSakura: '벚꽃', apEffectAurora: '오로라', apEffectFireflies: '반딧불이', apEffectRain: '비', apEffectShootingStars: '유성', apEffectEmbers: '불씨', apEffectFireworks: '불꽃놀이', apLevelLow: '낮음', apLevelMedium: '중간', apLevelHigh: '높음', apDisplaySection: '화면', apAppLanguage: '앱 언어', apUiScale: '인터페이스 배율', library: '라이브러리', updates: '업데이트', history: '기록', browse: '탐색', more: '더보기', sources: '소스', extensions: '확장 프로그램', syncTitle: '동기화', settings: '설정', support: '프로젝트 후원', about: '정보', search: '검색...', language: '언어', setAllCategories: '모든 카테고리', setCatAppearance: '외관', setSearchPlaceholder: '설정 검색...', setNoResults: '일치하는 설정이 없습니다.', setGrpPersonalization: '개인화', setGrpContent: '콘텐츠', setGrpServices: '서비스', setGrpSystem: '시스템', lightTheme: '라이트', apThemeModeSub: '라이트, 다크 또는 순수 블랙 AMOLED', apPureBlack: '다크 모드에서 순수 블랙 사용', apPureBlackSub: '최대 대비를 위한 완전한 검은색 배경', apLayoutDescNox: '플로팅 바와 에디토리얼 강조의 Obsidian 정체성', apLayoutDescYokai: '기록이 통합된 간결한 레이아웃', apLayoutDescTadami: '상세 화면 측면 표지가 있는 클래식 멀티미디어', apLayoutDescKomikku: '에디토리얼 헤더와 확대된 시각 배지', apLayoutDescMihon: '원본 Material 3에 충실한 미니멀 구성', apColorIndependent: '독립적인 UI 색상', apColorIndependentSub: 'HEX 검증 및 실시간 WCAG 대비로 기본/보조 색상을 개별 선택합니다.', apRestoreColors: '기본 색상 복원', apPrimaryColor: '기본 색상', apSecondaryColor: '보조 색상', apPrimaryDesc: '주요 버튼, 선택 항목, 활성 스위치 및 구조적 테두리', apSecondaryDesc: '배지, 활성 표시기, 섹션 제목 및 포커스 강조', apApply: '적용', apThemeDefault: '테마 기본값', apPreview: '미리보기', apCustomBgAndImage: '사용자 지정 배경 및 이미지 설정', apCustomBgActive: '사용자 지정 이미지 활성화됨', apCustomBgHint: 'PNG, JPEG, WebP 또는 GIF 이미지 선택(최대 24 MB)', apChooseImageGif: '이미지 / GIF 선택', apReplaceImage: '교체', apUseSavedGif: '저장된 GIF 사용', apUseSavedImage: '저장된 이미지 사용', apRestoreDefault: '기본값 복원', apBgOverlayOpacitySub: '다크/AMOLED에서는 어둡게, 라이트에서는 밝은 오버레이(0% = 없음)', apBgBlurSub: '사용자 지정 이미지 세부 묘사를 흐리게(0 = 선명)', apBgAnimations: '배경 애니메이션 및 입자', apBgAnimationsSub: '숨겨질 때 자동 일시 정지되는 미세한 흰색 입자', apBgAnimMode: '배경 애니메이션 모드', apGifScrollNote: '스크롤 중에도 사용자 지정 GIF를 부드럽게 재생', apModeDisabled: '비활성', apModeReduced: '감소', apModeFull: '전체', apEffectPauseNote: '리더, 플레이어, 숨겨진 창 및 모션 감소 시 자동 일시 정지', apRestoreNoxDefaults: 'Nox 기본값 복원', apRestoreNoxSub: 'Obsidian Purple + AMOLED #000000 + Nox Cosmic으로 초기화', apRestore: '복원', apDetailAndAmbient: '작품 상세 페이지 및 Nox Ambient', apPerfTitle: '성능 및 최적화', apPerfSub: '프로필 ({profile}), 애니메이션, 이미지 캐시 및 진단', apCoverDynamicColor: '표지 기반 동적 색상', apCoverDynamicColorSub: '작품 상세 페이지의 강조 색상을 자동 조정합니다', apLiquidGlass: 'Liquid Glass 효과', apLiquidGlassSub: '부드러운 흐림이 적용된 반투명 헤더, 탐색 및 버튼', apProfileEffects: '프로필 및 쇼케이스 애니메이션', apProfileEffectsSub: '오라, 아바타 링, XP 발광, 시차 및 트로피 카드', apNavPosition: '탐색 바 위치', apNavPositionSub: '이 컴퓨터의 로컬 환경설정', apNavBottomFloating: '하단 플로팅', apNavTop: '상단', apNavLeft: '왼쪽', apNavRight: '오른쪽', apNavAutoHide: '스크롤 시 바 자동 숨기기', apHideMangas: '만화 숨기기', apHideMangasSub: '데이터를 삭제하지 않고 모든 화면에서 만화를 숨깁니다', apHideAnimes: '애니메이션 숨기기', apHideAnimesSub: '데이터를 삭제하지 않고 모든 화면에서 애니메이션을 숨깁니다', apHideNovels: '라이트 노벨 숨기기', apHideNovelsSub: '데이터를 삭제하지 않고 모든 화면에서 라이트 노벨을 숨깁니다', apHideStreaming: '스트리밍 숨기기', apHideStreamingSub: '데이터 삭제 없이 스트리밍을 숨깁니다(애니는 애니에 유지)', apMinOneCategory: '최소 하나의 카테고리는 표시되어야 합니다.', apHideFeedTab: '피드 탭 숨기기', apHideFeedTabSub: '탐색 화면에서 피드 탭을 제거합니다', apShowSavedSearches: '피드에 이전 검색 표시', apShowSavedSearchesSub: '비활성화해도 저장된 데이터는 유지됩니다', apFeedTimeout: '피드 로딩 시간 제한', apFeedTimeoutSub: '시간 초과 전 피드 행당 최대 대기 시간({seconds}초)', apSecondsUnit: '초', apDefaultBadge: '기본', apMoveHistoryToMore: '기록을 더보기로 이동', apLanguagesCountSub: 'RTL 포함 18개 언어 지원', apAutoRecommended: '자동(권장)', apDisplayProfile: '화면 프로필', apDisplayProfileSub: '앱 전반의 밀도와 간격을 조정합니다', apProfileDefault: '기본', apProfileCompact: '컴팩트', apProfileComfortable: '여유롭게', apProfileWide: '와이드(데스크톱)', apDateFormat: '날짜 형식', apSystemDefault: '시스템 기본값', apTimeFormat: '시간 형식', apFollowLanguage: '언어 따르기', apFollowSystem: '시스템 따르기', apHours24: '24시간', apHours12: '12시간', apRelativeTime: '상대 시간', apRelativeTimeSub: '"오늘", "어제", "2일 전"으로 표시', apRenderDescImages: '설명에 이미지 표시', apPanoramaCover: '작품 페이지 파노라마 표지', apGroupUpdates: '제목별로 업데이트 그룹화', apDetailStyle: '작품 상세 스타일', apDetailStyleSub: '전역 앱 테마와 독립적으로 설정', apStyleNox: 'Nox 오리지널', apStyleCinematic: '시네마틱', apStyleCentered: '중앙 정렬', apStyleCompact: '컴팩트', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: '로컬 캐시로 표지 색상을 추출해 상세 화면을 은은하게 비춥니다', apNoxAmbientIntensity: 'Nox Ambient 강도', apBigPicture: '빅 픽처 모드(TV / 컨트롤러)', apBigPictureSub: '큰 카드와 게임패드 공간 탐색(단축키 Shift+F11)', apDefaultLibMedia: '라이브러리 기본 미디어', apDefaultLibMediaSub: '앱 시작 시 열릴 초기 탭 설정', apDefaultBrowseMedia: '탐색 기본 미디어', apDefaultBrowseMediaSub: '탐색 탭을 열 때 기본 미디어 설정'},
  pl: { ...en, apColorCustomization: 'Dostosowanie kolorów', apPerfSection: 'Wygląd i wydajność', apNavVisSection: 'Nawigacja i widoczność', apBgAnimated: 'Tło aplikacji — Animowane', apBgStatic: 'Tło aplikacji — Statyczne', library: 'Biblioteka', updates: 'Aktualizacje', history: 'Historia', browse: 'Przeglądaj', more: 'Więcej', sources: 'Źródła', extensions: 'Rozszerzenia', syncTitle: 'Synchronizacja', settings: 'Ustawienia', support: 'Wesprzyj projekt', about: 'O aplikacji', search: 'Szukaj...', language: 'Język' },
  ru: { ...en, apColorCustomization: 'Настройка цветов', apPerfSection: 'Внешний вид и производительность', apNavVisSection: 'Навигация и видимость', apBgAnimated: 'Фон приложения — Анимированные', apBgStatic: 'Фон приложения — Статичные', library: 'Библиотека', updates: 'Обновления', history: 'История', browse: 'Обзор', more: 'Ещё', sources: 'Источники', extensions: 'Расширения', syncTitle: 'Синхронизация', settings: 'Настройки', support: 'Поддержать проект', about: 'О приложении', search: 'Поиск...', language: 'Язык' },
  tr: { ...en, apColorCustomization: 'Renk özelleştirme', apPerfSection: 'Görünüm ve performans', apNavVisSection: 'Gezinme ve görünürlük', apBgAnimated: 'Uygulama arka planı — Animasyonlu', apBgStatic: 'Uygulama arka planı — Statik', library: 'Kütüphane', updates: 'Güncellemeler', history: 'Geçmiş', browse: 'Keşfet', more: 'Daha fazla', sources: 'Kaynaklar', extensions: 'Eklentiler', syncTitle: 'Eşitleme', settings: 'Ayarlar', support: 'Projeyi destekle', about: 'Hakkında', search: 'Ara...', language: 'Dil' },
  uk: { ...en, apColorCustomization: 'Налаштування кольорів', apPerfSection: 'Вигляд і продуктивність', apNavVisSection: 'Навігація та видимість', apBgAnimated: 'Фон застосунку — Анімовані', apBgStatic: 'Фон застосунку — Статичні', library: 'Бібліотека', updates: 'Оновлення', history: 'Історія', browse: 'Огляд', more: 'Більше', sources: 'Джерела', extensions: 'Розширення', syncTitle: 'Синхронізація', settings: 'Налаштування', support: 'Підтримати проєкт', about: 'Про програму', search: 'Пошук...', language: 'Мова' },
  vi: { ...en, apColorCustomization: 'Tùy chỉnh màu sắc', apPerfSection: 'Giao diện & hiệu năng', apNavVisSection: 'Điều hướng & hiển thị', apBgAnimated: 'Nền ứng dụng — Động', apBgStatic: 'Nền ứng dụng — Tĩnh', library: 'Thư viện', updates: 'Cập nhật', history: 'Lịch sử', browse: 'Khám phá', more: 'Thêm', sources: 'Nguồn', extensions: 'Tiện ích', syncTitle: 'Đồng bộ', settings: 'Cài đặt', support: 'Ủng hộ dự án', about: 'Giới thiệu', search: 'Tìm kiếm...', language: 'Ngôn ngữ' },
  'zh-CN': { ...en, manga: '漫画', anime: '动画', novel: '轻小说', streaming: '流媒体', apColorCustomization: '颜色自定义', apPerfSection: '外观与性能', apNavVisSection: '导航与可见性', apBgAnimated: '应用背景 — 动态', apBgStatic: '应用背景 — 静态', theme: '主题', apLayoutStyle: '布局样式', apThemeMode: '主题模式', apDark: '深色', apThemePalettes: '主题配色', apFilterPalette: '筛选配色...', apCustomBg: '自定义背景', apBgOverlayOpacity: '背景遮罩不透明度', apBgBlur: '背景图片模糊', apBgEffects: '背景效果', apEffectIntensity: '效果强度', apEffectOff: '关闭', apEffectSnow: '雪', apEffectSakura: '樱花', apEffectAurora: '极光', apEffectFireflies: '萤火虫', apEffectRain: '雨', apEffectShootingStars: '流星', apEffectEmbers: '余烬', apEffectFireworks: '烟花', apLevelLow: '低', apLevelMedium: '中', apLevelHigh: '高', apDisplaySection: '显示', apAppLanguage: '应用语言', apUiScale: '界面缩放', library: '书架', updates: '更新', history: '历史', browse: '浏览', more: '更多', sources: '图源', extensions: '扩展', syncTitle: '同步', settings: '设置', support: '支持项目', about: '关于', search: '搜索...', language: '语言', setAllCategories: '全部分类', setCatAppearance: '外观', setSearchPlaceholder: '搜索设置...', setNoResults: '未找到匹配的设置。', setGrpPersonalization: '个性化', setGrpContent: '内容', setGrpServices: '服务', setGrpSystem: '系统', lightTheme: '浅色', apThemeModeSub: '浅色、深色或纯黑 AMOLED', apPureBlack: '深色模式下使用纯黑', apPureBlackSub: '完全纯黑背景以获得最大对比度', apLayoutDescNox: '带有浮动导航栏与编辑强调的 Obsidian 风格', apLayoutDescYokai: '紧凑直接并集成历史记录', apLayoutDescTadami: '经典多媒体布局，详情页侧边封面', apLayoutDescKomikku: '编辑标题栏与放大视觉徽章', apLayoutDescMihon: '忠于原生 Material 3 的极简风格', apColorIndependent: '独立界面配色', apColorIndependentSub: '分别选择主色与辅色，支持 HEX 校验与实时 WCAG 对比度。', apRestoreColors: '恢复默认配色', apPrimaryColor: '主色调', apSecondaryColor: '辅助色', apPrimaryDesc: '主要按钮、选中项、开启的开关与结构边框', apSecondaryDesc: '徽章、活动指示器、分组标题与焦点高亮', apApply: '应用', apThemeDefault: '主题默认', apPreview: '预览', apCustomBgAndImage: '自定义背景与图片设置', apCustomBgActive: '已启用自定义图片', apCustomBgHint: '选择 PNG、JPEG、WebP 或 GIF 图片（最大 24 MB）', apChooseImageGif: '选择图片 / GIF', apReplaceImage: '替换', apUseSavedGif: '使用已保存的 GIF', apUseSavedImage: '使用已保存的图片', apRestoreDefault: '恢复默认', apBgOverlayOpacitySub: '深色/AMOLED 使用暗色遮罩，浅色使用亮色遮罩（0% = 无遮罩）', apBgBlurSub: '柔化自定义图片细节（0 = 清晰）', apBgAnimations: '背景动画与粒子', apBgAnimationsSub: '细微白色光点，窗口隐藏时自动暂停', apBgAnimMode: '背景动画模式', apGifScrollNote: '滚动时保持自定义 GIF 平滑动画', apModeDisabled: '已禁用', apModeReduced: '精简', apModeFull: '完整', apEffectPauseNote: '在阅读器、播放器、隐藏窗口及减弱动态效果时自动暂停', apRestoreNoxDefaults: '恢复 Nox 默认设置', apRestoreNoxSub: '重置为 Obsidian Purple + AMOLED #000000 + Nox Cosmic', apRestore: '恢复', apDetailAndAmbient: '作品详情页与 Nox Ambient', apPerfTitle: '性能与优化', apPerfSub: '性能配置 ({profile})、动画、图片缓存与诊断', apCoverDynamicColor: '基于封面的动态配色', apCoverDynamicColorSub: '自动适配作品详情页的强调色', apLiquidGlass: 'Liquid Glass 液态玻璃效果', apLiquidGlassSub: '带柔和模糊的半透明标题栏、导航与按钮', apProfileEffects: '个人资料与展示动画', apProfileEffectsSub: '光环、头像环、经验光效、视差与奖杯卡片', apNavPosition: '导航栏位置', apNavPositionSub: '仅保存在本机的本地偏好', apNavBottomFloating: '底部浮动', apNavTop: '顶部', apNavLeft: '左侧', apNavRight: '右侧', apNavAutoHide: '滚动时自动隐藏导航栏', apHideMangas: '隐藏漫画', apHideMangasSub: '在所有页面隐藏漫画，不删除任何数据', apHideAnimes: '隐藏动画', apHideAnimesSub: '在所有页面隐藏动画，不删除任何数据', apHideNovels: '隐藏轻小说', apHideNovelsSub: '在所有页面隐藏轻小说，不删除任何数据', apHideStreaming: '隐藏流媒体', apHideStreamingSub: '在所有页面隐藏流媒体，不删除数据；动画仍保留在动画分类', apMinOneCategory: '至少需要保留一个可见分类。', apHideFeedTab: '隐藏订阅源标签', apHideFeedTabSub: '从浏览页面中移除订阅源标签', apShowSavedSearches: '在订阅源中显示历史搜索', apShowSavedSearchesSub: '关闭时仍保留已保存的数据', apFeedTimeout: '订阅源加载超时', apFeedTimeoutSub: '每行订阅源超时前的最长等待时间（{seconds} 秒）', apSecondsUnit: '秒', apDefaultBadge: '默认', apMoveHistoryToMore: '将历史移动到“更多”', apLanguagesCountSub: '支持包括 RTL 在内的 18 种语言', apAutoRecommended: '自动（推荐）', apDisplayProfile: '显示配置', apDisplayProfileSub: '调整应用全局密度与间距', apProfileDefault: '默认', apProfileCompact: '紧凑', apProfileComfortable: '舒适', apProfileWide: '宽屏（桌面端）', apDateFormat: '日期格式', apSystemDefault: '系统默认', apTimeFormat: '时间格式', apFollowLanguage: '跟随语言', apFollowSystem: '跟随系统', apHours24: '24 小时制', apHours12: '12 小时制', apRelativeTime: '相对时间', apRelativeTimeSub: '显示“今天”、“昨天”和“2 天前”', apRenderDescImages: '在简介中渲染图片', apPanoramaCover: '作品页全景封面', apGroupUpdates: '按标题分组更新', apDetailStyle: '作品详情页样式', apDetailStyleSub: '独立于应用全局主题', apStyleNox: 'Nox 原生', apStyleCinematic: '电影感', apStyleCentered: '居中', apStyleCompact: '紧凑', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: '使用本地缓存提取封面配色并柔和照亮详情页', apNoxAmbientIntensity: 'Nox Ambient 强度', apBigPicture: '大屏模式（电视 / 手柄）', apBigPictureSub: '更大卡片与手柄方向键导航（快捷键 Shift+F11）', apDefaultLibMedia: '书架默认媒体', apDefaultLibMediaSub: '设置打开应用时的初始标签', apDefaultBrowseMedia: '浏览默认媒体', apDefaultBrowseMediaSub: '设置打开浏览标签时的初始媒体'},
  'zh-TW': { ...en, manga: '漫畫', anime: '動畫', novel: '輕小說', streaming: '串流', apColorCustomization: '色彩自訂', apPerfSection: '外觀與效能', apNavVisSection: '導覽與可見性', apBgAnimated: '應用程式背景 — 動態', apBgStatic: '應用程式背景 — 靜態', theme: '主題', apLayoutStyle: '版面樣式', apThemeMode: '主題模式', apDark: '深色', apThemePalettes: '主題配色', apFilterPalette: '篩選配色...', apCustomBg: '自訂背景', apBgOverlayOpacity: '背景遮罩不透明度', apBgBlur: '背景圖片模糊', apBgEffects: '背景效果', apEffectIntensity: '效果強度', apEffectOff: '關閉', apEffectSnow: '雪', apEffectSakura: '櫻花', apEffectAurora: '極光', apEffectFireflies: '螢火蟲', apEffectRain: '雨', apEffectShootingStars: '流星', apEffectEmbers: '餘燼', apEffectFireworks: '煙火', apLevelLow: '低', apLevelMedium: '中', apLevelHigh: '高', apDisplaySection: '顯示', apAppLanguage: '應用程式語言', apUiScale: '介面縮放', library: '書櫃', updates: '更新', history: '紀錄', browse: '瀏覽', more: '更多', sources: '來源', extensions: '擴充功能', syncTitle: '同步', settings: '設定', support: '支持專案', about: '關於', search: '搜尋...', language: '語言', setAllCategories: '全部分類', setCatAppearance: '外觀', setSearchPlaceholder: '搜尋設定...', setNoResults: '找不到相符的設定。', setGrpPersonalization: '個人化', setGrpContent: '內容', setGrpServices: '服務', setGrpSystem: '系統', lightTheme: '淺色', apThemeModeSub: '淺色、深色或純黑 AMOLED', apPureBlack: '深色模式下使用純黑', apPureBlackSub: '純黑背景以提供最高對比度', apLayoutDescNox: '具備浮動導覽列與編輯強調的 Obsidian 風格', apLayoutDescYokai: '精簡直接並整合瀏覽紀錄', apLayoutDescTadami: '經典多媒體版面，詳情頁側邊封面', apLayoutDescKomikku: '編輯標題列與放大視覺徽章', apLayoutDescMihon: '忠於原生 Material 3 的極簡風格', apColorIndependent: '獨立介面配色', apColorIndependentSub: '分別選擇主色與輔色，支援 HEX 驗證與即時 WCAG 對比度。', apRestoreColors: '恢復預設配色', apPrimaryColor: '主色調', apSecondaryColor: '輔助色', apPrimaryDesc: '主要按鈕、選取項目、開啟開關與結構邊框', apSecondaryDesc: '徽章、活動指示器、區段標題與焦點醒目提示', apApply: '套用', apThemeDefault: '主題預設', apPreview: '預覽', apCustomBgAndImage: '自訂背景與圖片設定', apCustomBgActive: '已啟用自訂圖片', apCustomBgHint: '選擇 PNG、JPEG、WebP 或 GIF 圖片（最大 24 MB）', apChooseImageGif: '選擇圖片 / GIF', apReplaceImage: '取代', apUseSavedGif: '使用已儲存的 GIF', apUseSavedImage: '使用已儲存的圖片', apRestoreDefault: '恢復預設', apBgOverlayOpacitySub: '深色/AMOLED 為暗色遮罩，淺色為亮色遮罩（0% = 無遮罩）', apBgBlurSub: '柔化自訂圖片細節（0 = 清晰）', apBgAnimations: '背景動畫與粒子', apBgAnimationsSub: '細緻白色粒子，視窗隱藏時自動暫停', apBgAnimMode: '背景動畫模式', apGifScrollNote: '捲動時保持自訂 GIF 平滑播放', apModeDisabled: '已停用', apModeReduced: '精簡', apModeFull: '完整', apEffectPauseNote: '於閱讀器、播放器、視窗隱藏及減少動態時自動暫停', apRestoreNoxDefaults: '恢復 Nox 預設值', apRestoreNoxSub: '重設為 Obsidian Purple + AMOLED #000000 + Nox Cosmic', apRestore: '還原', apDetailAndAmbient: '作品詳情頁與 Nox Ambient', apPerfTitle: '效能與最佳化', apPerfSub: '效能設定 ({profile})、動畫、圖片快取與診斷', apCoverDynamicColor: '依封面動態配色', apCoverDynamicColorSub: '自動調整作品詳情頁強調色', apLiquidGlass: 'Liquid Glass 效果', apLiquidGlassSub: '柔和模糊的半透明標題列、導覽與按鈕', apProfileEffects: '個人檔案與展示動畫', apProfileEffectsSub: '光環、頭像環、XP 光效、視差與獎盃卡片', apNavPosition: '導覽列位置', apNavPositionSub: '此電腦的本機偏好設定', apNavBottomFloating: '底部浮動', apNavTop: '頂部', apNavLeft: '左側', apNavRight: '右側', apNavAutoHide: '捲動時自動隱藏導覽列', apHideMangas: '隱藏漫畫', apHideMangasSub: '於所有畫面隱藏漫畫，不刪除資料', apHideAnimes: '隱藏動畫', apHideAnimesSub: '於所有畫面隱藏動畫，不刪除資料', apHideNovels: '隱藏輕小說', apHideNovelsSub: '於所有畫面隱藏輕小說，不刪除資料', apHideStreaming: '隱藏串流', apHideStreamingSub: '於所有畫面隱藏串流，不刪除資料；動畫仍保留於動畫分類', apMinOneCategory: '至少必須保留一個可見分類。', apHideFeedTab: '隱藏訂閱分頁', apHideFeedTabSub: '從瀏覽畫面移除訂閱分頁', apShowSavedSearches: '在訂閱中顯示先前搜尋', apShowSavedSearchesSub: '停用後仍保留已儲存的資料', apFeedTimeout: '訂閱載入逾時', apFeedTimeoutSub: '每列訂閱逾時前最長等待時間（{seconds} 秒）', apSecondsUnit: '秒', apDefaultBadge: '預設', apMoveHistoryToMore: '將紀錄移至「更多」', apLanguagesCountSub: '支援含 RTL 在內的 18 種語言', apAutoRecommended: '自動（建議）', apDisplayProfile: '顯示設定檔', apDisplayProfileSub: '調整應用程式全域密度與間距', apProfileDefault: '預設', apProfileCompact: '緊湊', apProfileComfortable: '舒適', apProfileWide: '寬螢幕（桌面）', apDateFormat: '日期格式', apSystemDefault: '系統預設', apTimeFormat: '時間格式', apFollowLanguage: '跟隨語言', apFollowSystem: '跟隨系統', apHours24: '24 小時制', apHours12: '12 小時制', apRelativeTime: '相對時間', apRelativeTimeSub: '顯示「今天」、「昨天」與「2 天前」', apRenderDescImages: '在簡介中顯示圖片', apPanoramaCover: '作品頁全景封面', apGroupUpdates: '依標題分組更新', apDetailStyle: '作品詳情頁樣式', apDetailStyleSub: '獨立於應用程式全域主題', apStyleNox: 'Nox 原創', apStyleCinematic: '電影感', apStyleCentered: '置中', apStyleCompact: '緊湊', apNoxAmbient: 'Nox Ambient', apNoxAmbientSub: '以本機快取擷取封面配色並柔和照亮詳情', apNoxAmbientIntensity: 'Nox Ambient 強度', apBigPicture: '大螢幕模式（TV / 控制器）', apBigPictureSub: '較大卡片與手把導覽（快速鍵 Shift+F11）', apDefaultLibMedia: '書櫃預設媒體', apDefaultLibMediaSub: '設定開啟應用程式時的初始分頁', apDefaultBrowseMedia: '瀏覽預設媒體', apDefaultBrowseMediaSub: '設定開啟瀏覽分頁時的初始媒體'},
};

export const LOCALE_LIST: { code: LocaleCode; label: string }[] = [
  { code: 'pt-BR', label: 'Português (Brasil)' },
  { code: 'en', label: 'English' },
  { code: 'pt', label: 'Português (Portugal)' },
  { code: 'es', label: 'Español' },
  { code: 'ar', label: 'العربية (RTL)' },
  { code: 'fr', label: 'Français' },
  { code: 'de', label: 'Deutsch' },
  { code: 'it', label: 'Italiano' },
  { code: 'ja', label: '日本語' },
  { code: 'ko', label: '한국어' },
  { code: 'zh-CN', label: '中文 (简体)' },
  { code: 'zh-TW', label: '中文 (繁體)' },
  { code: 'ru', label: 'Русский' },
  { code: 'uk', label: 'Українська' },
  { code: 'pl', label: 'Polski' },
  { code: 'tr', label: 'Türkçe' },
  { code: 'id', label: 'Bahasa Indonesia' },
  { code: 'vi', label: 'Tiếng Việt' },
];
