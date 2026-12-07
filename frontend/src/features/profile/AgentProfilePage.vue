<script setup lang="ts">
import AppSidebar from '@/shared/components/AppSidebar.vue'

import ProfilePanel from './ProfilePanel.vue'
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
            <h1 class="mt-3 font-serif text-[36px] leading-none sm:text-[42px]">读者画像</h1>
          </div>
          <p class="pb-1 text-xs text-[#7A7770]">理解你的阅读习惯，再安排下一步。</p>
        </header>

        <ProfilePanel />
      </div>
    </section>
  </main>
</template>
