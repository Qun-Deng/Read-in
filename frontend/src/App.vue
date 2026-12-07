<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()
// The reader opens its book once on mount, so moving to another book (a related note) needs a fresh instance.
const viewKey = computed(() => (route.name === 'reader' ? `reader:${String(route.params.bookId)}` : undefined))
</script>

<template>
  <RouterView v-slot="{ Component }">
    <component :is="Component" v-if="Component" :key="viewKey" />
    <main v-else class="grid min-h-screen place-items-center bg-[#FCFBF9] text-sm text-[#7A7770]" role="status">
      正在加载…
    </main>
  </RouterView>
</template>
