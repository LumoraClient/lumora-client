// Mods, packs and shaders from Modrinth and CurseForge: the types the Rust commands send and typed wrappers around
// them. The web view sends ids and choices only; downloads, checks and links stay in Rust.
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { t } from "./i18n";

export type Platform = "modrinth" | "curseforge";
export type ProjectType = "mod" | "modpack" | "resourcepack" | "shader" | "datapack";
export type Side = "required" | "optional" | "unsupported" | "unknown";
export type Sort = "relevance" | "downloads" | "follows" | "newest" | "updated";
export type Environment = "any" | "client" | "server" | "both";
export type Channel = "release" | "beta" | "alpha";

/** A language key with its arguments (Rust `Msg`). */
export interface Msg {
  key: string;
  args: string[];
}

export function tm(m: Msg | null | undefined): string {
  if (!m) return "";
  // arguments starting with "@" are language keys themselves (e.g. a file kind)
  return t(m.key, ...m.args.map((a) => (a.startsWith("@") ? t(a.substring(1)) : a)));
}

export interface ProjectSummary {
  platform: Platform;
  id: string;
  slug: string | null;
  title: string;
  description: string | null;
  author: string | null;
  downloads: number;
  follows: number;
  iconUrl: string | null;
  categories: string[];
  loaders: string[];
  gameVersions: string[];
  updated: number | null;
  created: number | null;
  license: string | null;
  type: ProjectType | null;
  featuredImage: string | null;
  client: Side;
  server: Side;
}

export const key = (p: { platform: Platform; id: string }) => `${p.platform}:${p.id}`;

export interface GalleryImage {
  url: string | null;
  rawUrl: string | null;
  title: string | null;
  description: string | null;
  featured: boolean;
}

export interface ProjectPage {
  summary: ProjectSummary;
  body: string | null;
  gallery: GalleryImage[];
  links: [string, string][];
  donations: string[];
  licenseName: string | null;
  licenseUrl: string | null;
  pageUrl: string;
  authors: string[];
}

export interface ProjectFile {
  url: string | null;
  fileName: string;
  size: number;
  sha1: string | null;
  sha512: string | null;
  primary: boolean;
}

export interface Dependency {
  projectId: string | null;
  versionId: string | null;
  fileName: string | null;
  kind: "required" | "optional" | "incompatible" | "embedded";
}

export interface ProjectVersion {
  platform: Platform;
  projectId: string;
  id: string;
  name: string | null;
  number: string;
  channel: Channel;
  published: number | null;
  gameVersions: string[];
  loaders: string[];
  files: ProjectFile[];
  dependencies: Dependency[];
  downloads: number;
  changelog: string | null;
}

export const versionName = (v: ProjectVersion) => (v.name && v.name.length ? v.name : v.number);

export interface SearchQuery {
  text: string;
  type: ProjectType | null;
  gameVersion: string | null;
  loaders: string[];
  categories: string[];
  environment: Environment;
  openSourceOnly: boolean;
  sort: Sort;
  offset: number;
  limit: number;
}

export interface SearchResult {
  page: { hits: ProjectSummary[]; offset: number; total: number };
  installed: string[];
  because: string[] | null;
}

export interface Category {
  id: string;
  name: string;
  type: ProjectType | null;
  header: string | null;
}

export interface ContentSettings {
  view: "list" | "grid" | "compact";
  cardSize: number;
  showCategories: boolean;
  favorites: string[];
  recentSearches: string[];
  curseforge: boolean;
  lumoraCategories: string[];
}

export interface ContentInstance {
  key: string;
  name: string;
  kind: string;
  kindLabel: string;
  minecraftVersion: string;
  icon: string | null;
  loaders: string[];
  supported: boolean;
}

export type Severity = "block" | "warn";

export interface Issue {
  severity: Severity;
  code: string;
  text: Msg;
  hint: Msg | null;
}

export type NodeStatus = "new" | "update" | "installed" | "optional" | "missing" | "conflict";

export interface TreeNode {
  projectId: string;
  title: string;
  iconUrl: string | null;
  versionNumber: string | null;
  relation: Dependency["kind"] | null;
  status: NodeStatus;
  reason: Msg | null;
  children: TreeNode[];
}

export interface Step {
  projectId: string;
  title: string;
  type: ProjectType;
  key: string;
  replacesKey: string | null;
  size: number;
}

