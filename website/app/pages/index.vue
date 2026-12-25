<script setup lang="ts">
const { siteUrl, appVersion, releasesUrl, repoUrl } = useRuntimeConfig().public

const description = 'Hyper Stream is a free, open-source media center for Mac, Windows, Linux, Android phones, tablets and Android TV. No ads, no analytics, offline downloads and sync.'

usePageSeo({
  title: 'Hyper Stream – Free Media Center for Mac, Windows, Linux & Android TV',
  description,
  path: '/',
})

// Grouped by the screen people use, instead of one generic feature grid
const screens = [
  {
    name: 'On your phone',
    icon: '<rect x="18" y="4" width="20" height="48" rx="4"/><path d="M25 46h6"/>',
    text: 'Made for one hand.',
    points: ['Double-tap to seek, hold for 2x speed', 'Swipe for brightness and volume', 'Download episodes to watch offline'],
  },
  {
    name: 'On your computer',
    icon: '<rect x="8" y="10" width="40" height="27" rx="3"/><path d="M3 44h50"/>',
    text: 'Made for the desk.',
    points: ['Subtitles, audio tracks and quality', 'Speed, aspect ratio, crop and zoom', 'Mouse and keyboard throughout'],
  },
  {
    name: 'On your TV',
    icon: '<rect x="4" y="8" width="48" height="31" rx="3"/><path d="M20 47h16M28 39v8"/>',
    text: 'Made for the couch.',
    points: ['Full remote navigation', 'Continue watching on the Google TV home screen', 'Sign in with a code from your phone'],
  },
]

// What the player does, beside the real screenshot
const playerFeatures = [
  { title: 'Subtitles and audio tracks', text: 'Pick a language, sync subtitles, switch audio on the fly.' },
  { title: 'Every source, one tap', text: 'See every link a film has; if one fails, the next takes over.' },
  { title: 'Speed, crop and zoom', text: 'Fill a wide TV or a tall phone without black bars.' },
  { title: 'Downloads for later', text: 'Save episodes and films to watch without a connection.' },
]

const services = [
  ['AniSkip, IntroDB, TheIntroDB, AniList, Kitsu', 'Title name or id, season and episode', 'Playing an episode, to find intro and credits times'],
  ['IMDb', 'Title name or IMDb id', 'Opening a title, for ratings and reviews'],
  ['GitHub', 'Your app version', 'Checking for updates, about every six hours'],
  ['Repositories you added', 'Nothing', 'Updating your extensions'],
  ['Sync server (Supabase)', 'Your email, progress, library, settings', 'Only when you sign in to sync'],
]

// One list feeds both the visible FAQ and its schema markup, so they can't drift apart
const faqs = [
  { q: 'Is Hyper Stream free?', a: 'Yes. Hyper Stream is free and open source under the GNU GPL v3. There are no ads, subscriptions or in-app purchases.' },
  { q: 'Does Hyper Stream come with movies or shows?', a: 'No. Hyper Stream contains no video sources and hosts no content. You choose what it plays by installing extensions, and you are responsible for using only sources you have the right to watch.' },
  { q: 'Which devices does Hyper Stream run on?', a: 'macOS on Apple silicon and Intel, Windows, Linux, and Android phones, tablets and Android TV. One APK covers all Android devices.' },
  { q: 'Does Hyper Stream track me?', a: 'No. The app has no analytics and no ads. It contacts a few services to look up titles, skip intros and check for updates, and none of them receive anything that identifies you beyond your IP address unless you sign in to sync.' },
  { q: 'How do I install the Android or TV version?', a: 'Download the android-and-tv APK from the latest release, allow installs from unknown sources for your browser or file manager, and open the file. Updates install from inside the app.' },
]

// Download links and the version both come from GitHub Releases when the site is built;
// every release triggers a rebuild (see .github/workflows/website-deploy.yml)
const { data: files } = await useDownloads()
const latestVersion = computed(() => Object.values(files.value)
  .map(f => f!.version)
  .sort((a, b) => b.localeCompare(a, undefined, { numeric: true }))[0] ?? appVersion)

useJsonLd(() => [
  { '@type': 'WebSite', '@id': `${siteUrl}/#website`, url: `${siteUrl}/`, name: 'Hyper Stream', inLanguage: 'en' },
  {
    '@type': 'SoftwareApplication',
    '@id': `${siteUrl}/#app`,
    name: 'Hyper Stream',
    description: 'A free, open-source media center for Mac, Windows, Linux, Android phones, tablets and Android TV. It plays sources from extensions you add, with no ads and no analytics.',
    url: `${siteUrl}/`,
    image: `${siteUrl}/icon-512.png`,
    applicationCategory: 'MultimediaApplication',
    operatingSystem: 'macOS, Windows, Linux, Android, Android TV',
    softwareVersion: latestVersion.value,
    license: 'https://www.gnu.org/licenses/gpl-3.0.html',
    isAccessibleForFree: true,
    downloadUrl: releasesUrl,
    installUrl: releasesUrl,
    codeRepository: repoUrl,
    offers: { '@type': 'Offer', price: '0', priceCurrency: 'USD' },
    featureList: [...screens.flatMap(s => s.points), ...playerFeatures.map(f => f.title)],
  },
  {
    '@type': 'FAQPage',
    '@id': `${siteUrl}/#faq`,
    mainEntity: faqs.map(f => ({ '@type': 'Question', name: f.q, acceptedAnswer: { '@type': 'Answer', text: f.a } })),
  },
])

