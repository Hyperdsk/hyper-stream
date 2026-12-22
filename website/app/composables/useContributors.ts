export type Contributor = { login: string, name: string, avatar: string, url: string, commits: number }

// Hyper Stream started here: commits before this date, and outside its own folders, belong to the project it grew from
const SINCE = '2026-10-21T00:00:00Z'
const PATHS = ['appCore', 'androidApp', 'desktopApp', 'backend', 'branding', 'website']
// Bots, CI and translation accounts aren't team members
const notPeople = /\[bot\]$|^(weblate|actions-user|github-actions|dependabot|renovate)$/i
// Commits from a service's own noreply address (not a person's GitHub noreply) are automated
const serviceEmail = /^noreply@(?!users\.noreply\.github\.com)/i

type GhCommit = { sha: string, parents: unknown[], commit: { author: { email: string } }, author: { login: string, avatar_url: string, html_url: string, type: string } | null }

/**
 * Hyper Stream's own contributors, read from GitHub while the site is built, most commits first.
 * Empty when GitHub can't be reached: the section then just links to the contributors page.
 */
export function useContributors() {
  return useAsyncData('contributors', async () => {
    try {
      const { githubToken, public: { repoUrl } } = useRuntimeConfig()
      const repo = repoUrl.replace('https://github.com/', '')
      const headers = { 'Accept': 'application/vnd.github+json', 'User-Agent': 'hyperstream-website', ...(githubToken ? { Authorization: `Bearer ${githubToken}` } : {}) }
      const seen = new Set<string>()
      const people = new Map<string, Contributor>()
      for (const path of PATHS) {
        // shortcut: reads at most 500 commits per folder, raise the page limit if a folder outgrows it
        for (let page = 1; page <= 5; page++) {
          const commits = await $fetch<GhCommit[]>(`https://api.github.com/repos/${repo}/commits`, {
            query: { path, since: SINCE, per_page: 100, page }, headers, timeout: 15000,
          })
          for (const c of commits) {
            if (seen.has(c.sha) || c.parents.length > 1) continue
            seen.add(c.sha)
            const a = c.author
            if (!a || a.type !== 'User' || notPeople.test(a.login) || serviceEmail.test(c.commit.author.email)) continue
            const p = people.get(a.login) ?? { login: a.login, name: a.login, avatar: `${a.avatar_url}${a.avatar_url.includes('?') ? '&' : '?'}s=192`, url: a.html_url, commits: 0 }
            p.commits++
            people.set(a.login, p)
          }
          if (commits.length < 100) break
        }
      }
      // Real names from public profiles; the login stays when a profile has none
      await Promise.all([...people.values()].map(async (p) => {
        const u = await $fetch<{ name: string | null }>(`https://api.github.com/users/${p.login}`, { headers, timeout: 15000 }).catch(() => null)
        if (u?.name) p.name = u.name
      }))
      return [...people.values()].sort((a, b) => b.commits - a.commits)
    }
    catch (e) {
      console.warn('[contributors] Could not read GitHub commits.', e)
      return [] as Contributor[]
    }
  }, { default: () => [] as Contributor[] })
}
