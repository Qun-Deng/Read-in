<script setup lang="ts">
import { computed } from 'vue'
import { Settings } from 'lucide-vue-next'

import { useAuthSession } from '@/features/auth/useAuthSession'
import { NAV_ITEMS, type ShellKey } from '@/shared/navigation'

defineProps<{
  active: ShellKey
}>()

const { session } = useAuthSession()
const displayName = computed(() => session.user?.nickname || session.user?.username || '读者')
</script>

<template>
  <aside class="flex w-[232px] shrink-0 flex-col border-r border-[#E5E2DC] bg-[#F3F1EC] px-6 py-8">
    <div>
      <p class="font-serif text-[30px] leading-none">Read/In</p>
      <p class="mt-3 text-[10px] tracking-[0.18em] text-[#8C8881]">PRIVATE READING ROOM</p>
    </div>

    <nav class="mt-16 space-y-1" aria-label="主导航">
      <RouterLink
        v-for="item in NAV_ITEMS"
        :key="item.key"
        :to="item.to"
        class="focus-ring flex w-full items-center gap-3 border-l-2 py-2.5 pl-3 text-sm"
        :class="active === item.key ? 'border-[#1A1918] text-[#1A1918]' : 'border-transparent text-[#7A7770] hover:text-[#1A1918]'"
        :aria-current="active === item.key ? 'page' : undefined"
      >
        <component :is="item.icon" :size="17" :stroke-width="1.6" aria-hidden="true" />
        {{ item.label }}
      </RouterLink>
    </nav>

    <RouterLink
      to="/settings"
      class="focus-ring -mx-2 mt-auto flex items-center gap-3 border-t border-[#E5E2DC] px-2 pt-5"
      :aria-current="active === 'settings' ? 'page' : undefined"
      aria-label="个人设置"
    >
      <span class="grid size-9 shrink-0 place-items-center rounded-full bg-[#1A1918] text-xs text-[#FCFBF9]" aria-hidden="true">
        {{ displayName.slice(0, 1).toUpperCase() }}
      </span>
      <span class="min-w-0 flex-1">
        <span class="block truncate text-sm text-[#1A1918]">{{ displayName }}</span>
        <span class="mt-0.5 block truncate text-[11px]" :class="active === 'settings' ? 'text-[#1A1918]' : 'text-[#8C8881]'">个人设置</span>
      </span>
      <Settings :size="15" class="shrink-0" :class="active === 'settings' ? 'text-[#1A1918]' : 'text-[#B4B0A8]'" aria-hidden="true" />
    </RouterLink>
  </aside>
</template>
