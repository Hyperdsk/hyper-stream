<script setup lang="ts">
const { releasesUrl } = useRuntimeConfig().public
const { data: files } = await useDownloads()

type Step = { title: string, html: string, cmd?: string, warn?: string }
type Platform = { id: string, label: string, downloads: { key: DownloadKey, label: string }[], needs: string, steps: Step[] }

// Step text is fixed markup written here, never user input, so v-html is safe
const platforms: Platform[] = [
  {
    id: 'android',
    label: 'Android & TV',
    downloads: [{ key: 'apk', label: 'Download the APK' }],
    needs: 'Android 8.0 or later. One APK works on phones, tablets, Android TV and Google TV.',
    steps: [
      { title: 'Download the APK', html: 'On your phone or tablet, open the latest release and tap the file that ends in <span class="path">-android-and-tv.apk</span>.' },
      { title: 'Allow the install', html: 'Android asks whether your browser may install apps. Tap <span class="path">Settings</span>, turn on <span class="path">Allow from this source</span>, then go back.' },
      { title: 'Install and open', html: 'Tap <span class="path">Install</span>, then <span class="path">Open</span>. Hyper Stream starts on the Home screen.' },
      {
        title: 'On Android TV or Google TV',
        html: 'Install a downloader or file-manager app from the Play Store, and in it open the release link to download the APK. Then go to <span class="path">Settings → Apps → Security &amp; restrictions → Unknown sources</span> and allow that app. Open the APK to install. On Google TV the setting is under <span class="path">Settings → System → About</span>: select <span class="path">Android TV OS build</span> seven times to turn on developer options first.',
      },
    ],
  },
  {
    id: 'mac',
    label: 'Mac',
    downloads: [{ key: 'macArm', label: 'Apple silicon (M1 and later)' }, { key: 'macIntel', label: 'Intel Mac' }],
    needs: 'VLC installed in Applications. The app plays video through it.',
    steps: [
      { title: 'Install VLC', html: 'Download VLC from <a href="https://www.videolan.org/vlc/">videolan.org</a> and drag it into Applications.' },
      { title: 'Download Hyper Stream', html: 'Pick the <span class="path">apple-silicon</span> file for Macs with M-series chips, or <span class="path">intel</span> for older Macs. Not sure? Open the Apple menu, choose <span class="path">About This Mac</span>, and look at Chip.' },
      { title: 'Move it to Applications', html: 'Open the .dmg and drag Hyper Stream into the Applications folder.' },
      {
        title: 'Open it the first time',
        html: 'The app isn\'t notarized by Apple, so macOS stops it the first time. Open <span class="path">System Settings → Privacy &amp; Security</span>, scroll down and click <span class="path">Open Anyway</span>. After that it opens normally.',
        warn: 'On macOS 14 and earlier you can instead right-click the app and choose Open.',
      },
    ],
  },
  {
    id: 'windows',
    label: 'Windows',
    downloads: [{ key: 'msi', label: 'Installer (.msi)' }, { key: 'winZip', label: 'Portable (.zip)' }],
    needs: '64-bit Windows 10 or 11, and VLC 64-bit.',
    steps: [
      { title: 'Install VLC', html: 'Download the 64-bit VLC installer from <a href="https://www.videolan.org/vlc/">videolan.org</a> and run it.' },
      { title: 'Run the installer', html: 'Download the <span class="path">.msi</span> and open it. If Windows shows <span class="path">Windows protected your PC</span>, click <span class="path">More info</span>, then <span class="path">Run anyway</span>.' },
      { title: 'Open Hyper Stream', html: 'Find Hyper Stream in the Start menu.' },
      { title: 'Prefer no installer?', html: 'Download the portable <span class="path">.zip</span>, extract it anywhere, and open <span class="path">HyperStream.exe</span> inside. It updates itself the same way.' },
    ],
  },
  {
    id: 'linux',
    label: 'Linux',
    downloads: [{ key: 'flatpak', label: 'Flatpak (VLC included)' }, { key: 'deb', label: 'Debian / Ubuntu (.deb)' }, { key: 'tar', label: 'Portable (.tar.gz)' }],
    needs: 'A 64-bit distribution. The Flatpak has everything inside; the others need VLC.',
    steps: [
      { title: 'Flatpak (any distribution)', html: 'Download the <span class="path">.flatpak</span> file and install it for your user:', cmd: 'flatpak install --user HyperStream-*.flatpak' },
      { title: 'Debian, Ubuntu, Mint', html: 'Or download the <span class="path">.deb</span> and install it together with VLC:', cmd: 'sudo apt install ./HyperStream-*.deb vlc' },
      { title: 'Any other distribution', html: 'Or extract the <span class="path">.tar.gz</span>, install VLC with your package manager, and run:', cmd: 'HyperStream/bin/HyperStream' },
    ],
  },
]

