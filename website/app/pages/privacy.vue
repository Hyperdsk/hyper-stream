<script setup lang="ts">
const { siteUrl } = useRuntimeConfig().public

usePageSeo({
  title: 'Privacy Policy – Hyper Stream',
  description: 'How the Hyper Stream app and website handle your data: no ads, no analytics, and only the online services listed here.',
  path: '/privacy',
  type: 'article',
})

useJsonLd([
  {
    '@type': 'WebPage',
    '@id': `${siteUrl}/privacy`,
    url: `${siteUrl}/privacy`,
    name: 'Privacy Policy – Hyper Stream',
    isPartOf: { '@id': `${siteUrl}/#website` },
    dateModified: '2026-12-21',
  },
  {
    '@type': 'BreadcrumbList',
    itemListElement: [
      { '@type': 'ListItem', position: 1, name: 'Home', item: `${siteUrl}/` },
      { '@type': 'ListItem', position: 2, name: 'Privacy Policy', item: `${siteUrl}/privacy` },
    ],
  },
])
</script>

<template>
  <main id="main" class="legal">
    <h1>Privacy Policy</h1>
    <p class="updated">Last updated: 21 December 2026</p>

    <p>This policy covers the Hyper Stream app on every platform and this website. In short: Hyper Stream has no ads and no analytics, doesn't sell data, and works without an account.</p>

    <h2>Data stored on your device</h2>
    <p>Your library, watch progress, settings, downloads, search history and installed extensions are stored on your device. They stay there unless you turn on sync.</p>

    <h2>Online services the app uses</h2>
    <p>Besides the extensions you install, the app contacts only these services:</p>
    <ul>
      <li><strong>AniSkip, IntroDB, TheIntroDB, AniList and Kitsu</strong> receive a title's name or id, season and episode number when you play an episode, to find intro, recap and credits times. You can turn this off in Settings → Player.</li>
      <li><strong>IMDb</strong> receives a title's name or IMDb id when you open a title, to show ratings and reviews.</li>
      <li><strong>GitHub</strong> receives your app version when the app checks for updates, about every six hours. You can turn this off in Settings → Updates.</li>
      <li><strong>Repositories you added</strong> are contacted when the app starts or Home reloads, to update your extensions. They receive nothing from the app beyond the request itself.</li>
      <li><strong>The sync server (Supabase)</strong> receives your email address and your progress, library, settings, searches and repositories, only if you sign in to sync. Signing out stops it.</li>
    </ul>
    <p>Like any internet request, each of these services can see your IP address. None of them receive anything else that identifies you unless you sign in to sync.</p>

    <h2>Extensions</h2>
    <p>Extensions are made by third parties, not by Hyper Stream. When you use one, it connects to its own websites, which have their own privacy practices. Only install extensions from sources you trust.</p>

    <h2>Sync accounts</h2>
    <p>Sync is optional. If you sign in, your email and synced data are stored with Supabase so they can be shared between your devices. You can sign out at any time. To have your sync account and its data deleted, open an issue on <a href="https://github.com/Hyperdsk/hyper-stream/issues">GitHub</a> and we'll explain how to send the request without posting your email publicly.</p>

    <h2>This website</h2>
    <p>This website uses no cookies, no analytics and no tracking scripts. It contacts only GitHub: for contributors' profile pictures, and to check for the newest release so the download links stay current. Our hosting provider, Vercel, keeps standard server logs (such as IP address, browser and pages requested) for security and operations. Download links lead to GitHub, which has its own <a href="https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement">privacy statement</a>.</p>

    <h2>Children</h2>
    <p>Hyper Stream isn't directed at children under 13 and doesn't knowingly collect personal information from them.</p>

    <h2>Your rights</h2>
    <p>Depending on where you live, you may have the right to access, correct or delete personal data held about you. Since the app keeps data on your device, you can delete it by clearing the app's data or uninstalling it. For sync data, contact us as described above.</p>

    <h2>Changes</h2>
    <p>If this policy changes, the new version will be posted on this page with a new date.</p>

    <h2>Contact</h2>
    <p>Questions about privacy: open an issue on <a href="https://github.com/Hyperdsk/hyper-stream/issues">GitHub</a>.</p>
  </main>
</template>
