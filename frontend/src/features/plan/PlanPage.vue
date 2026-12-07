<script setup lang="ts">
import { computed } from 'vue'
import { CalendarDays, UserRound } from 'lucide-vue-next'
import { useRoute, useRouter } from 'vue-router'

import AppShell from '@/shared/components/AppShell.vue'
import PageHeader from '@/shared/components/PageHeader.vue'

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
  <AppShell active="profile">
    <PageHeader eyebrow="READER AGENT" title="画像与计划">版本、证据与下一步安排</PageHeader>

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
  </AppShell>
</template>