const firstRun: Step[] = [
  { title: 'Add a repository', html: 'Open <span class="path">Extensions</span> in the top bar. Paste a repository link or short code into <span class="path">Repository link, code, or "all"</span> and choose <span class="path">Add</span>. Only add repositories you trust: extensions run code on your device.' },
  { title: 'Install extensions', html: 'Open the repository and choose <span class="path">Install</span> on the extensions you want. Their titles appear on Home. Installed extensions update when the app starts.' },
  { title: 'Want to try it first?', html: 'Turn on <span class="path">Settings → Extensions → Show demo provider with open movies</span>. It adds Big Buck Bunny, Tears of Steel and other free test videos.' },
  { title: 'Sync your devices (optional)', html: 'In <span class="path">Settings → Sync</span>, sign in with your email. On a TV, sign in with a code instead: on a signed-in phone or Mac, open <span class="path">Settings → Sync → Sign in another device</span>.' },
  { title: 'Stay up to date', html: '<span class="path">Settings → Updates</span> checks for new versions about every six hours and installs them when you agree.' },
]

const active = ref('android')
const tabs = ref<HTMLButtonElement[]>([])

onMounted(() => {
  // Open the guide for the device the visitor is on
  const ua = navigator.userAgent
  active.value = /Android/i.test(ua) ? 'android' : /Mac/i.test(ua) ? 'mac' : /Win/i.test(ua) ? 'windows' : /Linux/i.test(ua) ? 'linux' : 'android'
})

function onKey(e: KeyboardEvent, i: number) {
  const step = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0
  if (!step) return
  const next = (i + step + platforms.length) % platforms.length
  active.value = platforms[next]!.id
  tabs.value[next]?.focus()
}

const copied = ref('')
async function copy(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    copied.value = text
    setTimeout(() => { if (copied.value === text) copied.value = '' }, 1800)
  }
  catch {
    copied.value = ''
  }
}
</script>

<template>
  <div class="tabs" role="tablist" aria-label="Your device">
    <button
      v-for="(p, i) in platforms"
      :id="`tab-${p.id}`"
      :key="p.id"
      ref="tabs"
      class="tab"
      role="tab"
      :aria-selected="active === p.id"
      :aria-controls="`panel-${p.id}`"
      :tabindex="active === p.id ? 0 : -1"
      @click="active = p.id"
      @keydown="onKey($event, i)"
    >
      {{ p.label }}
    </button>
  </div>

  <div
    v-for="p in platforms"
    v-show="active === p.id"
    :id="`panel-${p.id}`"
    :key="p.id"
    class="guide"
    role="tabpanel"
    :aria-labelledby="`tab-${p.id}`"
  >
    <ol class="steps">
      <li v-for="s in p.steps" :key="s.title">
        <h3>{{ s.title }}</h3>
        <p v-html="s.html" />
        <div v-if="s.cmd" class="cmd">
          <code>{{ s.cmd }}</code>
          <button type="button" @click="copy(s.cmd)">{{ copied === s.cmd ? 'Copied' : 'Copy' }}</button>
        </div>
        <p v-if="s.warn" class="warn">{{ s.warn }}</p>
      </li>
    </ol>

    <aside class="guide-side">
      <h3>Download for {{ p.label }}</h3>
      <p>{{ p.needs }}</p>
      <div class="dl-list">
        <template v-for="d in p.downloads" :key="d.key">
          <a v-if="files[d.key]" class="dl" :href="files[d.key]!.url" download>
            <span class="dl-label">{{ d.label }}</span>
            <span class="dl-meta narrow">v{{ files[d.key]!.version }}, {{ formatSize(files[d.key]!.size) }}</span>
          </a>
          <a v-else class="dl" :href="releasesUrl">
            <span class="dl-label">{{ d.label }}</span>
            <span class="dl-meta narrow">From the release page</span>
          </a>
        </template>
      </div>
      <p class="narrow small-print">Files come straight from <a :href="releasesUrl">GitHub Releases</a>.</p>
    </aside>
  </div>

  <div class="after">
    <h2>After installing</h2>
    <p class="section-intro">Hyper Stream starts empty: it doesn't include any videos. These steps are the same on every device.</p>
    <ol class="steps">
      <li v-for="s in firstRun" :key="s.title">
        <h3>{{ s.title }}</h3>
        <p v-html="s.html" />
      </li>
    </ol>
  </div>
</template>
