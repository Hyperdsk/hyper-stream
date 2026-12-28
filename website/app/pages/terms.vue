<script setup lang="ts">
const { siteUrl } = useRuntimeConfig().public

usePageSeo({
  title: 'Terms of Use – Hyper Stream',
  description: 'The terms for using the Hyper Stream app and website: free software under the GPL v3, no content included, and your responsibility for the extensions you use.',
  path: '/terms',
  type: 'article',
})

useJsonLd([
  {
    '@type': 'WebPage',
    '@id': `${siteUrl}/terms`,
    url: `${siteUrl}/terms`,
    name: 'Terms of Use – Hyper Stream',
    isPartOf: { '@id': `${siteUrl}/#website` },
    dateModified: '2026-12-21',
  },
  {
    '@type': 'BreadcrumbList',
    itemListElement: [
      { '@type': 'ListItem', position: 1, name: 'Home', item: `${siteUrl}/` },
      { '@type': 'ListItem', position: 2, name: 'Terms of Use', item: `${siteUrl}/terms` },
    ],
  },
])
</script>

<template>
  <main id="main" class="legal">
    <h1>Terms of Use</h1>
    <p class="updated">Last updated: 21 December 2026</p>

    <p>These terms apply to the Hyper Stream app and this website. By using either, you agree to them. If you don't agree, don't use them.</p>

    <h2>The software and its license</h2>
    <p>Hyper Stream is free software, released under the <a href="https://www.gnu.org/licenses/gpl-3.0.html">GNU General Public License v3</a>. The license gives you the right to use, study, change and share the app. Where these terms and the license differ, the license wins for the software itself.</p>

    <h2>No content included</h2>
    <p>Hyper Stream is a media player. It doesn't include, host, upload or distribute any films, shows or other media, and it doesn't come with any video sources. What it plays depends entirely on the extensions you choose to install.</p>

    <h2>Extensions and your responsibility</h2>
    <p>Extensions are made and published by third parties, not by Hyper Stream. We don't make, review, endorse or control them or the websites they connect to. You are responsible for:</p>
    <ul>
      <li>the extensions and repositories you add;</li>
      <li>making sure you have the right to access and watch whatever you play; and</li>
      <li>following the copyright laws and other laws that apply where you live.</li>
    </ul>
    <p>Don't use Hyper Stream to infringe anyone's copyright or other rights.</p>

    <h2>Acceptable use</h2>
    <p>Don't use the app, the sync service or this website to break the law, to attack or overload our systems or anyone else's, or to get access to other people's accounts or data.</p>

    <h2>Sync accounts</h2>
    <p>Sync is optional. You're responsible for keeping access to your sign-in email safe. We may suspend or remove sync accounts that are used against these terms, and the sync service can change or stop at any time.</p>

    <h2>Updates</h2>
    <p>The app can check GitHub for new versions and install them when you agree. You can turn automatic checks off in Settings → Updates.</p>

    <h2>No warranty</h2>
    <p>Hyper Stream is provided “as is”, without warranty of any kind, express or implied, including warranties of merchantability, fitness for a particular purpose and non-infringement, as described in sections 15 and 16 of the GPL v3.</p>

    <h2>Limitation of liability</h2>
    <p>To the fullest extent the law allows, the Hyper Stream contributors aren't liable for any damages arising from your use of the app, the sync service, this website or any extension, including loss of data.</p>

    <h2>Copyright concerns</h2>
    <p>Hyper Stream hosts no media, so there is nothing on our side to take down. If you believe an extension infringes your rights, contact the extension's developer or the website it connects to. For anything about the Hyper Stream project itself, open an issue on <a href="https://github.com/Hyperdsk/hyper-stream/issues">GitHub</a>.</p>

    <h2>Trademarks</h2>
    <p>Names of third-party services mentioned in the app or on this site belong to their owners. Mentioning them doesn't mean they endorse Hyper Stream.</p>

    <h2>Changes</h2>
    <p>We may update these terms. The new version will be posted on this page with a new date. Continuing to use the app after a change means you accept it.</p>

    <h2>Contact</h2>
    <p>Questions about these terms: open an issue on <a href="https://github.com/Hyperdsk/hyper-stream/issues">GitHub</a>.</p>
  </main>
</template>
