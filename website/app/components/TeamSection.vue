<script setup lang="ts">
const { repoUrl } = useRuntimeConfig().public
const { data: team } = await useContributors()
const total = computed(() => team.value.reduce((n, c) => n + c.commits, 0) || 1)
</script>

<template>
  <section id="team" class="section team-section" aria-labelledby="team-title">
    <div class="wrap team-layout">
      <div class="team-head">
        <h2 id="team-title">The people building Hyper Stream</h2>
        <p class="section-intro">Hyper Stream is open source and made by a small team. Every number here comes from the project's commit history.</p>
        <a class="btn btn-line" :href="repoUrl">Contribute on GitHub</a>
      </div>

      <ul v-if="team.length" class="team">
        <li v-for="c in team" :key="c.login" class="member">
          <img :src="c.avatar" alt="" width="88" height="88" loading="lazy">
          <div class="member-body">
            <h3>{{ c.name }}</h3>
            <a class="member-handle" :href="c.url">@{{ c.login }}</a>
            <div class="member-share" :aria-label="`${c.commits} of ${total} commits`">
              <span class="member-count">{{ c.commits }}</span>
              <span class="member-unit">{{ c.commits === 1 ? 'commit' : 'commits' }}</span>
              <span class="member-bar" aria-hidden="true"><i :style="{ width: `${Math.max(4, (c.commits / total) * 100)}%` }" /></span>
            </div>
          </div>
        </li>
      </ul>
    </div>
  </section>
</template>
