<script setup lang="ts">
const { repoUrl } = useRuntimeConfig().public
const route = useRoute()
const onHome = computed(() => route.path === '/')

const scrolled = ref(false)
const onScroll = () => { scrolled.value = window.scrollY > 24 }
onMounted(() => { onScroll(); window.addEventListener('scroll', onScroll, { passive: true }) })
onBeforeUnmount(() => window.removeEventListener('scroll', onScroll))
</script>

<template>
  <a class="skip" href="#main">Skip to content</a>

  <header class="site-header" :class="{ 'over-hero': onHome, scrolled }">
    <div class="wrap">
      <NuxtLink class="brand" to="/" aria-label="Hyper Stream home">
        <img src="/favicon.svg" alt="" width="38" height="38"><span>Hyper Stream</span>
      </NuxtLink>
      <nav class="nav" aria-label="Main">
        <NuxtLink to="/#screens">Features</NuxtLink>
        <NuxtLink to="/#setup">Setup guide</NuxtLink>
        <NuxtLink to="/#faq">FAQ</NuxtLink>
        <NuxtLink class="btn btn-sm" to="/#setup">Get the app</NuxtLink>
      </nav>
    </div>
  </header>

  <slot />

  <footer class="site-footer">
    <div class="wrap">
      <p>
        © 2026 Hyper Stream. Free software under the
        <a href="https://www.gnu.org/licenses/gpl-3.0.html">GNU GPL v3</a>. Hyper Stream hosts no content.
        <span class="credit">App screenshots show the free open movies Tears of Steel and Big Buck Bunny, © Blender Foundation, <a href="https://creativecommons.org/licenses/by/3.0/">CC BY 3.0</a>.</span>
      </p>
      <nav aria-label="Footer">
        <NuxtLink to="/privacy">Privacy Policy</NuxtLink>
        <NuxtLink to="/terms">Terms of Use</NuxtLink>
        <a :href="repoUrl">GitHub</a>
        <a :href="`${repoUrl}/issues`">Contact</a>
      </nav>
    </div>
  </footer>
</template>