export interface Plan {
  tree: TreeNode;
  issues: Issue[];
  steps: Step[];
  downloadBytes: number;
  blocked: boolean;
}

export interface Outcome {
  installed: string[];
  replaced: string[];
}

export interface InstallRequest {
  instance: string;
  platform: Platform;
  projectId: string;
  versionId: string;
  type: ProjectType;
  optional: string[];
  world: string | null;
}

export interface InstallProgress {
  projectId: string;
  bytesDone: number;
  bytesTotal: number;
  filesDone: number;
  filesTotal: number;
}

export interface Item {
  type: ProjectType;
  key: string;
  fileName: string;
  enabled: boolean;
  size: number;
  name: string;
  version: string | null;
  description: string | null;
  icon: string | null;
  iconUrl: string | null;
  platform: Platform | null;
  projectId: string | null;
  dependency: boolean;
  pinned: boolean;
  depends: string[];
  authors: string[];
}

export interface Problem {
  kind: "duplicate" | "wrong_loader" | "missing_dependency" | "incompatible";
  files: string[];
  text: Msg;
  hint: Msg;
}

export interface ContentList {
  items: Item[];
  problems: Problem[];
  running: boolean;
}

export interface Counts {
  mods: number;
  resourcepacks: number;
  shaderpacks: number;
  addons: number;
  worlds: number;
}

export interface Addon {
  fileName: string;
  name: string;
  enabled: boolean;
  size: number;
}

export interface World {
  folder: string;
  name: string;
  lastPlayed: number | null;
  mode: string;
  hardcore: boolean;
  icon: string | null;
  datapacks: string[];
}

export type FileKind = "mod" | "modpack" | "resource_pack" | "datapack" | "shader" | "world" | "instance_archive" | "unknown";

export interface Classified {
  path: string;
  name: string;
  kind: FileKind;
  folder: boolean;
}

export interface FilesResult {
  added: string[];
  refused: Msg[];
  existing: string[];
}

export interface Update {
  key: string;
  title: string;
  type: ProjectType;
  platform: Platform;
  current: string | null;
  latest: ProjectVersion;
}

export const content = {
  settings: () => invoke<ContentSettings>("discover_settings"),
  setView: (view: string, cardSize: number) => invoke<ContentSettings>("discover_set_view", { view, cardSize }),
  toggleFavorite: (key: string) => invoke<ContentSettings>("discover_toggle_favorite", { key }),
  rememberSearch: (text: string | null) => invoke<ContentSettings>("discover_remember_search", { text }),
  instances: (projectType: ProjectType | null) => invoke<ContentInstance[]>("content_instances", { projectType }),
  search: (request: { mode: string; platform: Platform | null; query: SearchQuery; lumoraCategories: string[]; instance: string | null }) =>
    invoke<SearchResult>("content_search", { request }),
  categories: (platform: Platform) => invoke<Category[]>("content_categories", { platform }),
  project: (platform: Platform, id: string) => invoke<ProjectPage>("content_project", { platform, id }),
  projects: (platform: Platform, ids: string[]) => invoke<ProjectSummary[]>("content_projects", { platform, ids }),
  versions: (platform: Platform, id: string, loaders: string[], gameVersions: string[]) =>
    invoke<ProjectVersion[]>("content_versions", { platform, id, loaders, gameVersions }),
  changelog: (platform: Platform, projectId: string, versionId: string) => invoke<string | null>("content_changelog", { platform, projectId, versionId }),
  openPage: (platform: Platform, projectType: ProjectType | null, id: string) => invoke<void>("content_open_page", { platform, projectType, id }),
  openLink: (platform: Platform, projectId: string, url: string) => invoke<void>("content_open_link", { platform, projectId, url }),
  plan: (request: InstallRequest) => invoke<Plan>("content_plan", { request }),
  install: (request: InstallRequest) => invoke<Outcome>("content_install", { request }),
  cancel: () => invoke<void>("content_cancel"),
  onProgress: (f: (p: InstallProgress) => void): Promise<UnlistenFn> => listen<InstallProgress>("content-progress", (e) => f(e.payload)),
  counts: (instance: string) => invoke<Counts>("content_counts", { instance }),
  list: (instance: string, section: string) => invoke<ContentList>("content_list", { instance, section }),
  setEnabled: (instance: string, projectType: ProjectType, keys: string[], enabled: boolean) =>
    invoke<string[]>("content_set_enabled", { instance, projectType, keys, enabled }),
  remove: (instance: string, projectType: ProjectType, keys: string[]) => invoke<string[]>("content_remove", { instance, projectType, keys }),
  setPinned: (instance: string, projectType: ProjectType, key: string, pinned: boolean) =>
    invoke<void>("content_set_pinned", { instance, projectType, key, pinned }),
  reveal: (instance: string, projectType: ProjectType, key: string) => invoke<void>("content_reveal", { instance, projectType, key }),
  openFolder: (instance: string, section: string, world: string | null = null) => invoke<void>("content_open_folder", { instance, section, world }),
  pickFiles: () => invoke<string[]>("content_pick_files"),
  classify: (paths: string[]) => invoke<Classified[]>("content_classify", { paths }),
  addFiles: (instance: string, paths: string[], world: string | null, replace: string[]) =>
    invoke<FilesResult>("content_add_files", { instance, paths, world, replace }),
  transfer: (instance: string, projectType: ProjectType, keys: string[], to: string) =>
    invoke<FilesResult>("content_transfer", { instance, projectType, keys, to }),
  export: (instance: string, projectType: ProjectType, keys: string[]) => invoke<number | null>("content_export", { instance, projectType, keys }),
  addons: (instance: string) => invoke<Addon[]>("content_addons", { instance }),
  setAddonEnabled: (instance: string, fileName: string, enabled: boolean) => invoke<void>("content_addon_set_enabled", { instance, fileName, enabled }),
  worlds: (instance: string) => invoke<World[]>("content_worlds", { instance }),
  removeDatapack: (instance: string, world: string, name: string) => invoke<void>("content_datapack_remove", { instance, world, name }),
  updates: (instance: string) => invoke<Update[]>("content_updates", { instance }),
  applyUpdates: (instance: string, updates: { platform: Platform; projectId: string; versionId: string; type: ProjectType }[]) =>
    invoke<{ updated: string[]; failed: [string, { key: string; args: string[] }][] }>("content_apply_updates", { instance, updates }),
};

