<script setup lang="ts">
import { computed } from 'vue'
import { LogOut } from 'lucide-vue-next'

import { useAuthSession } from '@/features/auth/useAuthSession'
import { NAV_ITEMS, type NavKey } from '@/shared/navigation'

defineProps<{
  active: NavKey
}>()

const { session, logout } = useAuthSession()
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
