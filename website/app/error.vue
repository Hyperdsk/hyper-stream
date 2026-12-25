<script setup lang="ts">
import type { NuxtError } from '#app'

const props = defineProps<{ error: NuxtError }>()
const notFound = computed(() => props.error.statusCode === 404)

useSeoMeta({ title: () => (notFound.value ? 'Page not found' : 'Something went wrong') + ' – Hyper Stream', robots: 'noindex' })
</script>

<template>
  <NuxtLayout>
    <main id="main" class="legal" style="text-align:center">
      <h1>{{ notFound ? 'Page not found' : 'Something went wrong' }}</h1>
      <p>{{ notFound ? "That page doesn't exist. It may have moved." : 'Please try again in a moment.' }}</p>
      <p><a class="btn" href="/" @click.prevent="clearError({ redirect: '/' })">Go to the home page</a></p>
    </main>
  </NuxtLayout>
</template>
