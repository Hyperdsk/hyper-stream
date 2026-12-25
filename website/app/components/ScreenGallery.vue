<script setup lang="ts">

// Every screen captured from the app, using only the free demo films
const shots = [
  { img: '/screens/player.jpg', title: 'The player', text: 'Tears of Steel playing, with every control along the bottom.' },
  { img: '/screens/home.jpg', title: 'Home', text: 'A featured title up top, rows of films and shows below.' },
  { img: '/screens/movies.jpg', title: 'Movies', text: 'Browse films on their own, with posters and plots.' },
  { img: '/screens/details.jpg', title: 'Details', text: 'Plot, year, rating and cast before you press play.' },
  { img: '/screens/sources.jpg', title: 'Sources', text: 'Every link a film has; if one fails, pick the next.' },
  { img: '/screens/extensions.jpg', title: 'Extensions', text: 'Add a repository by link or code, then install what you want.' },
  { img: '/screens/settings.jpg', title: 'Settings', text: 'Sync, themes, accent colours and player options.' },
]

const dialog = ref<HTMLDialogElement>()
const current = ref(0)
// The full-size picture loads only once the viewer is opened
const opened = ref(false)
const shot = computed(() => shots[current.value]!)
let opener: HTMLElement | null = null

function show(i: number, e: MouseEvent) {
  current.value = i
  opener = e.currentTarget as HTMLElement
  opened.value = true
  dialog.value?.showModal()
  if (!window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    import('gsap').then(({ default: gsap }) => gsap.fromTo('.viewer-figure', { scale: 0.86, rotate: -2, opacity: 0 }, { scale: 1, rotate: 0, opacity: 1, duration: 0.5, ease: 'expo.out' }))
  }
}
function go(d: number) { current.value = (current.value + d + shots.length) % shots.length }
function close() { dialog.value?.close() }
function onKey(e: KeyboardEvent) {
  if (e.key === 'ArrowRight') go(1)
  else if (e.key === 'ArrowLeft') go(-1)
}
// Clicking the dark area around the picture closes it
function onBackdrop(e: MouseEvent) { if (e.target === dialog.value) close() }
function onClose() { opener?.focus() }
</script>

<template>
  <ul class="gallery">
    <li v-for="(s, i) in shots" :key="s.img" :class="`g-${i}`">
      <button type="button" class="lobby-card" @click="show(i, $event)">
        <img
          :src="s.img.replace('.jpg', '-800.jpg')"
          :srcset="`${s.img.replace('.jpg', '-800.jpg')} 800w, ${s.img} 1600w`"
          :sizes="i === 0 ? '(max-width: 560px) 92vw, (max-width: 1080px) 46vw, 46vw' : '(max-width: 560px) 92vw, (max-width: 1080px) 46vw, 23vw'"
          :alt="`${s.title} screen in Hyper Stream`"
          width="1600"
          height="990"
          loading="lazy"
          decoding="async"
        >
        <span class="visually-hidden">Open full size:</span>
        <span class="lobby-caption">
          <b>{{ s.title }}</b>
          <span>{{ s.text }}</span>
        </span>
      </button>
    </li>
  </ul>

  <dialog ref="dialog" class="viewer" aria-label="Screenshot viewer" @keydown="onKey" @click="onBackdrop" @close="onClose">
    <figure class="viewer-figure">
      <img v-if="opened" :src="shot.img" :alt="`${shot.title} screen in Hyper Stream`" width="1600" height="990">
      <figcaption>
        <b>{{ shot.title }}</b>
        <span>{{ shot.text }}</span>
        <span class="viewer-count">{{ current + 1 }} / {{ shots.length }}</span>
      </figcaption>
    </figure>
    <div class="viewer-controls">
      <button type="button" class="spin" aria-label="Previous screenshot" @click="go(-1)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m15 18-6-6 6-6" /></svg>
      </button>
      <button type="button" class="spin" aria-label="Next screenshot" @click="go(1)">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m9 18 6-6-6-6" /></svg>
      </button>
      <button type="button" class="btn btn-sm viewer-close" @click="close">Close</button>
    </div>
  </dialog>
</template>