// ---- pictures of the platforms: loaded by Rust (trusted hosts only), kept for the session

const pictures = new Map<string, Promise<string | null>>();

export function picture(url: string | null | undefined): Promise<string | null> {
  if (!url) return Promise.resolve(null);
  let p = pictures.get(url);
  if (!p) {
    p = invoke<string>("content_image", { url }).catch(() => null);
    pictures.set(url, p);
    if (pictures.size > 800) pictures.delete(pictures.keys().next().value!);
  }
  return p;
}

// ---- presentation helpers (Swing Ui.count / Ui.size, loader names)

export function count(n: number): string {
  const lang = navigator.language || "en";
  const one = (v: number) => v.toLocaleString(lang, { minimumFractionDigits: 1, maximumFractionDigits: 1 });
  if (n >= 1_000_000) return one(n / 1_000_000) + t("format.million");
  if (n >= 10_000) return one(n / 1000) + t("format.thousand");
  return n.toLocaleString(lang);
}

export function size(bytes: number): string {
  if (bytes >= 1024 * 1024) return (bytes / 1048576).toLocaleString(navigator.language || "en", { minimumFractionDigits: 1, maximumFractionDigits: 1 }) + " MB";
  return Math.max(1, Math.floor(bytes / 1024)) + " KB";
}

const LOADER_LABELS: Record<string, string> = {
  fabric: "Fabric",
  quilt: "Quilt",
  forge: "Forge",
  neoforge: "NeoForge",
  vanilla: "Vanilla",
  lumora: "Lumora",
  iris: "Iris",
  optifine: "OptiFine",
  minecraft: "Minecraft",
};

export const loaderLabel = (l: string) => LOADER_LABELS[l] ?? l;
export const platformLabel = (p: Platform) => (p === "modrinth" ? "Modrinth" : "CurseForge");

/** "discover.mcat.<id>" if translated, else the platform's name with a capital. */
export function categoryLabel(id: string, name?: string): string {
  const k = `discover.mcat.${id}`;
  const v = t(k);
  if (v !== k) return v;
  const n = name ?? id;
  return n.charAt(0).toUpperCase() + n.substring(1).replace(/-/g, " ");
}
