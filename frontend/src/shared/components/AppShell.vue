<script setup lang="ts">
import type { ShellKey } from '@/shared/navigation'

import AppSidebar from './AppSidebar.vue'

defineProps<{
  active: ShellKey
}>()
</script>

<template>
  <!-- Root element: listeners and attrs from the page (e.g. drag & drop) fall through here. -->
  <main class="relative flex h-screen min-w-[1024px] overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar :active="active" />
    <section class="min-w-0 flex-1 overflow-y-auto" data-shell-scroll>
      <div class="w-full px-10 py-7">
        <slot />
      </div>
    </section>
    <slot name="overlay" />
  </main>
</template>
