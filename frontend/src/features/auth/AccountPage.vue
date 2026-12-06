<script setup lang="ts">
import { LogOut } from 'lucide-vue-next'

import { useAuthSession } from './useAuthSession'

const { session, logout } = useAuthSession()
</script>

<template>
  <main class="min-h-screen bg-[#FCFBF9] px-12 py-10 text-[#1A1918]">
    <header class="flex items-center justify-between border-b border-[#E5E2DC] pb-7">
      <p class="font-serif text-3xl">Read/In</p>
      <button type="button" class="focus-ring flex items-center gap-2 rounded px-3 py-2 text-sm text-[#7A7770] hover:text-[#1A1918]" @click="logout">
        <LogOut :size="16" aria-hidden="true" />退出登录
      </button>
    </header>
    <section class="mx-auto max-w-2xl py-20">
      <h1 class="font-serif text-3xl">{{ session.user?.nickname || session.user?.username }}</h1>
      <p class="mt-4 text-sm text-[#7A7770]">@{{ session.user?.username }}</p>
    </section>
  </main>
</template>