const page = ref<HTMLElement>()
// The hero backdrop shows the screen on the cover that faces out
const backdrop = ref({ img: '/screens/cover-1-bg.jpg', key: 0 })
// A tiny pre-blurred copy: the backdrop only carries light, so it costs a few KB and no CSS blur
const onCover = (img: string) => {
  const bg = img.replace('.jpg', '-bg.jpg')
  if (bg !== backdrop.value.img) backdrop.value = { img: bg, key: backdrop.value.key + 1 }
}
useScrollMotion(page)

// The hero offers the file for the visitor's own device; the guide below covers the rest
const os = ref<'android' | 'mac' | 'windows' | 'linux' | null>(null)
onMounted(() => {
  const ua = navigator.userAgent
  os.value = /Android/i.test(ua) ? 'android' : /Mac/i.test(ua) ? 'mac' : /Win/i.test(ua) ? 'windows' : /Linux/i.test(ua) ? 'linux' : null
})
const heroDownload = computed(() => {
  const pick = { android: ['apk', 'Android & TV'], mac: ['macArm', 'Mac'], windows: ['msi', 'Windows'], linux: ['flatpak', 'Linux'] } as const
  if (!os.value) return null
  const [key, label] = pick[os.value]
  const f = files.value[key]
  return f ? { url: f.url, label, meta: `v${f.version}, ${formatSize(f.size)}` } : null
})
</script>


<template>
  <main id="main" ref="page">
    <section class="hero" aria-labelledby="hero-title">
      <div class="hero-backdrop" aria-hidden="true">
        <Transition name="backdrop">
          <img :key="backdrop.key" :src="backdrop.img" alt="" width="240" height="133" decoding="async">
        </Transition>
      </div>
      <div class="wrap hero-grid">
        <h1 id="hero-title" class="hero-title"><span>One app.</span><span>Every screen.</span></h1>
        <div class="hero-pitch">
          <ul class="coverlines">
            <li>Phone. Laptop. TV.</li>
            <li>No ads. No tracking.</li>
            <li>Made for the remote</li>
          </ul>
          <p class="lede">Hyper Stream is a free, open-source media center for Android, Android TV, Mac, Windows and Linux. With sync on, start a film on the TV and finish it on your phone.</p>
        </div>
        <div class="hero-action">
          <div class="cta">
            <a v-if="heroDownload" class="btn" :href="heroDownload.url" download>
              Download for {{ heroDownload.label }} <small>{{ heroDownload.meta }}</small>
            </a>
            <a v-else class="btn" href="#setup">Download free</a>
            <a class="btn btn-line" href="#setup">How to set it up</a>
          </div>
          <p class="hero-note">Free on every platform. Open source under the GPL v3.</p>
        </div>
        <CoverRack class="hero-rack" @change="onCover" />
      </div>
    </section>

    <div class="warning">
      <div class="wrap">
        <strong>No videos included</strong>
        <p>Hyper Stream hosts no content. You choose what it plays by installing extensions, and you're responsible for watching only what you have the right to watch.</p>
      </div>
    </div>

    <section id="screens" class="section" aria-labelledby="showing-title">
      <div class="wrap">
        <h2 id="showing-title">Now showing: the app</h2>
        <p class="lede">Seven real screens from Hyper Stream, playing only free open movies. Open any of them full size.</p>
        <LazyScreenGallery hydrate-on-visible />
        <ul class="showing-list">
          <li v-for="f in playerFeatures" :key="f.title">
            <b>{{ f.title }}</b>
            <span>{{ f.text }}</span>
          </li>
        </ul>
      </div>
    </section>

    <section class="section" aria-labelledby="screens-title">
      <div class="wrap">
        <h2 id="screens-title">Shaped for each screen</h2>
        <p class="lede">The same library everywhere, with controls that fit how you're holding it.</p>
        <div class="pile">
          <article v-for="(sc, i) in screens" :key="sc.name" class="edition">
            <span class="edition-no">No.{{ i + 1 }}</span>
            <div class="edition-head">
              <h3>{{ sc.name }}</h3>
              <p>{{ sc.text }}</p>
            </div>
            <ul class="edition-lines">
              <li v-for="pt in sc.points" :key="pt">{{ pt }}</li>
            </ul>
          </article>
        </div>
      </div>
    </section>

    <section id="setup" class="section on-paper" aria-labelledby="setup-title">
      <div class="wrap">
        <h2 id="setup-title">Set it up in a few minutes</h2>
        <p class="section-intro">Choose your device. Every file comes straight from GitHub Releases, and the app updates itself afterwards.</p>
        <LazySetupGuide hydrate-on-visible />
      </div>
    </section>

    <section id="privacy" class="section on-paper fine-print" aria-labelledby="privacy-title">
      <div class="wrap">
        <h2 id="privacy-title">The fine print</h2>
        <p class="lede">Besides the extensions you install, this is everything the app talks to. <NuxtLink to="/privacy">Read the privacy policy</NuxtLink>.</p>
        <div class="table-wrap">
          <table>
            <thead>
              <tr><th scope="col">Service</th><th scope="col">What it gets</th><th scope="col">When</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in services" :key="row[0]">
                <td v-for="cell in row" :key="cell">{{ cell }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </section>

    <section id="faq" class="section" aria-labelledby="faq-title">
      <div class="wrap">
        <h2 id="faq-title">Questions</h2>
        <div class="faq">
          <details v-for="f in faqs" :key="f.q">
            <summary>{{ f.q }}</summary>
            <p>{{ f.a }}</p>
          </details>
        </div>
      </div>
    </section>

    <LazyTeamSection hydrate-on-visible />
  </main>
</template>
