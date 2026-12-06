<script setup lang="ts">
import { RefreshCw } from 'lucide-vue-next'
import { useRouter } from 'vue-router'

import { useAuthSession } from './useAuthSession'

const { session, logout } = useAuthSession()
const router = useRouter()

async function retry(): Promise<void> {
  if (session.restoring) return
  try {
    await session.restore()
    await router.replace(session.hasSession ? '/' : '/login')
  } catch {
    // The store keeps a retryable message without discarding the token.
  }
}
</script>

<template>
  <main class="grid min-h-screen place-items-center bg-[#FCFBF9] text-[#1A1918]">
    <section class="max-w-md px-8">
      <h1 class="font-serif text-2xl">连接暂时中断</h1>
      <p role="alert" class="mt-4 text-sm text-[#7A7770]">{{ session.restoreError || '暂时无法验证登录状态，请重试' }}</p>
      <div class="mt-8 flex items-center gap-6">
        <button type="button" :disabled="session.restoring" class="focus-ring flex h-11 items-center gap-2 rounded-md bg-[#1A1918] px-5 text-sm text-white disabled:opacity-60" @click="retry">
          <RefreshCw :size="15" :class="{ 'motion-safe:animate-spin': session.restoring }" aria-hidden="true" />
          {{ session.restoring ? '重试中' : '重试' }}
        </button>
        <button type="button" class="focus-ring text-sm text-[#7A7770]" @click="logout">退出登录</button>
      </div>
    </section>
  </main>
</template>
