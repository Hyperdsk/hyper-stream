<script setup lang="ts">

// Each promise is a cover on the rack; the art is a film still cropped from the app's own screens
const covers = [
  { spine: 'Every Screen', title: 'Every Screen', lines: ['One library on your', '<em>phone, laptop and TV!</em>'], img: '/screens/cover-1.jpg', pos: 'center', alt: 'Hyper Stream Home screen' },
  { spine: 'Made for TV', title: 'Made for the TV', lines: ['Pick up the remote.', '<em>No mouse required!</em>'], img: '/screens/cover-2.jpg', pos: 'center', alt: 'Hyper Stream Movies screen' },
  { spine: 'No Ads', title: 'No Ads. Ever.', lines: ['Nothing watches', '<em>what you watch!</em>'], img: '/screens/cover-3.jpg', pos: 'center', alt: 'A film’s details page in Hyper Stream' },
  { spine: 'Pick a Source', title: 'Pick Your Source', lines: ['One link fails?', '<em>The next takes over!</em>'], img: '/screens/cover-4.jpg', pos: 'center', alt: 'Hyper Stream player with its sources list open' },
  { spine: 'Extensions', title: 'Your Extensions', lines: ['Add a repository.', '<em>Choose every one.</em>'], img: '/screens/cover-5.jpg', pos: 'center', alt: 'Hyper Stream Extensions screen' },
  { spine: 'Sync', title: 'Start Here. Finish There.', lines: ['Progress follows you', '<em>from TV to phone!</em>'], img: '/screens/cover-6.jpg', pos: 'center', alt: 'Hyper Stream Settings with sync' },
]

const active = ref(0)
const emit = defineEmits<{ change: [img: string, alt: string] }>()
onMounted(() => emit('change', covers[0]!.img, covers[0]!.alt))
const root = ref<HTMLElement>()
const books = ref<HTMLElement[]>([])
let gsapRef: typeof import('gsap').default | undefined
const reduce = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches

function open(i: number) {
  const next = (i + covers.length) % covers.length
  if (next === active.value) return
  active.value = next
  emit('change', covers[next]!.img, covers[next]!.alt)
  if (reduce()) return
  // The chosen cover turns face-out, swinging from its spine
  nextTick(() => {
    const cover = books.value[next]?.querySelector('.cover')
    if (cover) gsapRef?.fromTo(cover, { rotateY: -78, opacity: 0.4 }, { rotateY: 0, opacity: 1, duration: 0.75, ease: 'expo.out' })
  })
}

// The rack turns on its own every few seconds; hovering, focusing or a hidden tab holds it,
// the pause button stops it, and reduced motion never starts it
const playing = ref(true)
const held = ref(false)
let timer: ReturnType<typeof setInterval> | undefined
let firstTurn: ReturnType<typeof setTimeout> | undefined
function schedule(first = false) {
  clearInterval(timer)
  clearTimeout(firstTurn)
  if (!playing.value || held.value || reduce() || document.hidden) return
  // The first turn waits until the page has long finished loading, so it never delays the first paint
  firstTurn = setTimeout(() => {
    open(active.value + 1)
    timer = setInterval(() => open(active.value + 1), 4500)
  }, first ? 9000 : 4500)
}
function togglePlay() { playing.value = !playing.value; schedule() }
const hold = (v: boolean) => { held.value = v; schedule() }
function step(d: number) { open(active.value + d); schedule() }

function onKey(e: KeyboardEvent) {
  if (e.key === 'ArrowRight') { e.preventDefault(); step(1) }
  else if (e.key === 'ArrowLeft') { e.preventDefault(); step(-1) }
}

let startX = 0
const onDown = (e: PointerEvent) => { startX = e.clientX }
const onUp = (e: PointerEvent) => {
  const dx = e.clientX - startX
  if (Math.abs(dx) > 40) step(dx < 0 ? 1 : -1)
}

let ctx: { revert: () => void } | undefined
onMounted(async () => {
  if (reduce()) { playing.value = false; return }
  schedule(true)
  document.addEventListener('visibilitychange', () => schedule())
  const { default: gsap } = await import('gsap')
  gsapRef = gsap
  // One orchestrated arrival: the rack swings round and the books drop into their slots
  ctx = gsap.context(() => {
    gsap.from('.rack-body', { rotateY: -36, duration: 1.4, ease: 'expo.out' })
    gsap.from('.book', { y: -60, duration: 0.9, ease: 'back.out(1.6)', stagger: 0.07, delay: 0.15, clearProps: 'transform' })
  }, root.value)
})
onBeforeUnmount(() => { ctx?.revert(); clearInterval(timer); clearTimeout(firstTurn) })
</script>

<template>
  <div
    ref="root"
    class="rack"
    role="region"
    aria-roledescription="carousel"
    aria-label="Why Hyper Stream: spin the rack"
    @keydown="onKey"
    @pointerdown="onDown"
    @pointerup="onUp"
    @mouseenter="hold(true)"
    @mouseleave="hold(false)"
    @focusin="hold(true)"
    @focusout="hold(false)"
  >
    <div class="rack-body">
    <div class="rack-frame">
      <div class="rack-row">
        <button
          v-for="(c, i) in covers"
          :key="c.title"
          ref="books"
          type="button"
          class="book"
          :class="{ open: i === active }"
          :aria-current="i === active ? 'true' : undefined"
          @click="open(i); schedule()"
        >
          <span class="visually-hidden">{{ c.title }}: {{ c.lines.join(' ').replace(/<[^>]+>/g, '') }}</span>
          <span class="spine" aria-hidden="true">
            <span class="spine-title">{{ c.spine }}</span>
            <span class="spine-no">No.{{ i + 1 }}</span>
          </span>
          <span class="cover" aria-hidden="true">
            <span class="cover-art">
              <img :src="c.img" :alt="c.alt" width="720" height="400" :style="{ objectPosition: c.pos }" :loading="i === 0 ? 'eager' : 'lazy'" :fetchpriority="i === 0 ? 'high' : 'low'">
            </span>
            <span class="cover-box">No.{{ i + 1 }}</span>
            <span class="cover-title">{{ c.title }}</span>
            <span class="cover-lines"><span v-for="l in c.lines" :key="l" v-html="l" /></span>
          </span>
        </button>
      </div>
    </div>
    <div class="rack-shelf">
      <p>Take it home.</p>
      <span class="sticker">FREE</span>
    </div>
    </div>
    <div class="rack-controls">
      <button type="button" class="spin" aria-label="Previous cover" @click="step(-1)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m15 18-6-6 6-6" /></svg>
      </button>
      <button type="button" class="spin" aria-label="Next cover" @click="step(1)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
      </button>
      <button type="button" class="spin" :aria-label="playing ? 'Pause the rack' : 'Play the rack'" :aria-pressed="!playing" @click="togglePlay">
        <svg v-if="playing" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="6" y="5" width="4" height="14" rx="1" /><rect x="14" y="5" width="4" height="14" rx="1" /></svg>
        <svg v-else viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M8 5.5v13a1 1 0 0 0 1.5.86l10.5-6.5a1 1 0 0 0 0-1.72L9.5 4.64A1 1 0 0 0 8 5.5Z" /></svg>
      </button>
      <span class="rack-hint">Spin the rack</span>
      <span class="rack-count" aria-live="polite">{{ active + 1 }} / {{ covers.length }}</span>
    </div>
  </div>
</template>
