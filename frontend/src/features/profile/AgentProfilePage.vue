<script setup lang="ts">
import { computed } from 'vue'
import { CalendarDays, UserRound } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import AppSidebar from '@/shared/components/AppSidebar.vue'

import PlanPanel from '@/features/plan/PlanPanel.vue'
import ProfilePanel from './ProfilePanel.vue'

type ProfileTab = 'profile' | 'plan'

const route = useRoute()
const router = useRouter()
const activeTab = computed<ProfileTab>(() => route.query.tab === 'plan' ? 'plan' : 'profile')

function selectTab(tab: ProfileTab): void {
  void router.replace({
    query: {
      ...route.query,
      tab: tab === 'plan' ? 'plan' : undefined,
    },
  })
}
</script>

<template>
  <main class="flex h-[100dvh] w-screen overflow-hidden bg-[#FCFBF9] text-[#1A1918]">
    <AppSidebar class="max-md:hidden" active="profile" stats-available />

    <section class="min-w-0 flex-1 overflow-y-auto">
      <header class="flex items-center justify-between gap-4 border-b border-[#E5E2DC] px-5 py-4 md:hidden">
        <RouterLink to="/" class="focus-ring font-serif text-[27px] leading-none">Read/In</RouterLink>
        <nav class="flex items-center gap-4 text-[11px] text-[#7A7770]" aria-label="移动端主导航">
          <RouterLink to="/" class="focus-ring hover:text-[#1A1918]">书架</RouterLink>
          <RouterLink to="/stats" class="focus-ring hover:text-[#1A1918]">统计</RouterLink>
          <span class="border-b border-[#1A1918] pb-0.5 text-[#1A1918]" aria-current="page">画像与计划</span>
        </nav>
      </header>

      <div class="mx-auto max-w-[1120px] px-5 py-7 sm:px-8 lg:px-12 lg:py-11">
        <header class="flex flex-wrap items-end justify-between gap-5 border-b border-[#E5E2DC] pb-7">
          <div>
            <p class="text-[10px] tracking-[0.2em] text-[#8C8881]">READER AGENT</p>
            <h1 class="mt-3 font-serif text-[36px] leading-none sm:text-[42px]">画像与计划</h1>
          </div>
          <p class="pb-1 text-xs text-[#7A7770]">版本、证据与下一步安排</p>
        </header>

        <nav class="mt-5 flex items-center gap-7 border-b border-[#E5E2DC]" role="tablist" aria-label="画像与计划">
          <button
            type="button"
            role="tab"
            class="focus-ring relative flex items-center gap-2 pb-3 text-sm"
            :class="activeTab === 'profile' ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
            :aria-selected="activeTab === 'profile'"
            @click="selectTab('profile')"
          >
            <UserRound :size="15" aria-hidden="true" />
            读者画像
            <span v-if="activeTab === 'profile'" class="absolute inset-x-0 -bottom-px h-px bg-[#1A1918]" aria-hidden="true" />
          </button>
          <button
            type="button"
            role="tab"
            class="focus-ring relative flex items-center gap-2 pb-3 text-sm"
            :class="activeTab === 'plan' ? 'text-[#1A1918]' : 'text-[#8C8881] hover:text-[#1A1918]'"
            :aria-selected="activeTab === 'plan'"
            @click="selectTab('plan')"
          >
            <CalendarDays :size="15" aria-hidden="true" />
            阅读计划
            <span v-if="activeTab === 'plan'" class="absolute inset-x-0 -bottom-px h-px bg-[#1A1918]" aria-hidden="true" />
          </button>
        </nav>

        <KeepAlive>
          <component :is="activeTab === 'profile' ? ProfilePanel : PlanPanel" />
        </KeepAlive>
      </div>
    </section>
  </main>
</template>
