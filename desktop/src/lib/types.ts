export type LocaleCode =
  | 'pt-BR' | 'en' | 'pt' | 'ar' | 'de' | 'es' | 'fr' | 'id' | 'it'
  | 'ja' | 'ko' | 'pl' | 'ru' | 'tr' | 'uk' | 'vi' | 'zh-CN' | 'zh-TW';

export type NavTab = 'library' | 'updates' | 'history' | 'browse' | 'more';
export type BrowseSubTab = 'sources' | 'extensions' | 'addons' | 'migrate' | 'feed';
export type MediaTab = 'manga' | 'anime' | 'novel' | 'streaming';
export type ContentType = MediaTab;
export type LayoutStyle = 'Nox' | 'Yōkai' | 'Tadami' | 'Komikku' | 'Mihon';
export type ThemeMode = 'amoled' | 'obsidian' | 'light';
export type NavPosition = 'bottom_floating' | 'top' | 'left' | 'right';
export type UiScaleMode = 'auto' | '100' | '110' | '125' | '150' | '175' | '200';
export type ReaderMode = 'webtoon' | 'rtl' | 'ltr' | 'vertical_paged' | 'double_page';
export type ReaderFitMode = 'auto' | 'width' | 'height' | 'page' | 'original';
export type SettingsCategory =
  | 'main'
  | 'appearance'
  | 'performance'
  | 'library'
  | 'reader'
  | 'player'
  | 'downloads'
  | 'telegram'
  | 'translation'
  | 'tracking'
  | 'discord'
  | 'debrid'
  | 'browse'
  | 'data'
  | 'security'
  | 'advanced'
  | 'about';

export interface SourcePrefItem {
  key: string;
  type: 'switch' | 'checkbox' | 'edit_text' | 'list' | 'multi_select' | 'action';
  title: string;
  summary: string;
  group?: string;
  enabled?: boolean;
  visible?: boolean;
  value?: any;
  hasValue?: boolean;
  defaultValue?: any;
  isPassword?: boolean;
  entries?: string[];
  entryValues?: string[];
}
export type MoreSection =
  | 'root'
  | 'sync'
  | 'downloads'
  | 'categories'
  | 'stats'
  | 'local'
  | 'telegram'
  | 'translation'
  | 'backup'
  | 'settings'
  | 'support'
  | 'about';

export interface RepoSource {
  id: string;
  name: string;
  lang: string;
  baseUrl: string;
  supportsLatest?: boolean;
}

export interface RepoExtension {
  name: string;
  pkgName: string;
  apkUrl: string;
  iconUrl: string;
  versionName: string;
  versionCode: number;
  lang: string;
  isNsfw: boolean;
  isPrivate: boolean;
  repoUrl: string;
  repoName: string;
  mediaType: string;
  sources: RepoSource[];
}

export interface RepoCatalog {
  repoUrl: string;
  name: string;
  format: string;
  signingKey: string;
  mediaType: string;
  extensionCount: number;
  extensions: RepoExtension[];
}

export interface ExtensionRepoMeta {
  url: string;
  name: string;
  format: string;
  signingKey: string;
  mediaType: string;
  extensionCount: number;
  addedAt: string;
  enabled?: boolean;
}

export interface InstalledExt {
  pkgName: string;
  name: string;
  versionName: string;
  versionCode: number;
  apkSha256: string;
  trustOrigin: string;
  jarPath: string;
  extClass: string;
  repoUrl: string;
  iconUrl?: string;
  iconPath?: string;
  mediaType?: ContentType;
  isNsfw?: boolean;
  signatureSha256?: string;
  isDebuggable?: boolean;
  installOrigin?: string;
  sources: RepoSource[];
  installedAt: string;
}

export interface ExtensionUpdateDto {
  pkgName: string;
  name: string;
  installedVersionName: string;
  installedVersionCode: number;
  availableVersionName: string;
  availableVersionCode: number;
  repoUrl: string;
  entry: RepoExtension;
}

export interface TrackerAccountDto {
  serviceId: string;
  serviceName: string;
  username: string;
  connected: boolean;
  updatedAt: string;
}

export interface WorkTrackerDto {
  id: string;
  workKey: string;
  serviceId: string;
  remoteTitle: string;
  remoteId: string;
  status: string;
  progress: number;
  totalUnits: number;
  score: number;
  startedAt: string;
  finishedAt: string;
  updatedAt: string;
}

