import type { Ref } from 'vue'

export type DownloadKey = 'apk' | 'macArm' | 'macIntel' | 'msi' | 'winZip' | 'flatpak' | 'deb' | 'tar'
export type DownloadFile = { name: string, url: string, size: number, version: string }
type Files = Partial<Record<DownloadKey, DownloadFile>>

// Matched by name ending, like the app's own update checker
const patterns: Record<DownloadKey, RegExp> = {
  apk: /-android-and-tv\.apk$/i,
  macArm: /-macos-apple-silicon\.dmg$/i,
  macIntel: /-macos-intel\.dmg$/i,
  msi: /-windows-x64\.msi$/i,
  winZip: /-windows-x64-portable\.zip$/i,
  flatpak: /-linux-x64\.flatpak$/i,
  deb: /-linux-x64\.deb$/i,
  tar: /-linux-x64\.tar\.gz$/i,
}

type GhRelease = { tag_name: string, draft: boolean, prerelease: boolean, assets: { name: string, browser_download_url: string, size: number }[] }

/** The newest file per platform. Some releases are Android-only, so each platform takes the newest release that has its file. */
function pickNewest(releases: GhRelease[]): Files {
  const files: Files = {}
  // GitHub lists newest first
  for (const r of releases) {
    if (r.draft || r.prerelease) continue
    for (const [key, re] of Object.entries(patterns) as [DownloadKey, RegExp][]) {
      if (files[key]) continue
      const a = r.assets.find(x => re.test(x.name))
      if (a) files[key] = { name: a.name, url: a.browser_download_url, size: a.size, version: r.tag_name.replace(/^v/, '') }
    }
  }
  return files
}

const releasesApi = (repoUrl: string) => `https://api.github.com/repos/${repoUrl.replace('https://github.com/', '')}/releases?per_page=30`
const newer = (a?: DownloadFile, b?: DownloadFile) => !!a && (!b || a.version.localeCompare(b.version, undefined, { numeric: true }) > 0)

const CACHE_KEY = 'hs-releases'
const CACHE_MS = 30 * 60 * 1000
let refreshed = false

/**
 * After a release, the page may still carry the links it was built with. Once it has loaded, the
 * browser asks GitHub for the newest release (at most every 30 minutes per visitor) and swaps in any
 * file that is newer, so the buttons and version follow every release without rebuilding the site.
 */
async function refreshInBrowser(data: Ref<Files>, repoUrl: string) {
  if (refreshed) return
  refreshed = true
  try {
    let releases: GhRelease[] | undefined
    const cached = JSON.parse(sessionStorage.getItem(CACHE_KEY) ?? 'null')
    if (cached && Date.now() - cached.at < CACHE_MS) releases = cached.releases
    if (!releases) {
      releases = await $fetch<GhRelease[]>(releasesApi(repoUrl), { headers: { Accept: 'application/vnd.github+json' }, timeout: 10000 })
      sessionStorage.setItem(CACHE_KEY, JSON.stringify({ at: Date.now(), releases }))
    }
    const latest = pickNewest(releases)
    const next = { ...data.value }
    let changed = false
    for (const key of Object.keys(latest) as DownloadKey[]) {
      if (newer(latest[key], next[key])) { next[key] = latest[key]; changed = true }
    }
    if (changed) data.value = next
  }
  catch {
    // Offline or rate-limited: the links from the build stay, and they still work
  }
}

/**
 * The newest file for each platform. Read from GitHub when the site is built, so the page works with
 * no JavaScript, then refreshed in the browser. Empty when GitHub can't be reached at build time:
 * buttons then open the release page.
 */
export function useDownloads() {
  const { public: { repoUrl } } = useRuntimeConfig()
  const result = useAsyncData('downloads', async () => {
    try {
      const { githubToken } = useRuntimeConfig()
      const releases = await $fetch<GhRelease[]>(releasesApi(repoUrl), {
        headers: { 'Accept': 'application/vnd.github+json', 'User-Agent': 'hyperstream-website', ...(githubToken ? { Authorization: `Bearer ${githubToken}` } : {}) },
        timeout: 15000,
      })
      return pickNewest(releases)
    }
    catch (e) {
      console.warn('[downloads] Could not read GitHub releases; download buttons will open the release page.', e)
      return {} as Files
    }
  }, { default: () => ({}) as Files })
  if (import.meta.client) onMounted(() => { void refreshInBrowser(result.data as Ref<Files>, repoUrl) })
  return result
}

export function formatSize(bytes: number) {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1)} GB` : `${Math.round(bytes / 1e6)} MB`
}
