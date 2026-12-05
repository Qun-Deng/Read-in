<script setup lang="ts">
import {
  BookOpen,
  ChartNoAxesColumnIncreasing,
  LogOut,
  NotebookTabs,
} from 'lucide-vue-next'
import { RouterLink, RouterView, useRouter } from 'vue-router'

import { useAuthStore } from '@/features/auth/auth-store'
import BrandMark from '@/shared/components/BrandMark.vue'

const auth = useAuthStore()
const router = useRouter()

const navItems = [
  { name: 'library', label: '书架', icon: BookOpen },
  { name: 'notes', label: '笔记', icon: NotebookTabs },
  { name: 'stats', label: '统计', icon: ChartNoAxesColumnIncreasing },
]

function logout(): void {
  auth.logout()
  void router.replace({ name: 'login' })
}
</script>

<template>
  <div class="min-h-screen bg-paper-100 text-ink-950">
    <aside
      class="fixed inset-y-0 left-0 z-20 hidden w-[88px] flex-col items-center border-r border-ink-950/8 bg-paper-50/90 py-5 backdrop-blur md:flex"
    >
      <RouterLink to="/" class="focus-ring rounded-xl" aria-label="Read-in 书架">
        <BrandMark compact />
      </RouterLink>

      <nav class="mt-12 flex w-full flex-1 flex-col items-center gap-2" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="focus-ring group flex w-[64px] flex-col items-center gap-1.5 rounded-xl px-2 py-3 text-ink-600 transition hover:bg-paper-200 hover:text-ink-950"
          active-class="!bg-ink-950 !text-paper-50"
        >
          <component :is="item.icon" :size="20" :stroke-width="1.8" />
          <span class="text-[11px] font-medium">{{ item.label }}</span>
        </RouterLink>
      </nav>

      <button
        type="button"
        class="focus-ring flex w-[64px] flex-col items-center gap-1.5 rounded-xl px-2 py-3 text-ink-600 transition hover:bg-paper-200 hover:text-ink-950"
        @click="logout"
      >
        <LogOut :size="19" :stroke-width="1.8" />
        <span class="text-[11px] font-medium">退出</span>
      </button>
    </aside>

    <div class="min-h-screen pb-20 md:pl-[88px] md:pb-0">
      <RouterView />
    </div>

    <nav
      class="fixed inset-x-3 bottom-3 z-30 flex items-center justify-around rounded-2xl border border-ink-950/10 bg-ink-950 p-1.5 shadow-[0_18px_45px_rgba(24,34,29,0.24)] md:hidden"
      aria-label="移动端主导航"
    >
      <RouterLink
        v-for="item in navItems"
        :key="item.name"
        :to="{ name: item.name }"
        class="focus-ring flex min-w-16 flex-col items-center gap-1 rounded-xl px-3 py-2 text-paper-50/65 transition"
        active-class="!bg-paper-50 !text-ink-950"
      >
        <component :is="item.icon" :size="19" :stroke-width="1.8" />
        <span class="text-[10px] font-semibold">{{ item.label }}</span>
      </RouterLink>
      <button
        type="button"
        class="focus-ring flex min-w-16 flex-col items-center gap-1 rounded-xl px-3 py-2 text-paper-50/65"
        @click="logout"
      >
        <LogOut :size="19" :stroke-width="1.8" />
        <span class="text-[10px] font-semibold">退出</span>
      </button>
    </nav>
  </div>
</template>
