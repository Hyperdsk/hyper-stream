export type DownloadKey = 'apk' | 'macArm' | 'macIntel' | 'msi' | 'winZip' | 'flatpak' | 'deb' | 'tar'
export type DownloadFile = { name: string, url: string, size: number, version: string }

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

/**
 * The newest file for each platform, read from GitHub while the site is built, so visitors' browsers
 * never contact GitHub until they click. Some releases are Android-only, so each platform takes the
 * newest release that has its file. Empty when GitHub can't be reached: buttons then open the release page.
 */
export function useDownloads() {
  return useAsyncData('downloads', async () => {
    const files: Partial<Record<DownloadKey, DownloadFile>> = {}
    try {
      const { githubToken, public: { repoUrl } } = useRuntimeConfig()
      const repo = repoUrl.replace('https://github.com/', '')
      const releases = await $fetch<GhRelease[]>(`https://api.github.com/repos/${repo}/releases?per_page=30`, {
        headers: { 'Accept': 'application/vnd.github+json', 'User-Agent': 'hyperstream-website', ...(githubToken ? { Authorization: `Bearer ${githubToken}` } : {}) },
        timeout: 15000,
      })
      // GitHub lists newest first
      for (const r of releases) {
        if (r.draft || r.prerelease) continue
        for (const [key, re] of Object.entries(patterns) as [DownloadKey, RegExp][]) {
          if (files[key]) continue
          const a = r.assets.find(x => re.test(x.name))
          if (a) files[key] = { name: a.name, url: a.browser_download_url, size: a.size, version: r.tag_name.replace(/^v/, '') }
        }
      }
    }
    catch (e) {
      console.warn('[downloads] Could not read GitHub releases; download buttons will open the release page.', e)
    }
    return files
  }, { default: () => ({}) })
}

export function formatSize(bytes: number) {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(1)} GB` : `${Math.round(bytes / 1e6)} MB`
}
