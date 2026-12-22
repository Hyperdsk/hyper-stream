// Static site: `npm run generate` prerenders every page, the sitemap and robots.txt into .output/public.
export default defineNuxtConfig({
  compatibilityDate: '2026-12-01',
  css: ['~/assets/fonts.css', '~/assets/styles.css'],
  runtimeConfig: {
    // Optional, server-only: NUXT_GITHUB_TOKEN raises GitHub's limit when the build reads the releases
    githubToken: '',
    public: {
      // The only place the address is written. Override with NUXT_PUBLIC_SITE_URL when building.
      siteUrl: 'https://hyper-stream.vercel.app',
      // Fallback only: the site shows the newest release's version, read from GitHub at build time
      appVersion: '1.2.17',
      releasesUrl: 'https://github.com/Hyperdsk/hyper-stream/releases/latest',
      repoUrl: 'https://github.com/Hyperdsk/hyper-stream',
    },
  },
  app: {
    head: {
      htmlAttrs: { lang: 'en' },
      meta: [
        { name: 'theme-color', content: '#0b1630' },
        { name: 'application-name', content: 'Hyper Stream' },
        { name: 'apple-mobile-web-app-title', content: 'Hyper Stream' },
      ],
      link: [
        { rel: 'icon', href: '/favicon.svg', type: 'image/svg+xml' },
        { rel: 'icon', href: '/favicon-32.png', sizes: '32x32', type: 'image/png' },
        { rel: 'apple-touch-icon', href: '/apple-touch-icon.png' },
        { rel: 'manifest', href: '/site.webmanifest' },
        // The first screen's faces: brush titles, gothic cover lines and body text
        { rel: 'preload', href: '/fonts/kaushan-script.woff2', as: 'font', type: 'font/woff2', crossorigin: '' },
        { rel: 'preload', href: '/fonts/league-gothic.woff2', as: 'font', type: 'font/woff2', crossorigin: '' },
        { rel: 'preload', href: '/fonts/barlow-400.woff2', as: 'font', type: 'font/woff2', crossorigin: '' },
      ],
    },
  },
  nitro: {
    prerender: {
      crawlLinks: true,
      routes: ['/', '/sitemap.xml', '/robots.txt'],
    },
  },
})
