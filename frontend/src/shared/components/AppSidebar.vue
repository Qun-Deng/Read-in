<script setup lang="ts">
import { computed } from 'vue'
import { BookOpen, ChartColumn, LogOut, NotebookPen, UserRound, Waves } from 'lucide-vue-next'

import { useAuthSession } from '@/features/auth/useAuthSession'

type NavKey = 'bookshelf' | 'notes' | 'echoes' | 'stats' | 'profile'

const props = withDefaults(defineProps<{
  active: NavKey
  statsAvailable?: boolean
}>(), {
  statsAvailable: false,
})

const { session, logout } = useAuthSession()
const displayName = computed(() => session.user?.nickname || session.user?.username || '读者')

const navItems = computed(() => [
  { key: 'bookshelf' as const, label: '我的书架', icon: BookOpen, to: '/', enabled: true },
  { key: 'notes' as const, label: '全部笔记', icon: NotebookPen, to: '/notes', enabled: true },
  { key: 'echoes' as const, label: '跨书回声', icon: Waves, to: '/echoes', enabled: true },
  { key: 'stats' as const, label: '阅读统计', icon: ChartColumn, to: '/stats', enabled: props.statsAvailable },
  { key: 'profile' as const, label: '画像与计划', icon: UserRound, to: '/profile', enabled: true },
])
</script>

<template>
  <aside class="flex w-[232px] shrink-0 flex-col border-r border-[#E5E2DC] bg-[#F3F1EC] px-6 py-8">
    <div>
      <p class="font-serif text-[30px] leading-none">Read/In</p>
      <p class="mt-3 text-[10px] tracking-[0.18em] text-[#8C8881]">PRIVATE READING ROOM</p>
    </div>

    <nav class="mt-16 space-y-1" aria-label="主导航">
      <template v-for="item in navItems" :key="item.key">
        <RouterLink
          v-if="item.to && item.enabled"
          :to="item.to"
          class="focus-ring flex w-full items-center gap-3 border-l-2 py-2.5 pl-3 text-sm"
          :class="active === item.key ? 'border-[#1A1918] text-[#1A1918]' : 'border-transparent text-[#7A7770] hover:text-[#1A1918]'"
          :aria-current="active === item.key ? 'page' : undefined"
        >
          <component :is="item.icon" :size="17" :stroke-width="1.6" aria-hidden="true" />
          {{ item.label }}
        </RouterLink>
        <span
          v-else
          class="flex w-full cursor-not-allowed items-center gap-3 border-l-2 border-transparent py-2.5 pl-3 text-sm text-[#B4B0A8]"
          aria-disabled="true"
        >
          <component :is="item.icon" :size="17" :stroke-width="1.6" aria-hidden="true" />
          {{ item.label }}
        </span>
      </template>
    </nav>

    <div class="mt-auto border-t border-[#E5E2DC] pt-5">
      <div class="flex items-center gap-3">
        <span class="grid size-9 place-items-center rounded-full bg-[#1A1918] text-xs text-[#FCFBF9]">
          {{ displayName.slice(0, 1).toUpperCase() }}
        </span>
        <div class="min-w-0">
          <p class="truncate text-sm text-[#1A1918]">{{ displayName }}</p>
          <p class="mt-0.5 truncate text-[11px] text-[#8C8881]">@{{ session.user?.username }}</p>
        </div>
      </div>
      <button type="button" class="focus-ring mt-5 flex items-center gap-2 text-xs text-[#7A7770] transition-colors hover:text-[#1A1918]" @click="logout">
        <LogOut :size="15" aria-hidden="true" />
        退出登录
      </button>
    </div>
  </aside>
</template>
