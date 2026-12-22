# Hyper Stream website

Landing page, privacy policy and terms, built with Nuxt 4 and Vue and prerendered to static HTML.

```bash
npm install
npm run dev        # http://localhost:4173
npm run generate   # static site in .output/public
```

- Pages: `app/pages/` (`index.vue`, `privacy.vue`, `terms.vue`); header and footer: `app/layouts/default.vue`; 404: `app/error.vue`.
- SEO: `usePageSeo()` and `useJsonLd()` in `app/composables/usePageSeo.ts` set the title, description, canonical link, Open Graph, X/Twitter tags and schema markup for each page.
- `sitemap.xml` and `robots.txt` are made by `server/routes/` and prerendered. Add new pages to the list in `server/routes/sitemap.xml.ts`.

## Deploy on Vercel

Import the repository and set **Root Directory** to `website`. `vercel.json` sets the build (`npm run generate`), output folder and security headers.

## Moving to your own domain

The address is set once, in `runtimeConfig.public.siteUrl` in `nuxt.config.ts`. Change it there, or set `NUXT_PUBLIC_SITE_URL=https://your-domain` in Vercel's environment variables, then redeploy. Afterwards submit `https://your-domain/sitemap.xml` in Google Search Console and Bing Webmaster Tools.

When the app's version changes, update `appVersion` in `nuxt.config.ts`.

## Download links and version update themselves

The download buttons, file sizes and version number are read from GitHub Releases when the site is built (`app/composables/useDownloads.ts`). Every release rebuilds the site:

- `android-release.yml` and `release-all.yml` ping a Vercel deploy hook right after they publish.
- `.github/workflows/website-deploy.yml` does the same for releases published, edited or deleted by hand, on a manual run, and once a day as a safety net.

One-time setup:

1. In Vercel: **Project → Settings → Git → Deploy Hooks**, create a hook for the `master` branch and copy its URL.
2. In GitHub: **Settings → Secrets and variables → Actions**, add it as `VERCEL_DEPLOY_HOOK`.
3. In Vercel: **Project → Settings → Environment Variables**, add `NUXT_GITHUB_TOKEN` (a GitHub token with no scopes is enough). Builds then read releases with a higher rate limit than GitHub's 60 requests an hour for anonymous calls.

If GitHub can't be reached during a build, the buttons fall back to the release page instead of breaking.
