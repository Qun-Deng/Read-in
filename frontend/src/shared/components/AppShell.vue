<script setup lang="ts">
import type { ShellKey } from '@/shared/navigation'

import AppSidebar from './AppSidebar.vue'
import MobileNav from './MobileNav.vue'

defineProps<{
  active: ShellKey
}>()
</script>

<template>
  <!-- Root element: listeners and attrs from the page (e.g. drag & drop) fall through here. -->
  <main class="relative flex h-[100dvh] w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar class="max-md:hidden" :active="active" />
    <section class="min-w-0 flex-1 overflow-y-auto">
      <MobileNav class="md:hidden" :active="active" />
      <div class="mx-auto max-w-[1120px] px-5 py-6 sm:px-8 lg:px-12 lg:py-8">
        <slot />
      </div>
    </section>
    <slot name="overlay" />
  </main>
</template>