export interface LibraryItem {
  stableId: string;
  contentType: string;
  sourceId: number | string;
  sourceIdStr?: string;
  url: string;
  title: string;
  author?: string | null;
  coverUrl?: string | null;
  category: string;
  favorite: boolean;
  chaptersRead: number;
  chaptersTotal: number;
  updatedAt?: string;
  originalCoverUrl?: string | null;
  hasCustomCover?: boolean;
}

export interface HistoryEntry {
  contentType: string;
  mangaTitle: string;
  mangaUrl: string;
  chapterName: string;
  chapterUrl: string;
  sourcePkg: string;
  sourceId: string;
  coverUrl?: string;
  pageIndex: number;
  positionSec?: number;
  durationSec?: number;
  readAt: string;
}

export interface ExternalRepo {
  id: string;
  name: string;
  format: string;
  url: string;
  enabled: boolean;
  itemCount: number;
  addedAt?: string;
}

export interface LocalItem {
  id: string;
  title: string;
  kind: string;
  path: string;
  format: string;
  sizeBytes: number;
}

export interface SyncPeer {
  deviceId: string;
  displayName: string;
  platform: string;
  lastHost: string;
  lastPort: number;
  firstSyncDone: boolean;
  revoked: boolean;
}

export interface SyncOverview {
  deviceId: string;
  fingerprintShort: string;
  lanIps: string[];
  pairingCode: string;
  pairingExpiresAtMs: number;
  qrUri: string;
  pendingOutbox: number;
  totalXp: number;
  listenPort: number;
  lastSyncAt?: string | null;
  trustedPeers: SyncPeer[];
}

export interface PlayerStatus {
  embeddedAvailable: boolean;
  backendName: string;
  playing: boolean;
  paused: boolean;
  title: string;
  positionSec: number;
  durationSec: number;
  volume: number;
  muted: boolean;
  speed: number;
  hwdecCurrent: string;
  width: number;
  height: number;
  frameSeq?: number;
  cacheDurationSec?: number;
  tLoadfileMs?: number;
  tFirstFrameMs?: number;
  audioTracks: { id: number; title: string; lang: string }[];
  subtitleTracks: { id: number; title: string; lang: string }[];
  activeAudio: number;
  activeSub: number;
  activeSecondarySub?: number;
  audioDelay?: number;
  subSecondaryDelay?: number;
  chapters?: { title: string; timeSec: number }[];
  error?: string;
}

export interface DownloadTask {
  id: string;
  title: string;
  subtitle: string;
  progress: number;
  status: 'pending' | 'running' | 'paused' | 'done' | 'error' | 'canceled';
  error?: string;
  pkgName?: string;
  sourceId?: string;
  sourceName?: string;
  mediaType?: string;
  workTitle?: string;
  chapterName?: string;
  chapterUrl?: string;
}

export type StorageHealthState = 'OK' | 'PERMISSION_LOST' | 'NOT_AVAILABLE';
export type MigrationMode = 'migrate_move' | 'keep_previous' | 'new_downloads_only' | 'index_existing';

export interface StorageConfig {
  onboardingDone: boolean;
  baseDir: string;
  downloadsOverrideDir?: string | null;
  saveAsCbz: boolean;
}

export interface StorageUsageBreakdown {
  mangaBytes: number;
  animeBytes: number;
  novelBytes: number;
  streamingBytes?: number;
  translationsBytes: number;
  backupsBytes: number;
  localBytes: number;
  totalNoxBytes: number;
}

export interface MigrationJournal {
  targetKind: string;
  fromDir: string;
  toDir: string;
  mode: MigrationMode;
  phase: string;
  filesCopied: number;
  filesVerified: number;
  filesDeduped: number;
  conflictsRenamed: number;
  startedAt: string;
}

export interface StorageStatusDto {
  config: StorageConfig;
  recommendedDefaultDir: string;
  effectiveDownloadsDir: string;
  state: StorageHealthState;
  downloadsState: StorageHealthState;
  availableBytes: number;
  totalDiskBytes: number;
  usage: StorageUsageBreakdown;
  pendingJournal?: MigrationJournal | null;
  privateDataRoot: string;
}

export interface MigrationResultDto {
  mode: MigrationMode;
  newDir: string;
  filesCopied: number;
  filesVerified: number;
  filesDeduped: number;
  conflictsRenamed: number;
  bytesTransferred: number;
  originalsDeleted: boolean;
  detail: string;
}

export interface IndexedDownloadDto {
  mediaType: string;
  sourceName: string;
  workTitle: string;
  chapterName: string;
  path: string;
  isArchive: boolean;
  sizeBytes: number;
  pageCount: number;
  itemUrl?: string;
  subtitlePaths?: string[];
}
