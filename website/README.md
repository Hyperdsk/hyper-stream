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

The download buttons, file sizes and version number follow every new release on their own, with no rebuild and nothing outside this folder (`app/composables/useDownloads.ts`):

1. When the site is built, it reads GitHub Releases and writes the links into the page, so they work even without JavaScript.
2. When someone opens the page, their browser asks GitHub for the newest release (at most every 30 minutes per visitor) and swaps in any newer file and version.

Optional: add `NUXT_GITHUB_TOKEN` (a GitHub token with no scopes) to Vercel's environment variables, so builds read releases with a higher rate limit than GitHub's 60 anonymous requests an hour.

If GitHub can't be reached, the buttons keep the links from the last build, or open the release page.
