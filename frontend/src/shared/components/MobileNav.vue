<script setup lang="ts">
import { computed } from 'vue'

import { useAuthSession } from '@/features/auth/useAuthSession'
import { NAV_ITEMS, type ShellKey } from '@/shared/navigation'

defineProps<{
  active: ShellKey
}>()

const { session } = useAuthSession()
const initial = computed(() => (session.user?.nickname || session.user?.username || '读').slice(0, 1).toUpperCase())
</script>

<template>
  <header class="sticky top-0 z-30 border-b border-[#E5E2DC] bg-[#FCFBF9]/95 backdrop-blur">
    <div class="flex items-center justify-between px-5 pt-4">
      <RouterLink to="/" class="focus-ring font-serif text-[24px] leading-none">Read/In</RouterLink>
      <RouterLink
        to="/settings"
        class="focus-ring grid size-8 place-items-center rounded-full text-[11px]"
        :class="active === 'settings' ? 'bg-[#1A1918] text-[#FCFBF9] ring-2 ring-[#1A1918] ring-offset-2' : 'bg-[#1A1918] text-[#FCFBF9]'"
        :aria-current="active === 'settings' ? 'page' : undefined"
        aria-label="个人设置"
      >
        {{ initial }}
      </RouterLink>
    </div>
    <nav class="no-scrollbar mt-3 flex gap-5 overflow-x-auto px-5 text-[13px]" aria-label="移动端主导航">
      <RouterLink
        v-for="item in NAV_ITEMS"
        :key="item.key"
        :to="item.to"
        class="focus-ring shrink-0 whitespace-nowrap border-b pb-2.5"
        :class="active === item.key ? 'border-[#1A1918] text-[#1A1918]' : 'border-transparent text-[#7A7770]'"
        :aria-current="active === item.key ? 'page' : undefined"
      >
        {{ item.label }}
      </RouterLink>
    </nav>
  </header>
</template>
